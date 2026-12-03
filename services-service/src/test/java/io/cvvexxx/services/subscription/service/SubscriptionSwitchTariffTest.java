package io.cvvexxx.services.subscription.service;

import io.cvvexxx.services.client.BillingServiceRestClient;
import io.cvvexxx.services.client.ChargeOutcome;
import io.cvvexxx.services.subscription.dto.CreateChargeDto;
import io.cvvexxx.services.subscription.dto.SubscriptionDto;
import io.cvvexxx.services.subscription.entity.Subscription;
import io.cvvexxx.services.subscription.entity.SubscriptionStatus;
import io.cvvexxx.services.subscription.exception.ChargeDeclinedException;
import io.cvvexxx.services.subscription.exception.SubscriptionAlreadyCanceledException;
import io.cvvexxx.services.subscription.exception.SubscriptionSwitchNotAllowedException;
import io.cvvexxx.services.subscription.exception.TariffInactiveException;
import io.cvvexxx.services.subscription.repository.SubscriptionRepository;
import io.cvvexxx.services.tariff.entity.BillingPeriod;
import io.cvvexxx.services.tariff.entity.Tariff;
import io.cvvexxx.services.tariff.entity.TariffCategory;
import io.cvvexxx.services.tariff.repository.TariffRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.InOrder;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.transaction.TransactionStatus;
import org.springframework.transaction.support.SimpleTransactionStatus;
import org.springframework.transaction.support.TransactionCallback;
import org.springframework.transaction.support.TransactionTemplate;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.Optional;
import java.util.UUID;
import java.util.function.Consumer;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.*;

@ExtendWith(MockitoExtension.class)
class SubscriptionSwitchTariffTest {

    @Mock
    private SubscriptionRepository subscriptionRepository;

    @Mock
    private TariffRepository tariffRepository;

    @Mock
    private BillingServiceRestClient billingClient;

    private SubscriptionService subscriptionService;

    private UUID userId;
    private Tariff oldTariff;
    private Tariff newTariff;

    @BeforeEach
    void setUp() {
        TransactionTemplate transactionTemplate = new TransactionTemplate() {
            @Override
            public <T> T execute(TransactionCallback<T> action) {
                return action.doInTransaction(new SimpleTransactionStatus());
            }

            @Override
            public void executeWithoutResult(Consumer<TransactionStatus> action) {
                action.accept(new SimpleTransactionStatus());
            }
        };

        subscriptionService = new SubscriptionService(
                subscriptionRepository,
                tariffRepository,
                transactionTemplate,
                billingClient
        );
        ReflectionTestUtils.setField(subscriptionService, "leaseTtl", 300_000L);

        userId = UUID.randomUUID();
        oldTariff = tariff("Интернет 100", TariffCategory.INTERNET, new BigDecimal("500.00"), true);
        newTariff = tariff("Интернет 500", TariffCategory.INTERNET, new BigDecimal("900.00"), true);
    }

