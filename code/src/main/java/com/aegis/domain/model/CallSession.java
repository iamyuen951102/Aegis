package com.aegis.domain.model;

import java.time.Instant;
import java.util.Objects;

/**
 * 聚合根 - 通话会话
 *
 * 关键设计：
 * 1. 会话创建时固化规则版本，整个会话周期使用同一版本
 * 2. 状态只能 ACTIVE -> COMPLETED / ACTIVE -> ABORTED，终态不可再迁移
 */
public record CallSession(
    SessionId sessionId,
    TenantId tenantId,
    CaseId caseId,
    AgentId agentId,
    long rulePackageId,      // 会话创建时固化
    String ruleVersion,      // 会话创建时固化
    Instant startedAt,
    Instant endedAt,
    SessionStatus status
) {

    public CallSession {
        Objects.requireNonNull(sessionId, "sessionId cannot be null");
        Objects.requireNonNull(tenantId, "tenantId cannot be null");
        Objects.requireNonNull(caseId, "caseId cannot be null");
        Objects.requireNonNull(agentId, "agentId cannot be null");
        Objects.requireNonNull(startedAt, "startedAt cannot be null");
        Objects.requireNonNull(status, "status cannot be null");
        if (ruleVersion == null || ruleVersion.isBlank()) {
            throw new IllegalArgumentException("ruleVersion cannot be blank");
        }
        if (rulePackageId <= 0) {
            throw new IllegalArgumentException("rulePackageId must be positive");
        }
        if (status != SessionStatus.ACTIVE && endedAt == null) {
            throw new IllegalArgumentException("endedAt is required when status is " + status);
        }
        if (endedAt != null && endedAt.isBefore(startedAt)) {
            throw new IllegalArgumentException("endedAt cannot be before startedAt");
        }
    }

    /**
     * 创建新会话
     */
    public static CallSession create(
        TenantId tenantId,
        CaseId caseId,
        AgentId agentId,
        long rulePackageId,
        String ruleVersion
    ) {
        return new CallSession(
            SessionId.generate(),
            tenantId,
            caseId,
            agentId,
            rulePackageId,
            ruleVersion,
            Instant.now(),
            null,
            SessionStatus.ACTIVE
        );
    }

    /**
     * 完成会话（仅允许从 ACTIVE 迁移）
     */
    public CallSession complete() {
        return transitionTo(SessionStatus.COMPLETED);
    }

    /**
     * 中止会话（仅允许从 ACTIVE 迁移）
     */
    public CallSession abort() {
        return transitionTo(SessionStatus.ABORTED);
    }

    private CallSession transitionTo(SessionStatus target) {
        if (status != SessionStatus.ACTIVE) {
            throw new IllegalStateException(
                "Cannot change session " + sessionId.value() + " from " + status + " to " + target);
        }
        return new CallSession(
            sessionId,
            tenantId,
            caseId,
            agentId,
            rulePackageId,
            ruleVersion,
            startedAt,
            Instant.now(),
            target
        );
    }
}
