package com.aegis.infrastructure.outbox;

import com.aegis.infrastructure.ledger.DecisionOutboxEntity;
import com.aegis.infrastructure.ledger.DecisionOutboxRepository;
import com.aegis.infrastructure.ledger.OutboxStatus;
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
 * 领取协议（H-06）：
 * 1. 先回收租约过期的 PROCESSING（实例崩溃自愈）；
 * 2. 查候选 NEW，逐条执行 {@code UPDATE ... WHERE status=NEW}，只有影响行数=1 的实例获得投递权；
 * 3. 租约期内其它实例不会重复投递；投递成功/失败后清空租约。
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

    /** 退避上限：2^6 = 64 秒 */
    private static final int MAX_BACKOFF_SHIFT = 6;

    private final DecisionOutboxRepository repository;
    private final OutboxPublisher publisher;
    private final int batchSize;
    private final int maxRetries;
    private final long leaseSeconds;
    /** 实例标识：写进 lease_owner，排障时能看出是哪个实例领走的 */
    private final String instanceId = "outbox-" + UUID.randomUUID();

    /** 兼容旧构造（单测）：租约默认 60 秒 */
    public OutboxDispatcher(
            DecisionOutboxRepository repository,
            OutboxPublisher publisher,
            int batchSize,
            int maxRetries) {
        this(repository, publisher, batchSize, maxRetries, 60);
    }

    @Autowired
    public OutboxDispatcher(
            DecisionOutboxRepository repository,
            OutboxPublisher publisher,
            @Value("${aegis.outbox.batch-size:50}") int batchSize,
            @Value("${aegis.outbox.max-retries:5}") int maxRetries,
            @Value("${aegis.outbox.lease-seconds:60}") long leaseSeconds) {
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
        this.batchSize = batchSize;
        this.maxRetries = maxRetries;
        this.leaseSeconds = leaseSeconds;
    }

    /**
     * 投递一批待发送记录
     *
     * @return 本轮成功投递条数
     */
    public int dispatchPending() {
        Instant now = Instant.now();
        reclaimExpiredLeases(now);

        List<DecisionOutboxEntity> candidates = repository.findDispatchable(
                OutboxStatus.NEW, now, PageRequest.of(0, batchSize));
        int sent = 0;
        for (DecisionOutboxEntity record : candidates) {
            Instant leaseUntil = Instant.now().plusSeconds(leaseSeconds);
            int claimed = repository.claim(record.getId(), instanceId,
                    OutboxStatus.PROCESSING, OutboxStatus.NEW, leaseUntil);
            if (claimed != 1) {
                // 已被其它实例领走：本轮跳过，不做任何投递
                continue;
            }
            record.markProcessing(instanceId, leaseUntil);
            try {
                publisher.publish(record.getDecisionId(), record.getPayload());
                record.markSent(Instant.now());
                repository.save(record);
                sent++;
            } catch (RuntimeException e) {
                record.markFailed(e.getMessage(), maxRetries, nextAttemptAt(record.getRetryCount()));
                repository.save(record);
                log.warn("[outbox] publish failed decisionId={} retry={} status={}",
                        record.getDecisionId(), record.getRetryCount(), record.getStatus(), e);
            }
        }
        return sent;
    }

    private void reclaimExpiredLeases(Instant now) {
        int reclaimed = repository.reclaimExpired(OutboxStatus.PROCESSING, OutboxStatus.NEW, now);
        if (reclaimed > 0) {
            log.warn("[outbox] reclaimed {} expired lease(s) from crashed/stopped instances", reclaimed);
        }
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

    /** 指数退避：2,4,8,16,32,64 秒封顶 */
    private static Instant nextAttemptAt(int retryCount) {
        long seconds = 1L << Math.min(retryCount + 1, MAX_BACKOFF_SHIFT);
        return Instant.now().plusSeconds(seconds);
    }
}
