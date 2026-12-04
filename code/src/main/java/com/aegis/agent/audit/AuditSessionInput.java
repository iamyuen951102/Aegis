package com.aegis.agent.audit;

import java.util.Objects;

/**
 * 单通会话的质检输入
 *
 * 与 {@code AuditFact} 一一对应，但**只放可空事实**：未采集的转写传 null，
 * 规则会据此跳过判定（QA-001/QA-002 不做"没数据就报违规"的推断）。
 *
 * @param sessionId       会话（结果回填用）
 * @param head60s         通话前 60 秒转写（未采集为 null）
 * @param head120s        通话前 120 秒转写（未采集为 null）
 * @param durationSeconds 通话时长（秒）
 * @param status          会话终态（COMPLETED / ABORTED）
 */
public record AuditSessionInput(
        String sessionId,
        String head60s,
        String head120s,
        long durationSeconds,
        String status) {

    public AuditSessionInput {
        if (sessionId == null || sessionId.isBlank()) {
            throw new IllegalArgumentException("sessionId cannot be blank");
        }
        // 时长/状态合法性不在本层拦截：交给 AuditFact 在质检时校验，
        // 这样一批里的非法数据只计入 failed，不拖垓其它会话（见 AuditService#failed）
        if (status == null || status.isBlank()) {
            throw new IllegalArgumentException("status cannot be blank");
        }
        sessionId = sessionId.trim();
        status = status.trim();
    }

    /** 便捷构造：只关心时长的场景（转写未采集） */
    public static AuditSessionInput of(String sessionId, long durationSeconds, String status) {
        return new AuditSessionInput(sessionId, null, null, durationSeconds, status);
    }

    static AuditSessionInput requireNonNull(AuditSessionInput input) {
        return Objects.requireNonNull(input, "session input cannot be null");
    }
}
