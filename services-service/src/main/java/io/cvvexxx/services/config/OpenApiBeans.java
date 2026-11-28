package io.cvvexxx.services.config;

import io.swagger.v3.oas.models.Components;
import io.swagger.v3.oas.models.OpenAPI;
import io.swagger.v3.oas.models.info.Info;
import io.swagger.v3.oas.models.security.SecurityRequirement;
import io.swagger.v3.oas.models.security.SecurityScheme;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

//Настройка Swagger: UI доступен по /swagger-ui.html, спека по /v3/api-docs
@Configuration
public class OpenApiBeans {

    //TODO(УБрать и подключить через зависимость)
    public static final String BEARER_AUTH = "bearerAuth";

    @Bean
    public OpenAPI openAPI() {
        return new OpenAPI()
                .info(new Info()
                        .title("Services Service API")
                        .description("Каталог тарифов и подписки пользователя")
                        .version("v1"))
                //Кнопка Authorize в UI: access-токен уходит в заголовке Authorization: Bearer <token>
                .components(new Components()
                        .addSecuritySchemes(BEARER_AUTH, new SecurityScheme()
                                .type(SecurityScheme.Type.HTTP)
                                .scheme("bearer")
                                .bearerFormat("JWT")))
                //По умолчанию все эндпоинты требуют токен, публичные помечаются @SecurityRequirements() без аргументов
                .addSecurityItem(new SecurityRequirement().addList(BEARER_AUTH));
    }
}
