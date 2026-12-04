package com.aegis.infrastructure.session;

import com.aegis.agent.guard.GuardAlert;

/**
 * 已推送的告警（告警 + 落库后的 violationId）
 *
 * 只有通过去重、真正推给坐席的告警才会生成这个对象，因此它的 violationId 与
 * {@code violation} 表一一对应，SSE 客户端与审计侧看到的是同一批数据。
 */
public record PublishedAlert(String violationId, GuardAlert alert) {

    public PublishedAlert {
        if (violationId == null || violationId.isBlank()) {
            throw new IllegalArgumentException("violationId cannot be blank");
        }
        if (alert == null) {
            throw new IllegalArgumentException("alert cannot be null");
        }
    }
}
