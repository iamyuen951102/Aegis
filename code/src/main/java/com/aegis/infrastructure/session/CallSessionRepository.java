package com.aegis.infrastructure.session;

import com.aegis.domain.model.SessionStatus;
import java.time.Instant;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.transaction.annotation.Transactional;

public interface CallSessionRepository extends JpaRepository<CallSessionEntity, String> {

    /**
     * 回收"陈旧 ACTIVE"：实例崩溃/重启后没有正常 end 的会话。
     *
     * 用 updated_at 判定而不是实例 ID：多实例部署时只回收真正超时的会话，
     * 不会因为另一个实例刚启动就误杀它正在处理的通话。
     *
     * @return 回收条数
     */
    @Transactional
    @Modifying(clearAutomatically = true, flushAutomatically = true)
    @Query("""
            update CallSessionEntity s
               set s.status = :aborted,
                   s.endedAt = :now,
                   s.updatedAt = :now
             where s.status = :active
               and s.updatedAt < :cutoff
            """)
    int expireStale(@Param("active") SessionStatus active,
                    @Param("aborted") SessionStatus aborted,
                    @Param("cutoff") Instant cutoff,
                    @Param("now") Instant now);

    long countByStatus(SessionStatus status);
}
