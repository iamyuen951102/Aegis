package com.aegis.api.dto;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;

/**
 * POST /api/v1/sessions 请求
 *
 * @param tenantId    租户
 * @param caseId      案件
 * @param agentId     坐席（会话必须归属坐席：事中告警是按坐席追责/辅导的）
 * @param ruleVersion 可选：显式指定规则版本；为空时按租户灰度/默认版本
 */
public record CreateSessionRequest(
        @NotBlank(message = "tenantId is required")
        @Size(max = 64, message = "tenantId too long")
        String tenantId,

        @NotBlank(message = "caseId is required")
        @Size(max = 64, message = "caseId too long")
        String caseId,

        @NotBlank(message = "agentId is required")
        @Size(max = 64, message = "agentId too long")
        String agentId,

        @Size(max = 32, message = "ruleVersion too long")
        String ruleVersion) {
}
