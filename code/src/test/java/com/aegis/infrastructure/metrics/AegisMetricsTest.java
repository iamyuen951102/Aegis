package com.aegis.infrastructure.metrics;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.aegis.infrastructure.cache.BlacklistStats;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.Test;

/**
 * 业务指标口径：名字、tag、计数增量
 *
 * 用 `SimpleMeterRegistry` 而不是 mock：要验证的是"Micrometer 里真的出现了这些指标"，
 * mock 只能证明"方法被调用过"，证明不了注册语义（例如 tag 写错时 mock 仍然通过）。
 */
class AegisMetricsTest {

    @Test
    void precheckRecordsTimerAndDecisionCounter() {
        MeterRegistry registry = new SimpleMeterRegistry();
        AegisMetrics metrics = new AegisMetrics(registry);

        metrics.precheck(5_000_000L, "BLOCK");

        assertEquals(1, registry.get(AegisMetrics.PRECHECK_DURATION).timer().count());
        assertEquals(1.0, registry.get("aegis.precheck.decisions")
                .tag("result", "BLOCK").counter().count());
    }

    @Test
    void guardFrameSeparatesOkAndDegradedOutcomes() {
        MeterRegistry registry = new SimpleMeterRegistry();
        AegisMetrics metrics = new AegisMetrics(registry);

        metrics.guardFrame(1_000_000L, false);
        metrics.guardFrame(2_000_000L, true);

        assertEquals(2, registry.get(AegisMetrics.GUARD_FRAME_DURATION).timer().count());
        assertEquals(1.0, registry.get("aegis.guard.frames").tag("outcome", "ok").counter().count());
        assertEquals(1.0, registry.get("aegis.guard.frames").tag("outcome", "degraded").counter().count());
    }

    @Test
    void guardAlertTagsRuleAndSeverity() {
        MeterRegistry registry = new SimpleMeterRegistry();
        AegisMetrics metrics = new AegisMetrics(registry);

        metrics.guardAlert("RT-001", "HIGH");
        metrics.guardAlert("RT-001", "HIGH");
        metrics.guardAlert("RT-003", "MEDIUM");

        assertEquals(2.0, registry.get("aegis.guard.alerts")
                .tag("rule", "RT-001").tag("severity", "HIGH").counter().count());
        assertEquals(1.0, registry.get("aegis.guard.alerts")
                .tag("rule", "RT-003").tag("severity", "MEDIUM").counter().count());
    }

    @Test
    void auditBatchRecordsProcessedAndFailedSessions() {
        MeterRegistry registry = new SimpleMeterRegistry();
        AegisMetrics metrics = new AegisMetrics(registry);

        metrics.auditBatch(10_000_000L, 10, 2);

        assertEquals(1, registry.get(AegisMetrics.AUDIT_BATCH_DURATION).timer().count());
        assertEquals(8.0, registry.get("aegis.audit.sessions").tag("outcome", "succeeded").counter().count(),
                "processed 含失败，成功数必须扣掉失败");
        assertEquals(2.0, registry.get("aegis.audit.sessions").tag("outcome", "failed").counter().count());
    }

    @Test
    void auditBatchSkipsFailedCounterWhenNoFailure() {
        MeterRegistry registry = new SimpleMeterRegistry();
        AegisMetrics metrics = new AegisMetrics(registry);

        metrics.auditBatch(1_000_000L, 5, 0);

        // 没有失败就不该出现 failed 序列（避免 0 值撑大指标基数）
        assertTrue(registry.find("aegis.audit.sessions").tag("outcome", "failed").counters().isEmpty());
    }

    @Test
    void blacklistGaugesReadFromSupplier() {
        MeterRegistry registry = new SimpleMeterRegistry();
        AegisMetrics metrics = new AegisMetrics(registry);
        AtomicReference<BlacklistStats> stats = new AtomicReference<>(
                new BlacklistStats(9, 1, 9, 1, 3, 0.9, 0.95));

        metrics.bindBlacklist("default", stats::get);

        assertEquals(0.95, registry.get("aegis.blacklist.hit.rate").tag("cache", "default").gauge().value());
        assertEquals(0.9, registry.get("aegis.blacklist.l1.hit.rate").tag("cache", "default").gauge().value());
        assertEquals(1.0, registry.get("aegis.blacklist.unknown").tag("cache", "default").gauge().value());
        assertEquals(3.0, registry.get("aegis.blacklist.blocked").tag("cache", "default").gauge().value());

        // Gauge 读的是 Supplier 的当前值，不是注册时的快照
        stats.set(new BlacklistStats(20, 0, 20, 0, 5, 1.0, 1.0));
        assertEquals(1.0, registry.get("aegis.blacklist.hit.rate").tag("cache", "default").gauge().value());
    }

    @Test
    void blacklistGaugesSurviveGarbageCollection() {
        MeterRegistry registry = new SimpleMeterRegistry();
        AegisMetrics metrics = new AegisMetrics(registry);
        metrics.bindBlacklist("gc", () -> new BlacklistStats(1, 1, 1, 0, 0, 0.5, 1.0));

        System.gc();
        System.gc();

        // Micrometer Gauge 只持弱引用：不强引用 Supplier 时这里会读到 NaN
        assertEquals(1.0, registry.get("aegis.blacklist.hit.rate").tag("cache", "gc").gauge().value());
    }

    @Test
    void noopInstanceAcceptsCallsWithoutRegistry() {
        AegisMetrics noop = AegisMetrics.noop();

        noop.precheck(1L, "PASS");
        noop.guardFrame(1L, true);
        noop.guardAlert("RT-001", "HIGH");
        noop.auditBatch(1L, 1, 1);
        noop.bindBlacklist("default", () -> new BlacklistStats(0, 0, 0, 0, 0, 0, 0));

        assertNotNull(noop);
    }
}
