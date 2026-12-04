package com.aegis.infrastructure.limiter;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.util.List;
import org.junit.jupiter.api.Test;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.script.RedisScript;

/**
 * Redis 适配器：计数来自 Lua，TTL = 窗口 + grace；异常必须向上抛（由判定层降级）
 */
class RedisCounterStoreTest {

    private static StringRedisTemplate redisReturning(Long value) {
        StringRedisTemplate redis = mock(StringRedisTemplate.class);
        when(redis.execute(any(RedisScript.class), any(List.class), any(Object.class))).thenReturn(value);
        return redis;
    }

    @Test
    void returnsCountFromScript() {
        RedisCounterStore store = new RedisCounterStore(redisReturning(7L), 60);

        assertEquals(7, store.incrementAndExpire("freq:t1:c1:D:1", 60));
    }

    @Test
    void appliesWindowPlusGraceAsTtl() {
        StringRedisTemplate redis = redisReturning(1L);
        RedisCounterStore store = new RedisCounterStore(redis, 60);

        store.incrementAndExpire("freq:t1:c1:D:1", 300);

        // 窗口 300 秒 + grace 60 秒
        verify(redis).execute(any(RedisScript.class), eq(List.of("freq:t1:c1:D:1")), eq(360L));
    }

    @Test
    void nullScriptResultIsTreatedAsFailure() {
        RedisCounterStore store = new RedisCounterStore(redisReturning(null), 60);

        assertThrows(IllegalStateException.class, () -> store.incrementAndExpire("k", 60));
    }

    @Test
    void redisFailurePropagatesForDegradation() {
        StringRedisTemplate redis = mock(StringRedisTemplate.class);
        when(redis.execute(any(RedisScript.class), any(List.class), any(Object.class)))
                .thenThrow(new IllegalStateException("connection refused"));
        RedisCounterStore store = new RedisCounterStore(redis, 60);

        assertThrows(IllegalStateException.class, () -> store.incrementAndExpire("k", 60));
    }

    @Test
    void rejectsNegativeGrace() {
        assertThrows(IllegalArgumentException.class, () -> new RedisCounterStore(redisReturning(1L), -1));
        assertThrows(NullPointerException.class, () -> new RedisCounterStore(null, 0));
    }
}
