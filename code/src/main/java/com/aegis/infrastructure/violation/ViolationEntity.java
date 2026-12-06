package com.aegis.infrastructure.violation;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Index;
import jakarta.persistence.Lob;
import jakarta.persistence.Table;
import java.time.Instant;

/**
 * 事中告警记录（violation）
 *
 * 一条记录 = 一条**已推送**的告警（去重之后的），因此它可以直接回答
 * "坐席当时到底看到了什么提示"。被 LLM 否决的命中不进这张表 —— 它们在
 * decision_event.hits_json 里（审计口径），两者职责不同。
 *
 * 与方案的差异（有意简化）：暂未做工作流字段（处理状态/处理人），
 * 那些属于后续"审计工单"能力；当前只保留复现所需的最小集合。
 */
@Entity
@Table(name = "violation", indexes = {
        @Index(name = "idx_violation_session", columnList = "session_id,occurred_at"),
        @Index(name = "idx_violation_tenant", columnList = "tenant_id,occurred_at"),
        @Index(name = "idx_violation_rule", columnList = "rule_id,severity")
})
public class ViolationEntity {

    @Id
    @Column(name = "violation_id", length = 26, nullable = false)
    private String violationId;

    @Column(name = "session_id", length = 26, nullable = false)
    private String sessionId;

    @Column(name = "tenant_id", length = 64, nullable = false)
    private String tenantId;

    @Column(name = "case_id", length = 64, nullable = false)
    private String caseId;

    @Column(name = "rule_id", length = 32, nullable = false)
    private String ruleId;

    @Column(name = "severity", length = 16, nullable = false)
    private String severity;

    @Column(name = "message", length = 256, nullable = false)
    private String message;

    @Column(name = "legal_basis", length = 256)
    private String legalBasis;

    /** 处置动作，逗号拼接（ALERT,FORCE_HANDOFF） */
    @Column(name = "actions", length = 128, nullable = false)
    private String actions;

    @Column(name = "speaker", length = 16, nullable = false)
    private String speaker;

    @Column(name = "window_seq", nullable = false)
    private long windowSeq;

    /** 已脱敏的命中片段（见 SnippetMasker） */
    @Lob
    @Column(name = "snippet", length = 1000000)
    private String snippet;

    @Column(name = "occurred_at", nullable = false)
    private Instant occurredAt;

    protected ViolationEntity() {
    }

    public ViolationEntity(
            String violationId,
            String sessionId,
            String tenantId,
            String caseId,
            String ruleId,
            String severity,
            String message,
            String legalBasis,
            String actions,
            String speaker,
            long windowSeq,
            String snippet,
            Instant occurredAt) {
        this.violationId = violationId;
        this.sessionId = sessionId;
        this.tenantId = tenantId;
        this.caseId = caseId;
        this.ruleId = ruleId;
        this.severity = severity;
        this.message = message;
        this.legalBasis = legalBasis;
        this.actions = actions;
        this.speaker = speaker;
        this.windowSeq = windowSeq;
        this.snippet = snippet;
        this.occurredAt = occurredAt;
    }

    public String getViolationId() {
        return violationId;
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

    public String getRuleId() {
        return ruleId;
    }

    public String getSeverity() {
        return severity;
    }

    public String getMessage() {
        return message;
    }

    public String getLegalBasis() {
        return legalBasis;
    }

    public String getActions() {
        return actions;
    }

    public String getSpeaker() {
        return speaker;
    }

    public long getWindowSeq() {
        return windowSeq;
    }

    public String getSnippet() {
        return snippet;
    }

    public Instant getOccurredAt() {
        return occurredAt;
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

    /** 匿名化：清空命中原文（snippet），时间截断到小时 */
    public void anonymize(Instant truncatedTime, Instant now) {
        this.snippet = null;
        this.occurredAt = truncatedTime;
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

}
