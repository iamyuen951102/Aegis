package com.aegis.infrastructure.retention;

import com.aegis.agent.audit.AuditJobEntity;
import com.aegis.infrastructure.ledger.DecisionEventEntity;
import com.aegis.infrastructure.session.CallSessionEntity;
import com.aegis.infrastructure.violation.ViolationEntity;
import jakarta.persistence.EntityManager;
import jakarta.persistence.PersistenceContext;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Duration;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.HexFormat;
import java.util.List;
import java.util.Objects;
import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * 数据生命周期清理（C-2 / C-6 / C-7）
 *
 * 三阶段，任何一种都**跳过 legal_hold = true 的行**：
 * <ol>
 *   <li>超过保留期 -> 匿名化（清空原文/快照，坐席与主体 ID 伪名化，时间截断到小时）并打 deleted_at；</li>
 *   <li>deleted_at 超过 purgeAfterAnonymizedDays（默认 365 天）-> 物理删除；</li>
 *   <li>客户同意删除时由管理员显式调用 {@link #purgeSessionNow(String)} 立即物理删除。</li>
 * </ol>
 *
 * 安全默认（Z-6）：总开关默认关闭；dry-run 只统计不修改。
 * 没有 HMAC 密钥时**拒绝执行匿名化**（用固定密钥等于没匿名化），并每轮 WARN 一次。
 */
@Service
public class RetentionService {

    private static final Logger log = LoggerFactory.getLogger(RetentionService.class);

    private static final String PSEUDONYM_PREFIX = "anon-";

    @PersistenceContext
    private EntityManager entityManager;

    private final RetentionPolicy policy;
    private volatile boolean missingSecretWarned;

    @Autowired
    public RetentionService(RetentionProperties properties) {
        this(properties.toPolicy());
    }

    /** 单测/手工装配 */
    public RetentionService(RetentionPolicy policy) {
        this.policy = Objects.requireNonNull(policy, "policy cannot be null");
    }

    /** 供定时任务判断是否需要执行 */
    public boolean enabled() {
        return policy.enabled();
    }

    /**
     * 执行一轮清理。
     *
     * @param dryRunOverride true = 强制只统计（试运行）；false/null = 按配置
     * @return 统计结果（dryRun=true 时 count 是"将会处理"的数量）
     */
    @Transactional
    public RetentionReport runOnce(Boolean dryRunOverride) {
        boolean dryRun = dryRunOverride != null ? dryRunOverride : policy.dryRun();
        if (!policy.enabled() && dryRunOverride == null) {
            return RetentionReport.skipped(dryRun, "retention disabled (aegis.retention.enabled=false)");
        }
        String secret = policy.anonymizationSecret();
        if (secret == null || secret.isBlank()) {
            if (!missingSecretWarned) {
                missingSecretWarned = true;
                log.warn("清理任务未执行：缺少 aegis.retention.anonymization-secret。"
                        + "用固定/空密钥做伪名化等于没有匿名化，因此拒绝执行。");
            }
            return RetentionReport.skipped(dryRun, "missing anonymization secret");
        }

        Instant now = Instant.now();
        int sessions = anonymizeSessions(now, dryRun, secret);
        int violations = anonymizeViolations(now, dryRun);
        int decisions = anonymizeDecisionEvents(now, dryRun, secret);
        int audits = anonymizeAuditJobs(now, dryRun);

        Instant purgeCutoff = now.minus(policy.purgeAfterAnonymizedDays());
        int purgedSessions = purge("CallSessionEntity", purgeCutoff, dryRun);
        int purgedViolations = purge("ViolationEntity", purgeCutoff, dryRun);
        int purgedDecisions = purge("DecisionEventEntity", purgeCutoff, dryRun);
        int purgedAudits = purge("AuditJobEntity", purgeCutoff, dryRun);

        RetentionReport report = new RetentionReport(dryRun, false, null,
                sessions, violations, decisions, audits,
                purgedSessions, purgedViolations, purgedDecisions, purgedAudits);
        log.info("数据生命周期清理完成：{}", report);
        return report;
    }

    /**
     * 客户同意删除后立即物理删除某会话的全部数据（含违规与决策事件）。
     *
     * legal_hold = true 时拒绝：保全中的证据不能被"客户同意"覆盖，需先解除保全。
     *
     * @return 删除的会话行数（0 = 不存在或处于保全）
     */
    @Transactional
    public int purgeSessionNow(String sessionId) {
        Objects.requireNonNull(sessionId, "sessionId cannot be null");
        List<CallSessionEntity> sessions = entityManager
                .createQuery("select s from CallSessionEntity s where s.sessionId = :id", CallSessionEntity.class)
                .setParameter("id", sessionId)
                .getResultList();
        if (sessions.isEmpty()) {
            return 0;
        }
        if (sessions.get(0).isLegalHold()) {
            throw new IllegalStateException(
                    "会话处于法律保全（legal hold），解除保全后才能物理删除：" + sessionId);
        }
        entityManager.createQuery("delete from ViolationEntity v where v.sessionId = :id and v.legalHold = false")
                .setParameter("id", sessionId)
                .executeUpdate();
        entityManager.createQuery("delete from CallSessionEntity s where s.sessionId = :id and s.legalHold = false")
                .setParameter("id", sessionId)
                .executeUpdate();
        log.warn("按客户同意物理删除会话：sessionId={}", sessionId);
        return 1;
    }

    // ------------------------------------------------------------ 阶段 1：匿名化

    private int anonymizeSessions(Instant now, boolean dryRun, String secret) {
        Instant cutoff = now.minus(policy.sessionRetention());
        List<CallSessionEntity> rows = entityManager.createQuery(
                        "select s from CallSessionEntity s where s.deletedAt is null and s.legalHold = false"
                                + " and s.startedAt < :cutoff order by s.startedAt", CallSessionEntity.class)
                .setParameter("cutoff", cutoff)
                .setMaxResults(policy.batchSize())
                .getResultList();
        if (!dryRun) {
            for (CallSessionEntity row : rows) {
                row.anonymize(pseudonymize(row.getAgentId(), secret), truncateToHour(row.getStartedAt()), now);
            }
        }
        return rows.size();
    }

    private int anonymizeViolations(Instant now, boolean dryRun) {
        Instant cutoff = now.minus(policy.violationRetention());
        List<ViolationEntity> rows = entityManager.createQuery(
                        "select v from ViolationEntity v where v.deletedAt is null and v.legalHold = false"
                                + " and v.occurredAt < :cutoff order by v.occurredAt", ViolationEntity.class)
                .setParameter("cutoff", cutoff)
                .setMaxResults(policy.batchSize())
                .getResultList();
        if (!dryRun) {
            for (ViolationEntity row : rows) {
                row.anonymize(truncateToHour(row.getOccurredAt()), now);
            }
        }
        return rows.size();
    }

    private int anonymizeDecisionEvents(Instant now, boolean dryRun, String secret) {
        Instant cutoff = now.minus(policy.decisionEventRetention());
        List<DecisionEventEntity> rows = entityManager.createQuery(
                        "select d from DecisionEventEntity d where d.deletedAt is null and d.legalHold = false"
                                + " and d.occurredAt < :cutoff order by d.occurredAt", DecisionEventEntity.class)
                .setParameter("cutoff", cutoff)
                .setMaxResults(policy.batchSize())
                .getResultList();
        if (!dryRun) {
            for (DecisionEventEntity row : rows) {
                row.anonymize(pseudonymize(row.getSubjectId(), secret),
                        truncateToHour(row.getOccurredAt()), now);
            }
        }
        return rows.size();
    }

    private int anonymizeAuditJobs(Instant now, boolean dryRun) {
        Instant cutoff = now.minus(policy.violationRetention());
        List<AuditJobEntity> rows = entityManager.createQuery(
                        "select a from AuditJobEntity a where a.deletedAt is null and a.legalHold = false"
                                + " and a.submittedAt < :cutoff order by a.submittedAt", AuditJobEntity.class)
                .setParameter("cutoff", cutoff)
                .setMaxResults(policy.batchSize())
                .getResultList();
        if (!dryRun) {
            for (AuditJobEntity row : rows) {
                row.anonymize(truncateToHour(row.getSubmittedAt()), now);
            }
        }
        return rows.size();
    }

    // ------------------------------------------------------------ 阶段 2：物理删除

    private int purge(String entity, Instant cutoff, boolean dryRun) {
        if (dryRun) {
            return entityManager.createQuery(
                            "select count(e) from " + entity + " e where e.deletedAt is not null"
                                    + " and e.legalHold = false and e.deletedAt < :cutoff", Long.class)
                    .setParameter("cutoff", cutoff)
                    .getSingleResult()
                    .intValue();
        }
        return entityManager.createQuery(
                        "delete from " + entity + " e where e.deletedAt is not null"
                                + " and e.legalHold = false and e.deletedAt < :cutoff")
                .setParameter("cutoff", cutoff)
                .executeUpdate();
    }

    // ------------------------------------------------------------ 工具

    /** 时间截断到小时：分钟级精度 + 坐席 + 时长足以重识别，降到小时可显著降低粒度 */
    static Instant truncateToHour(Instant instant) {
        return instant == null ? null : instant.truncatedTo(ChronoUnit.HOURS);
    }

    /**
     * HMAC-SHA256 伪名化。
     *
     * 用 HMAC 而不是裸 SHA-256：手机号/坐席号的取值空间很小，裸哈希可被彩虹表反查。
     */
    static String pseudonymize(String value, String secret) {
        if (value == null || value.isBlank()) {
            return null;
        }
        try {
            Mac mac = Mac.getInstance("HmacSHA256");
            mac.init(new SecretKeySpec(secret.getBytes(StandardCharsets.UTF_8), "HmacSHA256"));
            byte[] digest = mac.doFinal(value.getBytes(StandardCharsets.UTF_8));
            return PSEUDONYM_PREFIX + HexFormat.of().formatHex(digest).substring(0, 32);
        } catch (NoSuchAlgorithmException | java.security.InvalidKeyException e) {
            throw new IllegalStateException("HmacSHA256 not available", e);
        }
    }

    /** 保留期配置（便于测试与文档展示） */
    public RetentionPolicy policy() {
        return policy;
    }

    /** 清理统计 */
    public record RetentionReport(
            boolean dryRun,
            boolean skipped,
            String skipReason,
            int anonymizedSessions,
            int anonymizedViolations,
            int anonymizedDecisionEvents,
            int anonymizedAuditJobs,
            int purgedSessions,
            int purgedViolations,
            int purgedDecisionEvents,
            int purgedAuditJobs
    ) {

        public static RetentionReport skipped(boolean dryRun, String reason) {
            return new RetentionReport(dryRun, true, reason, 0, 0, 0, 0, 0, 0, 0, 0);
        }

        public int anonymizedTotal() {
            return anonymizedSessions + anonymizedViolations + anonymizedDecisionEvents + anonymizedAuditJobs;
        }

        public int purgedTotal() {
            return purgedSessions + purgedViolations + purgedDecisionEvents + purgedAuditJobs;
        }
    }
}
