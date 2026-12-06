package com.aegis.infrastructure.outbox;

import com.aegis.infrastructure.ledger.DecisionOutboxEntity;
import com.aegis.infrastructure.ledger.DecisionOutboxRepository;
import com.aegis.infrastructure.ledger.OutboxStatus;
import com.aegis.infrastructure.time.ClockSource;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.data.domain.PageRequest;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/**
 * Outbox 调度器：轮询 NEW 记录，**原子领取**后投递，失败按指数退避重试
 *
 * 语义：至少一次（at-least-once）。下游需按 decisionId 幂等消费。
 * 事务边界（返工项 H-06）：
 * 1. 领取/回收/状态回写都走 {@link OutboxLeaseStore} 的独立短事务，
 *    因此 {@code scheduledDispatch()} 无调用方事务也能工作；
 * 2. publisher 调用**不在事务内**，避免长事务占连接/等下游；
 * 3. 领取协议：先回收租约过期的 PROCESSING（实例崩溃自愈），
 *    再对候选逐条执行 {@code UPDATE ... WHERE status=NEW}，影响行数=1 才有投递权。
 *
 * 仍存在的重复窗口：投递成功但进程在标记 SENT 前崩溃 -> 租约到期后重投，
 * 这是 at-least-once 的固有代价，必须由下游按 decisionId 幂等兜住。
 *
 * 逐条独立提交（不包整个批次事务）：某条投递成功但状态保存失败时，下轮会重投。
 * 时间统一用 Instant（UTC 绝对时间），与 JVM/DB 时区无关。
 * 失败超过 maxRetries 转 FAILED 并停止自动重试，等人工介入（避免毒消息打满 CPU）。
 */
@Component
public class OutboxDispatcher {

    private static final Logger log = LoggerFactory.getLogger(OutboxDispatcher.class);

    private final DecisionOutboxRepository repository;
    private final OutboxPublisher publisher;
    private final OutboxLeaseStore leaseStore;
    private final int batchSize;
    private final int maxRetries;
    private final long leaseSeconds;
    /** 租约判断的时间来源（N-1）：生产读数据库时钟，避免多实例漂移 */
    private final ClockSource clock;
    /** 实例标识：写进 lease_owner，排障时能看出是哪个实例领走的 */
    private final String instanceId = "outbox-" + UUID.randomUUID();

    @Autowired
    public OutboxDispatcher(
            DecisionOutboxRepository repository,
            OutboxPublisher publisher,
            OutboxLeaseStore leaseStore,
            @Value("${aegis.outbox.batch-size:50}") int batchSize,
            @Value("${aegis.outbox.max-retries:5}") int maxRetries,
            @Value("${aegis.outbox.lease-seconds:60}") long leaseSeconds,
            ClockSource clock) {
        if (batchSize <= 0) {
            throw new IllegalArgumentException("outbox batch-size must be positive");
        }
        if (maxRetries <= 0) {
            throw new IllegalArgumentException("outbox max-retries must be positive");
        }
        if (leaseSeconds <= 0) {
            throw new IllegalArgumentException("outbox lease-seconds must be positive");
        }
        this.repository = repository;
        this.publisher = publisher;
        this.leaseStore = leaseStore;
        this.batchSize = batchSize;
        this.maxRetries = maxRetries;
        this.leaseSeconds = leaseSeconds;
        this.clock = java.util.Objects.requireNonNull(clock, "clock cannot be null");
    }

    /**
     * 投递一批待发送记录
     *
     * @return 本轮成功投递条数
     */
    public int dispatchPending() {
        // 权威时钟来自数据库：否则两台机器差几秒就会互相抢租约（N-1）
        Instant now = clock.now();
        int reclaimed = leaseStore.reclaimExpired(now);
        if (reclaimed > 0) {
            log.warn("[outbox] reclaimed {} expired lease(s) from crashed/stopped instances", reclaimed);
        }

        List<DecisionOutboxEntity> candidates = repository.findDispatchable(
                OutboxStatus.NEW, now, PageRequest.of(0, batchSize));
        int sent = 0;
        for (DecisionOutboxEntity record : candidates) {
            Instant leaseUntil = now.plusSeconds(leaseSeconds);
            int claimed = leaseStore.claim(record.getId(), instanceId, leaseUntil);
            if (claimed != 1) {
                // 已被其它实例领走：本轮跳过，不做任何投递
                continue;
            }
            try {
                publisher.publish(record.getDecisionId(), record.getPayload());
                leaseStore.markSent(record.getId());
                sent++;
            } catch (RuntimeException e) {
                leaseStore.markFailed(record.getId(), e.getMessage(), maxRetries);
                log.warn("[outbox] publish failed decisionId={}", record.getDecisionId(), e);
            }
        }
        return sent;
    }

    @Scheduled(fixedDelayString = "${aegis.outbox.poll-interval-ms:5000}")
    public void scheduledDispatch() {
        try {
            dispatchPending();
        } catch (RuntimeException e) {
            // 调度线程不能因单轮异常终止
            log.error("[outbox] dispatch round failed", e);
        }
    }
}
