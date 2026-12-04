package com.aegis.api.dto;

import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;

/**
 * 事前闸门频次阈值（管理端读写）
 *
 * 三档维度都是「每日 N 次 + 每 M 小时 K 次」；号码另有最小呼叫间隔。
 * 提交后**立即生效**（内存热更新），无需重启。
 *
 * @param zone              业务时区
 * @param failClosedOnError 限流存储故障时是否也拦截
 */
public record PrecheckLimitsView(
        @Min(1) int caseDaily, @Min(1) int caseWindowHours, @Min(1) int caseWindowLimit,
        @Min(1) int phoneDaily, @Min(1) int phoneWindowHours, @Min(1) int phoneWindowLimit,
        @Min(0) long phoneMinIntervalMinutes,
        @Min(1) int agentDaily, @Min(1) int agentWindowHours, @Min(1) int agentWindowLimit,
        @NotBlank String zone,
        @NotNull Boolean failClosedOnError
) {
}
