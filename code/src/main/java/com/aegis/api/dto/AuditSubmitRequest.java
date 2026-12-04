package com.aegis.api.dto;

import com.aegis.agent.audit.AuditRequest;
import com.aegis.agent.audit.AuditSessionInput;
import jakarta.validation.Valid;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotEmpty;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;
import java.util.List;

/**
 * POST /api/v1/audit 请求（批量事后质检）
 *
 * {@code durationSeconds} 用包装类型 + {@code @NotNull}：若用原始 long，JSON 漏传会被
 * Jackson 填 0，从而把"没传时长"静默变成"通话 0 秒"，凭空造出 QA-003 违规。
 */
public record AuditSubmitRequest(
        @NotBlank(message = "tenantId is required")
        @Size(max = 64, message = "tenantId too long")
        String tenantId,

        @Size(max = 32, message = "ruleVersion too long")
        String ruleVersion,

        @NotEmpty(message = "sessions cannot be empty")
        @Size(max = 500, message = "at most 500 sessions per batch")
        List<@Valid SessionSpec> sessions) {

    /**
     * 单通会话输入；转写未采集时可不传（规则会跳过，而不是判违规）
     */
    public record SessionSpec(
            @NotBlank(message = "sessionId is required")
            @Size(max = 26, message = "sessionId too long")
            String sessionId,

            @Size(max = 4000, message = "head60s too long")
            String head60s,

            @Size(max = 8000, message = "head120s too long")
            String head120s,

            @NotNull(message = "durationSeconds is required")
            @Min(value = 0, message = "durationSeconds cannot be negative")
            Long durationSeconds,

            @NotBlank(message = "status is required")
            @Size(max = 16, message = "status too long")
            String status) {
    }

    public AuditRequest toCommand() {
        List<AuditSessionInput> inputs = sessions.stream()
                .map(spec -> new AuditSessionInput(spec.sessionId(), spec.head60s(), spec.head120s(),
                        spec.durationSeconds(), spec.status()))
                .toList();
        return new AuditRequest(tenantId, inputs, ruleVersion);
    }
}
