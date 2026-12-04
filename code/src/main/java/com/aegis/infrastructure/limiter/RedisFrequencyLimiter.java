package com.aegis.infrastructure.limiter;

import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Redis 频次限流（多维度）
 *
 * 键设计：{@code <prefix>:<tenant>:<case>:<dimension>:<windowStartEpochSecond>}
 * - 窗口起点进键，天然分桶：跨窗口自动用新键，不依赖"清零"；
 * - TTL = 窗口长度 + grace，过期后由 Redis 回收，不需要定时清理任务。
 *
 * 降级（fail-open）：任何存储异常都记 {@code degraded} 并**放行**。
 * 取舍理由见 {@link FrequencyLimiter}：频次限流是降骚扰的辅助闸门，
 * 不可让渡的红线（禁呼时段/黑名单）在事前闸门的 DRL 里，不依赖 Redis。
 */
class RedisFrequencyLimiter implements FrequencyLimiter {

    private static final Logger log = LoggerFactory.getLogger(RedisFrequencyLimiter.class);

    private final CounterStore counterStore;
    private final String keyPrefix;

    RedisFrequencyLimiter(CounterStore counterStore, String keyPrefix) {
        this.counterStore = Objects.requireNonNull(counterStore, "counterStore cannot be null");
        if (keyPrefix == null || keyPrefix.isBlank()) {
            throw new IllegalArgumentException("keyPrefix cannot be blank");
        }
        this.keyPrefix = keyPrefix.trim();
    }

    @Override
    public FrequencyDecision check(String tenantId, String caseId, List<FrequencyRule> rules) {
        if (tenantId == null || tenantId.isBlank()) {
            throw new IllegalArgumentException("tenantId cannot be blank");
        }
        if (caseId == null || caseId.isBlank()) {
            throw new IllegalArgumentException("caseId cannot be blank");
        }
        Objects.requireNonNull(rules, "rules cannot be null");
        if (rules.isEmpty()) {
            throw new IllegalArgumentException("rules cannot be empty");
        }

        List<RuleOutcome> outcomes = new ArrayList<>(rules.size());
        boolean degraded = false;
        for (FrequencyRule rule : rules) {
            String key = key(tenantId, caseId, rule);
            try {
                long count = counterStore.incrementAndExpire(key, rule.windowSeconds());
                outcomes.add(new RuleOutcome(rule.dimension(), rule.limit(), count,
                        count > rule.limit(), false));
            } catch (RuntimeException e) {
                degraded = true;
                outcomes.add(new RuleOutcome(rule.dimension(), rule.limit(), 0L, false, true));
                log.warn("频次限流降级（放行）：tenant={} case={} dimension={} cause={}",
                        tenantId, caseId, rule.dimension(), e.toString());
            }
        }
        boolean allowed = outcomes.stream().noneMatch(RuleOutcome::exceeded);
        return new FrequencyDecision(allowed, degraded, outcomes);
    }

    /** 键 = prefix:tenant:case:dimension:windowStart；冒号分隔便于 redis-cli 按前缀扫 */
    private String key(String tenantId, String caseId, FrequencyRule rule) {
        return keyPrefix + ':' + tenantId + ':' + caseId + ':' + rule.dimension()
                + ':' + rule.windowStart().getEpochSecond();
    }
}
