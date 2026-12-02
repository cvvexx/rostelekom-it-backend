package io.cvvexxx.users.sms;

public class SmsDeliveryException extends RuntimeException {
    public SmsDeliveryException() {
        super("Не удалось подтвердить отправку SMS");
    }
}
