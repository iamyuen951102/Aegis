package com.aegis.infrastructure.violation;

import com.aegis.agent.guard.GuardAlert;
import com.aegis.infrastructure.ledger.SnippetMasker;
import com.github.f4b6a3.ulid.UlidCreator;
import java.time.Instant;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.domain.Specification;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * 告警落库
 *
 * 只接收**已推送**的告警（SessionManager 去重之后）：落库内容 = 坐席实际看到的提示，
 * 这样"告警记录"与"推送记录"不会对不上。
 *
 * 片段落库前脱敏（与 decision_event 同一套规则，避免两处口径漂移）。
 */
@Service
public class ViolationService {

    private final ViolationRepository repository;

    public ViolationService(ViolationRepository repository) {
        this.repository = Objects.requireNonNull(repository, "repository cannot be null");
    }

    /**
     * 批量记录并返回与入参同序的 violationId
     */
    @Transactional
    public List<String> record(String tenantId, String caseId, String sessionId, List<GuardAlert> alerts) {
        Objects.requireNonNull(alerts, "alerts cannot be null");
        List<String> ids = new ArrayList<>(alerts.size());
        Instant now = Instant.now();
        for (GuardAlert alert : alerts) {
            String violationId = UlidCreator.getUlid().toString();
            String actions = alert.actions().stream().map(Enum::name)
                    .reduce((a, b) -> a + "," + b).orElse("");
            repository.save(new ViolationEntity(
                    violationId,
                    sessionId,
                    tenantId,
                    caseId,
                    alert.ruleId(),
                    alert.severity().name(),
                    truncate(alert.message(), 256),
                    truncate(alert.legalBasis(), 256),
                    // actions 为枚举名拼接，理论上有长度上限；仍显式截断，避免新增动作后写库失败
                    truncate(actions, 128),
                    alert.speaker().name(),
                    alert.windowSeq(),
                    SnippetMasker.mask(alert.snippet()),
                    now));
            ids.add(violationId);
        }
        return ids;
    }

    /** 单条查询（鉴权在 API 层按记录所属租户执行） */
    @Transactional(readOnly = true)
    public Optional<ViolationEntity> find(String violationId) {
        if (violationId == null || violationId.isBlank()) {
            return Optional.empty();
        }
        return repository.findById(violationId);
    }

    /**
     * 按租户检索（caseId / 时间范围为可选过滤），按时间倒序分页。
     *
     * 调用方必须先通过 TenantAccessGuard 校验租户范围；这里不再重复鉴权，
     * 避免两处口径不一致。
     */
    @Transactional(readOnly = true)
    public Page<ViolationEntity> search(String tenantId, String caseId, Instant from, Instant to,
                                        Pageable pageable) {
        Specification<ViolationEntity> spec = (root, query, cb) ->
                cb.equal(root.get("tenantId"), tenantId);
        if (caseId != null && !caseId.isBlank()) {
            spec = spec.and((root, query, cb) -> cb.equal(root.get("caseId"), caseId.trim()));
        }
        if (from != null) {
            spec = spec.and((root, query, cb) -> cb.greaterThanOrEqualTo(root.get("occurredAt"), from));
        }
        if (to != null) {
            spec = spec.and((root, query, cb) -> cb.lessThanOrEqualTo(root.get("occurredAt"), to));
        }
        return repository.findAll(spec, pageable);
    }

    /** 会话告警（按时间升序），供审计与测试使用 */
    public List<ViolationEntity> findBySession(String sessionId) {
        return repository.findBySessionIdOrderByOccurredAtAsc(sessionId);
    }

    private static String truncate(String value, int max) {
        if (value == null) {
            return null;
        }
        return value.length() <= max ? value : value.substring(0, max);
    }
}
