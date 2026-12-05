package com.aegis.infrastructure.admin;

import java.time.Instant;
import java.util.List;
import org.springframework.data.jpa.repository.JpaRepository;

public interface BlacklistCommandRepository extends JpaRepository<BlacklistCommandEntity, String> {

    /** 到期待重试的命令（按创建时间先来先处理） */
    List<BlacklistCommandEntity> findTop100ByStatusAndNextAttemptAtLessThanEqualOrderByCreatedAtAsc(
            BlacklistCommandEntity.Status status, Instant now);

    long countByStatus(BlacklistCommandEntity.Status status);
}
