package com.aegis.rule;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.aegis.domain.decision.Action;
import com.aegis.domain.decision.RuleHit;
import com.aegis.domain.decision.Severity;
import com.aegis.infrastructure.cache.BlacklistState;
import com.aegis.rule.fact.PrecheckFact;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.kie.api.KieBase;

/**
 * 事前闸门规则契约测试：DRL（classpath:rules/precheck.drl）+ Drools 执行链路
 *
 * 覆盖：命中/不命中两侧、时段边界、多规则同时命中、审计元数据、延迟预算、虚拟线程并发。
 */
class PrecheckRuleContractTest {

    private static KieBase kieBase;
    private static RuleExecutionService service;

    @BeforeAll
    static void loadDrl() {
        kieBase = DrlRuleBaseFactory.fromClasspath("classpath*:rules/**/*.drl");
        new RuleMetadataResolver().validateAll(kieBase);
        service = new RuleExecutionService(kieBase, new RuleMetadataResolver());
    }

    private static PrecheckFact fact(int localHour, int todayCallCount) {
        return new PrecheckFact("demo", "case-1", "agent-1", localHour, todayCallCount);
    }

    private static PrecheckFact fact(int localHour, int todayCallCount, BlacklistState state) {
        return new PrecheckFact("demo", "case-1", "agent-1", localHour, todayCallCount, state);
    }

    private static List<String> ids(List<RuleHit> hits) {
        return hits.stream().map(RuleHit::ruleId).sorted().toList();
    }

    @Test
    void loadsAllPrecheckRulesWithMetadata() {
        // KieBase 同时装载 PC/RT/QA 三类规则，这里只断言事前闸门部分
        List<String> ruleIds = kieBase.getKiePackages().stream()
                .flatMap(pkg -> pkg.getRules().stream())
                .map(rule -> String.valueOf(rule.getMetaData().get("ruleId")))
                .sorted()
                .toList();

        assertEquals(List.of("PC-001", "PC-002", "PC-003", "PC-004", "PC-005"),
                ruleIds.stream().filter(id -> id.startsWith("PC-")).toList());
        assertEquals(12, ruleIds.size(), "PC(5) + RT(4) + QA(3)");
    }

    @Test
    void pc001BlocksOutsideAllowedWindow() {
        // 合规口径（已确认）：允许 8:00-20:59，21:00 起禁止
        assertEquals(List.of("PC-001"), ids(service.evaluate(fact(0, 0))));
        assertEquals(List.of("PC-001"), ids(service.evaluate(fact(1, 0))));
        assertEquals(List.of("PC-001"), ids(service.evaluate(fact(7, 0))));
        assertEquals(List.of("PC-001"), ids(service.evaluate(fact(21, 0))));
        assertEquals(List.of("PC-001"), ids(service.evaluate(fact(22, 0))));
        assertEquals(List.of("PC-001"), ids(service.evaluate(fact(23, 0))));
    }

    @Test
    void pc001AllowsWindowUpTo2059() {
        // 8 点起放行；20 点仍放行；21 点整点即拦截
        assertTrue(service.evaluate(fact(8, 0)).isEmpty());
        assertTrue(service.evaluate(fact(12, 0)).isEmpty());
        assertTrue(service.evaluate(fact(20, 0)).isEmpty());
        assertFalse(service.evaluate(fact(21, 0)).isEmpty());
    }

    @Test
    void pc002BlocksAtThirdCall() {
        assertEquals(List.of("PC-002"), ids(service.evaluate(fact(12, 3))));
        assertTrue(service.evaluate(fact(12, 2)).isEmpty());
    }

    @Test
    void pc003BlocksBlacklisted() {
        assertEquals(List.of("PC-003"), ids(service.evaluate(fact(12, 0, BlacklistState.BLOCKED))));
        assertTrue(service.evaluate(fact(12, 0)).isEmpty());
    }

    @Test
    void pc004BlocksWhenBlacklistCannotBeVerified() {
        // UNKNOWN = 存储不可用/名单未加载：必须拦截（fail-closed），不能静默放行
        List<RuleHit> hits = service.evaluate(
                fact(12, 0, com.aegis.infrastructure.cache.BlacklistState.UNKNOWN));

        assertEquals(List.of("PC-004"), ids(hits));
        assertEquals(Severity.BLOCK, hits.get(0).severity());
        assertTrue(hits.get(0).actions().contains(com.aegis.domain.decision.Action.FORCE_HANDOFF),
                "UNKNOWN 应附带人工复核动作，实际: " + hits.get(0).actions());
    }

    @Test
    void blacklistClearsWhenCacheSaysClear() {
        assertTrue(service.evaluate(
                fact(12, 0, com.aegis.infrastructure.cache.BlacklistState.CLEAR)).isEmpty(),
                "CLEAR 不应触发任何黑名单规则");
    }

