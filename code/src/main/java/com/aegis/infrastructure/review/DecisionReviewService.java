package com.aegis.infrastructure.review;

import java.util.List;
import java.util.Locale;
import java.util.Objects;
import java.util.Optional;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * 复核记录服务（M-3）：只追加、可查询"最近一次复核"。
 *
 * 明确不做的事：**不修改原判定**（`call_session` / `violation` / `decision_event` 一律不动）。
 * 生效结论由查询侧组合：原判 + 最近一次复核。
 */
@Service
public class DecisionReviewService {

    /** 复核对象类型 */
    public enum TargetType {
        VIOLATION,
        DECISION
    }

    /** 复核结论 */
    public enum Conclusion {
        /** 维持原判 */
        CONFIRMED,
        /** 误判：应放行/降级（但不改写原记录） */
        OVERTURNED
    }

    private final DecisionReviewRepository repository;

    public DecisionReviewService(DecisionReviewRepository repository) {
        this.repository = Objects.requireNonNull(repository, "repository cannot be null");
    }

    /**
     * 追加一条复核记录
     *
     * @param reviewer 复核人（来自服务端认证主体，不信任请求体）
     * @throws IllegalArgumentException 参数为空或枚举非法
     */
    @Transactional
    public DecisionReviewEntity append(String tenantId, String sessionId, String targetType, String targetId,
                                       String conclusion, String reason, String reviewer) {
        requireText(tenantId, "tenantId");
        requireText(sessionId, "sessionId");
        requireText(targetId, "targetId");
        requireText(reviewer, "reviewer");
        TargetType type = parse(TargetType.class, targetType, "targetType");
        Conclusion verdict = parse(Conclusion.class, conclusion, "conclusion");

        DecisionReviewEntity entity = new DecisionReviewEntity(
                com.aegis.domain.model.DecisionId.generate().value(),
                tenantId.trim(),
                sessionId.trim(),
                type.name(),
                targetId.trim(),
                verdict.name(),
                reviewer.trim(),
                reason == null || reason.isBlank() ? null : truncate(reason.trim(), 512),
                java.time.Instant.now());
        return repository.save(entity);
    }

    /** 某会话的全部复核记录（按时间倒序） */
    @Transactional(readOnly = true)
    public List<DecisionReviewEntity> findBySession(String sessionId) {
        requireText(sessionId, "sessionId");
        return repository.findBySessionIdOrderByReviewedAtDesc(sessionId.trim());
    }

    /** 某会话最近一次复核（用于"生效结论"展示） */
    @Transactional(readOnly = true)
    public Optional<DecisionReviewEntity> latestForSession(String sessionId) {
        List<DecisionReviewEntity> all = findBySession(sessionId);
        return all.isEmpty() ? Optional.empty() : Optional.of(all.get(0));
    }

    private static void requireText(String value, String field) {
        if (value == null || value.isBlank()) {
            throw new IllegalArgumentException(field + " cannot be blank");
        }
    }

    private static <E extends Enum<E>> E parse(Class<E> type, String raw, String field) {
        requireText(raw, field);
        try {
            return Enum.valueOf(type, raw.trim().toUpperCase(Locale.ROOT));
        } catch (IllegalArgumentException e) {
            throw new IllegalArgumentException(field + " 非法: " + raw + "（可选值见接口文档）", e);
        }
    }

    private static String truncate(String value, int max) {
        return value.length() <= max ? value : value.substring(0, max);
    }
}
