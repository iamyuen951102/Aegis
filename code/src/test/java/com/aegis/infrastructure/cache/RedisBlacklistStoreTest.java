package com.aegis.infrastructure.cache;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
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
 * Redis 黑名单存储适配器：三态查询、原子替换、键转义、null 结果按失败处理
 */
class RedisBlacklistStoreTest {

    /** 查询用两把键：成员集合 + loaded 标记 */
    private static final List<String> LOOKUP_KEYS = List.of("blacklist:t1", "blacklist:t1:loaded");
    /** 替换用三把键：成员集合 + loaded 标记 + staging 临时集合 */
    private static final List<String> REPLACE_KEYS =
            List.of("blacklist:t1", "blacklist:t1:loaded", "blacklist:t1:staging");

    /** 只接管 execute（varargs 的参数个数随名单长度变化，用 Answer 避免匹配歧义） */
    private static StringRedisTemplate redisReturning(Long value) {
        return mock(StringRedisTemplate.class, invocation -> {
            if ("execute".equals(invocation.getMethod().getName())) {
                return value;
            }
            return org.mockito.Answers.RETURNS_DEFAULTS.answer(invocation);
        });
    }

    @Test
    void lookupMapsTriStateFromScript() {
        RedisBlacklistStore blocked = new RedisBlacklistStore(redisReturning(1L), 3600);
        RedisBlacklistStore clear = new RedisBlacklistStore(redisReturning(0L), 3600);
        RedisBlacklistStore notLoaded = new RedisBlacklistStore(redisReturning(-1L), 3600);

        assertEquals(BlacklistState.BLOCKED, blocked.lookup("t1", "p1"));
        assertEquals(BlacklistState.CLEAR, clear.lookup("t1", "p1"));
        assertEquals(BlacklistState.UNKNOWN, notLoaded.lookup("t1", "p1"), "名单未加载必须是 UNKNOWN");
    }

    @Test
    void lookupPassesMemberSetAndLoadedMarkerKeys() {
        StringRedisTemplate redis = redisReturning(0L);
        RedisBlacklistStore store = new RedisBlacklistStore(redis, 3600);

        store.lookup("t1", "p1");

        verify(redis).execute(any(RedisScript.class), eq(LOOKUP_KEYS), eq("p1"));
    }

    @Test
    void nullLookupResultIsTreatedAsFailure() {
        RedisBlacklistStore store = new RedisBlacklistStore(redisReturning(null), 3600);

        assertThrows(IllegalStateException.class, () -> store.lookup("t1", "p1"));
    }

    @Test
    void replaceSendsTtlAndMembersInOneScriptCall() {
        StringRedisTemplate redis = redisReturning(1L);
        RedisBlacklistStore store = new RedisBlacklistStore(redis, 3600);

        store.replace("t1", List.of("p1", "p2"));

        verify(redis).execute(any(RedisScript.class), eq(REPLACE_KEYS), eq(3600L), eq("p1"), eq("p2"));
    }

    @Test
    void replaceWithNoMembersStillMarksTenantLoaded() {
        StringRedisTemplate redis = redisReturning(1L);
        RedisBlacklistStore store = new RedisBlacklistStore(redis, 3600);

        store.replace("t1", List.of());

        // 空名单也要执行脚本：否则 loaded 标记不写，查询会退化成 UNKNOWN
        verify(redis).execute(any(RedisScript.class), eq(REPLACE_KEYS), eq(3600L));
    }

    @Test
    void nullReplaceResultIsTreatedAsFailure() {
        RedisBlacklistStore store = new RedisBlacklistStore(redisReturning(null), 3600);

        assertThrows(IllegalStateException.class, () -> store.replace("t1", List.of("p1")),
                "脚本未执行成功不能被当成替换成功");
    }

    @Test
    void deleteRemovesMemberLoadedAndStagingKeys() {
        StringRedisTemplate redis = mock(StringRedisTemplate.class);
        RedisBlacklistStore store = new RedisBlacklistStore(redis, 3600);

        store.delete("t1");

        verify(redis).delete(REPLACE_KEYS);
    }

    @Test
    void keysEscapeColonAndPercentInTenant() {
        StringRedisTemplate redis = redisReturning(0L);
        RedisBlacklistStore store = new RedisBlacklistStore(redis, 3600);

        store.lookup("t:1%2", "p1");

        verify(redis).execute(any(RedisScript.class),
                eq(List.of("blacklist:t%3A1%252", "blacklist:t%3A1%252:loaded")),
                eq("p1"));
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
