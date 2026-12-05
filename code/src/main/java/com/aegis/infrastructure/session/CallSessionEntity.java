package com.aegis.infrastructure.session;

import com.aegis.domain.model.CallSession;
import com.aegis.domain.model.SessionStatus;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.Id;
import jakarta.persistence.Index;
import jakarta.persistence.Table;
import java.time.Instant;

/**
 * 会话元数据持久化（P1-4）
 *
 * 只持久化"可跨实例/重启查询"的生命周期事实：会话归属、规则版本、状态、时间戳。
 * 窗口内容、SSE 订阅者、告警去重游标仍是实例内状态：
 * 多实例下会话不迁移，查询到"在别的实例上 ACTIVE"的会话会明确返回 410（sticky routing）。
 * 这样至少不会静默丢失，也不会把别人的活跃会话误判为不存在。
 */
@Entity
@Table(name = "call_session", indexes = {
        @Index(name = "idx_session_tenant_status", columnList = "tenant_id,status"),
        @Index(name = "idx_session_updated", columnList = "status,updated_at")
})
public class CallSessionEntity {

    @Id
    @Column(name = "session_id", length = 26, nullable = false)
    private String sessionId;

    @Column(name = "tenant_id", length = 64, nullable = false)
    private String tenantId;

    @Column(name = "case_id", length = 64, nullable = false)
    private String caseId;

    @Column(name = "agent_id", length = 64)
    private String agentId;

    @Column(name = "rule_version", length = 32, nullable = false)
    private String ruleVersion;

    @Enumerated(EnumType.STRING)
    @Column(name = "status", length = 16, nullable = false)
    private SessionStatus status;

    @Column(name = "started_at", nullable = false)
    private Instant startedAt;

    @Column(name = "updated_at", nullable = false)
    private Instant updatedAt;

    @Column(name = "ended_at")
    private Instant endedAt;

    protected CallSessionEntity() {
        // JPA
    }

    public CallSessionEntity(CallSession session, Instant now) {
        this.sessionId = session.sessionId().value();
        this.tenantId = session.tenantId().value();
        this.caseId = session.caseId().value();
        this.agentId = session.agentId().value();
        this.ruleVersion = session.ruleVersion();
        this.status = session.status();
        this.startedAt = session.startedAt();
        this.updatedAt = now;
    }

    public void touch(Instant now) {
        this.updatedAt = now;
    }

    public void end(SessionStatus finalStatus, Instant now) {
        this.status = finalStatus;
        this.endedAt = now;
        this.updatedAt = now;
    }

    public String getSessionId() {
        return sessionId;
    }

    public String getTenantId() {
        return tenantId;
    }

    public String getCaseId() {
        return caseId;
    }

    public String getAgentId() {
        return agentId;
    }

    public String getRuleVersion() {
        return ruleVersion;
    }

    public SessionStatus getStatus() {
        return status;
    }

    public Instant getStartedAt() {
        return startedAt;
    }

    public Instant getUpdatedAt() {
        return updatedAt;
    }

    public Instant getEndedAt() {
        return endedAt;
    }
}
