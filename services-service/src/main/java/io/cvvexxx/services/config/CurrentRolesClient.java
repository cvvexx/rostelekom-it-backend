package io.cvvexxx.services.config;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.client.JdkClientHttpRequestFactory;
import org.springframework.security.oauth2.server.resource.InvalidBearerTokenException;
import org.springframework.web.client.HttpClientErrorException;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientException;

import java.net.http.HttpClient;
import java.time.Duration;
import java.util.Arrays;
import java.util.Set;

public class CurrentRolesClient {
    private final RestClient client;

    public CurrentRolesClient(@Value("${rostelekom.uri.user-service}") String userServiceUrl) {
        var http = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(2)).build();
        var factory = new JdkClientHttpRequestFactory(http);
        factory.setReadTimeout(Duration.ofSeconds(3));
        client = RestClient.builder().baseUrl(userServiceUrl).requestFactory(factory).build();
    }

    // Передаём уже проверенный JWT. user-service определяет владельца по его sub.
    public Set<String> getRoles(String token) {
        try {
            String[] roles = client.get().uri("/internal/auth/current-roles")
                    .headers(headers -> headers.setBearerAuth(token))
                    .retrieve().body(String[].class);
            if (roles == null || Arrays.asList(roles).contains(null)) {
                throw new RoleLookupUnavailableException(null);
            }
            return Set.copyOf(Arrays.asList(roles));
        } catch (HttpClientErrorException.Unauthorized e) {
            throw new InvalidBearerTokenException("Access token rejected by user-service", e);
        } catch (RestClientException e) {
            throw new RoleLookupUnavailableException(e);
        }
    }
}
