package com.aegis.domain.model;

/**
 * 值对象 - 坐席ID
 */
public record AgentId(String value) {
    public AgentId {
        if (value == null || value.isBlank()) {
            throw new IllegalArgumentException("AgentId cannot be blank");
        }
    }
}
