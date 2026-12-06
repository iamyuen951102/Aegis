package com.aegis.infrastructure.idempotency;

import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import java.util.Locale;
import java.util.Set;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.web.filter.OncePerRequestFilter;
import org.springframework.web.util.ContentCachingResponseWrapper;

/**
 * 写接口幂等过滤器（H-5）
 *
 * 只对**有副作用的方法**生效（POST/PUT/PATCH/DELETE），GET 交给缓存层；
 * 只对 `/api/v1/**` 生效，避开 actuator/swagger。
 *
 * 键的组成：`调用方 + 方法 + 路径 + X-Request-Id`。
 * 用认证主体而不是请求体里的 tenantId：请求体可伪造，用它当键等于让调用方
 * 通过构造 requestId 命中别人的历史响应。
 */
public class IdempotencyFilter extends OncePerRequestFilter {

    /** 请求头：调用方生成，服务端只读不写 */
    public static final String HEADER = "X-Request-Id";

    private static final Set<String> MUTATING = Set.of("POST", "PUT", "PATCH", "DELETE");
    private static final String PREFIX = "/api/v1";

    private final IdempotencyService service;

    public IdempotencyFilter(IdempotencyService service) {
        this.service = service;
    }

    @Override
    protected boolean shouldNotFilter(HttpServletRequest request) {
        return !MUTATING.contains(request.getMethod().toUpperCase(Locale.ROOT))
                || !request.getRequestURI().startsWith(PREFIX)
                || requestId(request) == null;
    }

    @Override
    protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain chain)
            throws ServletException, IOException {
        String requestId = requestId(request);
        String key = key(request, requestId);

        IdempotencyService.Outcome replayed;
        try {
            replayed = service.begin(key).orElse(null);
        } catch (IdempotencyService.IdempotencyUnavailableException e) {
            // fail-closed：判不了重就不执行写操作（B-7）
            response.setStatus(HttpServletResponse.SC_SERVICE_UNAVAILABLE);
            response.setContentType("application/json;charset=UTF-8");
            response.getWriter().write(
                    "{\"error\":\"IDEMPOTENCY_UNAVAILABLE\",\"message\":\"无法校验请求幂等性，请稍后重试\"}");
            return;
        }
        if (replayed != null) {
            if (replayed.inProgress()) {
                response.setStatus(HttpServletResponse.SC_CONFLICT);
                response.setContentType("application/json;charset=UTF-8");
                response.getWriter().write(
                        "{\"error\":\"REQUEST_IN_PROGRESS\",\"message\":\"同一 X-Request-Id 的请求正在处理中\"}");
                return;
            }
            response.setStatus(replayed.status());
            if (replayed.contentType() != null) {
                response.setContentType(replayed.contentType());
            }
            response.getOutputStream().write(replayed.body());
            return;
        }

        ContentCachingResponseWrapper wrapper = new ContentCachingResponseWrapper(response);
        boolean success = false;
        try {
            chain.doFilter(request, wrapper);
            success = wrapper.getStatus() < 500;
            if (success) {
                service.complete(key, wrapper.getStatus(), wrapper.getContentType(), wrapper.getContentAsByteArray());
            }
        } finally {
            // 5xx 或抛异常时释放占位：这类失败通常是暂时性的，调用方应当能用同一个
            // requestId 重试，而不是被"永久 409"锁住
            if (!success) {
                service.abort(key);
            }
            wrapper.copyBodyToResponse();
        }
    }

    private static String requestId(HttpServletRequest request) {
        String value = request.getHeader(HEADER);
        return value == null || value.isBlank() ? null : value.trim();
    }

    private static String key(HttpServletRequest request, String requestId) {
        Authentication authentication = SecurityContextHolder.getContext().getAuthentication();
        String principal = authentication == null ? null : authentication.getName();
        if (principal == null || principal.isBlank() || "anonymousUser".equals(principal)) {
            // 安全关闭（本地/演示）时没有认证主体：退化为匿名作用域。
            // 仍然按 requestId 去重，只是不区分调用方（文档已说明该限制）。
            principal = "anon";
        }
        return "idem:" + principal + ":" + request.getMethod() + ":" + request.getRequestURI() + ":" + requestId;
    }
}
