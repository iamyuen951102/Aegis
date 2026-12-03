package com.aegis.rule;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.aegis.domain.decision.Action;
import com.aegis.domain.decision.RuleHit;
import com.aegis.domain.decision.Severity;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import org.junit.jupiter.api.Test;

/**
 * 命中收集器：线程隔离、可嵌套、异常后可恢复
 *
 * 这些用例锁死一个曾经的真实缺陷：内层 evaluate 覆盖 ThreadLocal 后直接 remove，
 * 导致外层后续命中被静默丢弃。
 */
class HitCollectorTest {

    private final HitCollector collector = new HitCollector();

    private static RuleHit hit(String ruleId) {
        return new RuleHit(ruleId, Severity.LOW, "msg", null, List.of(Action.AUDIT_ONLY), null);
    }

    @Test
    void collectsWithinScope() {
        try (HitCollector.Scope scope = collector.open()) {
            collector.collect(hit("A-1"));
            collector.collect(hit("A-2"));

            assertEquals(List.of("A-1", "A-2"), ids(scope.hits()));
        }
    }

    @Test
    void nestedScopeRestoresOuterCollector() {
        try (HitCollector.Scope outer = collector.open()) {
            collector.collect(hit("OUT-1"));

            try (HitCollector.Scope inner = collector.open()) {
                collector.collect(hit("IN-1"));
                assertEquals(List.of("IN-1"), ids(inner.hits()));
            }

            // 内层关闭后，外层必须继续接收命中（这正是之前的缺陷点）
            collector.collect(hit("OUT-2"));
            assertEquals(List.of("OUT-1", "OUT-2"), ids(outer.hits()));
        }
    }

    @Test
    void exceptionInsideNestedScopeStillRestoresOuter() {
        try (HitCollector.Scope outer = collector.open()) {
            collector.collect(hit("OUT-1"));

            try (HitCollector.Scope inner = collector.open()) {
                collector.collect(hit("IN-1"));
                throw new IllegalStateException("boom");
            } catch (IllegalStateException expected) {
                // 忽略，验证外层已恢复
            }

            collector.collect(hit("OUT-2"));
            assertEquals(List.of("OUT-1", "OUT-2"), ids(outer.hits()));
        }
    }

    @Test
    void collectWithoutScopeIsIgnoredNotLeaked() {
        // 作用域已关闭：不应抛异常，也不应把命中泄漏到下一次调用
        assertTrue(collector.open().hits().isEmpty());
        collector.collect(hit("LEAK"));
        try (HitCollector.Scope scope = collector.open()) {
            assertEquals(List.of(), ids(scope.hits()));
        }
    }

    @Test
    void hitsSnapshotIsImmutable() {
        try (HitCollector.Scope scope = collector.open()) {
            collector.collect(hit("A-1"));
            List<RuleHit> snapshot = scope.hits();

            collector.collect(hit("A-2"));

            assertEquals(List.of("A-1"), ids(snapshot));
            assertThrows(UnsupportedOperationException.class, () -> snapshot.add(hit("A-3")));
        }
    }

    @Test
    void scopesAreIsolatedAcrossVirtualThreads() throws Exception {
        int workers = 16;
        int rounds = 200;
        List<String> failures = java.util.Collections.synchronizedList(new ArrayList<>());

        try (var pool = Executors.newVirtualThreadPerTaskExecutor()) {
            List<Future<?>> futures = new ArrayList<>();
            for (int w = 0; w < workers; w++) {
                String prefix = "W" + w + "-";
                futures.add(pool.submit(() -> {
                    for (int r = 0; r < rounds; r++) {
                        try (HitCollector.Scope scope = collector.open()) {
                            collector.collect(hit(prefix + "1"));
                            collector.collect(hit(prefix + "2"));
                            List<String> seen = ids(scope.hits());
                            if (!seen.equals(List.of(prefix + "1", prefix + "2"))) {
                                failures.add("scope cross-talk: " + seen);
                            }
                        }
                    }
                }));
            }
            for (Future<?> future : futures) {
                future.get();
            }
        }

        assertTrue(failures.isEmpty(), "failures: " + failures.subList(0, Math.min(3, failures.size())));
    }

    private static List<String> ids(List<RuleHit> hits) {
        return hits.stream().map(RuleHit::ruleId).toList();
    }
}
