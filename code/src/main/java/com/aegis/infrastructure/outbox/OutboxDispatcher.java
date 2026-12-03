package com.aegis.infrastructure.outbox;

import com.aegis.infrastructure.ledger.DecisionOutboxEntity;
import com.aegis.infrastructure.ledger.DecisionOutboxRepository;
import com.aegis.infrastructure.ledger.OutboxStatus;
import java.time.Instant;
import java.util.List;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.data.domain.PageRequest;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/**
 * Outbox 调度器：轮询 NEW 记录并投递，失败按指数退避重试
 *
 * 语义：至少一次（at-least-once）。下游需按 decisionId 幂等消费。
 * 逐条独立提交（不包整个批次事务）：某条投递成功但状态保存失败时，下轮会重投，
 * 这是 at-least-once 的固有代价，优于"整批回滚导致已发消息状态全丢"。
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

    public OutboxDispatcher(
            DecisionOutboxRepository repository,
            OutboxPublisher publisher,
            @Value("${aegis.outbox.batch-size:50}") int batchSize,
            @Value("${aegis.outbox.max-retries:5}") int maxRetries) {
        if (batchSize <= 0) {
            throw new IllegalArgumentException("outbox batch-size must be positive");
        }
        if (maxRetries <= 0) {
            throw new IllegalArgumentException("outbox max-retries must be positive");
        }
        this.repository = repository;
        this.publisher = publisher;
        this.batchSize = batchSize;
        this.maxRetries = maxRetries;
    }

    /**
     * 投递一批待发送记录
     *
     * @return 本轮成功投递条数
     */
    public int dispatchPending() {
        Instant now = Instant.now();
        List<DecisionOutboxEntity> batch = repository.findDispatchable(
                OutboxStatus.NEW, now, PageRequest.of(0, batchSize));
        int sent = 0;
        for (DecisionOutboxEntity record : batch) {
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
