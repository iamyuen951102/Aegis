package com.aegis.domain.rule;

/**
 * 规则包元数据
 *
 * @param key         规则包标识（如 collection-compliance）
 * @param version     版本号（如 2.3.0）
 * @param tenant      租户标识
 * @param description 描述（可为 null）
 */
public record RulePackageMeta(String key, String version, String tenant, String description) {

    public RulePackageMeta {
        if (key == null || key.isBlank()) {
            throw new IllegalArgumentException("package.key cannot be blank");
        }
        if (version == null || version.isBlank()) {
            throw new IllegalArgumentException("package.version cannot be blank");
        }
        if (tenant == null || tenant.isBlank()) {
            throw new IllegalArgumentException("package.tenant cannot be blank");
        }
    }
}
