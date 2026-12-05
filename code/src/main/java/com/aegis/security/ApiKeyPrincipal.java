package com.aegis.security;

import java.util.List;

/**
 * 已认证调用方身份（来自 API Key 配置，不接受请求体/普通请求头声明）
 *
 * @param name    调用方名称（审计用）
 * @param role    角色（ADMIN/AGENT）
 * @param tenants 允许访问的租户；包含 "*" 表示全部
 */
public record ApiKeyPrincipal(String name, String role, List<String> tenants) {

    public ApiKeyPrincipal {
        tenants = tenants == null ? List.of() : List.copyOf(tenants);
    }

    public boolean allowsTenant(String tenantId) {
        return tenants.contains("*") || (tenantId != null && tenants.contains(tenantId));
    }
}
