package com.aegis.agent.gate;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.aegis.domain.decision.Pass;
import com.aegis.infrastructure.cache.BlacklistCache;
import com.aegis.infrastructure.cache.BlacklistState;
import com.aegis.infrastructure.ledger.DecisionLedgerService;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.beans.factory.ObjectProvider;

/**
 * 黑名单接线：PrecheckService 必须把缓存的**三态**原样交给规则层
 *
 * 关键约定（容易做反）：
 * 1. 缓存返回 UNKNOWN 时不能自己"降级放行"，要交给规则 PC-004 去 BLOCK；
 * 2. "没有缓存 Bean"（能力未部署 / 无 Redis 装配）与"查不到"是两件事，前者是 CLEAR；
 * 3. 轻量构造（单测）没有 provider，也必须按 CLEAR 处理而不是 NPE。
 */
class PrecheckServiceTest {

    private final GateAgent gateAgent = mock(GateAgent.class);
    private final DecisionLedgerService ledger = mock(DecisionLedgerService.class);

    @SuppressWarnings("unchecked")
    private static ObjectProvider<BlacklistCache> provider(BlacklistCache cache) {
        ObjectProvider<BlacklistCache> provider = mock(ObjectProvider.class);
        when(provider.getIfAvailable()).thenReturn(cache);
        return provider;
    }

    private static PrecheckCommand command() {
        return new PrecheckCommand("demo", "case-1", "agent-1", 10, 0, null);
    }

    @SuppressWarnings("unchecked")
    /** 只返回给定冷却器的 ObjectProvider（Mockito mock 接口的默认方法会返回 null，故显式实现） */
    private static final class CooldownProvider
            implements ObjectProvider<com.aegis.infrastructure.limiter.CallCooldown> {
        private final com.aegis.infrastructure.limiter.CallCooldown cooldown;

        private CooldownProvider(com.aegis.infrastructure.limiter.CallCooldown cooldown) {
            this.cooldown = cooldown;
        }

        @Override
        public com.aegis.infrastructure.limiter.CallCooldown getObject(Object... args) {
            return cooldown;
        }

        @Override
        public com.aegis.infrastructure.limiter.CallCooldown getIfAvailable() {
            return cooldown;
        }

        @Override
        public com.aegis.infrastructure.limiter.CallCooldown getIfUnique() {
            return cooldown;
        }

        @Override
        public java.util.Iterator<com.aegis.infrastructure.limiter.CallCooldown> iterator() {
            return java.util.List.of(cooldown).iterator();
        }
    }

    private static ObjectProvider<com.aegis.infrastructure.limiter.FrequencyLimiter> noLimiter() {
        ObjectProvider<com.aegis.infrastructure.limiter.FrequencyLimiter> provider = mock(ObjectProvider.class);
        when(provider.getIfAvailable()).thenReturn(null);
        return provider;
    }

    @SuppressWarnings("unchecked")
    private static ObjectProvider<com.aegis.infrastructure.limiter.FrequencyLimiter> limiterProvider(
            com.aegis.infrastructure.limiter.FrequencyLimiter limiter) {
        ObjectProvider<com.aegis.infrastructure.limiter.FrequencyLimiter> provider = mock(ObjectProvider.class);
        when(provider.getIfAvailable()).thenReturn(limiter);
        return provider;
    }

    private static final PrecheckLimitsHolder LIMITS = new PrecheckLimitsHolder(new PrecheckLimits(
            3, 3, 2, 2, 3, 1, 120, 60, 1, 12, java.time.ZoneId.of("Asia/Shanghai"), true));

    private PrecheckService service(ObjectProvider<BlacklistCache> cacheProvider) {
        return new PrecheckService(gateAgent, ledger, false,
                com.aegis.infrastructure.metrics.AegisMetrics.noop(), cacheProvider, noLimiter(),
                null, LIMITS);
    }

    private BlacklistState capturedState(PrecheckService service) {
        service.precheck(command());
        ArgumentCaptor<BlacklistState> captor = ArgumentCaptor.forClass(BlacklistState.class);
        verify(gateAgent).precheck(any(PrecheckCommand.class), captor.capture(), org.mockito.ArgumentMatchers.anyBoolean());
        return captor.getValue();
    }

    @Test
    void blockedStateIsPassedToRules() {
        when(gateAgent.precheck(any(), any(), org.mockito.ArgumentMatchers.anyBoolean())).thenReturn(new GateDecision(Pass.now(), java.util.List.of(), "2.3.0"));
        BlacklistCache cache = mock(BlacklistCache.class);
        when(cache.lookup("demo", "case:case-1")).thenReturn(BlacklistState.BLOCKED);

        PrecheckService service = service(provider(cache));

        assertEquals(BlacklistState.BLOCKED, capturedState(service));
    }

