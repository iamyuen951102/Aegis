package com.aegis.infrastructure.outbox;

import com.aegis.infrastructure.ledger.DecisionOutboxRepository;
import com.aegis.infrastructure.ledger.OutboxStatus;
import java.time.Instant;
import org.springframework.stereotype.Component;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * Outbox 领取/状态回写的事务边界（返工项 H-06）
 *
 * 为什么单独抽出来：
 * {@code @Modifying} 的 UPDATE 必须在事务中执行；而调度线程 {@code scheduledDispatch()}
 * 本身没有事务，直接在调度器里调用 repository 会抛
 * {@code TransactionRequiredException}，记录永远领不走。测试类上的 {@code @Transactional}
 * 会掩盖这个问题，因此这里用**显式短事务**，并补一个"无调用方事务"的集成测试。
 *
 * 另一个关键取舍：外部 publisher 调用**不放进事务**。
 * 长事务会占着数据库连接等下游（Kafka/HTTP），且"发布成功但提交失败"会让状态回退。
 * 因此拆成三个独立短事务：领取 -> 发布（无事务）-> 标记结果。
 */
@Component
public class OutboxLeaseStore {

    /** 退避上限：2^6 = 64 秒 */
    private static final int MAX_BACKOFF_SHIFT = 6;

    private final DecisionOutboxRepository repository;
    private final TransactionTemplate transactionTemplate;

    public OutboxLeaseStore(DecisionOutboxRepository repository,
                            PlatformTransactionManager transactionManager) {
        this.repository = repository;
        this.transactionTemplate = new TransactionTemplate(transactionManager);
        this.transactionTemplate.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
    }

    /** 原子领取；无事务调用也安全（内部开启短事务） */
    public int claim(Long id, String owner, Instant leaseUntil) {
        Integer claimed = transactionTemplate.execute(status ->
                repository.claim(id, owner, OutboxStatus.PROCESSING, OutboxStatus.NEW, leaseUntil));
        return claimed == null ? 0 : claimed;
    }

    /** 回收租约过期的 PROCESSING（实例崩溃自愈） */
    public int reclaimExpired(Instant now) {
        Integer reclaimed = transactionTemplate.execute(status ->
                repository.reclaimExpired(OutboxStatus.PROCESSING, OutboxStatus.NEW, now));
        return reclaimed == null ? 0 : reclaimed;
    }

    /** 投递成功：独立短事务把状态推进到 SENT */
    public void markSent(Long id) {
        transactionTemplate.executeWithoutResult(status -> repository.findById(id).ifPresent(record -> {
            record.markSent(Instant.now());
            repository.save(record);
        }));
    }

    /** 投递失败：独立短事务写回退避或 FAILED（重新加载，不依赖调用方持久化上下文） */
    public void markFailed(Long id, String error, int maxRetries) {
        transactionTemplate.executeWithoutResult(status -> repository.findById(id).ifPresent(record -> {
            record.markFailed(error, maxRetries, nextAttemptAt(record.getRetryCount()));
            repository.save(record);
        }));
    }

    /** 指数退避：2,4,8,16,32,64 秒封顶 */
    private static Instant nextAttemptAt(int retryCount) {
        long seconds = 1L << Math.min(retryCount + 1, MAX_BACKOFF_SHIFT);
        return Instant.now().plusSeconds(seconds);
    }
}
