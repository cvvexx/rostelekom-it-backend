package io.cvvexxx.services.subscription.service;

import io.cvvexxx.services.client.BillingServiceRestClient;
import io.cvvexxx.services.client.ChargeOutcome;
import io.cvvexxx.services.subscription.dto.CreateChargeDto;
import io.cvvexxx.services.subscription.dto.SubscriptionDto;
import io.cvvexxx.services.subscription.entity.Subscription;
import io.cvvexxx.services.subscription.entity.SubscriptionStatus;
import io.cvvexxx.services.subscription.exception.*;
import io.cvvexxx.services.subscription.repository.SubscriptionRepository;
import io.cvvexxx.services.tariff.entity.Tariff;
import io.cvvexxx.services.tariff.exception.TariffNotFoundException;
import io.cvvexxx.services.tariff.repository.TariffRepository;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;

import java.time.Duration;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.UUID;

@Service
@RequiredArgsConstructor
@Slf4j
public class SubscriptionService {

    @Value("${app.subscription.lease-ttl:300000}")
    private long leaseTtl;

    private final SubscriptionRepository subscriptionRepository;
    private final TariffRepository tariffRepository;
    private final TransactionTemplate transactionTemplate;
    private final BillingServiceRestClient billingClient;

    public SubscriptionDto subscribe(UUID userId, UUID tariffId) {
        UUID subscriptionId = UUID.randomUUID();
        Instant now = Instant.now().truncatedTo(ChronoUnit.MICROS);
        Instant lockedUntil = now.plus(Duration.ofMillis(leaseTtl));

        Tariff tariff = transactionTemplate.execute(status -> {
            Tariff found = tariffRepository.findById(tariffId)
                    .orElseThrow(() -> new TariffNotFoundException("tariff.not-found", tariffId));
            if (!found.isActive()) {
                throw new TariffInactiveException("tariff.inactive", tariffId);
            }

            int inserted = subscriptionRepository.insertActiveIfAbsent(
                    subscriptionId,
                    userId,
                    tariffId,
                    found.getCategory().name(),
                    found.getPrice(),
                    found.getCurrency(),
                    now,
                    found.getBillingPeriod().next(now),
                    lockedUntil
            );
            if (inserted == 0) {
                throw new SubscriptionAlreadyExistsException("subscription.already-exists", found.getCategory());
            }
            return found;
        });

        ChargeOutcome outcome;
        try {
            outcome = billingClient.createCharge(new CreateChargeDto(
                    userId,
                    tariff.getPrice(),
                    subscriptionId + ":" + now.getEpochSecond(),
                    "Оплата тарифа " + tariff.getName()
            ));
        } catch (RuntimeException e) {
            transactionTemplate.executeWithoutResult(status -> {
                subscriptionRepository.findByIdForUpdate(subscriptionId).ifPresent(sub -> {
                    sub.setStatus(SubscriptionStatus.SUSPENDED);
                    sub.setNextChargeAt(now);
                    sub.setChargeLockedUntil(null);
                });
            });
            throw e;
        }

        return switch (outcome) {
            case ChargeOutcome.Charged charged -> transactionTemplate.execute(status -> {
                Subscription subscription = subscriptionRepository.findByIdForUpdate(subscriptionId)
                        .orElseThrow(() -> new SubscriptionNotFoundException("subscription.not-found", subscriptionId));
                subscription.setLastChargeTransactionId(charged.transactionId());
                subscription.setChargeLockedUntil(null);
                return toDto(subscription);
            });
            case ChargeOutcome.Declined declined -> {
                transactionTemplate.executeWithoutResult(status -> subscriptionRepository.deleteById(subscriptionId));
                throw new ChargeDeclinedException(declined.code(), userId);
            }
            case ChargeOutcome.AccountClosed ignored -> {
                transactionTemplate.executeWithoutResult(status -> subscriptionRepository.deleteById(subscriptionId));
                throw new ChargeDeclinedException("charge.account-closed", userId);
            }
        };
    }

