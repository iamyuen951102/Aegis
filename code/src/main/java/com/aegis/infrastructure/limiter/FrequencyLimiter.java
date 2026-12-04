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
 * 3. **存储不可用时放行**（fail-open）并标记 {@code degraded}：
 *    频次限流是"降本/降骚扰"的辅助闸门，Redis 抖动不应阻断催收作业；
 *    真正不可让渡的红线（禁呼时段、黑名单）由事前闸门的 DRL 规则负责。
 */
public interface FrequencyLimiter {

    /**
     * @param tenantId 租户
     * @param caseId   案件（限流主体）
     * @param rules    维度规则（每日/每小时/自定义窗口）
     */
    FrequencyDecision check(String tenantId, String caseId, List<FrequencyRule> rules);
}
