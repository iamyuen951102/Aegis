package com.aegis.security;

import java.util.ArrayList;
import java.util.List;
import org.springframework.boot.context.properties.ConfigurationProperties;

/**
 * API Key 认证配置（{@code aegis.security.*}）
 *
 * 设计取舍：
 * - 默认 {@code OFF}：本地/演示/测试保持零配置可跑；生产 profile 显式开启 api-key。
 * - 开启后**默认拒绝**：没有匹配的 key 一律 401，不存在"配置漏了自动放行"。
 * - key 只从环境变量/密钥管理系统注入，不写进仓库；yml 里只有占位符。
 * - 角色用于粗粒度授权（ADMIN 才能调管理端/Actuator）；租户列表是**服务端权威边界**，
 *   请求体里的 tenantId 必须落在该范围内（H-01）。
 *
 * 这只是可落地的最小认证层，不等价于完整 IAM：生产环境建议由网关/OIDC 终止身份，
 * 本层作为服务自身防越权的第二道闸。
 */
@ConfigurationProperties(prefix = "aegis.security")
public class AegisSecurityProperties {

    public enum Mode {
        /** 关闭认证（仅限本地/演示/测试） */
        OFF,
        /** 要求 X-Aegis-Api-Key */
        API_KEY
    }

    private Mode mode = Mode.OFF;
    private List<ApiKey> apiKeys = new ArrayList<>();

    public boolean enabled() {
        return mode == Mode.API_KEY;
    }

    public Mode getMode() {
        return mode;
    }

    public void setMode(Mode mode) {
        this.mode = mode == null ? Mode.OFF : mode;
    }

    public List<ApiKey> getApiKeys() {
        return apiKeys;
    }

    public void setApiKeys(List<ApiKey> apiKeys) {
        this.apiKeys = apiKeys == null ? new ArrayList<>() : apiKeys;
    }

    /** 单个调用方凭证 */
    public static class ApiKey {

        private String name = "unnamed";
        /** 密钥本体；为空表示未配置，永远不会匹配成功 */
        private String key;
        /** 角色：ADMIN / AGENT（大小写不敏感） */
        private String role = "AGENT";
        /** 允许访问的租户；"*" 表示全部 */
        private List<String> tenants = new ArrayList<>(List.of("*"));

        public String getName() {
            return name;
        }

        public void setName(String name) {
            this.name = name;
        }

        public String getKey() {
            return key;
        }

        public void setKey(String key) {
            this.key = key;
        }

        public String getRole() {
            return role;
        }

        public void setRole(String role) {
            this.role = role;
        }

        public List<String> getTenants() {
            return tenants;
        }

        public void setTenants(List<String> tenants) {
            this.tenants = tenants == null ? new ArrayList<>() : tenants;
        }
    }
}
