package io.cvvexxx.services.tariff.entity;

import java.time.Instant;
import java.time.ZoneOffset;
import java.time.temporal.ChronoUnit;

public enum BillingPeriod {
    MONTH,
    MINUTE;

    //Дата следующего списания, для каждого периода свое
    public Instant next(Instant from) {
        return switch (this) {
            case MONTH -> from.atOffset(ZoneOffset.UTC).plusMonths(1).toInstant();
            case MINUTE -> from.plus(1, ChronoUnit.MINUTES);
        };
    }
}
