package io.cvvexxx.users.user.controller;

import io.cvvexxx.users.user.dto.AdminUserDto;
import io.cvvexxx.users.user.service.AdminService;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import lombok.RequiredArgsConstructor;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.web.PagedModel;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.util.UUID;

@RestController
@RequiredArgsConstructor
@RequestMapping("/api/admin")
@PreAuthorize("hasRole('ADMIN')")
public class AdminController {

    private final AdminService adminService;

    @GetMapping("/admins")
    public ResponseEntity<PagedModel<AdminUserDto>> listAdmins(
            @RequestParam(defaultValue = "0") @Min(0) int page,
            @RequestParam(defaultValue = "20") @Min(1) @Max(100) int size
    ) {
        return ResponseEntity.ok(new PagedModel<>(adminService.listAdmins(PageRequest.of(page, size))));
    }

    @GetMapping("/users/by-phone")
    public ResponseEntity<AdminUserDto> findUser(@RequestParam String phone) {
        return ResponseEntity.ok(adminService.findUser(phone));
    }

    @PutMapping("/admins/{userId}")
    @PreAuthorize("hasRole('ROOT')")
    public ResponseEntity<Void> grantAdmin(
            @AuthenticationPrincipal Jwt jwt,
            @PathVariable UUID userId
    ) {
        adminService.setAdminRole(currentUserId(jwt), userId, true);
        return ResponseEntity.noContent().build();
    }

    @DeleteMapping("/admins/{userId}")
    @PreAuthorize("hasRole('ROOT')")
    public ResponseEntity<Void> revokeAdmin(
            @AuthenticationPrincipal Jwt jwt,
            @PathVariable UUID userId
    ) {
        adminService.setAdminRole(currentUserId(jwt), userId, false);
        return ResponseEntity.noContent().build();
    }

    private UUID currentUserId(Jwt jwt) {
        return UUID.fromString(jwt.getSubject());
    }
}
