package com.aegis.infrastructure.ledger;

import java.time.Instant;
import java.util.List;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

public interface DecisionOutboxRepository extends JpaRepository<DecisionOutboxEntity, Long> {

    /**
     * 取出候选记录：状态匹配且（无重试时间 或 已到重试时间），按 id 顺序保证近似 FIFO
     *
     * 注意：这只是"候选"，真正投递前必须用 {@link #claim} 原子领取；
     * 直接投递候选会让多实例重复发送（历史缺陷 H-06）。
     */
    @Query("""
            select o from DecisionOutboxEntity o
            where o.status = :status
              and (o.nextRetryAt is null or o.nextRetryAt <= :now)
            order by o.id asc
            """)
    List<DecisionOutboxEntity> findDispatchable(
            @Param("status") OutboxStatus status,
            @Param("now") Instant now,
            Pageable pageable);

    /**
     * 原子领取：只有把 NEW 成功改成 PROCESSING 的调用方才有投递权。
     *
     * @return 1 = 领取成功；0 = 已被其它实例/线程领走
     */
    @Modifying(clearAutomatically = true, flushAutomatically = true)
    @Query("""
            update DecisionOutboxEntity o
               set o.status = :processing,
                   o.leaseOwner = :owner,
                   o.leaseUntil = :leaseUntil
             where o.id = :id
               and o.status = :expected
            """)
    int claim(@Param("id") Long id,
              @Param("owner") String owner,
              @Param("processing") OutboxStatus processing,
              @Param("expected") OutboxStatus expected,
              @Param("leaseUntil") Instant leaseUntil);

    /**
     * 回收租约过期的 PROCESSING：实例崩溃后记录不会永久卡死。
     *
     * @return 回收条数
     */
    @Modifying(clearAutomatically = true, flushAutomatically = true)
    @Query("""
            update DecisionOutboxEntity o
               set o.status = :newStatus,
                   o.leaseOwner = null,
                   o.leaseUntil = null
             where o.status = :processing
               and o.leaseUntil is not null
               and o.leaseUntil < :now
            """)
    int reclaimExpired(@Param("processing") OutboxStatus processing,
                       @Param("newStatus") OutboxStatus newStatus,
                       @Param("now") Instant now);

    List<DecisionOutboxEntity> findByDecisionId(String decisionId);
}
