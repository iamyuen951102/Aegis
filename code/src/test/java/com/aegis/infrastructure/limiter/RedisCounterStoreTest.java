package com.aegis.infrastructure.limiter;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.atLeastOnce;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.util.List;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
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
    void scriptIsAtomicIncrementWithExpiryAndTtlRepair() {
        // 契约测试：Lua 在本仓库里无法用 mock 验证行为（需要真实 Redis，见实施日志遗留），
        // 但至少要钉死脚本里同时出现 INCR / TTL / EXPIRE —— 少任何一个都会退化成
        // "计数与过期分两步"，正是分步实现要避免的缺陷。
        StringRedisTemplate redis = redisReturning(1L);
        RedisCounterStore store = new RedisCounterStore(redis, 0);

        store.incrementAndExpire("k", 10);

        ArgumentCaptor<RedisScript> scriptCaptor = ArgumentCaptor.forClass(RedisScript.class);
        verify(redis, atLeastOnce()).execute(scriptCaptor.capture(), any(List.class), any(Object.class));
        String script = String.valueOf(scriptCaptor.getValue().getScriptAsString());
        assertTrue(script.contains("INCR"), "脚本必须包含 INCR: " + script);
        assertTrue(script.contains("EXPIRE"), "脚本必须包含 EXPIRE: " + script);
        assertTrue(script.contains("TTL"), "脚本必须修复无 TTL 的脏键: " + script);
    }

    @Test
    void rejectsNegativeGrace() {
        assertThrows(IllegalArgumentException.class, () -> new RedisCounterStore(redisReturning(1L), -1));
        assertThrows(NullPointerException.class, () -> new RedisCounterStore(null, 0));
    }
}
