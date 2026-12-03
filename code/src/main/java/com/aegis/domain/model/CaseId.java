package com.aegis.domain.model;

/**
 * 值对象 - 案件ID
 */
public record CaseId(String value) {
    public CaseId {
        if (value == null || value.isBlank()) {
            throw new IllegalArgumentException("CaseId cannot be blank");
        }
    }
}
