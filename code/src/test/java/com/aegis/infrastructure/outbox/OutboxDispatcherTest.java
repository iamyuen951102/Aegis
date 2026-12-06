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
import org.springframework.transaction.PlatformTransactionManager;

/**
 * Outbox 调度与领取协议
 *
 * 注意：本类**刻意不加** {@code @Transactional}（返工项 H-06）。
 * 之前类级事务会掩盖"调度线程没有事务 -> @Modifying 抛异常"的生产缺陷；
 * 现在每条领取/回写都是独立短事务（{@link OutboxLeaseStore}），
 * 因此这里的用例与生产调度路径同构。
 */
@SpringBootTest
class OutboxDispatcherTest {

    @Autowired
    private DecisionOutboxRepository repository;

    @Autowired
    private PlatformTransactionManager transactionManager;

    private OutboxLeaseStore leaseStore;

    @BeforeEach
    void cleanOutbox() {
        this.leaseStore = new OutboxLeaseStore(repository, transactionManager);
        // 留痕走 REQUIRES_NEW 提交，不随测试事务回滚，必须先清空再断言条数
        repository.deleteAll();
    }

    private OutboxDispatcher dispatcher(OutboxPublisher publisher, int maxRetries) {
        // 单测注入固定时钟：租约判断的生产实现读数据库时钟（N-1），这里不需要真库
        return new OutboxDispatcher(repository, publisher, leaseStore, 50, maxRetries, 60,
                java.time.Instant::now);
    }

    private DecisionOutboxEntity persist(String decisionId) {
        return repository.save(new DecisionOutboxEntity(decisionId, "{\"k\":1}", Instant.now()));
    }

    @Test
    void successMarksSentWithoutCallerTransaction() {
        DecisionOutboxEntity record = persist("01AAAAAAAAAAAAAAAAAAAAAAAA");

        assertEquals(1, dispatcher((id, payload) -> { }, 5).dispatchPending());

        DecisionOutboxEntity reloaded = repository.findById(record.getId()).orElseThrow();
        assertEquals(OutboxStatus.SENT, reloaded.getStatus());
        assertNotNull(reloaded.getSentAt());
        assertNull(reloaded.getNextRetryAt());
        assertNull(reloaded.getLeaseOwner());
        assertNull(reloaded.getLeaseUntil());
    }

    @Test
    void scheduledDispatchAlsoWorksWithoutCallerTransaction() {
        persist("01SSSSSSSSSSSSSSSSSSSSSSSS");
        AtomicInteger calls = new AtomicInteger();

        dispatcher((id, payload) -> calls.incrementAndGet(), 5).scheduledDispatch();

        assertEquals(1, calls.get(), "调度入口必须能真正领取并投递");
    }

    @Test
    void failureSchedulesRetryWithBackoff() {
        DecisionOutboxEntity record = persist("01BBBBBBBBBBBBBBBBBBBBBBBB");
        OutboxDispatcher dispatcher = dispatcher((id, payload) -> {
            throw new IllegalStateException("broker down");
        }, 5);

        assertEquals(0, dispatcher.dispatchPending());

        DecisionOutboxEntity reloaded = repository.findById(record.getId()).orElseThrow();
        assertEquals(OutboxStatus.NEW, reloaded.getStatus());
        assertEquals(1, reloaded.getRetryCount());
        assertNotNull(reloaded.getNextRetryAt());
        assertEquals("broker down", reloaded.getLastError());
        assertNull(reloaded.getLeaseOwner(), "失败后必须释放租约");
    }

    @Test
    void failureBeyondMaxRetriesMarksFailed() {
        DecisionOutboxEntity record = persist("01CCCCCCCCCCCCCCCCCCCCCCCC");
        OutboxDispatcher dispatcher = dispatcher((id, payload) -> {
            throw new IllegalStateException("poison");
        }, 1);

        dispatcher.dispatchPending();

        DecisionOutboxEntity reloaded = repository.findById(record.getId()).orElseThrow();
        assertEquals(OutboxStatus.FAILED, reloaded.getStatus());
        assertNull(reloaded.getNextRetryAt());
    }

    @Test
    void failedRecordsAreNotRedelivered() {
        DecisionOutboxEntity record = persist("01EEEEEEEEEEEEEEEEEEEEEEEE");
        OutboxDispatcher failing = dispatcher((id, payload) -> {
            throw new IllegalStateException("poison");
        }, 1);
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

        assertEquals(0, dispatcher((id, payload) -> { }, 5).dispatchPending());
        assertEquals(OutboxStatus.NEW, repository.findById(record.getId()).orElseThrow().getStatus());
    }

    // ---------------------------------------------------------------- 领取/租约（H-06）

    @Test
    void claimIsExclusiveAcrossInstances() {
        DecisionOutboxEntity record = persist("01FFFFFFFFFFFFFFFFFFFFFFFF");
        Instant leaseUntil = Instant.now().plusSeconds(60);

        assertEquals(1, leaseStore.claim(record.getId(), "instance-a", leaseUntil));
        assertEquals(0, leaseStore.claim(record.getId(), "instance-b", leaseUntil),
                "已被领取的记录不能再被第二个实例领走");
    }

    @Test
    void claimedRecordIsNotRedeliveredByAnotherDispatcher() {
        DecisionOutboxEntity record = persist("01GGGGGGGGGGGGGGGGGGGGGGGG");
        // 模拟另一个实例已领取且租约未过期
        record.markProcessing("instance-a", Instant.now().plusSeconds(60));
        repository.save(record);

        AtomicInteger calls = new AtomicInteger();
        assertEquals(0, dispatcher((id, payload) -> calls.incrementAndGet(), 5).dispatchPending());
        assertEquals(0, calls.get(), "租约未过期的记录不应被重复投递");
    }

    @Test
    void expiredLeaseIsReclaimedAndDeliveredOnce() {
        DecisionOutboxEntity record = persist("01HHHHHHHHHHHHHHHHHHHHHHHH");
        // 模拟实例崩溃：状态停在 PROCESSING，租约已过期
        record.markProcessing("dead-instance", Instant.now().minusSeconds(30));
        repository.save(record);

        AtomicInteger calls = new AtomicInteger();
        assertEquals(1, dispatcher((id, payload) -> calls.incrementAndGet(), 5).dispatchPending());
        assertEquals(1, calls.get());
        assertEquals(OutboxStatus.SENT, repository.findById(record.getId()).orElseThrow().getStatus());
    }
}
