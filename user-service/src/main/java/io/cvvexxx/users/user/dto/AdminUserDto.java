package io.cvvexxx.users.user.dto;

import io.cvvexxx.users.user.entity.Role;
import io.cvvexxx.users.user.entity.User;

import java.util.Set;
import java.util.UUID;

public record AdminUserDto(
        UUID id,
        String phone,
        String firstName,
        String lastName,
        String middleName,
        Set<Role> roles
) {
    public static AdminUserDto from(User user) {
        return new AdminUserDto(user.getId(), user.getPhone(), user.getFirstName(), user.getLastName(),
                user.getMiddleName(), Set.copyOf(user.getRoles()));
    }
}
