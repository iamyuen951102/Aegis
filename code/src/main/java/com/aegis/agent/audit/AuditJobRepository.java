package com.aegis.agent.audit;

import java.time.Instant;
import java.util.List;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.transaction.annotation.Transactional;

public interface AuditJobRepository extends JpaRepository<AuditJobEntity, String> {

    List<AuditJobEntity> findByTenantIdOrderBySubmittedAtDesc(String tenantId);

    /**
     * 回收"执行器丢失"的任务：RUNNING/PENDING 且有租约但已过期。
     *
     * 不重新执行（原始转写不落库），而是明确置 FAILED 并给出可重放提示，
     * 避免任务永久停在 RUNNING（P1-7 的"明确可重放语义"）。
     *
     * @return 回收条数
     */
    @Transactional
    @Modifying(clearAutomatically = true, flushAutomatically = true)
    @Query("""
            update AuditJobEntity j
               set j.state = :failed,
                   j.error = :error,
                   j.completedAt = :now,
                   j.leaseUntil = null
             where j.state in (:pending, :running)
               and j.leaseUntil is not null
               and j.leaseUntil < :now
            """)
    int expireLeases(@Param("pending") AuditJobState pending,
                     @Param("running") AuditJobState running,
                     @Param("failed") AuditJobState failed,
                     @Param("error") String error,
                     @Param("now") Instant now);
}