    @Test
    void pc005BlocksWhenServerSideFrequencyExceeded() {
        // 服务端计数超限：即使调用方自报 todayCallCount=0 也必须拦
        PrecheckFact fact = new PrecheckFact("demo", "case-1", "agent-1", 10, 0,
                com.aegis.infrastructure.cache.BlacklistState.CLEAR, true);

        List<RuleHit> hits = service.evaluate(fact);

        assertEquals(List.of("PC-005"), ids(hits));
        assertEquals(Severity.BLOCK, hits.get(0).severity());
    }

    @Test
    void multipleRulesFireTogether() {
        List<RuleHit> hits = service.evaluate(fact(23, 5, com.aegis.infrastructure.cache.BlacklistState.BLOCKED));

        assertEquals(List.of("PC-001", "PC-002", "PC-003"), ids(hits));
        assertTrue(hits.stream().allMatch(hit -> hit.severity() == Severity.BLOCK));
    }

    @Test
    void hitCarriesAuditMetadata() {
        RuleHit hit = service.evaluate(fact(22, 0)).get(0);

        assertEquals("PC-001", hit.ruleId());
        assertEquals(Severity.BLOCK, hit.severity());
        assertEquals(List.of(Action.BLOCK), hit.actions());
        assertTrue(hit.message().contains("8:00-20:59"));
        assertTrue(hit.legalBasis().contains("自律公约"));
    }

    @Test
    void eachPrecheckRuleCarriesItsLegalBasis() {
        // K-1（2026-12-06 决策）：依据必填。旧行为允许 @legalBasis 缺失，
        // 结果是审计里出现"拦了但说不出依据"的规则，申诉/复核时无法自证。
        RuleHit blocked = service.evaluate(fact(12, 0, BlacklistState.BLOCKED)).get(0);

        assertEquals("PC-003", blocked.ruleId());
        assertNotNull(blocked.legalBasis(), "禁呼名单规则必须写明依据");
        assertFalse(blocked.legalBasis().isBlank());
    }

    @Test
    void singleEvaluationStaysWithinGateLatencyBudget() {
        // aegis.agent.gate.max-latency-ms = 50
        PrecheckFact fact = fact(23, 5, com.aegis.infrastructure.cache.BlacklistState.BLOCKED);
        for (int i = 0; i < 100; i++) {
            service.evaluate(fact);
        }

        long worstNanos = 0;
        for (int i = 0; i < 500; i++) {
            long start = System.nanoTime();
            service.evaluate(fact);
            worstNanos = Math.max(worstNanos, System.nanoTime() - start);
        }

        assertTrue(worstNanos < 50_000_000L,
                "worst single evaluation took " + (worstNanos / 1_000_000) + " ms, budget is 50 ms");
    }

    @Test
    void sharedSessionIsSafeUnderVirtualThreadConcurrency() throws Exception {
        int workers = 8;
        int perWorker = 250;
        List<String> failures = java.util.Collections.synchronizedList(new ArrayList<>());

        try (var pool = Executors.newVirtualThreadPerTaskExecutor()) {
            List<Future<?>> futures = new ArrayList<>();
            for (int w = 0; w < workers; w++) {
                futures.add(pool.submit(() -> {
                    for (int i = 0; i < perWorker; i++) {
                        try {
                            List<String> hitIds = ids(service.evaluate(fact(23, 5, com.aegis.infrastructure.cache.BlacklistState.BLOCKED)));
                            if (!hitIds.equals(List.of("PC-001", "PC-002", "PC-003"))) {
                                failures.add("unexpected hits: " + hitIds);
                            }
                        } catch (RuntimeException e) {
                            failures.add(e.getClass().getSimpleName() + ": " + e.getMessage());
                        }
                    }
                }));
            }
            for (Future<?> future : futures) {
                future.get();
            }
        }

        assertTrue(failures.isEmpty(), "concurrent evaluation failures: " + failures.subList(0, Math.min(3, failures.size())));
    }

    @Test
    void unsupportedFactTypeYieldsNoHits() {
        // 行为约定：传入与规则无关的 Fact 类型 -> 不命中、不抛异常（调用方按空结果处理）
        assertTrue(service.evaluate("not-a-fact").isEmpty());
        assertTrue(service.evaluate(java.util.Map.of("localHour", 22)).isEmpty());
    }

    @Test
    void emptyContextStyleFactStillEvaluates() {
        // 不含任何阻断条件时应完全放行
        assertTrue(service.evaluate(fact(9, 0)).isEmpty());
        assertFalse(service.evaluate(fact(9, 0)).stream().findAny().isPresent());
    }
}
