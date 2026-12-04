package com.aegis.agent.guard;

import com.aegis.domain.model.Speaker;
import java.util.Objects;

/**
 * 事中稽查输入（一个转写帧）
 *
 * 与 Web 层解耦：控制器把 {@code POST /api/v1/sessions/{id}/transcript} 的请求体映射成本命令。
 *
 * @param tenantId            租户（灰度/留痕关联键）
 * @param caseId              案件
 * @param sessionId           会话（窗口与 LLM 预算按此隔离）
 * @param speaker             说话人（客户/坐席/未知），用于告警标注
 * @param text                本帧转写文本
 * @param requestedRuleVersion 会话固化的规则版本，可为 null（走灰度/默认版本）
 */
public record GuardCommand(
        String tenantId,
        String caseId,
        String sessionId,
        Speaker speaker,
        String text,
        String requestedRuleVersion) {

    public GuardCommand {
        tenantId = requireText(tenantId, "tenantId");
        caseId = requireText(caseId, "caseId");
        sessionId = requireText(sessionId, "sessionId");
        Objects.requireNonNull(text, "text cannot be null");
        speaker = speaker == null ? Speaker.UNKNOWN : speaker;
    }

    /** 未固化版本时的便捷构造 */
    public GuardCommand(String tenantId, String caseId, String sessionId, Speaker speaker, String text) {
        this(tenantId, caseId, sessionId, speaker, text, null);
    }

    private static String requireText(String value, String name) {
        if (value == null || value.isBlank()) {
            throw new IllegalArgumentException(name + " cannot be blank");
        }
        return value.trim();
    }
}
