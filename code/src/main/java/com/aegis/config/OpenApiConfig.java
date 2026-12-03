package com.aegis.config;

import io.swagger.v3.oas.models.OpenAPI;
import io.swagger.v3.oas.models.info.Info;
import io.swagger.v3.oas.models.info.Contact;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/**
 * OpenAPI配置
 */
@Configuration
public class OpenApiConfig {

    @Bean
    public OpenAPI customOpenAPI() {
        return new OpenAPI()
            .info(new Info()
                .title("Aegis Platform API")
                .version("1.0.0")
                .description("AI-Powered Compliance Orchestration Platform")
                .contact(new Contact()
                    .name("刘中源")
                    .email("chuenyuenlau@163.com")
                )
            );
    }
}
