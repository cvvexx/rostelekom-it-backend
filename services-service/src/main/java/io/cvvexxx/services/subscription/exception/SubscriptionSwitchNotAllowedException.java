package io.cvvexxx.services.subscription.exception;

import io.cvvexxx.services.advice.LocalizedException;

public class SubscriptionSwitchNotAllowedException extends LocalizedException {
    public SubscriptionSwitchNotAllowedException(String messageCode, Object... args) {
        super(messageCode, args);
    }
}
