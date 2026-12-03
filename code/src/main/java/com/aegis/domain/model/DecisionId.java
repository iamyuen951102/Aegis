package com.aegis.domain.model;

import com.github.f4b6a3.ulid.UlidCreator;

/**
 * 值对象 - 决策ID
 * 使用ULID（Universally Unique Lexicographically Sortable Identifier）
 */
public record DecisionId(String value) {
    public DecisionId {
        if (value == null || value.isBlank()) {
            throw new IllegalArgumentException("DecisionId cannot be blank");
        }
    }
    
    /**
     * 生成新的决策ID
     */
    public static DecisionId generate() {
        return new DecisionId(UlidCreator.getUlid().toString());
    }
}
