package io.cvvexxx.users.user.service;

import io.cvvexxx.users.phone.PhoneNumbersUtils;
import io.cvvexxx.users.user.dto.AdminUserDto;
import io.cvvexxx.users.user.entity.Role;
import io.cvvexxx.users.user.entity.User;
import io.cvvexxx.users.user.exception.UserNotFoundException;
import io.cvvexxx.users.user.repository.UserRepository;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.UUID;

@Service
@RequiredArgsConstructor
@Slf4j
@Transactional(readOnly = true)
public class AdminService {

    private final UserRepository users;

    public Page<AdminUserDto> listAdmins(Pageable pageable) {
        return users.findByRolesContainingOrderById(Role.ADMIN, pageable).map(AdminUserDto::from);
    }

    public AdminUserDto findUser(String phone) {
        return users.findByPhone(PhoneNumbersUtils.normalize(phone)).map(AdminUserDto::from)
                .orElseThrow(() -> new UserNotFoundException("admin.user-not-found"));
    }

    @Transactional
    public void setAdminRole(UUID actorId, UUID userId, boolean grant) {
        if (!users.existsByIdAndRolesContaining(actorId, Role.ROOT)) {
            throw new AccessDeniedException("ROOT required");
        }
        User user = users.findForRoleUpdate(userId)
                .orElseThrow(() -> new UserNotFoundException("user.not-found", userId));
        if (user.getRoles().contains(Role.ROOT)) {
            throw new AccessDeniedException("ROOT account is protected");
        }
        boolean changed = grant ? user.getRoles().add(Role.ADMIN) : user.getRoles().remove(Role.ADMIN);
        if (changed) {
            log.info("ROOT {} {} ADMIN for user {}", actorId, grant ? "granted" : "revoked", userId);
        }
    }
}
