package com.aegis.agent.gate;

/**
 * 事前闸门输入命令（与 Web 层解耦，HTTP DTO 在 api.dto 中）
 *
 * 黑名单事实**不在命令里**：由服务端从黑名单缓存解析（见 {@code PrecheckService}）。
 * 调用方自报的黑名单/禁呼标记不进入判定，避免不可信输入变成"安全字段"（历史缺陷 H-05）。
 *
 * @param requestedRuleVersion 会话已固化的规则版本；为 null 时由灰度路由决定。
 *                             非服务端当前版本时需在 {@code client-selectable-versions} 白名单中（H-04）
 */
public record PrecheckCommand(
        String tenantId,
        String caseId,
        String agentId,
        int localHour,
        int todayCallCount,
        String requestedRuleVersion,
        String debtorName,
        String phone
) {

    /** 兼容旧调用（无姓名/号码）：黑名单只按案件维度查 */
    public PrecheckCommand(String tenantId, String caseId, String agentId, int localHour,
                           int todayCallCount, String requestedRuleVersion) {
        this(tenantId, caseId, agentId, localHour, todayCallCount,
                requestedRuleVersion, null, null);
    }
}
