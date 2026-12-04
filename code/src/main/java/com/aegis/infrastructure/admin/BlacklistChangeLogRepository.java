package com.aegis.infrastructure.admin;

import java.util.List;
import org.springframework.data.jpa.repository.JpaRepository;

public interface BlacklistChangeLogRepository extends JpaRepository<BlacklistChangeLogEntity, String> {

    List<BlacklistChangeLogEntity> findByTenantIdOrderByOccurredAtDesc(String tenantId);
}