    @Test
    void switchTariff_activeSubscription_cancelsOldAndCreatesNew() {
        Subscription oldSub = subscription(oldTariff, SubscriptionStatus.ACTIVE, null);
        UUID txId = UUID.randomUUID();

        when(subscriptionRepository.findByIdAndUserIdForUpdate(oldSub.getId(), userId))
                .thenReturn(Optional.of(oldSub));
        when(tariffRepository.findById(newTariff.getId())).thenReturn(Optional.of(newTariff));
        when(billingClient.createCharge(any())).thenReturn(new ChargeOutcome.Charged(txId));
        when(subscriptionRepository.findByIdForUpdate(oldSub.getId())).thenReturn(Optional.of(oldSub));
        when(subscriptionRepository.insertActiveWithTransaction(
                any(), eq(userId), eq(newTariff.getId()), eq("INTERNET"),
                eq(newTariff.getPrice()), eq("RUB"), any(), any(), eq(txId)
        )).thenReturn(1);
        when(subscriptionRepository.findWithTariffById(any())).thenAnswer(inv -> Optional.of(
                Subscription.builder()
                        .id(inv.getArgument(0))
                        .userId(userId)
                        .tariff(newTariff)
                        .category(newTariff.getCategory())
                        .status(SubscriptionStatus.ACTIVE)
                        .price(newTariff.getPrice())
                        .currency("RUB")
                        .currentPeriodStart(Instant.now())
                        .nextChargeAt(Instant.now().plusSeconds(3600))
                        .lastChargeTransactionId(txId)
                        .build()
        ));

        SubscriptionDto result = subscriptionService.switchTariff(userId, oldSub.getId(), newTariff.getId(), false);

        assertThat(oldSub.getStatus()).isEqualTo(SubscriptionStatus.CANCELED);
        assertThat(oldSub.getCanceledAt()).isNotNull();
        assertThat(oldSub.isCancelAtPeriodEnd()).isFalse();
        assertThat(oldSub.getChargeLockedUntil()).isNull();

        assertThat(result.tariffId()).isEqualTo(newTariff.getId());
        assertThat(result.tariffCategory()).isEqualTo(TariffCategory.INTERNET);
        assertThat(result.price()).isEqualByComparingTo("900.00");
        assertThat(result.lastChargeTransactionId()).isEqualTo(txId);

        // Проверяем, что списалась именно цена нового тарифа
        ArgumentCaptor<CreateChargeDto> chargeCaptor = ArgumentCaptor.forClass(CreateChargeDto.class);
        verify(billingClient).createCharge(chargeCaptor.capture());
        assertThat(chargeCaptor.getValue().amount()).isEqualByComparingTo("900.00");
        assertThat(chargeCaptor.getValue().userId()).isEqualTo(userId);

        // flush обязан пройти до insertActiveWithTransaction, иначе упадёт partial unique index
        InOrder inOrder = inOrder(subscriptionRepository);
        inOrder.verify(subscriptionRepository).flush();
        inOrder.verify(subscriptionRepository).insertActiveWithTransaction(
                eq(result.id()), eq(userId), eq(newTariff.getId()), eq("INTERNET"),
                eq(newTariff.getPrice()), eq("RUB"), any(), any(), eq(txId)
        );
    }

    @Test
    void switchTariff_suspendedWithFutureRetryBackoff_isAllowed() {
        Instant retryBackoff = Instant.now().plusSeconds(7200);
        Subscription oldSub = subscription(oldTariff, SubscriptionStatus.SUSPENDED, retryBackoff);
        UUID txId = UUID.randomUUID();

        when(subscriptionRepository.findByIdAndUserIdForUpdate(oldSub.getId(), userId))
                .thenReturn(Optional.of(oldSub));
        when(tariffRepository.findById(newTariff.getId())).thenReturn(Optional.of(newTariff));
        when(billingClient.createCharge(any())).thenReturn(new ChargeOutcome.Charged(txId));
        when(subscriptionRepository.findByIdForUpdate(oldSub.getId())).thenReturn(Optional.of(oldSub));
        when(subscriptionRepository.insertActiveWithTransaction(
                any(), eq(userId), eq(newTariff.getId()), eq("INTERNET"),
                eq(newTariff.getPrice()), eq("RUB"), any(), any(), eq(txId)
        )).thenReturn(1);
        when(subscriptionRepository.findWithTariffById(any())).thenAnswer(inv -> Optional.of(Subscription.builder()
                .id(inv.getArgument(0))
                .userId(userId)
                .tariff(newTariff)
                .category(newTariff.getCategory())
                .status(SubscriptionStatus.ACTIVE)
                .price(newTariff.getPrice())
                .currency("RUB")
                .currentPeriodStart(Instant.now())
                .nextChargeAt(Instant.now().plusSeconds(3600))
                .lastChargeTransactionId(txId)
                .build()
        ));

        SubscriptionDto result = subscriptionService.switchTariff(userId, oldSub.getId(), newTariff.getId(), false);

        assertThat(result.status()).isEqualTo(SubscriptionStatus.ACTIVE);
        assertThat(oldSub.getStatus()).isEqualTo(SubscriptionStatus.CANCELED);
    }

