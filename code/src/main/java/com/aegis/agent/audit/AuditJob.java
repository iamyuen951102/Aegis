package com.aegis.agent.audit;

import java.time.Instant;
import java.util.List;
import java.util.Objects;

/**
 * 质检任务快照（不可变，查询接口直接返回）
 *
 * @param jobId              任务 ID（ULID）
 * @param tenantId           租户
 * @param ruleVersion        本次使用的规则版本
 * @param state              状态
 * @param submittedAt        提交时间
 * @param startedAt          开始执行时间（未开始为 null）
 * @param completedAt        结束时间（未结束为 null）
 * @param total              提交的会话数
 * @param processed          已处理会话数（含失败）
 * @param failed             因输入非法等原因未能质检的会话数
 * @param sessionsWithFindings 有质检发现的会话数
 * @param results            每通会话的结果（按提交顺序）
 * @param error              整批失败原因（仅 FAILED 时非空）
 */
public record AuditJob(
        String jobId,
        String tenantId,
        String ruleVersion,
        AuditJobState state,
        Instant submittedAt,
        Instant startedAt,
        Instant completedAt,
        int total,
        int processed,
        int failed,
        int sessionsWithFindings,
        List<AuditSessionResult> results,
        String error) {

    public AuditJob {
        Objects.requireNonNull(jobId, "jobId cannot be null");
        Objects.requireNonNull(tenantId, "tenantId cannot be null");
        Objects.requireNonNull(ruleVersion, "ruleVersion cannot be null");
        Objects.requireNonNull(state, "state cannot be null");
        Objects.requireNonNull(submittedAt, "submittedAt cannot be null");
        results = results == null ? List.of() : List.copyOf(results);
    }

    public boolean finished() {
        return state == AuditJobState.COMPLETED || state == AuditJobState.FAILED;
    }

    /** 质检发现总数（跨会话累加） */
    public int findingCount() {
        return results.stream().mapToInt(result -> result.findings().size()).sum();
    }

    /**
     * 有问题的会话占比（0..1，保留 4 位小数）
     *
     * 分母用 processed（已质检数），避免把"尚未处理"算成通过或失败。
     * 注意：任务刚提交（processed=0）时返回 0.0 —— 语义是"尚无数据"，
     * **不代表全部合规**；调用方应结合 {@link #state()} 判断（PENDING/RUNNING 时的占比无意义）。
     */
    public double findingRate() {
        if (processed == 0) {
            return 0.0;
        }
        return Math.round(sessionsWithFindings * 10000.0 / processed) / 10000.0;
    }
}
