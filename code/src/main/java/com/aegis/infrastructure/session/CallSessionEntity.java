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

    /**
     * 会话创建时该规则版本的内容哈希（E-3）
     *
     * 只有版本号无法证明“当时用的就是这份规则”：同号被热改后版本字符串不变。
     * 复现时拿它与当前加载的哈希比对，不一致则明确报告无法复现。
     * 历史行为 null（本字段上线前的数据）。
     */
    @Column(name = "rule_content_hash", length = 64)
    private String ruleContentHash;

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
        this(session, now, null);
    }

    public CallSessionEntity(CallSession session, Instant now, String ruleContentHash) {
        this.sessionId = session.sessionId().value();
        this.tenantId = session.tenantId().value();
        this.caseId = session.caseId().value();
        this.agentId = session.agentId().value();
        this.ruleVersion = session.ruleVersion();
        this.ruleContentHash = ruleContentHash;
        this.status = session.status();
        this.startedAt = session.startedAt();
        this.updatedAt = now;
    }

    public String getRuleContentHash() {
        return ruleContentHash;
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

    public boolean isLegalHold() {
        return legalHold;
    }

    public Instant getAnonymizedAt() {
        return anonymizedAt;
    }

    public Instant getDeletedAt() {
        return deletedAt;
    }

    public void setLegalHold(boolean legalHold) {
        this.legalHold = legalHold;
    }

    public boolean isDegraded() {
        return degraded;
    }

    public String getDegradedReason() {
        return degradedReason;
    }

    /**
     * 标记降级（B-7）：实时稽查没有完整覆盖这通电话，会话结束后需要补一次质检。
     *
     * 只在"依赖不可用"时置位，不用于"发现违规"——后者是正常判定结果。
     */
    public void markDegraded(String reason, Instant now) {
        this.degraded = true;
        this.degradedReason = reason == null ? null
                : reason.substring(0, Math.min(reason.length(), 64));
        this.updatedAt = now;
    }

    /**
     * 匿名化（C-2/C-7）：清除可重识别信息并把时间降精度
     *
     * 只去掉手机号是不够的 —— "时间 + 坐席 + 时长"的组合足以重识别到具体通话。
     */
    public void anonymize(String pseudonymizedAgentId, Instant truncatedTime, Instant now) {
        this.agentId = pseudonymizedAgentId;
        this.startedAt = truncatedTime;
        this.updatedAt = truncatedTime;
        this.endedAt = truncatedTime;
        this.anonymizedAt = now;
        this.deletedAt = now;
    }
    /**
     * 法律保全（C-6）：争议/申诉/调查中的证据不允许被清理任务删除。
     * 清理 SQL 一律带 legal_hold = false。
     */
    @Column(name = "legal_hold", nullable = false)
    private boolean legalHold;

    /** 匿名化时间：非空表示个人信息已清除、准标识符已降精度 */
    @Column(name = "anonymized_at")
    private Instant anonymizedAt;

    /** 软删除时间：非空表示已从正常查询中排除；超过保留期后物理删除 */
    @Column(name = "deleted_at")
    private Instant deletedAt;

    /** 实时稽查降级标记（B-7）：true 表示这通电话的实时覆盖不完整 */
    @Column(name = "degraded", nullable = false)
    private boolean degraded;

    /** 降级原因（转写不可用 / 积压溢出 / 低置信度等），便于统计与排障 */
    @Column(name = "degraded_reason", length = 64)
    private String degradedReason;

}
