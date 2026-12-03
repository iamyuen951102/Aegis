package com.aegis.infrastructure.ledger;

import java.util.List;
import org.springframework.data.jpa.repository.JpaRepository;

public interface DecisionEventRepository extends JpaRepository<DecisionEventEntity, String> {

    List<DecisionEventEntity> findByTenantIdOrderByOccurredAtDesc(String tenantId);

    long countByResult(String result);
}
