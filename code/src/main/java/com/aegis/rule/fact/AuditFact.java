package com.aegis.rule.fact;

import java.util.Objects;

/**
 * 事后质检事实（通话结束后输入）
 *
 * @param sessionId       会话
 * @param head60s         通话前 60 秒转写文本（未采集可为 null，此时 QA-001 不判定）
 * @param head120s        通话前 120 秒转写文本（未采集可为 null，此时 QA-002 不判定）
 * @param durationSeconds 通话时长（秒）
 * @param status          会话状态（如 COMPLETED / ABORTED），与 CallSession 状态机取值一致
 */
public record AuditFact(
        String sessionId,
        String head60s,
        String head120s,
        long durationSeconds,
        String status
) {

    public AuditFact {
        Objects.requireNonNull(sessionId, "sessionId cannot be null");
        if (sessionId.isBlank()) {
            throw new IllegalArgumentException("sessionId cannot be blank");
        }
        if (durationSeconds < 0) {
            throw new IllegalArgumentException("durationSeconds cannot be negative");
        }
        Objects.requireNonNull(status, "status cannot be null");
    }
}
