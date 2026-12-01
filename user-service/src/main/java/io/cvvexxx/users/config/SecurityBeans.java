package io.cvvexxx.users.config;

import io.cvvexxx.users.user.entity.Role;
import io.cvvexxx.users.user.repository.UserRepository;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.dao.DataAccessException;
import org.springframework.http.HttpMethod;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.config.annotation.web.configurers.AbstractHttpConfigurer;
import org.springframework.security.config.http.SessionCreationPolicy;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.oauth2.server.resource.authentication.JwtAuthenticationConverter;
import org.springframework.security.oauth2.server.resource.web.BearerTokenAuthenticationEntryPoint;
import org.springframework.security.oauth2.server.resource.web.access.BearerTokenAccessDeniedHandler;
import org.springframework.security.web.AuthenticationEntryPoint;
import org.springframework.security.web.SecurityFilterChain;
import org.springframework.security.web.access.AccessDeniedHandler;
import org.springframework.web.servlet.HandlerExceptionResolver;

import java.util.Collection;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Collectors;

@Configuration //Класс-конфиг: при старте Spring вызовет все @Bean-методы внутри и сохранит их результаты
public class SecurityBeans {

    //Основной бин конфигурации для Spring Security, определяет цепочку фильтров, которые проходит запрос перед тем,
    //как дойти до самого контроллера
    //@Bean - Spring вызывает метод один раз при старте и подставляет результат туда, где этот тип нужен
    //(как функция для Depends() в FastAPI, только объект один на все приложение). Параметры метода подставляет сам
    @Bean
    public SecurityFilterChain securityFilterChain(
            HttpSecurity http,
            JwtAuthenticationConverter jwtAuthenticationConverter,
            AuthenticationEntryPoint authenticationEntryPoint,
            AccessDeniedHandler accessDeniedHandler
    ) {
        return http
                .csrf(AbstractHttpConfigurer::disable)
                .authorizeHttpRequests(
                        request -> request
                                .requestMatchers("/api/auth/**").permitAll()
                                .requestMatchers(HttpMethod.GET, "/.well-known/jwks.json").permitAll()
                                //Выдача сервисного токена: сервис ещё без токена, проверка по clientId/clientSecret внутри
                                .requestMatchers(HttpMethod.POST, "/internal/auth/service-token").permitAll()
                                //Swagger UI и OpenAPI-спека
                                .requestMatchers("/swagger-ui.html", "/swagger-ui/**", "/v3/api-docs/**").permitAll()
                                //Для доступа к остальным эндпоинтам юзер должен быть аутентифицирован
                                .anyRequest().authenticated()
                )
                //Сессия нигде не хранится, все взаимодействие идет через JWT
                .sessionManagement(
                        session -> session.sessionCreationPolicy(SessionCreationPolicy.STATELESS)
                )
                .oauth2ResourceServer(
                        oauth2 -> oauth2
                                .jwt(jwtConfigurer ->
                                        //Конвертер достает роли из токена связывает их с ролями Spring Security
                                        jwtConfigurer.jwtAuthenticationConverter(jwtAuthenticationConverter)
                                )
                                .authenticationEntryPoint(authenticationEntryPoint)//При 401 вызывает обработчик ошибок, описанный ниже в @Bean
                                .accessDeniedHandler(accessDeniedHandler))//Аналогично тому, что сверху
                .exceptionHandling(
                        exceptions -> exceptions.authenticationEntryPoint(authenticationEntryPoint)
                )
                .build();
    }


    //Создаем обработчик ошибки 401
    @Bean
    public AuthenticationEntryPoint authenticationEntryPoint(
            //Бинов типа HandlerExceptionResolver в Spring несколько, поэтому через @Qualifier явно говорим, какой взять(по имени)
            @Qualifier("handlerExceptionResolver") HandlerExceptionResolver handlerExceptionResolver) {
        AuthenticationEntryPoint bearer = new BearerTokenAuthenticationEntryPoint();
        //Bearer-обработчик ставит статус и WWW-Authenticate, resolver пишет тело в ProblemDetail
        return (request, response, e) -> {
            if (!(e instanceof RoleLookupUnavailableException)) {
                bearer.commence(request, response, e);
            }
            handlerExceptionResolver.resolveException(request, response, null, e);
        };
    }

    //Создаем обработчик ошибки 403
    @Bean
    public AccessDeniedHandler accessDeniedHandler(
            @Qualifier("handlerExceptionResolver") HandlerExceptionResolver handlerExceptionResolver) {
        AccessDeniedHandler bearer = new BearerTokenAccessDeniedHandler();
        return (request, response, e) -> {
            bearer.handle(request, response, e);
            handlerExceptionResolver.resolveException(request, response, null, e);
        };
    }

    //Конвертер JWT в роли
    @Bean
    public JwtAuthenticationConverter jwtAuthenticationConverter(UserRepository users) {
        var converter = new JwtAuthenticationConverter();

        converter.setJwtGrantedAuthoritiesConverter(jwt -> {
            List<String> claims = jwt.getClaimAsStringList("roles");
            if (claims == null) {
                return List.of();
            }
            List<String> roles = claims.stream()
                    .filter(role -> role != null && !role.isBlank())
                    .map(role -> role.startsWith("ROLE_") ? role.substring(5) : role)
                    .distinct()
                    .toList();
            Collection<String> current = roles.contains("ADMIN") || roles.contains("ROOT")
                    ? currentRoles(users, jwt.getSubject()) : roles;
            return roles.stream()
                    .filter(current::contains)
                    .map(role -> "ROLE_" + role)
                    .map(SimpleGrantedAuthority::new)
                    .collect(Collectors.toList());
        });

        return converter;
    }

    private Set<String> currentRoles(UserRepository users, String subject) {
        try {
            return users.findRolesByUserId(UUID.fromString(subject)).stream()
                    .map(Role::name).collect(Collectors.toSet());
        } catch (DataAccessException e) {
            throw new RoleLookupUnavailableException(e);
        }
    }
}
