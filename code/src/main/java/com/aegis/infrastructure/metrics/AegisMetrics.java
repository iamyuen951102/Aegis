package com.aegis.infrastructure.metrics;

import com.aegis.infrastructure.cache.BlacklistStats;
import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.Gauge;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.Timer;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.concurrent.TimeUnit;
import java.util.function.Supplier;

/**
 * Aegis 业务指标
 *
 * 全部走 Micrometer，`/actuator/prometheus` 直接可抓；命名遵循 Prometheus 约定
 * （`aegis_<domain>_<metric>`，tag 用小写下划线）。
 *
 * 设计取舍：
 * 1. **指标是旁路**：`noop()` 返回不接注册表的实例，测试/离线装配不会因为指标而失败
 *    （已有单测直接 new 服务，不启动容器）。
 * 2. **tag 基数可控**：ruleId/severity/result 都是枚举/规则号（数量有限），
 *    不把 tenantId/caseId 打进去 —— 高基数标签会把 Prometheus 打爆。
 * 3. **Gauge 用 Supplier 读现有对象**：不缓存业务状态，避免"指标与真实状态不一致"。
 */
public class AegisMetrics {

    /** 事前闸门判定耗时（含规则执行） */
    public static final String PRECHECK_DURATION = "aegis.precheck.duration";
    /** 事中稽查单帧耗时 */
    public static final String GUARD_FRAME_DURATION = "aegis.guard.frame.duration";
    /** 事后质检单批耗时 */
    public static final String AUDIT_BATCH_DURATION = "aegis.audit.batch.duration";

    private static final AegisMetrics NOOP = new AegisMetrics(null);

    private final MeterRegistry registry;
    /**
     * Gauge 的强引用：Micrometer 的 {@code DefaultGauge} 只持弱引用，lambda 被 GC 后导出 NaN。
     * 这是最容易"本地测过、线上全是 NaN"的坑，所以在这里显式持有。
     */
    private final List<Supplier<?>> gaugeStrongRefs = new ArrayList<>();
    private final Timer precheckTimer;
    private final Timer guardTimer;
    private final Timer auditTimer;

    public AegisMetrics(MeterRegistry registry) {
        this.registry = registry;
        if (registry == null) {
            this.precheckTimer = null;
            this.guardTimer = null;
            this.auditTimer = null;
            return;
        }
        this.precheckTimer = Timer.builder(PRECHECK_DURATION)
                .description("事前闸门判定耗时")
                .publishPercentileHistogram()
                .register(registry);
        this.guardTimer = Timer.builder(GUARD_FRAME_DURATION)
                .description("事中稽查单帧耗时（含可能的 LLM 二次确认）")
                .publishPercentileHistogram()
                .register(registry);
        this.auditTimer = Timer.builder(AUDIT_BATCH_DURATION)
                .description("事后质检单批耗时")
                .publishPercentileHistogram()
                .register(registry);
    }

    /** 不接注册表的实例：单元测试与不关心指标的装配使用 */
    public static AegisMetrics noop() {
        return NOOP;
    }

    /** 事前闸门：耗时 + 结论分布 */
    public void precheck(long nanos, String result) {
        if (registry == null) {
            return;
        }
        precheckTimer.record(nanos, TimeUnit.NANOSECONDS);
        counter("aegis.precheck.decisions", "result", result).increment();
    }

    /** 事中稽查：单帧耗时 + 是否降级 */
    public void guardFrame(long nanos, boolean degraded) {
        if (registry == null) {
            return;
        }
        guardTimer.record(nanos, TimeUnit.NANOSECONDS);
        if (degraded) {
            counter("aegis.guard.frames", "outcome", "degraded").increment();
        } else {
            counter("aegis.guard.frames", "outcome", "ok").increment();
        }
    }

    /** 事中稽查告警：按规则与严重度计数（ruleId 数量有限，基数可控） */
    public void guardAlert(String ruleId, String severity) {
        if (registry == null) {
            return;
        }
        counter("aegis.guard.alerts", "rule", ruleId, "severity", severity).increment();
    }

    /** 事后质检：单批耗时与结果分布 */
    public void auditBatch(long nanos, int processed, int failed) {
        if (registry == null) {
            return;
        }
        auditTimer.record(nanos, TimeUnit.NANOSECONDS);
        // processed 含失败会话，必须扣掉再计"成功"，否则失败会被计两次
        long succeeded = Math.max(0, processed - failed);
        if (succeeded > 0) {
            counter("aegis.audit.sessions", "outcome", "succeeded").increment(succeeded);
        }
        if (failed > 0) {
            counter("aegis.audit.sessions", "outcome", "failed").increment(failed);
        }
    }

    /**
     * 黑名单缓存命中率（Gauge 直接读 BlacklistCache#stats，避免维护第二份状态）
     *
     * @param cacheName 指标上的缓存名（当前只有 default）
     */
    public void bindBlacklist(String cacheName, Supplier<BlacklistStats> statsSupplier) {
        if (registry == null) {
            return;
        }
        Objects.requireNonNull(statsSupplier, "statsSupplier cannot be null");
        gauge("aegis.blacklist.hit.rate", "cache", cacheName, () -> statsSupplier.get().hitRate());
        gauge("aegis.blacklist.l1.hit.rate", "cache", cacheName, () -> statsSupplier.get().l1HitRate());
        gauge("aegis.blacklist.unknown", "cache", cacheName, () -> statsSupplier.get().unknown());
        gauge("aegis.blacklist.blocked", "cache", cacheName, () -> statsSupplier.get().blockedHits());
    }

    private Counter counter(String name, String... tags) {
        return Counter.builder(name).tags(tags).register(registry);
    }

    private void gauge(String name, String tagKey, String tagValue, Supplier<Number> supplier) {
        gaugeStrongRefs.add(supplier);
        Gauge.builder(name, supplier, value -> value.get().doubleValue())
                .tag(tagKey, tagValue)
                .register(registry);
    }
}
