package io.cvvexxx.services.subscription.dto;

import jakarta.validation.constraints.NotNull;

import java.util.UUID;

public record SwitchTariffDto(
    @NotNull(message = "{validation.subscription-switch.tariff-id.required}")
    UUID tariffId
){}