    public SubscriptionDto switchTariff(UUID userId, UUID subscriptionId, UUID newTariffId, boolean isAdmin) {
        UUID newSubscriptionId = UUID.randomUUID();
        Instant now = Instant.now().truncatedTo(ChronoUnit.MICROS);
        Instant lockedUntil = now.plus(Duration.ofMillis(leaseTtl));

        SwitchContext ctx = transactionTemplate.execute(status -> {
            Subscription old = (isAdmin
                    ? subscriptionRepository.findByIdForUpdate(subscriptionId)
                    : subscriptionRepository.findByIdAndUserIdForUpdate(subscriptionId, userId))
                    .orElseThrow(() -> new SubscriptionNotFoundException("subscription.not-found", subscriptionId));
            if (old.getStatus() == SubscriptionStatus.CANCELED) {
                throw new SubscriptionAlreadyCanceledException("subscription.already-canceled", subscriptionId);
            }
            if (old.getStatus() == SubscriptionStatus.ACTIVE
                    && old.getChargeLockedUntil() != null
                    && old.getChargeLockedUntil().isAfter(now)) {
                throw new SubscriptionSwitchNotAllowedException("subscription.switch.in-progress", subscriptionId);
            }

            Tariff newTariff = tariffRepository.findById(newTariffId)
                    .orElseThrow(() -> new TariffNotFoundException("tariff.not-found", newTariffId));
            if (!newTariff.isActive()) {
                throw new TariffInactiveException("tariff.inactive", newTariffId);
            }
            if (old.getTariff().getId().equals(newTariffId)) {
                throw new SubscriptionSwitchNotAllowedException("subscription.switch.same-tariff", newTariffId);
            }
            if (old.getCategory() != newTariff.getCategory()) {
                throw new SubscriptionSwitchNotAllowedException(
                        "subscription.switch.category-mismatch", old.getCategory(), newTariff.getCategory());
            }

            Instant previousLockedUntil = old.getChargeLockedUntil();
            Instant effectiveLock = (previousLockedUntil != null && previousLockedUntil.isAfter(lockedUntil))
                    ? previousLockedUntil
                    : lockedUntil;
            old.setChargeLockedUntil(effectiveLock);

            return new SwitchContext(old.getUserId(), newTariff, previousLockedUntil);
        });

        // 2. Списываем стоимость нового тарифа вне транзакции БД (если не хватит денег — старая подписка останется цела)
        ChargeOutcome outcome;
        try {
            outcome = billingClient.createCharge(new CreateChargeDto(
                    ctx.ownerUserId(),
                    ctx.newTariff().getPrice(),
                    newSubscriptionId + ":" + now.getEpochSecond(),
                    "Смена тарифа на " + ctx.newTariff().getName()
            ));
        } catch (RuntimeException e) {
            restoreLock(subscriptionId, ctx.previousLockedUntil());
            throw e;
        }

        // 3. Фиксируем результат
        return switch (outcome) {
            case ChargeOutcome.Charged charged -> transactionTemplate.execute(status -> {
                Subscription old = subscriptionRepository.findByIdForUpdate(subscriptionId)
                        .orElseThrow(() -> new SubscriptionNotFoundException("subscription.not-found", subscriptionId));
                if (old.getStatus() == SubscriptionStatus.CANCELED) {
                    log.warn("Списали {} при смене подписки {}, но она уже отменена. Транзакция {}",
                            ctx.newTariff().getPrice(), subscriptionId, charged.transactionId());
                    throw new SubscriptionAlreadyCanceledException("subscription.already-canceled", subscriptionId);
                }

                old.setStatus(SubscriptionStatus.CANCELED);
                old.setCanceledAt(now);
                old.setCancelAtPeriodEnd(false);
                old.setChargeLockedUntil(null);
                // Сначала отправляем UPDATE в БД, чтобы освободить уникальный индекс по (user_id, category)
                subscriptionRepository.flush();

                int inserted = subscriptionRepository.insertActiveWithTransaction(
                        newSubscriptionId,
                        ctx.ownerUserId(),
                        ctx.newTariff().getId(),
                        ctx.newTariff().getCategory().name(),
                        ctx.newTariff().getPrice(),
                        ctx.newTariff().getCurrency(),
                        now,
                        ctx.newTariff().getBillingPeriod().next(now),
                        charged.transactionId()
                );
                if (inserted == 0) {
                    throw new SubscriptionAlreadyExistsException("subscription.already-exists", ctx.newTariff().getCategory());
                }

                Subscription created = subscriptionRepository.findWithTariffById(newSubscriptionId)
                        .orElseThrow(() -> new SubscriptionNotFoundException("subscription.not-found", newSubscriptionId));
                return toDto(created);
            });
            case ChargeOutcome.Declined declined -> {
                restoreLock(subscriptionId, ctx.previousLockedUntil());
                throw new ChargeDeclinedException(declined.code(), ctx.ownerUserId());
            }
            case ChargeOutcome.AccountClosed ignored -> {
                transactionTemplate.executeWithoutResult(status ->
                        subscriptionRepository.findByIdForUpdate(subscriptionId).ifPresent(old -> {
                            if (old.getStatus() != SubscriptionStatus.CANCELED) {
                                old.setStatus(SubscriptionStatus.CANCELED);
                                old.setCanceledAt(now);
                                old.setCancelAtPeriodEnd(false);
                                old.setChargeLockedUntil(null);
                            }
                        })
                );
                throw new ChargeDeclinedException("charge.account-closed", ctx.ownerUserId());
            }
        };
    }

