package com.aegis.security;

import org.springframework.http.HttpStatus;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.stereotype.Component;
import org.springframework.web.server.ResponseStatusException;

/**
 * 租户/对象级授权校验（H-01）
 *
 * 认证只回答"是谁"；本类回答"这个身份能不能动这个租户的数据"。
 * 租户范围来自服务端 API Key 配置，**不以请求体/请求头里的 tenantId 作为授权依据**：
 * 请求里的 tenantId 只是"要操作哪个租户"，必须落在凭证允许的范围内。
 *
 * mode=off 时直接放行（保持本地演示/测试可用），开启后默认拒绝（fail-closed）。
 */
@Component
public class TenantAccessGuard {

    private final AegisSecurityProperties properties;

    public TenantAccessGuard(AegisSecurityProperties properties) {
        this.properties = properties;
    }

    /**
     * 审计用操作者身份：优先取服务端认证主体名称，**不信任请求体/普通请求头**。
     *
     * mode=off（本地/演示）没有认证主体，才回落到调用方自称值并明确标注为不可信。
     *
     * @param claimedByClient 调用方自称的 operator（仅作为 fallback/备注）
     */
    public String currentOperator(String claimedByClient) {
        Authentication authentication = SecurityContextHolder.getContext().getAuthentication();
        if (authentication != null && authentication.getPrincipal() instanceof ApiKeyPrincipal principal) {
            return principal.name();
        }
        return claimedByClient == null || claimedByClient.isBlank()
                ? "anonymous(unverified)"
                : claimedByClient.trim() + "(unverified)";
    }

    /**
     * @throws ResponseStatusException 403：凭证不允许访问该租户（或上下文没有认证信息）
     */
    public void verifyTenant(String tenantId) {
        if (!properties.enabled()) {
            return;
        }
        Authentication authentication = SecurityContextHolder.getContext().getAuthentication();
        if (authentication == null || !(authentication.getPrincipal() instanceof ApiKeyPrincipal principal)) {
            throw new ResponseStatusException(HttpStatus.UNAUTHORIZED, "authentication required");
        }
        if (!principal.allowsTenant(tenantId)) {
            // 不回显凭证允许的租户清单，避免横向探测
            throw new ResponseStatusException(HttpStatus.FORBIDDEN, "tenant not allowed for this credential");
        }
    }

    /**
     * 要求 ADMIN 角色（用于绕过所有权的强制操作，如强制释放冷却占位）。
     *
     * mode=off（本地/演示）没有认证链路，直接放行；开启后默认拒绝（fail-closed）。
     *
     * @throws ResponseStatusException 401 未认证 / 403 角色不足
     */
    public void requireAdmin() {
        if (!properties.enabled()) {
            return;
        }
        Authentication authentication = SecurityContextHolder.getContext().getAuthentication();
        if (authentication == null || !(authentication.getPrincipal() instanceof ApiKeyPrincipal principal)) {
            throw new ResponseStatusException(HttpStatus.UNAUTHORIZED, "authentication required");
        }
        if (!"ADMIN".equalsIgnoreCase(principal.role())) {
            throw new ResponseStatusException(HttpStatus.FORBIDDEN, "admin role required");
        }
    }
}