    @Test
    void unknownStateIsNotSilentlyTreatedAsClear() {
        when(gateAgent.precheck(any(), any(), org.mockito.ArgumentMatchers.anyBoolean())).thenReturn(new GateDecision(Pass.now(), java.util.List.of(), "2.3.0"));
        BlacklistCache cache = mock(BlacklistCache.class);
        when(cache.lookup("demo", "case:case-1")).thenReturn(BlacklistState.UNKNOWN);

        PrecheckService service = service(provider(cache));

        // 拦截由规则 PC-004 完成；服务层绝不能把它改写成 CLEAR
        assertEquals(BlacklistState.UNKNOWN, capturedState(service));
    }

    @Test
    void missingCacheBeanMeansFeatureNotDeployedNotUnknown() {
        when(gateAgent.precheck(any(), any(), org.mockito.ArgumentMatchers.anyBoolean())).thenReturn(new GateDecision(Pass.now(), java.util.List.of(), "2.3.0"));

        PrecheckService service = service(provider(null));

        assertEquals(BlacklistState.CLEAR, capturedState(service));
    }

    @Test
    void anySubjectDimensionBlockedWins() {
        when(gateAgent.precheck(any(), any(), org.mockito.ArgumentMatchers.anyBoolean()))
                .thenReturn(new GateDecision(Pass.now(), java.util.List.of(), "2.3.0"));
        BlacklistCache cache = mock(BlacklistCache.class);
        when(cache.lookup("demo", "case:case-1")).thenReturn(BlacklistState.CLEAR);
        when(cache.lookup("demo", "phone:13800000000")).thenReturn(BlacklistState.BLOCKED);

        PrecheckService service = service(provider(cache));
        // 一个债务人多个案件/号码：任一维度命中即拦
        service.precheck(new PrecheckCommand("demo", "case-1", "agent-1", 10, 0, null,
                "张三", "13800000000"));

        ArgumentCaptor<BlacklistState> captor = ArgumentCaptor.forClass(BlacklistState.class);
        verify(gateAgent).precheck(any(PrecheckCommand.class), captor.capture(),
                org.mockito.ArgumentMatchers.anyBoolean());
        assertEquals(BlacklistState.BLOCKED, captor.getValue());
    }

    @Test
    void anySubjectDimensionUnknownYieldsUnknown() {
        when(gateAgent.precheck(any(), any(), org.mockito.ArgumentMatchers.anyBoolean()))
                .thenReturn(new GateDecision(Pass.now(), java.util.List.of(), "2.3.0"));
        BlacklistCache cache = mock(BlacklistCache.class);
        when(cache.lookup("demo", "case:case-1")).thenReturn(BlacklistState.CLEAR);
        when(cache.lookup("demo", "name:张三")).thenReturn(BlacklistState.UNKNOWN);

        PrecheckService service = service(provider(cache));
        service.precheck(new PrecheckCommand("demo", "case-1", "agent-1", 10, 0, null,
                "张三", null));

        ArgumentCaptor<BlacklistState> captor = ArgumentCaptor.forClass(BlacklistState.class);
        verify(gateAgent).precheck(any(PrecheckCommand.class), captor.capture(),
                org.mockito.ArgumentMatchers.anyBoolean());
        assertEquals(BlacklistState.UNKNOWN, captor.getValue(), "任一维度查不到即按 UNKNOWN fail-closed");
    }

    @Test
    void frequencyExceededIsPassedToRules() {
        when(gateAgent.precheck(any(), any(), org.mockito.ArgumentMatchers.anyBoolean()))
                .thenReturn(new GateDecision(Pass.now(), java.util.List.of(), "2.3.0"));
        com.aegis.infrastructure.limiter.FrequencyLimiter limiter =
                mock(com.aegis.infrastructure.limiter.FrequencyLimiter.class);
        when(limiter.check(any(), any(), any())).thenReturn(
                new com.aegis.infrastructure.limiter.FrequencyDecision(false, false, java.util.List.of()));

        PrecheckService service = new PrecheckService(gateAgent, ledger, false,
                com.aegis.infrastructure.metrics.AegisMetrics.noop(), provider(null),
                limiterProvider(limiter), null, LIMITS);

        service.precheck(command());
        verify(gateAgent).precheck(any(PrecheckCommand.class), any(), org.mockito.ArgumentMatchers.eq(true));
    }

    @Test
    void limiterDegradationIsFailClosedByDefault() {
        when(gateAgent.precheck(any(), any(), org.mockito.ArgumentMatchers.anyBoolean()))
                .thenReturn(new GateDecision(Pass.now(), java.util.List.of(), "2.3.0"));
        com.aegis.infrastructure.limiter.FrequencyLimiter limiter =
                mock(com.aegis.infrastructure.limiter.FrequencyLimiter.class);
        // degraded=true 表示存储故障；默认按超限处理（不能因 Redis 抖动就放行高频外呼）
        when(limiter.check(any(), any(), any())).thenReturn(
                new com.aegis.infrastructure.limiter.FrequencyDecision(true, true, java.util.List.of()));

        PrecheckService service = new PrecheckService(gateAgent, ledger, false,
                com.aegis.infrastructure.metrics.AegisMetrics.noop(), provider(null),
                limiterProvider(limiter), null, LIMITS);

        service.precheck(command());
        verify(gateAgent).precheck(any(PrecheckCommand.class), any(), org.mockito.ArgumentMatchers.eq(true));
    }

