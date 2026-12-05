package com.aegis.infrastructure.outbox;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;

import com.aegis.infrastructure.ledger.DecisionOutboxEntity;
import com.aegis.infrastructure.ledger.DecisionOutboxRepository;
import com.aegis.infrastructure.ledger.OutboxStatus;
import java.time.Instant;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.transaction.annotation.Transactional;

@SpringBootTest
@Transactional
class OutboxDispatcherTest {

    @Autowired
    private DecisionOutboxRepository repository;

    @BeforeEach
    void cleanOutbox() {
        // 留痕走 REQUIRES_NEW 提交，不随测试事务回滚，必须先清空再断言条数
        repository.deleteAll();
    }

    private DecisionOutboxEntity persist(String decisionId) {
        return repository.save(new DecisionOutboxEntity(decisionId, "{\"k\":1}", Instant.now()));
    }

    @Test
    void successMarksSent() {
        DecisionOutboxEntity record = persist("01AAAAAAAAAAAAAAAAAAAAAAAA");
        OutboxDispatcher dispatcher = new OutboxDispatcher(repository, (id, payload) -> { }, 50, 5);

        assertEquals(1, dispatcher.dispatchPending());

        DecisionOutboxEntity reloaded = repository.findById(record.getId()).orElseThrow();
        assertEquals(OutboxStatus.SENT, reloaded.getStatus());
        assertNotNull(reloaded.getSentAt());
        assertNull(reloaded.getNextRetryAt());
    }

    @Test
    void failureSchedulesRetryWithBackoff() {
        DecisionOutboxEntity record = persist("01BBBBBBBBBBBBBBBBBBBBBBBB");
        OutboxDispatcher dispatcher = new OutboxDispatcher(repository, (id, payload) -> {
            throw new IllegalStateException("broker down");
        }, 50, 5);

        assertEquals(0, dispatcher.dispatchPending());

        DecisionOutboxEntity reloaded = repository.findById(record.getId()).orElseThrow();
        assertEquals(OutboxStatus.NEW, reloaded.getStatus());
        assertEquals(1, reloaded.getRetryCount());
        assertNotNull(reloaded.getNextRetryAt());
        assertEquals("broker down", reloaded.getLastError());
    }

    @Test
    void failureBeyondMaxRetriesMarksFailed() {
        DecisionOutboxEntity record = persist("01CCCCCCCCCCCCCCCCCCCCCCCC");
        OutboxDispatcher dispatcher = new OutboxDispatcher(repository, (id, payload) -> {
            throw new IllegalStateException("poison");
        }, 50, 1);

        dispatcher.dispatchPending();

        DecisionOutboxEntity reloaded = repository.findById(record.getId()).orElseThrow();
        assertEquals(OutboxStatus.FAILED, reloaded.getStatus());
        assertNull(reloaded.getNextRetryAt());
    }

    @Test
    void failedRecordsAreNotRedelivered() {
        DecisionOutboxEntity record = persist("01EEEEEEEEEEEEEEEEEEEEEEEE");
        OutboxDispatcher failing = new OutboxDispatcher(repository, (id, payload) -> {
            throw new IllegalStateException("poison");
        }, 50, 1);
        failing.dispatchPending();
        assertEquals(OutboxStatus.FAILED, repository.findById(record.getId()).orElseThrow().getStatus());

        // 同一调度器再跑一轮，FAILED 不应被重新取出
        assertEquals(0, failing.dispatchPending());
        assertEquals(OutboxStatus.FAILED, repository.findById(record.getId()).orElseThrow().getStatus());
    }

    @Test
    void recordsScheduledForFutureAreNotDispatched() {
        DecisionOutboxEntity record = persist("01DDDDDDDDDDDDDDDDDDDDDDDD");
        record.markFailed("boom", 5, Instant.now().plusSeconds(600));
        repository.save(record);

        OutboxDispatcher dispatcher = new OutboxDispatcher(repository, (id, payload) -> { }, 50, 5);

        assertEquals(0, dispatcher.dispatchPending());
        assertEquals(OutboxStatus.NEW, repository.findById(record.getId()).orElseThrow().getStatus());
    }

    // ---------------------------------------------------------------- 领取/租约（H-06）

    @Test
    void claimIsExclusiveAcrossInstances() {
        DecisionOutboxEntity record = persist("01FFFFFFFFFFFFFFFFFFFFFFFF");
        Instant leaseUntil = Instant.now().plusSeconds(60);

        assertEquals(1, repository.claim(record.getId(), "instance-a",
                OutboxStatus.PROCESSING, OutboxStatus.NEW, leaseUntil));
        assertEquals(0, repository.claim(record.getId(), "instance-b",
                OutboxStatus.PROCESSING, OutboxStatus.NEW, leaseUntil),
                "已被领取的记录不能再被第二个实例领走");
    }

    @Test
    void claimedRecordIsNotRedeliveredByAnotherDispatcher() {
        DecisionOutboxEntity record = persist("01GGGGGGGGGGGGGGGGGGGGGGGG");
        // 模拟另一个实例已领取且租约未过期
        record.markProcessing("instance-a", Instant.now().plusSeconds(60));
        repository.save(record);

        AtomicInteger calls = new AtomicInteger();
        OutboxDispatcher dispatcher = new OutboxDispatcher(repository,
                (id, payload) -> calls.incrementAndGet(), 50, 5);
        assertEquals(0, dispatcher.dispatchPending());
        assertEquals(0, calls.get(), "租约未过期的记录不应被重复投递");
    }

    @Test
    void expiredLeaseIsReclaimedAndDeliveredOnce() {
        DecisionOutboxEntity record = persist("01HHHHHHHHHHHHHHHHHHHHHHHH");
        // 模拟实例崩溃：状态停在 PROCESSING，租约已过期
        record.markProcessing("dead-instance", Instant.now().minusSeconds(30));
        repository.save(record);

        AtomicInteger calls = new AtomicInteger();
        OutboxDispatcher dispatcher = new OutboxDispatcher(repository,
                (id, payload) -> calls.incrementAndGet(), 50, 5);

        assertEquals(1, dispatcher.dispatchPending());
        assertEquals(1, calls.get());
        assertEquals(OutboxStatus.SENT, repository.findById(record.getId()).orElseThrow().getStatus());
    }
}
