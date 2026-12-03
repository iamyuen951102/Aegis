package com.aegis.api.dto;

import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;

/**
 * POST /api/v1/precheck 请求
 *
 * @param localHour     本地小时（0-23），由调用方按案件时区换算后传入
 * @param ruleVersion   可选：会话已固化的规则版本；为空时按租户灰度/默认版本选择
 */
public record PrecheckRequest(
        @NotBlank(message = "tenantId is required")
        @Size(max = 64, message = "tenantId too long")
        String tenantId,

        @NotBlank(message = "caseId is required")
        @Size(max = 64, message = "caseId too long")
        String caseId,

        @Size(max = 64, message = "agentId too long")
        String agentId,

        @Min(value = 0, message = "localHour must be within 0-23")
        @Max(value = 23, message = "localHour must be within 0-23")
        int localHour,

        @Min(value = 0, message = "todayCallCount cannot be negative")
        int todayCallCount,

        boolean inBlacklist,

        @Size(max = 32, message = "ruleVersion too long")
        String ruleVersion
) {
}