    @Transactional(readOnly = true)
    public Page<SubscriptionDto> getMySubscriptions(UUID userId, Pageable pageable) {
        return subscriptionRepository.findByUserId(userId, pageable).map(this::toDto);
    }


    @Transactional(readOnly = true)
    public SubscriptionDto getSubscription(UUID userId, UUID subscriptionId, boolean isAdmin) {
        Subscription subscription = (isAdmin
                ? subscriptionRepository.findWithTariffById(subscriptionId)
                : subscriptionRepository.findByIdAndUserId(subscriptionId, userId))
                .orElseThrow(() -> new SubscriptionNotFoundException("subscription.not-found", subscriptionId));
        return toDto(subscription);
    }

    @Transactional
    public SubscriptionDto cancelSubscription(UUID userId, UUID subscriptionId, boolean immediate, boolean isAdmin) {
        Subscription subscription = (isAdmin
                ? subscriptionRepository.findByIdForUpdate(subscriptionId)
                : subscriptionRepository.findByIdAndUserIdForUpdate(subscriptionId, userId))
                .orElseThrow(() -> new SubscriptionNotFoundException("subscription.not-found", subscriptionId));

        if (subscription.getStatus() == SubscriptionStatus.CANCELED) {
            throw new SubscriptionAlreadyCanceledException("subscription.already-canceled", subscriptionId);
        }

        if (immediate || subscription.getStatus() == SubscriptionStatus.SUSPENDED) {
            subscription.setStatus(SubscriptionStatus.CANCELED);
            subscription.setCanceledAt(Instant.now());
            subscription.setCancelAtPeriodEnd(false);
            subscription.setChargeLockedUntil(null);
        } else {
            subscription.setCancelAtPeriodEnd(true);
        }

        return toDto(subscription);
    }


    private SubscriptionDto toDto(Subscription s) {
        Tariff tariff = s.getTariff();
        return new SubscriptionDto(
                s.getId(),
                s.getUserId(),
                tariff.getId(),
                tariff.getName(),
                tariff.getCategory(),
                s.getStatus(),
                s.getPrice(),
                s.getCurrency(),
                tariff.getBillingPeriod(),
                s.getCurrentPeriodStart(),
                s.getNextChargeAt(),
                s.isCancelAtPeriodEnd(),
                s.getCanceledAt(),
                s.getLastChargeTransactionId(),
                s.getCreatedAt()
        );
    }

    private void restoreLock(UUID subscriptionId, Instant previousLockedUntil) {
        transactionTemplate.executeWithoutResult(status ->
                subscriptionRepository.findByIdForUpdate(subscriptionId).ifPresent(old -> {
                    if (old.getStatus() != SubscriptionStatus.CANCELED) {
                        old.setChargeLockedUntil(previousLockedUntil);
                    }
                })
        );
    }

    private record SwitchContext(
            UUID ownerUserId,
            Tariff newTariff,
            Instant previousLockedUntil
    ){
    }
}
