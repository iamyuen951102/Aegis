package com.aegis.infrastructure.limiter;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.time.Duration;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import org.junit.jupiter.api.Test;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.ValueOperations;

/**
 * 号码冷却：占位成功才放行；存储故障按 fail-closed 处理
 *
 * 与频次限流的区别在这里钉死：冷却只关心"距上次多久"，所以是 TTL 占位键，
 * 不能用窗口计数器（窗口起点每次都在变，永远数不到 2）。
 */
class CallCooldownTest {

    private static final Duration INTERVAL = Duration.ofMinutes(120);

    @Test
    void firstCallIsAllowedAndSecondOneWithinIntervalIsBlocked() {
        FakeStore store = new FakeStore();
        CallCooldown cooldown = new CallCooldown(store);

        assertTrue(cooldown.reserve("t1", "13800000000", INTERVAL));
        assertFalse(cooldown.reserve("t1", "13800000000", INTERVAL), "间隔内重复呼叫必须拒绝");
        assertTrue(cooldown.reserve("t1", "13900000000", INTERVAL), "不同号码互不影响");
        assertTrue(cooldown.reserve("t2", "13800000000", INTERVAL), "不同租户互不影响");
    }

    @Test
    void expiredMarkerAllowsCallAgain() {
        FakeStore store = new FakeStore();
        CallCooldown cooldown = new CallCooldown(store);
        assertTrue(cooldown.reserve("t1", "13800000000", INTERVAL));

        store.expireAll(); // 模拟 TTL 到期

        assertTrue(cooldown.reserve("t1", "13800000000", INTERVAL));
    }

    @Test
    void storageFailureBlocksInsteadOfLettingCallsThrough() {
        FakeStore store = new FakeStore();
        store.fail = true;
        CallCooldown cooldown = new CallCooldown(store);

        assertFalse(cooldown.reserve("t1", "13800000000", INTERVAL),
                "存储不可用时不能放行：连续骚扰客户是红线");
    }

    @Test
    void releaseAllowsRetryWhenCallDidNotStart() {
        FakeStore store = new FakeStore();
        CallCooldown cooldown = new CallCooldown(store);
        assertTrue(cooldown.reserve("t1", "13800000000", INTERVAL));

        assertTrue(cooldown.release("t1", "13800000000"));

        assertTrue(cooldown.reserve("t1", "13800000000", INTERVAL),
                "呼叫未发起并释放后应允许重试");
    }

    @Test
    void releaseFailureKeepsReservationConservatively() {
        FakeStore store = new FakeStore();
        CallCooldown cooldown = new CallCooldown(store);
        assertTrue(cooldown.reserve("t1", "13800000000", INTERVAL));
        store.fail = true;

        assertFalse(cooldown.release("t1", "13800000000"));
        store.fail = false;
        assertFalse(cooldown.reserve("t1", "13800000000", INTERVAL),
                "释放失败时保留占位，避免放大重拨");
    }

    @Test
    void redisStoreReleaseDeletesKey() {
        StringRedisTemplate redis = mock(StringRedisTemplate.class);
        RedisCooldownStore store = new RedisCooldownStore(redis);

        store.release("cooldown:t1:p");

        verify(redis).delete("cooldown:t1:p");
    }

    @Test
    void keyEscapesDelimiterSoSubjectsCannotCollide() {
        FakeStore store = new FakeStore();
        CallCooldown cooldown = new CallCooldown(store);

        cooldown.reserve("t:1", "p", INTERVAL);

        assertTrue(store.keys.containsKey("cooldown:t%3A1:p"), store.keys.toString());
    }

    @Test
    void rejectsInvalidArguments() {
        CallCooldown cooldown = new CallCooldown(new FakeStore());

        assertThrows(IllegalArgumentException.class, () -> cooldown.reserve(" ", "p", INTERVAL));
        assertThrows(IllegalArgumentException.class, () -> cooldown.reserve("t1", " ", INTERVAL));
        assertThrows(IllegalArgumentException.class, () -> cooldown.reserve("t1", "p", Duration.ZERO));
        assertThrows(IllegalArgumentException.class, () -> cooldown.reserve("t1", "p", Duration.ofMinutes(-1)));
    }

    @Test
    void redisStoreUsesSetIfAbsentWithTtl() {
        StringRedisTemplate redis = mock(StringRedisTemplate.class);
        @SuppressWarnings("unchecked")
        ValueOperations<String, String> ops = mock(ValueOperations.class);
        when(redis.opsForValue()).thenReturn(ops);
        when(ops.setIfAbsent(any(), eq("token-1"), any(Duration.class))).thenReturn(true);
        RedisCooldownStore store = new RedisCooldownStore(redis);

        assertTrue(store.reserveIfAbsent("cooldown:t1:p", "token-1", INTERVAL));
        verify(ops).setIfAbsent("cooldown:t1:p", "token-1", INTERVAL);
    }

