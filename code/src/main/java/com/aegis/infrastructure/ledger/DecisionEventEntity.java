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

    /**
     * 该判定所用规则版本的内容哈希（E-3）
     *
     * 复现校验的唯一依据：版本号相同不代表内容相同。历史行为 null。
     */
    @Column(name = "rule_content_hash", length = 64)
    private String ruleContentHash;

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
        this(decisionId, tenantId, subjectType, subjectId, ruleVersion, null, stage, result, severity,
                ruleIds, inputHash, inputSnapshot, hitsJson, costMs, occurredAt);
    }

    public DecisionEventEntity(String decisionId, String tenantId, String subjectType, String subjectId,
                               String ruleVersion, String ruleContentHash, String stage, String result,
                               String severity, String ruleIds, String inputHash, String inputSnapshot,
                               String hitsJson, Integer costMs, Instant occurredAt) {
        this.decisionId = decisionId;
        this.tenantId = tenantId;
        this.subjectType = subjectType;
        this.subjectId = subjectId;
        this.ruleVersion = ruleVersion;
        this.ruleContentHash = ruleContentHash;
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

    public String getRuleContentHash() {
        return ruleContentHash;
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

    /**
     * 匿名化：主体 ID 改为不可逆伪名，输入快照与命中明细（可能含原文）清空。
     *
     * 保留结论、规则号、规则版本与哈希：追责需要"事实"，不需要原文。
     */
    public void anonymize(String pseudonymizedSubjectId, Instant truncatedTime, Instant now) {
        this.subjectId = pseudonymizedSubjectId;
        this.inputSnapshot = "{}";
        this.hitsJson = "[]";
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
