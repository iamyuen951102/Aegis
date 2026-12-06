package com.aegis.infrastructure.review;

import java.util.List;
import org.springframework.data.jpa.repository.JpaRepository;

/** 复核记录仓储（只追加，无更新/删除方法） */
public interface DecisionReviewRepository extends JpaRepository<DecisionReviewEntity, String> {

    List<DecisionReviewEntity> findBySessionIdOrderByReviewedAtDesc(String sessionId);

    long countBySessionId(String sessionId);
}
