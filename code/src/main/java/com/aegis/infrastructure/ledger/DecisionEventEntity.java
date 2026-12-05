package com.aegis.infrastructure.ledger;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Index;
import jakarta.persistence.Lob;
import jakarta.persistence.Table;
import java.time.Instant;

/**
 * 决策事件（只追加，不可变）
 *
 * 对齐技术方案 §4.2.1 decision_event 表：存"结论 + 证据 + 输入快照"，
 * 用于事后复现"为什么当时判了 BLOCK"。
 *
 * 与方案的差异（有意简化，记录于此）：
 * - 方案按"单条规则命中一行"拆表；当前一次判定可能命中多条，故用 hits_json 承载全部命中，
 *   并把 rule_ids 逗号拼接存一份**派生列**用于索引检索（不参与业务判断）。
 * - 未引入 rule_package_id：当前规则按 version 字符串固化，KieBase 无数据库主键。
 */
@Entity
@Table(name = "decision_event", indexes = {
        @Index(name = "idx_decision_subject", columnList = "tenant_id,subject_type,subject_id,occurred_at"),
        @Index(name = "idx_decision_rule", columnList = "rule_ids"),
        @Index(name = "idx_decision_stage", columnList = "stage,result,occurred_at")
})
public class DecisionEventEntity {

    @Id
    @Column(name = "decision_id", length = 26, nullable = false)
    private String decisionId;

    @Column(name = "tenant_id", length = 64, nullable = false)
    private String tenantId;

    @Column(name = "subject_type", length = 16, nullable = false)
    private String subjectType;

    @Column(name = "subject_id", length = 64, nullable = false)
    private String subjectId;

    @Column(name = "rule_version", length = 32, nullable = false)
    private String ruleVersion;

    @Column(name = "stage", length = 16, nullable = false)
    private String stage;

    @Column(name = "result", length = 16, nullable = false)
    private String result;

    @Column(name = "severity", length = 16)
    private String severity;

    /** 派生列：逗号拼接的 ruleId，便于按规则检索；完整命中共在 hits_json */
    @Column(name = "rule_ids", length = 256)
    private String ruleIds;

    @Column(name = "input_hash", length = 64, nullable = false)
    private String inputHash;

    /** 脱敏后的输入快照（agentId 等标识已掩码） */
    @Lob
    @Column(name = "input_snapshot", length = 1000000, nullable = false)
    private String inputSnapshot;

    @Lob
    @Column(name = "hits_json", length = 1000000, nullable = false)
    private String hitsJson;

    @Column(name = "cost_ms")
    private Integer costMs;

    @Column(name = "occurred_at", nullable = false)
    private Instant occurredAt;

    protected DecisionEventEntity() {
        // JPA
    }

    public DecisionEventEntity(String decisionId, String tenantId, String subjectType, String subjectId,
                               String ruleVersion, String stage, String result, String severity,
                               String ruleIds, String inputHash, String inputSnapshot, String hitsJson,
                               Integer costMs, Instant occurredAt) {
        this.decisionId = decisionId;
        this.tenantId = tenantId;
        this.subjectType = subjectType;
        this.subjectId = subjectId;
        this.ruleVersion = ruleVersion;
        this.stage = stage;
        this.result = result;
        this.severity = severity;
        this.ruleIds = ruleIds;
        this.inputHash = inputHash;
        this.inputSnapshot = inputSnapshot;
        this.hitsJson = hitsJson;
        this.costMs = costMs;
        this.occurredAt = occurredAt;
    }

    public String getDecisionId() {
        return decisionId;
    }

    public String getTenantId() {
        return tenantId;
    }

    public String getSubjectType() {
        return subjectType;
    }

    public String getSubjectId() {
        return subjectId;
    }

    public String getRuleVersion() {
        return ruleVersion;
    }

    public String getStage() {
        return stage;
    }

    public String getResult() {
        return result;
    }

    public String getSeverity() {
        return severity;
    }

    public String getRuleIds() {
        return ruleIds;
    }

    public String getInputHash() {
        return inputHash;
    }

    public String getInputSnapshot() {
        return inputSnapshot;
    }

    public String getHitsJson() {
        return hitsJson;
    }

    public Integer getCostMs() {
        return costMs;
    }

    public Instant getOccurredAt() {
        return occurredAt;
    }
}
