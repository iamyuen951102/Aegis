package com.aegis.domain.model;

import com.github.f4b6a3.ulid.UlidCreator;

/**
 * 值对象 - 会话ID
 */
public record SessionId(String value) {
    public SessionId {
        if (value == null || value.isBlank()) {
            throw new IllegalArgumentException("SessionId cannot be blank");
        }
    }

    /**
     * 生成新的会话ID
     */
    public static SessionId generate() {
        return new SessionId(UlidCreator.getUlid().toString());
    }
}
