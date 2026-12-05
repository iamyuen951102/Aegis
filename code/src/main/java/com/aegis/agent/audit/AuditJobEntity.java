package com.aegis.agent.audit;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.Id;
import jakarta.persistence.Lob;
import jakarta.persistence.Table;
import java.time.Instant;

/**
 * 质检任务持久化（M-02 返工）
 *
 * 只存"对外可见的报告快照"：状态、计数、结果 JSON、错误与租户边界。
 * 执行仍在本实例的虚拟线程上完成；多实例查询通过数据库读取最后一次快照。
 */
@Entity
@Table(name = "audit_job")
public class AuditJobEntity {

    @Id
    @Column(name = "job_id", length = 26, nullable = false)
    private String jobId;

    @Column(name = "tenant_id", length = 64, nullable = false)
    private String tenantId;

    @Column(name = "rule_version", length = 32, nullable = false)
    private String ruleVersion;

    @Enumerated(EnumType.STRING)
    @Column(name = "state", length = 16, nullable = false)
    private AuditJobState state;

    @Column(name = "submitted_at", nullable = false)
    private Instant submittedAt;

    @Column(name = "started_at")
    private Instant startedAt;

    @Column(name = "completed_at")
    private Instant completedAt;

    @Column(name = "total_sessions", nullable = false)
    private int total;

    @Column(name = "processed_sessions", nullable = false)
    private int processed;

    @Column(name = "failed_sessions", nullable = false)
    private int failed;

    @Column(name = "sessions_with_findings", nullable = false)
    private int sessionsWithFindings;

    /** 结果 JSON（AuditSessionResult 数组）；不存通话原文，只存规则结论 */
    @Lob
    @Column(name = "results_json", length = 1000000)
    private String resultsJson;

    @Column(name = "error", length = 512)
    private String error;

    /** 执行租约：RUNNING/PENDING 期间由执行实例续期；过期后可判定为执行器丢失 */
    @Column(name = "lease_until")
    private Instant leaseUntil;

    protected AuditJobEntity() {
        // JPA
    }

    public AuditJobEntity(AuditJob job, String resultsJson) {
        this(job, resultsJson, null);
    }

    public AuditJobEntity(AuditJob job, String resultsJson, Instant leaseUntil) {
        this.jobId = job.jobId();
        apply(job, resultsJson, leaseUntil);
    }

    public void apply(AuditJob job, String resultsJson) {
        apply(job, resultsJson, this.leaseUntil);
    }

    public void apply(AuditJob job, String resultsJson, Instant leaseUntil) {
        this.tenantId = job.tenantId();
        this.ruleVersion = job.ruleVersion();
        this.state = job.state();
        this.submittedAt = job.submittedAt();
        this.startedAt = job.startedAt();
        this.completedAt = job.completedAt();
        this.total = job.total();
        this.processed = job.processed();
        this.failed = job.failed();
        this.sessionsWithFindings = job.sessionsWithFindings();
        this.resultsJson = resultsJson;
        this.error = job.error();
        // 已结束的任务不再持有租约（否则会被回收器误判）
        this.leaseUntil = job.finished() ? null : leaseUntil;
    }

    public String getJobId() {
        return jobId;
    }

    public String getTenantId() {
        return tenantId;
    }

    public String getRuleVersion() {
        return ruleVersion;
    }

    public AuditJobState getState() {
        return state;
    }

    public Instant getSubmittedAt() {
        return submittedAt;
    }

    public Instant getStartedAt() {
        return startedAt;
    }

    public Instant getCompletedAt() {
        return completedAt;
    }

    public int getTotal() {
        return total;
    }

    public int getProcessed() {
        return processed;
    }

    public int getFailed() {
        return failed;
    }

    public int getSessionsWithFindings() {
        return sessionsWithFindings;
    }

    public String getResultsJson() {
        return resultsJson;
    }

    public String getError() {
        return error;
    }

    public Instant getLeaseUntil() {
        return leaseUntil;
    }
}
