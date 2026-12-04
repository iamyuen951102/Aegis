package com.aegis.infrastructure.limiter;

import java.time.LocalDate;
import java.time.ZoneId;
import java.time.ZonedDateTime;
import java.util.List;

/**
 * 频次限流（多维度）
 *
 * 契约：
 * 1. **先计数再判定**：本次调用本身就占用一次配额（与"外呼前校验"语义一致）；
 * 2. **任一维度超限即拒绝**，但仍然统计其余维度（便于事后看"到底哪条规则先破"）；
 * 3. **本接口在存储不可用时返回 allowed=true + degraded=true**（fail-open），
 *    只表达"这次没算出来"这一事实；**如何处置由调用方决定**。
 *    事前闸门（`PrecheckService`）默认把 degraded 视为超限（`aegis.limiter.precheck.fail-closed-on-error=true`），
 *    因为高频外呼直接导致骚扰与客诉；需要"Redis 抖动时不阻断作业"时可显式关闭。
 */
public interface FrequencyLimiter {

    /**
     * @param tenantId 租户
     * @param caseId   案件（限流主体）
     * @param rules    维度规则（每日/每小时/自定义窗口）
     */
    FrequencyDecision check(String tenantId, String caseId, List<FrequencyRule> rules);
}
