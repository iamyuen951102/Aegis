package com.aegis.domain.model;

/**
 * 值对象 - 租户ID
 */
public record TenantId(String value) {
    public TenantId {
        if (value == null || value.isBlank()) {
            throw new IllegalArgumentException("TenantId cannot be blank");
        }
    }
}
