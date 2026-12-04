package com.aegis.infrastructure.cache;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.util.List;
import org.junit.jupiter.api.Test;
import org.springframework.data.redis.core.SetOperations;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.script.RedisScript;

/**
 * Redis 黑名单存储适配器：成员判断、原子替换、键转义
 */
class RedisBlacklistStoreTest {

    @SuppressWarnings("unchecked")
    private static SetOperations<String, String> setOps(StringRedisTemplate redis) {
        SetOperations<String, String> ops = mock(SetOperations.class);
        when(redis.opsForSet()).thenReturn(ops);
        return ops;
    }

    @Test
    void isMemberDelegatesToRedisSet() {
        StringRedisTemplate redis = mock(StringRedisTemplate.class);
        SetOperations<String, String> ops = setOps(redis);
        when(ops.isMember("blacklist:t1", "p1")).thenReturn(true);
        when(ops.isMember("blacklist:t1", "p2")).thenReturn(false);
        RedisBlacklistStore store = new RedisBlacklistStore(redis, 3600);

        assertTrue(store.isMember("t1", "p1"));
        assertFalse(store.isMember("t1", "p2"));
    }

    @Test
    void nullMembershipIsTreatedAsFailure() {
        StringRedisTemplate redis = mock(StringRedisTemplate.class);
        SetOperations<String, String> ops = setOps(redis);
        when(ops.isMember("blacklist:t1", "p1")).thenReturn(null);
        RedisBlacklistStore store = new RedisBlacklistStore(redis, 3600);

        assertThrows(IllegalStateException.class, () -> store.isMember("t1", "p1"));
    }

    @Test
    void replaceSendsTtlAndMembersInOneScriptCall() {
        StringRedisTemplate redis = mock(StringRedisTemplate.class);
        when(redis.execute(any(RedisScript.class), any(List.class), any(Object.class)))
                .thenReturn(1L);
        RedisBlacklistStore store = new RedisBlacklistStore(redis, 3600);

        store.replace("t1", List.of("p1", "p2"));

        // TTL 在 ARGV[1]，成员跟在后面；一次 Lua 调用完成 DEL+SADD+EXPIRE
        verify(redis).execute(any(RedisScript.class), eq(List.of("blacklist:t1")),
                eq(3600L), eq("p1"), eq("p2"));
    }

    @Test
    void replaceWithNoMembersOnlyDeletes() {
        StringRedisTemplate redis = mock(StringRedisTemplate.class);
        when(redis.execute(any(RedisScript.class), any(List.class), any(Object.class)))
                .thenReturn(1L);
        RedisBlacklistStore store = new RedisBlacklistStore(redis, 3600);

        store.replace("t1", List.of());

        verify(redis).execute(any(RedisScript.class), eq(List.of("blacklist:t1")), eq(3600L));
    }

    @Test
    void deleteRemovesTenantKey() {
        StringRedisTemplate redis = mock(StringRedisTemplate.class);
        RedisBlacklistStore store = new RedisBlacklistStore(redis, 3600);

        store.delete("t1");

        verify(redis).delete("blacklist:t1");
    }

    @Test
    void keyEscapesDelimiterInTenant() {
        StringRedisTemplate redis = mock(StringRedisTemplate.class);
        SetOperations<String, String> ops = setOps(redis);
        when(ops.isMember("blacklist:t%3A1", "p1")).thenReturn(true);
        RedisBlacklistStore store = new RedisBlacklistStore(redis, 3600);

        assertTrue(store.isMember("t:1", "p1"));
        verify(ops).isMember("blacklist:t%3A1", "p1");
    }

    @Test
    void rejectsInvalidConstruction() {
        assertThrows(IllegalArgumentException.class,
                () -> new RedisBlacklistStore(mock(StringRedisTemplate.class), 0));
        assertThrows(IllegalArgumentException.class,
                () -> new RedisBlacklistStore(mock(StringRedisTemplate.class), -1));
        assertThrows(NullPointerException.class, () -> new RedisBlacklistStore(null, 60));
    }
}
