package com.aegis.infrastructure.retention;

import jakarta.persistence.EntityManager;
import jakarta.persistence.PersistenceContext;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Instant;
import java.util.HexFormat;
import java.util.List;
import java.util.Objects;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * 法律保全（C-6）：把会话标记为"争议/申诉/调查中"，清理任务必须跳过。
 *
 * 为什么要持久化审计：保全决定了证据能否被删除，属于高影响操作。
 * 只在应用日志里留痕，日志轮转后就查不到"谁在什么时候解除了保全"。
 * 因此每次开/关都写一条 `decision_event`（stage=ADMIN），与业务判定共用同一账本语义（只追加）。
 */
@Service
public class LegalHoldService {

    private static final Logger log = LoggerFactory.getLogger(LegalHoldService.class);

    static final String STAGE_ADMIN = "ADMIN";
    static final String SUBJECT_TYPE_SESSION = "SESSION";
    static final String RESULT_ON = "LEGAL_HOLD_ON";
    static final String RESULT_OFF = "LEGAL_HOLD_OFF";

    @PersistenceContext
    private EntityManager entityManager;

    /**
     * 开/关保全。
     *
     * @param sessionId 会话 ID
     * @param hold      true = 保全（禁止清理）；false = 解除
     * @param operator  操作者（服务端认证主体，见 TenantAccessGuard#currentOperator）
     * @return true = 状态发生变化；false = 已是目标状态（幂等）
     * @throws IllegalStateException 会话不存在
     */
    @Transactional
    public boolean setLegalHold(String sessionId, boolean hold, String operator) {
        Objects.requireNonNull(sessionId, "sessionId cannot be null");
        List<com.aegis.infrastructure.session.CallSessionEntity> rows = entityManager.createQuery(
                        "select s from CallSessionEntity s where s.sessionId = :id",
                        com.aegis.infrastructure.session.CallSessionEntity.class)
                .setParameter("id", sessionId)
                .getResultList();
        if (rows.isEmpty()) {
            throw new IllegalStateException("会话不存在: " + sessionId);
        }
        var entity = rows.get(0);
        if (entity.isLegalHold() == hold) {
            return false;
        }
        entity.setLegalHold(hold);
        recordAudit(sessionId, hold, operator);
        log.warn("法律保全变更：sessionId={} hold={} operator={}", sessionId, hold, operator);
        return true;
    }

    private void recordAudit(String sessionId, boolean hold, String operator) {
        var event = new com.aegis.infrastructure.ledger.DecisionEventEntity(
                com.aegis.domain.model.DecisionId.generate().value(),
                "system",
                SUBJECT_TYPE_SESSION,
                sessionId,
                "admin",
                null,
                STAGE_ADMIN,
                hold ? RESULT_ON : RESULT_OFF,
                null,
                null,
                sha256(sessionId),
                "{\"operator\":\"" + sanitize(operator) + "\"}",
                "[]",
                0,
                Instant.now());
        entityManager.persist(event);
    }

    private static String sha256(String value) {
        try {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            return HexFormat.of().formatHex(digest.digest(value.getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException("SHA-256 not available", e);
        }
    }

    /** 操作者名称可能来自配置，写进 JSON 前去掉引号与控制字符，避免拼出坏 JSON */
    private static String sanitize(String operator) {
        if (operator == null || operator.isBlank()) {
            return "anonymous(unverified)";
        }
        return operator.replace("\\", "_").replace("\"", "'").replaceAll("[\\r\\n\\t]", " ").trim();
    }
}
