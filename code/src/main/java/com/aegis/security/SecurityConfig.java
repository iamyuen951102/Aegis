package com.aegis.security;

import com.fasterxml.jackson.databind.ObjectMapper;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.Map;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.config.annotation.web.configuration.EnableWebSecurity;
import org.springframework.security.config.annotation.web.configurers.AbstractHttpConfigurer;
import org.springframework.security.config.http.SessionCreationPolicy;
import org.springframework.security.web.AuthenticationEntryPoint;
import org.springframework.security.web.SecurityFilterChain;
import org.springframework.security.web.access.AccessDeniedHandler;
import org.springframework.security.web.authentication.UsernamePasswordAuthenticationFilter;

/**
 * HTTP 安全配置
 *
 * 两种模式：
 * - OFF（默认，本地/演示/测试）：全部放行，保持零配置启动；
 * - API_KEY（生产 profile）：除健康探针外全部要求有效 API Key；
 *   管理端与 Actuator 额外要求 ADMIN 角色。
 *
 * 无状态：关闭 CSRF/表单登录/Basic/会话，避免给纯 API 服务引入浏览器态；
 * 生产建议在网关终止 TLS 与用户身份，本层负责服务自身的租户边界（H-01）。
 */
@Configuration
@EnableWebSecurity
@EnableConfigurationProperties(AegisSecurityProperties.class)
public class SecurityConfig {

    private static final Logger log = LoggerFactory.getLogger(SecurityConfig.class);

    @Bean
    public SecurityFilterChain securityFilterChain(HttpSecurity http,
                                                   AegisSecurityProperties properties,
                                                   ObjectMapper objectMapper) throws Exception {
        http.csrf(AbstractHttpConfigurer::disable)
                .cors(AbstractHttpConfigurer::disable)
                .httpBasic(AbstractHttpConfigurer::disable)
                .formLogin(AbstractHttpConfigurer::disable)
                .logout(AbstractHttpConfigurer::disable)
                .sessionManagement(session -> session.sessionCreationPolicy(SessionCreationPolicy.STATELESS));

        if (!properties.enabled()) {
            http.authorizeHttpRequests(authorize -> authorize.anyRequest().permitAll());
            log.info("API 认证已关闭（aegis.security.mode=off）：请勿把端口暴露到不可信网络");
            return http.build();
        }

        if (properties.getApiKeys().stream().noneMatch(key -> key.getKey() != null && !key.getKey().isBlank())) {
            log.warn("aegis.security.mode=api-key 但未配置任何可用密钥：所有受保护接口将返回 401");
        }

        http.addFilterBefore(new ApiKeyAuthenticationFilter(properties), UsernamePasswordAuthenticationFilter.class)
                .authorizeHttpRequests(authorize -> authorize
                        .requestMatchers(HttpMethod.GET, "/api/v1/health").permitAll()
                        .requestMatchers(HttpMethod.GET, "/actuator/health", "/actuator/health/**").permitAll()
                        .requestMatchers("/api/v1/admin/**").hasRole("ADMIN")
                        .requestMatchers("/actuator/**").hasRole("ADMIN")
                        .anyRequest().authenticated())
                .exceptionHandling(handler -> handler
                        .authenticationEntryPoint(unauthorized(objectMapper))
                        .accessDeniedHandler(forbidden(objectMapper)));
        return http.build();
    }

    private static AuthenticationEntryPoint unauthorized(ObjectMapper objectMapper) {
        return (request, response, authException) ->
                write(objectMapper, response, HttpStatus.UNAUTHORIZED, "UNAUTHORIZED",
                        "missing or invalid API credential (X-Aegis-Api-Key or Authorization: Bearer)");
    }

    private static AccessDeniedHandler forbidden(ObjectMapper objectMapper) {
        return (request, response, accessDeniedException) ->
                write(objectMapper, response, HttpStatus.FORBIDDEN, "FORBIDDEN", "insufficient permission");
    }

    private static void write(ObjectMapper objectMapper, HttpServletResponse response,
                              HttpStatus status, String code, String message) throws IOException {
        response.setStatus(status.value());
        response.setContentType(MediaType.APPLICATION_JSON_VALUE);
        response.setCharacterEncoding("UTF-8");
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("timestamp", Instant.now());
        body.put("status", status.value());
        body.put("code", code);
        body.put("message", message);
        objectMapper.writeValue(response.getWriter(), body);
    }
}
