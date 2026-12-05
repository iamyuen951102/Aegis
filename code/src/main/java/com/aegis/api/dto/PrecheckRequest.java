package com.aegis.api.dto;

import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;

/**
 * POST /api/v1/precheck 请求
 *
 * 注意：{@code localHour} / {@code todayCallCount} 必须用包装类型 + {@code @NotNull}。
 * 若用原始 int，JSON 缺字段时 Jackson 会默认填 0 并通过 {@code @Min} 校验，
 * 把"调用方漏传"静默解释成"凌晨 0 点 / 今日 0 次"，在合规判定上是危险的误判。
 *
 * 黑名单状态**不接受调用方传值**：服务端按 caseId/姓名/号码查黑名单缓存，
 * 查不到时按 UNKNOWN fail-closed（历史缺陷 H-05）。旧客户端多传的字段会被 Jackson 忽略。
 *
 * @param localHour     本地小时（0-23），由调用方按案件时区换算后传入，必填
 * @param todayCallCount 该债务人今日已呼次数，必填（仅提示，服务端另有频次计数）
 * @param ruleVersion   可选：会话已固化的规则版本；只能复述服务端当前版本或白名单版本，
 *                      其它版本返回 400（H-04）
 * @param debtorName    可选：债务人姓名（黑名单维度之一）
 * @param phone         可选：被叫号码（黑名单维度之一；一个债务人可能有多个案件/号码）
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

        @NotNull(message = "localHour is required")
        @Min(value = 0, message = "localHour must be within 0-23")
        @Max(value = 23, message = "localHour must be within 0-23")
        Integer localHour,

        @NotNull(message = "todayCallCount is required")
        @Min(value = 0, message = "todayCallCount cannot be negative")
        Integer todayCallCount,

        @Size(max = 32, message = "ruleVersion too long")
        String ruleVersion,

        @Size(max = 64, message = "debtorName too long")
        String debtorName,

        @Size(max = 32, message = "phone too long")
        String phone
) {
}
