package com.aegis.infrastructure.ledger;

import java.time.Instant;
import java.util.List;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

public interface DecisionOutboxRepository extends JpaRepository<DecisionOutboxEntity, Long> {

    /**
     * 取出可投递记录：状态匹配且（无重试时间 或 已到重试时间），按 id 顺序保证近似 FIFO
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

    List<DecisionOutboxEntity> findByDecisionId(String decisionId);
}
