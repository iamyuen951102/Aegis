package com.aegis.api.dto;

import com.aegis.agent.audit.AuditFinding;
import com.aegis.agent.audit.AuditJob;
import com.aegis.agent.audit.AuditSessionResult;
import java.time.Instant;
import java.util.List;

/**
 * 质检任务响应（提交与查询共用）
 *
 * {@code findingRate} 的分母是 {@code processed}（已质检数），不是 {@code total}：
 * 尚未处理完的任务不会因为"还没跑"而显得合规率更高。
 * 但 {@code processed=0} 时该值为 0.0，表示"尚无数据"，**不是"全部合规"**——
 * 前端必须先看 {@code state}，只在 COMPLETED/部分完成后再展示占比。
 *
 * @param jobId       任务
 * @param state       PENDING / RUNNING / COMPLETED / FAILED
 * @param total       提交会话数
 * @param processed   已处理会话数（含失败）
 * @param failed      未能质检的会话数（输入非法等）
 * @param findingRate 有问题会话占比（0..1）
 * @param results     每通会话的发现（按提交顺序）
 */
public record AuditJobResponse(
        String jobId,
        String tenantId,
        String ruleVersion,
        String state,
        Instant submittedAt,
        Instant startedAt,
        Instant completedAt,
        int total,
        int processed,
        int failed,
        int sessionsWithFindings,
        int findingCount,
        double findingRate,
        List<SessionResultView> results,
        String error) {

    public record SessionResultView(String sessionId, boolean passed, List<FindingView> findings) {

        static SessionResultView from(AuditSessionResult result) {
            return new SessionResultView(result.sessionId(), result.passed(),
                    result.findings().stream().map(FindingView::from).toList());
        }
    }

    public record FindingView(String ruleId, String severity, String message, String legalBasis,
                             List<String> actions) {

        static FindingView from(AuditFinding finding) {
            return new FindingView(finding.ruleId(), finding.severity().name(), finding.message(),
                    finding.legalBasis(), finding.actions().stream().map(Enum::name).toList());
        }
    }

    public static AuditJobResponse from(AuditJob job) {
        return new AuditJobResponse(
                job.jobId(),
                job.tenantId(),
                job.ruleVersion(),
                job.state().name(),
                job.submittedAt(),
                job.startedAt(),
                job.completedAt(),
                job.total(),
                job.processed(),
                job.failed(),
                job.sessionsWithFindings(),
                job.findingCount(),
                job.findingRate(),
                job.results().stream().map(SessionResultView::from).toList(),
                job.error());
    }
}