    @Test
    void switchTariff_chargeDeclined_restoresPreviousLockAndKeepsOldSubscription() {
        Instant previousLock = Instant.now().plusSeconds(3600);
        Subscription oldSub = subscription(oldTariff, SubscriptionStatus.SUSPENDED, previousLock);

        when(subscriptionRepository.findByIdAndUserIdForUpdate(oldSub.getId(), userId))
                .thenReturn(Optional.of(oldSub));
        when(tariffRepository.findById(newTariff.getId())).thenReturn(Optional.of(newTariff));
        when(billingClient.createCharge(any()))
                .thenReturn(new ChargeOutcome.Declined("charge.insufficient-funds"));
        when(subscriptionRepository.findByIdForUpdate(oldSub.getId())).thenReturn(Optional.of(oldSub));

        assertThatThrownBy(() -> subscriptionService.switchTariff(userId, oldSub.getId(), newTariff.getId(), false))
                .isInstanceOf(ChargeDeclinedException.class)
                .hasMessage("charge.insufficient-funds");

        assertThat(oldSub.getStatus()).isEqualTo(SubscriptionStatus.SUSPENDED);
        assertThat(oldSub.getChargeLockedUntil()).isEqualTo(previousLock);
        verify(subscriptionRepository, never()).insertActiveWithTransaction(
                any(), any(), any(), any(), any(), any(), any(), any(), any()
        );
    }

    @Test
    void switchTariff_accountClosed_cancelsOldSubscriptionAndThrows() {
        Subscription oldSub = subscription(oldTariff, SubscriptionStatus.ACTIVE, null);

        when(subscriptionRepository.findByIdAndUserIdForUpdate(oldSub.getId(), userId))
                .thenReturn(Optional.of(oldSub));
        when(tariffRepository.findById(newTariff.getId())).thenReturn(Optional.of(newTariff));
        when(billingClient.createCharge(any())).thenReturn(new ChargeOutcome.AccountClosed());
        when(subscriptionRepository.findByIdForUpdate(oldSub.getId())).thenReturn(Optional.of(oldSub));

        assertThatThrownBy(() -> subscriptionService.switchTariff(userId, oldSub.getId(), newTariff.getId(), false))
                .isInstanceOf(ChargeDeclinedException.class)
                .hasMessage("charge.account-closed");

        assertThat(oldSub.getStatus()).isEqualTo(SubscriptionStatus.CANCELED);
        assertThat(oldSub.getCanceledAt()).isNotNull();
        assertThat(oldSub.getChargeLockedUntil()).isNull();
    }

    @Test
    void switchTariff_billingThrowsRuntimeException_restoresLockAndRethrows() {
        Subscription oldSub = subscription(oldTariff, SubscriptionStatus.ACTIVE, null);

        when(subscriptionRepository.findByIdAndUserIdForUpdate(oldSub.getId(), userId))
                .thenReturn(Optional.of(oldSub));
        when(tariffRepository.findById(newTariff.getId())).thenReturn(Optional.of(newTariff));
        when(billingClient.createCharge(any())).thenThrow(new RuntimeException("billing timeout"));
        when(subscriptionRepository.findByIdForUpdate(oldSub.getId())).thenReturn(Optional.of(oldSub));

        assertThatThrownBy(() -> subscriptionService.switchTariff(userId, oldSub.getId(), newTariff.getId(), false))
                .isInstanceOf(RuntimeException.class)
                .hasMessage("billing timeout");assertThat(oldSub.getStatus()).isEqualTo(SubscriptionStatus.ACTIVE);
        assertThat(oldSub.getChargeLockedUntil()).isNull();
    }

    @Test
    void switchTariff_categoryMismatch_throwsWithoutCharging() {
        Tariff tvTariff = tariff("ТВ Базовый", TariffCategory.TV, new BigDecimal("400.00"), true);
        Subscription oldSub = subscription(oldTariff, SubscriptionStatus.ACTIVE, null);

        when(subscriptionRepository.findByIdAndUserIdForUpdate(oldSub.getId(), userId))
                .thenReturn(Optional.of(oldSub));
        when(tariffRepository.findById(tvTariff.getId())).thenReturn(Optional.of(tvTariff));

        assertThatThrownBy(() -> subscriptionService.switchTariff(userId, oldSub.getId(), tvTariff.getId(), false))
                .isInstanceOf(SubscriptionSwitchNotAllowedException.class)
                .hasMessage("subscription.switch.category-mismatch");

        verifyNoInteractions(billingClient);
    }

