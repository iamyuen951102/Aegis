package com.aegis.api.dto;

import com.aegis.domain.model.SessionStatus;
import com.aegis.infrastructure.session.SessionManager;

/**
 * POST /api/v1/sessions/{sessionId}/end 响应
 *
 * @param status COMPLETED（正常挂断）/ ABORTED（异常中止）
 */
public record EndSessionResponse(String sessionId, SessionStatus status) {

    public static EndSessionResponse from(SessionManager.EndedSession ended) {
        return new EndSessionResponse(ended.sessionId(), ended.status());
    }
}
