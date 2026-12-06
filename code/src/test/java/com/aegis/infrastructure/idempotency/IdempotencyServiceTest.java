package com.aegis.infrastructure.idempotency;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.fasterxml.jackson.databind.ObjectMapper;
import java.time.Duration;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/**
 * 幂等控制（H-5）
 *
 * 关注三件事：同一个 requestId 只执行一次副作用；并发重复请求得到 409 而不是执行；
 * 存储不可用时 fail-closed（宁可 503 也不重复执行写操作）。
 */
class IdempotencyServiceTest {

    private static final String KEY = "idem:caller:POST:/api/v1/precheck:req-1";

    private static IdempotencyService service(IdempotencyStore store) {
        return new IdempotencyService(store, new ObjectMapper());
    }

    @Test
    @DisplayName("第一次请求可以执行，完成的响应可被回放")
    void firstRequestProceedsAndResponseIsReplayable() {
        InMemoryStore store = new InMemoryStore();
        IdempotencyService svc = service(store);

        assertTrue(svc.begin(KEY).isEmpty(), "首次请求应当拿到执行权");
        svc.complete(KEY, 200, "application/json", "{\"ok\":true}".getBytes());

        IdempotencyService.Outcome replay = svc.begin(KEY).orElseThrow();
        assertFalse(replay.inProgress());
        assertEquals(200, replay.status());
        assertEquals("application/json", replay.contentType());
        assertEquals("{\"ok\":true}", new String(replay.body()));
    }

    @Test
    @DisplayName("并发重复请求看到占位 -> 409，而不是再执行一次")
    void concurrentDuplicateIsRejectedAsInProgress() {
        IdempotencyService svc = service(new InMemoryStore());

        assertTrue(svc.begin(KEY).isEmpty());
        IdempotencyService.Outcome second = svc.begin(KEY).orElseThrow();

        assertTrue(second.inProgress());
        assertEquals(409, second.status());
    }

    @Test
    @DisplayName("执行失败释放占位后，同一个 requestId 可以重试")
    void failedExecutionReleasesTheSlot() {
        IdempotencyService svc = service(new InMemoryStore());
        assertTrue(svc.begin(KEY).isEmpty());

        svc.abort(KEY);

        assertTrue(svc.begin(KEY).isEmpty(), "失败后必须允许用同一 requestId 重试");
    }

    @Test
    @DisplayName("存储不可用时明确失败（fail-closed），不静默放行")
    void storeFailureIsFailClosed() {
        IdempotencyStore broken = new IdempotencyStore() {
            @Override
            public boolean claim(String key, String value, Duration ttl) {
                throw new IllegalStateException("redis down");
            }

            @Override
            public Optional<String> get(String key) {
                throw new IllegalStateException("redis down");
            }

            @Override
            public void complete(String key, String value, Duration ttl) {
                throw new IllegalStateException("redis down");
            }

            @Override
            public void release(String key) {
                throw new IllegalStateException("redis down");
            }
        };

        assertThrows(IdempotencyService.IdempotencyUnavailableException.class,
                () -> service(broken).begin(KEY));
    }

    @Test
    @DisplayName("结果保存失败不影响已经成功的写操作，也不抛给调用方")
    void completeFailureDoesNotEscalate() {
        InMemoryStore store = new InMemoryStore();
        store.failOnComplete = true;
        IdempotencyService svc = service(store);
        svc.begin(KEY);

        // 写操作已经执行完了，这里抛异常会让调用方以为失败并重试 -> 重复执行
        svc.complete(KEY, 200, "application/json", "{}".getBytes());
    }

    @Test
    @DisplayName("损坏的记录按执行中处理，不回放垃圾内容")
    void corruptedRecordIsTreatedAsInProgress() {
        InMemoryStore store = new InMemoryStore();
        store.values.put(KEY, "not-json");
        IdempotencyService svc = service(store);

        IdempotencyService.Outcome outcome = svc.begin(KEY).orElseThrow();

        assertTrue(outcome.inProgress());
    }

    /** 内存替身：模拟 SET NX EX + 覆盖写 */
    private static final class InMemoryStore implements IdempotencyStore {

        private final Map<String, String> values = new ConcurrentHashMap<>();
        private volatile boolean failOnComplete;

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
            if (failOnComplete) {
                throw new IllegalStateException("redis down");
            }
            values.put(key, value);
        }

        @Override
        public void release(String key) {
            values.remove(key);
        }
    }
}
