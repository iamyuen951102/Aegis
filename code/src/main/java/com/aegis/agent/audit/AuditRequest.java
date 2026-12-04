package com.aegis.agent.audit;

import java.util.List;
import java.util.Objects;

/**
 * 批量质检请求
 *
 * @param tenantId    租户（版本灰度与报告归属）
 * @param sessions    待质检会话（非空）
 * @param ruleVersion 可选：显式指定规则版本；为空时按租户灰度/默认版本
 */
public record AuditRequest(String tenantId, List<AuditSessionInput> sessions, String ruleVersion) {

    public AuditRequest {
        if (tenantId == null || tenantId.isBlank()) {
            throw new IllegalArgumentException("tenantId cannot be blank");
        }
        Objects.requireNonNull(sessions, "sessions cannot be null");
        if (sessions.isEmpty()) {
            throw new IllegalArgumentException("sessions cannot be empty");
        }
        if (sessions.stream().anyMatch(Objects::isNull)) {
            throw new IllegalArgumentException("sessions cannot contain null");
        }
        tenantId = tenantId.trim();
        ruleVersion = ruleVersion == null || ruleVersion.isBlank() ? null : ruleVersion.trim();
        sessions = List.copyOf(sessions);
    }

    public AuditRequest(String tenantId, List<AuditSessionInput> sessions) {
        this(tenantId, sessions, null);
    }
}
