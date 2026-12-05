package com.aegis.infrastructure.admin;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;

import com.aegis.infrastructure.cache.BlacklistCache;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.transaction.annotation.Transactional;

/**
 * 黑名单命令表与重试语义（M-03 返工）
 *
 * 核心：审计与命令同事务落库；Redis 失败命令保持 PENDING 等重试，而不是丢掉变更。
 */
@SpringBootTest
@Transactional
class BlacklistCommandServiceTest {

    @Autowired
    private BlacklistCommandService service;

    @Autowired
    private BlacklistCommandRepository commandRepository;

    @Autowired
    private BlacklistChangeLogRepository changeLogRepository;

    @Test
    void submitWritesAuditAndCommandTogether() {
        List<String> ids = service.submit("t-cmd-1", List.of(" phone:1 ", "phone:2"),
                BlacklistChangeLogEntity.Action.ADD, "admin");

        assertEquals(2, ids.size());
        assertEquals(2, changeLogRepository.findByTenantIdOrderByOccurredAtDesc("t-cmd-1").size());
        for (String id : ids) {
            BlacklistCommandEntity command = commandRepository.findById(id).orElseThrow();
            assertEquals(BlacklistCommandEntity.Status.PENDING, command.getStatus());
            assertEquals("admin", command.getOperator());
        }
    }

    @Test
    void applyNowMarksAppliedAndIsIdempotent() {
        BlacklistCache cache = mock(BlacklistCache.class);
        List<String> ids = service.submit("t-cmd-2", List.of("phone:3"),
                BlacklistChangeLogEntity.Action.ADD, "admin");

        assertEquals(1, service.applyNow(ids, cache));
        BlacklistCommandEntity applied = commandRepository.findById(ids.get(0)).orElseThrow();
        assertEquals(BlacklistCommandEntity.Status.APPLIED, applied.getStatus());
        assertNotNull(applied.getAppliedAt());

        // 已 APPLIED 的命令重复执行不再调用 Redis
        assertEquals(0, service.applyNow(ids, cache));
        verify(cache, times(1)).add(eq("t-cmd-2"), anyList());
    }

    @Test
    void failureKeepsCommandPendingWithBackoff() {
        BlacklistCache cache = mock(BlacklistCache.class);
        doThrow(new IllegalStateException("redis down"))
                .when(cache).add(eq("t-cmd-3"), anyList());
        List<String> ids = service.submit("t-cmd-3", List.of("phone:4"),
                BlacklistChangeLogEntity.Action.ADD, "admin");

        assertEquals(0, service.applyNow(ids, cache));

        BlacklistCommandEntity pending = commandRepository.findById(ids.get(0)).orElseThrow();
        assertEquals(BlacklistCommandEntity.Status.PENDING, pending.getStatus());
        assertEquals(1, pending.getAttempts());
        assertNotNull(pending.getNextAttemptAt());
        assertNull(pending.getAppliedAt());
        assertEquals("redis down", pending.getLastError());
    }

    @Test
    void retryExhaustionMarksFailed() {
        BlacklistCache cache = mock(BlacklistCache.class);
        doThrow(new IllegalStateException("redis down"))
                .when(cache).add(eq("t-cmd-4"), anyList());
        BlacklistCommandService limited = new BlacklistCommandService(
                commandRepository, changeLogRepository, 2, 100);
        List<String> ids = limited.submit("t-cmd-4", List.of("phone:5"),
                BlacklistChangeLogEntity.Action.ADD, "admin");

        limited.applyNow(ids, cache);
        limited.applyNow(ids, cache);

        BlacklistCommandEntity failed = commandRepository.findById(ids.get(0)).orElseThrow();
        assertEquals(BlacklistCommandEntity.Status.FAILED, failed.getStatus());
        assertEquals(2, failed.getAttempts());
        assertNull(failed.getNextAttemptAt());
    }

    @Test
    void applyPendingPicksDueCommands() {
        BlacklistCache cache = mock(BlacklistCache.class);
        service.submit("t-cmd-5", List.of("phone:6"),
                BlacklistChangeLogEntity.Action.REMOVE, "admin");
        assertEquals(1, service.applyPending(cache));
        verify(cache).remove(eq("t-cmd-5"), anyList());
    }
}
