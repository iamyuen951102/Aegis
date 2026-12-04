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
        return new PrecheckCommand("demo", "case-1", "agent-1", 10, 0, false, null);
    }

    private BlacklistState capturedState(PrecheckService service) {
        service.precheck(command());
        ArgumentCaptor<BlacklistState> captor = ArgumentCaptor.forClass(BlacklistState.class);
        verify(gateAgent).precheck(any(PrecheckCommand.class), captor.capture());
        return captor.getValue();
    }

    @Test
    void blockedStateIsPassedToRules() {
        when(gateAgent.precheck(any(), any())).thenReturn(new GateDecision(Pass.now(), java.util.List.of(), "2.3.0"));
        BlacklistCache cache = mock(BlacklistCache.class);
        when(cache.lookup("demo", "case-1")).thenReturn(BlacklistState.BLOCKED);

        PrecheckService service = new PrecheckService(gateAgent, ledger, false,
                com.aegis.infrastructure.metrics.AegisMetrics.noop(), provider(cache));

        assertEquals(BlacklistState.BLOCKED, capturedState(service));
    }

    @Test
    void unknownStateIsNotSilentlyTreatedAsClear() {
        when(gateAgent.precheck(any(), any())).thenReturn(new GateDecision(Pass.now(), java.util.List.of(), "2.3.0"));
        BlacklistCache cache = mock(BlacklistCache.class);
        when(cache.lookup("demo", "case-1")).thenReturn(BlacklistState.UNKNOWN);

        PrecheckService service = new PrecheckService(gateAgent, ledger, false,
                com.aegis.infrastructure.metrics.AegisMetrics.noop(), provider(cache));

        // 拦截由规则 PC-004 完成；服务层绝不能把它改写成 CLEAR
        assertEquals(BlacklistState.UNKNOWN, capturedState(service));
    }

    @Test
    void missingCacheBeanMeansFeatureNotDeployedNotUnknown() {
        when(gateAgent.precheck(any(), any())).thenReturn(new GateDecision(Pass.now(), java.util.List.of(), "2.3.0"));

        PrecheckService service = new PrecheckService(gateAgent, ledger, false,
                com.aegis.infrastructure.metrics.AegisMetrics.noop(), provider(null));

        assertEquals(BlacklistState.CLEAR, capturedState(service));
    }

    @Test
    void lightweightConstructorDefaultsToClear() {
        when(gateAgent.precheck(any(), any())).thenReturn(new GateDecision(Pass.now(), java.util.List.of(), "2.3.0"));

        PrecheckService service = new PrecheckService(gateAgent, ledger, false);

        assertEquals(BlacklistState.CLEAR, capturedState(service));
    }
}
