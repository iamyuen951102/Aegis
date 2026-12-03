package com.aegis.agent.gate;

/**
 * 事前闸门输入命令（与 Web 层解耦，HTTP DTO 在 api.dto 中）
 *
 * @param requestedRuleVersion 会话已固化的规则版本；为 null 时由灰度路由决定
 */
public record PrecheckCommand(
        String tenantId,
        String caseId,
        String agentId,
        int localHour,
        int todayCallCount,
        boolean inBlacklist,
        String requestedRuleVersion
) {
}
