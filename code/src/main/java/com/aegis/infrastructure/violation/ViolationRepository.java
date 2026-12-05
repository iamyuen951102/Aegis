package com.aegis.infrastructure.violation;

import java.util.List;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.JpaSpecificationExecutor;

/**
 * 告警查询入口
 *
 * 当前只提供按会话/租户的必要检索；审计页面需要的分页/时间范围查询随该功能再加，
 * 避免先写出没人用的查询方法。
 */
public interface ViolationRepository extends JpaRepository<ViolationEntity, String>,
        JpaSpecificationExecutor<ViolationEntity> {

    List<ViolationEntity> findBySessionIdOrderByOccurredAtAsc(String sessionId);

    long countByTenantId(String tenantId);
}
