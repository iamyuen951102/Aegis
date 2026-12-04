package com.aegis.api.dto;

import com.aegis.infrastructure.session.PublishedAlert;
import java.util.List;

/**
 * SSE {@code alert} 事件载荷 / 转写响应的告警明细
 *
 * 刻意**不含**命中原文（snippet）：推送会进入前端日志、浏览器缓存与代理访问日志，
 * 通话内容是个人敏感信息。需要原文时按 violationId 走审计接口（有鉴权与脱敏）。
 *
 * @param violationId 告警记录 ID（已落库，可直接用于事后核查）
 * @param ruleId      规则
 * @param severity    HIGH/MEDIUM/LOW
 * @param message     给坐席的提示
 * @param actions     处置动作
 * @param speaker     说话人（AGENT/CUSTOMER/UNKNOWN）
 * @param windowSeq   窗口序号（同一会话内递增）
 */
public record AlertEvent(
        String violationId,
        String ruleId,
        String severity,
        String message,
        List<String> actions,
        String speaker,
        long windowSeq) {

    public static AlertEvent from(PublishedAlert published) {
        return new AlertEvent(
                published.violationId(),
                published.alert().ruleId(),
                published.alert().severity().name(),
                published.alert().message(),
                published.alert().actions().stream().map(Enum::name).toList(),
                published.alert().speaker().name(),
                published.alert().windowSeq());
    }
}