    @Test
    void switchTariff_sameTariff_throwsWithoutCharging() {
        Subscription oldSub = subscription(oldTariff, SubscriptionStatus.ACTIVE, null);

        when(subscriptionRepository.findByIdAndUserIdForUpdate(oldSub.getId(), userId))
                .thenReturn(Optional.of(oldSub));
        when(tariffRepository.findById(oldTariff.getId())).thenReturn(Optional.of(oldTariff));

        assertThatThrownBy(() -> subscriptionService.switchTariff(userId, oldSub.getId(), oldTariff.getId(), false))
                .isInstanceOf(SubscriptionSwitchNotAllowedException.class)
                .hasMessage("subscription.switch.same-tariff");

        verifyNoInteractions(billingClient);
    }

    @Test
    void switchTariff_activeSubscriptionLockedInProgress_throwsWithoutCharging() {
        Subscription oldSub = subscription(oldTariff, SubscriptionStatus.ACTIVE, Instant.now().plusSeconds(60));

        when(subscriptionRepository.findByIdAndUserIdForUpdate(oldSub.getId(), userId))
                .thenReturn(Optional.of(oldSub));

        assertThatThrownBy(() -> subscriptionService.switchTariff(userId, oldSub.getId(), newTariff.getId(), false))
                .isInstanceOf(SubscriptionSwitchNotAllowedException.class)
                .hasMessage("subscription.switch.in-progress");

        verifyNoInteractions(billingClient);
    }

    @Test
    void switchTariff_canceledSubscription_throwsWithoutCharging() {
        Subscription oldSub = subscription(oldTariff, SubscriptionStatus.CANCELED, null);

        when(subscriptionRepository.findByIdAndUserIdForUpdate(oldSub.getId(), userId))
                .thenReturn(Optional.of(oldSub));

        assertThatThrownBy(() -> subscriptionService.switchTariff(userId, oldSub.getId(), newTariff.getId(), false))
                .isInstanceOf(SubscriptionAlreadyCanceledException.class);

        verifyNoInteractions(billingClient);
    }

    @Test
    void switchTariff_inactiveTargetTariff_throwsWithoutCharging() {
        Tariff archivedTariff = tariff("Архивный", TariffCategory.INTERNET, new BigDecimal("300.00"), false);
        Subscription oldSub = subscription(oldTariff, SubscriptionStatus.ACTIVE, null);

        when(subscriptionRepository.findByIdAndUserIdForUpdate(oldSub.getId(), userId))
                .thenReturn(Optional.of(oldSub));
        when(tariffRepository.findById(archivedTariff.getId())).thenReturn(Optional.of(archivedTariff));

        assertThatThrownBy(() -> subscriptionService.switchTariff(userId, oldSub.getId(), archivedTariff.getId(), false))
                .isInstanceOf(TariffInactiveException.class);

        verifyNoInteractions(billingClient);
    }

    private Tariff tariff(String name, TariffCategory category, BigDecimal price, boolean active) {
        return Tariff.builder()
                .id(UUID.randomUUID())
                .name(name)
                .category(category)
                .price(price)
                .currency("RUB")
                .billingPeriod(BillingPeriod.MONTH)
                .active(active)
                .build();
    }

    private Subscription subscription(Tariff tariff, SubscriptionStatus status, Instant lockedUntil) {
        Instant now = Instant.now();
        return Subscription.builder()
                .id(UUID.randomUUID())
                .userId(userId)
                .tariff(tariff)
                .category(tariff.getCategory())
                .status(status)
                .price(tariff.getPrice())
                .currency("RUB")
                .currentPeriodStart(now.minusSeconds(3600))
                .nextChargeAt(now.plusSeconds(3600))
                .chargeLockedUntil(lockedUntil)
                .build();
    }
}