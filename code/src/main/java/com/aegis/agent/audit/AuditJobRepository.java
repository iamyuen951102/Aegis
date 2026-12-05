package com.aegis.agent.audit;

import java.util.List;
import org.springframework.data.jpa.repository.JpaRepository;

public interface AuditJobRepository extends JpaRepository<AuditJobEntity, String> {

    List<AuditJobEntity> findByTenantIdOrderBySubmittedAtDesc(String tenantId);
}
