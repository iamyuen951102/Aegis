package com.aegis.infrastructure.limiter;

import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.concurrent.atomic.AtomicLong;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Redis 频次限流（多维度）
 *
 * 键设计：{@code <prefix>:<tenant>:<case>:<dimension>:<windowStartEpochSecond>}
 * - 窗口起点进键，天然分桶：跨窗口自动用新键，不依赖"清零"；
 * - TTL = 窗口长度 + grace，过期后由 Redis 回收，不需要定时清理任务。
 *
 * 降级（fail-open）：任何存储异常都记 {@code degraded} 并**放行**，此时计数为 -1。
 * 取舍理由见 {@link FrequencyLimiter}：频次限流是降骚扰的辅助闸门，
 * 不可让渡的红线（禁呼时段/黑名单）在事前闸门的 DRL 里，不依赖 Redis。
 *
 * 运维细节：
 * - 降级日志按 {@value #DEGRADE_LOG_INTERVAL_SECONDS} 秒节流：Redis 长时间不可用时
 *   每帧一条 WARN 会把日志盘打满，反而淹没真正要看的告警；
 * - 键各段做冒号/Perc 转义，避免 tenantId 里出现冒号时把键结构拆错（跨租户串计数）。
 */
class RedisFrequencyLimiter implements FrequencyLimiter {

    private static final Logger log = LoggerFactory.getLogger(RedisFrequencyLimiter.class);

    /** 降级日志节流间隔（秒）：同一时间窗内只打一条 WARN */
    private static final long DEGRADE_LOG_INTERVAL_SECONDS = 60;

    private final CounterStore counterStore;
    private final String keyPrefix;
    private final AtomicLong lastDegradeLogAtMillis = new AtomicLong();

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
        // 与 FrequencyRule 的 dimension 一致：先 trim 再入键，避免" t1" 与 "t1" 变成两个键
        tenantId = tenantId.trim();
        caseId = caseId.trim();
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
                // count=-1：明确表示"计数不可用"，避免被读成"0 次调用"
                outcomes.add(new RuleOutcome(rule.dimension(), rule.limit(), -1L, false, true));
                logDegraded(tenantId, caseId, rule, e);
            }
        }
        boolean allowed = outcomes.stream().noneMatch(RuleOutcome::exceeded);
        return new FrequencyDecision(allowed, degraded, outcomes);
    }

    /** 键 = prefix:tenant:case:dimension:windowStart；冒号分隔便于 redis-cli 按前缀扫 */
    private String key(String tenantId, String caseId, FrequencyRule rule) {
        return keyPrefix + ':' + escape(tenantId) + ':' + escape(caseId) + ':'
                + escape(rule.dimension()) + ':' + rule.windowStart().getEpochSecond();
    }

    /** 转义分隔符：冒号会拆错键结构，百分号是本转义符 */
    private static String escape(String value) {
        return value.replace("%", "%25").replace(":", "%3A");
    }

    /** 降级日志节流：Redis 长时间故障时每 60 秒最多一条 WARN */
    private void logDegraded(String tenantId, String caseId, FrequencyRule rule, RuntimeException e) {
        long now = System.currentTimeMillis();
        long last = lastDegradeLogAtMillis.get();
        if (now - last < DEGRADE_LOG_INTERVAL_SECONDS * 1000L
                || !lastDegradeLogAtMillis.compareAndSet(last, now)) {
            log.debug("频次限流降级（已节流）：tenant={} case={} dimension={} cause={}",
                    tenantId, caseId, rule.dimension(), e.toString());
            return;
        }
        log.warn("频次限流降级（放行，{} 秒内只记一条）：tenant={} case={} dimension={} cause={}",
                DEGRADE_LOG_INTERVAL_SECONDS, tenantId, caseId, rule.dimension(), e.toString());
    }
}
