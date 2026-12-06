package com.aegis.infrastructure.review;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Index;
import jakarta.persistence.Table;
import java.time.Instant;

/**
 * 人工复核记录（M-3）：**只追加**，绝不修改原判定。
 *
 * 为什么不覆盖原判：README 的核心承诺是"决策账本只追加、可复现"。
 * 如果复核直接改 `call_session` / `violation`，就再也解释不了"系统当时为什么判错"，
 * 而这恰恰是规则改进最重要的输入（回流到金标准集，见 K-3）。
 *
 * 因此生效结论 = 若无复核则原判，否则以最近一次复核为准；两者都保留。
 */
@Entity
@Table(name = "decision_review", indexes = {
        @Index(name = "idx_review_session", columnList = "session_id,reviewed_at"),
        @Index(name = "idx_review_tenant", columnList = "tenant_id,reviewed_at")
})
public class DecisionReviewEntity {

    @Id
    @Column(name = "review_id", length = 26, nullable = false)
    private String reviewId;

    @Column(name = "tenant_id", length = 64, nullable = false)
    private String tenantId;

    @Column(name = "session_id", length = 26, nullable = false)
    private String sessionId;

    /** 复核对象类型：VIOLATION / DECISION */
    @Column(name = "target_type", length = 16, nullable = false)
    private String targetType;

    /** 复核对象 ID（violationId 或 decisionId） */
    @Column(name = "target_id", length = 64, nullable = false)
    private String targetId;

    /** 结论：CONFIRMED（维持原判）/ OVERTURNED（误判，应放行/降级） */
    @Column(name = "conclusion", length = 32, nullable = false)
    private String conclusion;

    @Column(name = "reviewer", length = 64, nullable = false)
    private String reviewer;

    @Column(name = "reason", length = 512)
    private String reason;

    @Column(name = "reviewed_at", nullable = false)
    private Instant reviewedAt;

    protected DecisionReviewEntity() {
        // JPA
    }

    public DecisionReviewEntity(String reviewId, String tenantId, String sessionId, String targetType,
                                String targetId, String conclusion, String reviewer, String reason,
                                Instant reviewedAt) {
        this.reviewId = reviewId;
        this.tenantId = tenantId;
        this.sessionId = sessionId;
        this.targetType = targetType;
        this.targetId = targetId;
        this.conclusion = conclusion;
        this.reviewer = reviewer;
        this.reason = reason;
        this.reviewedAt = reviewedAt;
    }

    public String getReviewId() {
        return reviewId;
    }

    public String getTenantId() {
        return tenantId;
    }

    public String getSessionId() {
        return sessionId;
    }

    public String getTargetType() {
        return targetType;
    }

    public String getTargetId() {
        return targetId;
    }

    public String getConclusion() {
        return conclusion;
    }

    public String getReviewer() {
        return reviewer;
    }

    public String getReason() {
        return reason;
    }

    public Instant getReviewedAt() {
        return reviewedAt;
    }
}
