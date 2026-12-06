package com.aegis.agent.audit;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.aegis.infrastructure.idempotency.IdempotencyService;
import com.aegis.infrastructure.idempotency.IdempotencyStore;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.time.Duration;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.ObjectProvider;

/**
 * 降级会话补质检（B-7）
 *
 * 关键不是"能提交"，而是"同一（租户, 会话, 规则版本）只提交一次"：
 * 会话结束可能被重试，重复提交会白烧算力并让 audit_job 出现重复报告。
 */
class DegradedAuditTriggerTest {

    private static ObjectProvider<AuditService> provider(AuditService value) {
        @SuppressWarnings("unchecked")
        ObjectProvider<AuditService> provider = mock(ObjectProvider.class);
        when(provider.getIfAvailable()).thenReturn(value);
        return provider;
    }

    private static ObjectProvider<IdempotencyService> idemProvider(IdempotencyService value) {
        @SuppressWarnings("unchecked")
        ObjectProvider<IdempotencyService> provider = mock(ObjectProvider.class);
        when(provider.getIfAvailable()).thenReturn(value);
        return provider;
    }

    @Test
    void submitsOncePerSessionAndRuleVersion() {
        AuditService audit = mock(AuditService.class);
        when(audit.submit(any())).thenReturn(mock(AuditJob.class));
        DegradedAuditTrigger trigger = new DegradedAuditTrigger(
                provider(audit),
                idemProvider(new IdempotencyService(new InMemoryStore(), new ObjectMapper())));

        assertTrue(trigger.onDegradedSessionEnded("t1", "s1", "2.3.0", "transcript-unavailable"));
        assertFalse(trigger.onDegradedSessionEnded("t1", "s1", "2.3.0", "transcript-unavailable"),
                "同一会话同一规则版本不应重复提交质检");

        verify(audit, times(1)).submit(any());
    }

    @Test
    void differentRuleVersionIsTreatedAsNewWork() {
        AuditService audit = mock(AuditService.class);
        when(audit.submit(any())).thenReturn(mock(AuditJob.class));
        DegradedAuditTrigger trigger = new DegradedAuditTrigger(
                provider(audit),
                idemProvider(new IdempotencyService(new InMemoryStore(), new ObjectMapper())));

        assertTrue(trigger.onDegradedSessionEnded("t1", "s1", "2.3.0", "transcript-unavailable"));
        assertTrue(trigger.onDegradedSessionEnded("t1", "s1", "2.4.0", "transcript-unavailable"));

        verify(audit, times(2)).submit(any());
    }

    @Test
    void missingAuditCapabilityIsSkippedNotThrown() {
        DegradedAuditTrigger trigger = new DegradedAuditTrigger(
                provider(null),
                idemProvider(new IdempotencyService(new InMemoryStore(), new ObjectMapper())));

        assertFalse(trigger.onDegradedSessionEnded("t1", "s1", "2.3.0", "backlog-overflow"));
    }

    @Test
    void submissionFailureReleasesSlotSoItCanBeRetried() {
        AuditService audit = mock(AuditService.class);
        when(audit.submit(any())).thenThrow(new IllegalStateException("db down"));
        InMemoryStore store = new InMemoryStore();
        DegradedAuditTrigger trigger = new DegradedAuditTrigger(
                provider(audit),
                idemProvider(new IdempotencyService(store, new ObjectMapper())));

        assertFalse(trigger.onDegradedSessionEnded("t1", "s1", "2.3.0", "transcript-unavailable"));
        assertTrue(store.values.isEmpty(), "失败后必须释放占位，允许下一轮重试");
    }

    /** 内存替身：模拟 SET NX EX + 覆盖写 */
    private static final class InMemoryStore implements IdempotencyStore {

        private final Map<String, String> values = new ConcurrentHashMap<>();

        @Override
        public boolean claim(String key, String value, Duration ttl) {
            synchronized (values) {
                if (values.containsKey(key)) {
                    return false;
                }
                values.put(key, value);
                return true;
            }
        }

        @Override
        public Optional<String> get(String key) {
            return Optional.ofNullable(values.get(key));
        }

        @Override
        public void complete(String key, String value, Duration ttl) {
            values.put(key, value);
        }

        @Override
        public void release(String key) {
            values.remove(key);
        }
    }
}
