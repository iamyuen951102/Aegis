package com.aegis.api.dto;

import com.aegis.infrastructure.session.SessionManager;
import java.time.Instant;

/**
 * POST /api/v1/sessions 响应
 *
 * {@code ruleVersion} 是**会话固化的版本**：后续 transcript 帧都按它判定，
 * 热更新/灰度切换不会中途改变同一通会话的判定口径。
 */
public record CreateSessionResponse(String sessionId, String ruleVersion, Instant startedAt) {

    public static CreateSessionResponse from(SessionManager.CreatedSession session) {
        return new CreateSessionResponse(session.sessionId(), session.ruleVersion(), session.startedAt());
    }
}
