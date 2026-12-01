package io.cvvexxx.billings.config;

import org.springframework.security.core.AuthenticationException;

public class RoleLookupUnavailableException extends AuthenticationException {
    public RoleLookupUnavailableException(Throwable cause) {
        super("Не удалось проверить права пользователя", cause);
    }
}