    // ---------------------------------------------------------------- F-3 所有权

    @Test
    void reservationCarriesAnOwnerToken() {
        CallCooldown cooldown = new CallCooldown(new FakeStore());

        CooldownReservation granted = cooldown.reserveWithToken("t1", "13800000000", INTERVAL);

        assertTrue(granted.allowed());
        assertTrue(granted.token() != null && !granted.token().isBlank());
    }

    @Test
    void wrongTokenCannotReleaseSomeoneElsesReservation() {
        FakeStore store = new FakeStore();
        CallCooldown cooldown = new CallCooldown(store);
        String owner = cooldown.reserveWithToken("t1", "13800000000", INTERVAL).token();

        assertEquals(CallCooldown.ReleaseResult.TOKEN_MISMATCH,
                cooldown.release("t1", "13800000000", "not-my-token"));
        assertFalse(cooldown.reserve("t1", "13800000000", INTERVAL), "占位未被他方释放，仍在冷却中");

        assertEquals(CallCooldown.ReleaseResult.RELEASED,
                cooldown.release("t1", "13800000000", owner));
        assertTrue(cooldown.reserve("t1", "13800000000", INTERVAL), "所有者释放后应允许重试");
    }

    @Test
    void releaseOfMissingReservationIsIdempotentNotForbidden() {
        CallCooldown cooldown = new CallCooldown(new FakeStore());

        assertEquals(CallCooldown.ReleaseResult.NOT_FOUND,
                cooldown.release("t1", "13800000000", "any-token"));
    }

    @Test
    void releaseWithoutTokenIsMismatch() {
        CallCooldown cooldown = new CallCooldown(new FakeStore());

        assertEquals(CallCooldown.ReleaseResult.TOKEN_MISMATCH, cooldown.release("t1", "p", null));
        assertEquals(CallCooldown.ReleaseResult.TOKEN_MISMATCH, cooldown.release("t1", "p", " "));
    }

    @Test
    void storageFailureDuringReleaseReportsUnavailable() {
        FakeStore store = new FakeStore();
        CallCooldown cooldown = new CallCooldown(store);
        String token = cooldown.reserveWithToken("t1", "13800000000", INTERVAL).token();
        store.fail = true;

        assertEquals(CallCooldown.ReleaseResult.UNAVAILABLE, cooldown.release("t1", "13800000000", token));
    }

    @Test
    void forceReleaseBypassesOwnershipButIsExplicit() {
        CallCooldown cooldown = new CallCooldown(new FakeStore());
        cooldown.reserveWithToken("t1", "13800000000", INTERVAL);

        assertTrue(cooldown.forceRelease("t1", "13800000000"));
        assertTrue(cooldown.reserve("t1", "13800000000", INTERVAL));
    }

    @Test
    void redisNullResultIsTreatedAsFailure() {
        StringRedisTemplate redis = mock(StringRedisTemplate.class);
        @SuppressWarnings("unchecked")
        ValueOperations<String, String> ops = mock(ValueOperations.class);
        when(redis.opsForValue()).thenReturn(ops);
        when(ops.setIfAbsent(any(), any(), any(Duration.class))).thenReturn(null);
        RedisCooldownStore store = new RedisCooldownStore(redis);

        assertThrows(IllegalStateException.class, () -> store.markIfAbsent("cooldown:t1:p", INTERVAL));
    }

    /** 内存占位替身：模拟 SET NX EX + 比较删除 */
    private static final class FakeStore implements CooldownStore {

        private final Map<String, String> keys = new ConcurrentHashMap<>();
        private volatile boolean fail;

        @Override
        public boolean reserveIfAbsent(String key, String token, Duration ttl) {
            if (fail) {
                throw new IllegalStateException("redis down");
            }
            synchronized (keys) {
                if (keys.containsKey(key)) {
                    return false;
                }
                keys.put(key, token);
                return true;
            }
        }

        @Override
        public boolean releaseIfTokenMatches(String key, String token) {
            if (fail) {
                throw new IllegalStateException("redis down");
            }
            synchronized (keys) {
                if (token.equals(keys.get(key))) {
                    keys.remove(key);
                    return true;
                }
                return false;
            }
        }

        @Override
        public void release(String key) {
            if (fail) {
                throw new IllegalStateException("redis down");
            }
            keys.remove(key);
        }

        @Override
        public boolean exists(String key) {
            if (fail) {
                throw new IllegalStateException("redis down");
            }
            return keys.containsKey(key);
        }

        private void expireAll() {
            keys.clear();
        }
    }
}
