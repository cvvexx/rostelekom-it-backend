package io.cvvexxx.billings.config;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.security.core.GrantedAuthority;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.security.oauth2.server.resource.authentication.JwtAuthenticationConverter;

import java.util.List;
import java.util.Set;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;
import static org.mockito.Mockito.verifyNoInteractions;

class JwtAuthenticationConverterTest {

    private final CurrentRolesClient client = mock(CurrentRolesClient.class);
    private final JwtAuthenticationConverter converter = new SecurityBeans().jwtAuthenticationConverter(client);

    @Test
    @DisplayName("Роли из claim roles получают префикс ROLE_, пустые и дубли отбрасываются")
    void rolesClaimIsMappedToAuthorities() {
        when(client.getRoles("t")).thenReturn(Set.of("USER", "ADMIN"), Set.of("USER"));
        Jwt token = Jwt.withTokenValue("t").header("alg", "RS256")
                .claim("roles", List.of("USER", "ROLE_ADMIN", " ", "USER")).build();
        assertThat(roles(token)).containsExactly("ROLE_USER", "ROLE_ADMIN");
        assertThat(roles(token)).containsExactly("ROLE_USER");
    }

    @Test
    @DisplayName("Нет claim roles — пустой список ролей, а не NPE")
    void missingRolesClaim_givesNoRoles() {
        assertThat(roles(Jwt.withTokenValue("t").header("alg", "RS256").subject("u").build())).isEmpty();
    }

    @Test
    void ordinaryUserDoesNotNeedRoleLookup() {
        Jwt token = Jwt.withTokenValue("t").header("alg", "RS256").claim("roles", List.of("USER")).build();
        assertThat(roles(token)).containsExactly("ROLE_USER");
        verifyNoInteractions(client);
    }

    //Spring Security 7 сам добавляет FACTOR_BEARER, нас интересуют только роли
    private List<String> roles(Jwt jwt) {
        return converter.convert(jwt).getAuthorities().stream()
                .map(GrantedAuthority::getAuthority)
                .filter(authority -> authority.startsWith("ROLE_"))
                .toList();
    }
}
