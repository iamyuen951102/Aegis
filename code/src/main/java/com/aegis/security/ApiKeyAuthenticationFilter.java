package com.aegis.security;

import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.List;
import java.util.Locale;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.web.filter.OncePerRequestFilter;

/**
 * API Key 认证过滤器：{@code X-Aegis-Api-Key} -> SecurityContext
 *
 * 只负责"认证"（这是谁），授权（能不能访问该租户/管理端）交给
 * {@code SecurityConfig} 的 URL 规则与 {@link TenantAccessGuard}。
 *
 * 失败时不在这里直接写响应：不设置 Authentication 即可，由 entry point 统一返回 401 JSON，
 * 避免两处响应格式不一致。
 */
public class ApiKeyAuthenticationFilter extends OncePerRequestFilter {

    public static final String HEADER = "X-Aegis-Api-Key";
    private static final String AUTHORIZATION = "Authorization";
    private static final String BEARER_PREFIX = "Bearer ";

    private static final Logger log = LoggerFactory.getLogger(ApiKeyAuthenticationFilter.class);

    private final AegisSecurityProperties properties;

    public ApiKeyAuthenticationFilter(AegisSecurityProperties properties) {
        this.properties = properties;
    }

    @Override
    protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response,
                                    FilterChain filterChain) throws ServletException, IOException {
        String presented = resolvePresentedKey(request);
        if (presented != null && !presented.isBlank()
                && SecurityContextHolder.getContext().getAuthentication() == null) {
            AegisSecurityProperties.ApiKey matched = match(presented);
            if (matched != null) {
                SecurityContextHolder.getContext().setAuthentication(authentication(matched));
            } else {
                log.debug("API key 未匹配：method={} path={}", request.getMethod(), request.getRequestURI());
            }
        }
        filterChain.doFilter(request, response);
    }

    /** 支持 X-Aegis-Api-Key；同时兼容 Authorization: Bearer（Prometheus 抓取端只能配 Bearer） */
    private static String resolvePresentedKey(HttpServletRequest request) {
        String direct = request.getHeader(HEADER);
        if (direct != null && !direct.isBlank()) {
            return direct.trim();
        }
        String authorization = request.getHeader(AUTHORIZATION);
        if (authorization != null && authorization.regionMatches(true, 0, BEARER_PREFIX, 0, BEARER_PREFIX.length())) {
            return authorization.substring(BEARER_PREFIX.length()).trim();
        }
        return null;
    }

    private AegisSecurityProperties.ApiKey match(String presented) {
        List<AegisSecurityProperties.ApiKey> configured = properties.getApiKeys();
        byte[] presentedBytes = presented.getBytes(StandardCharsets.UTF_8);
        AegisSecurityProperties.ApiKey matched = null;
        for (AegisSecurityProperties.ApiKey candidate : configured) {
            String key = candidate.getKey();
            if (key == null || key.isBlank()) {
                continue;
            }
            // 恒定时间比较：避免通过响应时间逐字节猜 key
            boolean equal = MessageDigest.isEqual(key.getBytes(StandardCharsets.UTF_8), presentedBytes);
            if (equal) {
                matched = candidate;
            }
        }
        return matched;
    }

    private static UsernamePasswordAuthenticationToken authentication(AegisSecurityProperties.ApiKey key) {
        String role = (key.getRole() == null || key.getRole().isBlank() ? "AGENT" : key.getRole())
                .trim().toUpperCase(Locale.ROOT);
        ApiKeyPrincipal principal = new ApiKeyPrincipal(key.getName(), role, key.getTenants());
        return new UsernamePasswordAuthenticationToken(
                principal, null, List.of(new SimpleGrantedAuthority("ROLE_" + role)));
    }
}