    @Test
    void phoneCooldownBlocksImmediateRecall() {
        when(gateAgent.precheck(any(), any(), org.mockito.ArgumentMatchers.anyBoolean()))
                .thenReturn(new GateDecision(Pass.now(), java.util.List.of(), "2.3.0"));
        com.aegis.infrastructure.limiter.CallCooldown cooldown =
                mock(com.aegis.infrastructure.limiter.CallCooldown.class);
        // 冷却中：不允许本次外呼
        when(cooldown.reserveWithToken(any(), any(), any()))
                .thenReturn(com.aegis.infrastructure.limiter.CooldownReservation.denied());

        PrecheckService service = new PrecheckService(gateAgent, ledger, false,
                com.aegis.infrastructure.metrics.AegisMetrics.noop(), provider(null), noLimiter(),
                new CooldownProvider(cooldown), LIMITS);

        service.precheck(new PrecheckCommand("demo", "case-1", "agent-1", 10, 0, null,
                "张三", "13800000000"));
        verify(gateAgent).precheck(any(PrecheckCommand.class), any(), org.mockito.ArgumentMatchers.eq(true));
        verify(cooldown).reserveWithToken(org.mockito.ArgumentMatchers.eq("demo"),
                org.mockito.ArgumentMatchers.eq("13800000000"), any());
    }

    @Test
    void grantedCooldownTokenIsReturnedToTheCaller() {
        when(gateAgent.precheck(any(), any(), org.mockito.ArgumentMatchers.anyBoolean()))
                .thenReturn(new GateDecision(Pass.now(), java.util.List.of(), "2.3.0"));
        com.aegis.infrastructure.limiter.CallCooldown cooldown =
                mock(com.aegis.infrastructure.limiter.CallCooldown.class);
        when(cooldown.reserveWithToken(any(), any(), any()))
                .thenReturn(com.aegis.infrastructure.limiter.CooldownReservation.granted("token-1"));

        PrecheckService service = new PrecheckService(gateAgent, ledger, false,
                com.aegis.infrastructure.metrics.AegisMetrics.noop(), provider(null), noLimiter(),
                new CooldownProvider(cooldown), LIMITS);

        PrecheckService.PrecheckOutcome outcome = service.precheckWithReservation(
                new PrecheckCommand("demo", "case-1", "agent-1", 10, 0, null, "张三", "13800000000"));

        // 预检必须把预约令牌交回调用方，否则无法释放自己的占位（F-3）
        org.junit.jupiter.api.Assertions.assertEquals("token-1", outcome.cooldownToken());
    }

    @Test
    void agentDimensionExceededBlocksEvenWhenCaseIsClear() {
        when(gateAgent.precheck(any(), any(), org.mockito.ArgumentMatchers.anyBoolean()))
                .thenReturn(new GateDecision(Pass.now(), java.util.List.of(), "2.3.0"));
        com.aegis.infrastructure.limiter.FrequencyLimiter limiter =
                mock(com.aegis.infrastructure.limiter.FrequencyLimiter.class);
        // 案件维度放行，坐席维度超限（同一坐席狂打不同案件）
        when(limiter.check(any(), org.mockito.ArgumentMatchers.startsWith("case:"), any()))
                .thenReturn(new com.aegis.infrastructure.limiter.FrequencyDecision(true, false, java.util.List.of()));
        when(limiter.check(any(), org.mockito.ArgumentMatchers.startsWith("agent:"), any()))
                .thenReturn(new com.aegis.infrastructure.limiter.FrequencyDecision(false, false, java.util.List.of()));

        PrecheckService service = new PrecheckService(gateAgent, ledger, false,
                com.aegis.infrastructure.metrics.AegisMetrics.noop(), provider(null),
                limiterProvider(limiter), null, LIMITS);

        service.precheck(new PrecheckCommand("demo", "case-1", "agent-1", 10, 0, null, null, null));
        verify(gateAgent).precheck(any(PrecheckCommand.class), any(), org.mockito.ArgumentMatchers.eq(true));
    }

    @Test
    void lightweightConstructorDefaultsToClear() {
        when(gateAgent.precheck(any(), any(), org.mockito.ArgumentMatchers.anyBoolean())).thenReturn(new GateDecision(Pass.now(), java.util.List.of(), "2.3.0"));

        PrecheckService service = new PrecheckService(gateAgent, ledger, false);

        assertEquals(BlacklistState.CLEAR, capturedState(service));
    }
}
