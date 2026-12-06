package com.aegis.infrastructure.ledger;

import com.aegis.agent.gate.GateDecision;
import com.aegis.domain.decision.AllowDegraded;
import com.aegis.domain.decision.Block;
import com.aegis.domain.decision.DecisionResult;
import com.aegis.domain.decision.Pass;
import com.aegis.domain.decision.RuleHit;
import com.aegis.domain.decision.Severity;
import com.aegis.domain.decision.Warn;
import com.aegis.rule.RuleBaseCatalog;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.MapperFeature;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.SerializationFeature;
import com.fasterxml.jackson.databind.json.JsonMapper;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Instant;
import java.util.Comparator;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.List;
import java.util.Map;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * 决策留痕服务（技术方案 §4.2）
 *
 * 核心承诺：**决策与待投递事件在同一事务内落库**。
 * 因此不存在"判定已返回给调用方、但留痕丢失"的中间态；下游消费由 Outbox 轮询保证最终一致。
 *
 * 幂等：以 decisionId（ULID）为主键，重复 append 直接返回，不重复写 Outbox。
 * 并发下的双重保护：先查 existsById（快路径），仍可能两个线程同时判 false，
 * 此时主键冲突由 catch DataIntegrityViolationException 兜底 —— 冲突说明另一个事务
 * 已经写成功，本调用直接幂等返回。写入在独立事务（REQUIRES_NEW）中执行，
 * 冲突回滚不会污染调用方事务。
 */
@Service
public class DecisionLedgerService {

    private final DecisionEventRepository eventRepository;
    private final DecisionOutboxRepository outboxRepository;
    private final ObjectMapper json;
    private final ObjectMapper canonicalJson;
    private final TransactionTemplate writeTransaction;
    /** 可为 null：轻量装配（单测）不提供规则目录，此时不写内容哈希 */
    private final RuleBaseCatalog ruleBaseCatalog;

    public DecisionLedgerService(
            DecisionEventRepository eventRepository,
            DecisionOutboxRepository outboxRepository,
            ObjectMapper json,
            PlatformTransactionManager transactionManager) {
        this(eventRepository, outboxRepository, json, transactionManager, null);
    }

    /**
     * @param ruleBaseCatalog 用于取“本次判定所用规则版本的内容哈希”（E-3），可为 null
     */
    @org.springframework.beans.factory.annotation.Autowired
    public DecisionLedgerService(
            DecisionEventRepository eventRepository,
            DecisionOutboxRepository outboxRepository,
            ObjectMapper json,
            PlatformTransactionManager transactionManager,
            RuleBaseCatalog ruleBaseCatalog) {
        this.eventRepository = eventRepository;
        this.outboxRepository = outboxRepository;
        this.json = json;
        this.ruleBaseCatalog = ruleBaseCatalog;
        this.writeTransaction = new TransactionTemplate(transactionManager);
        this.writeTransaction.setPropagationBehavior(TransactionTemplate.PROPAGATION_REQUIRES_NEW);
        // 哈希必须稳定：键排序 + 属性排序，避免同一输入因字段顺序不同得到不同 hash
        this.canonicalJson = JsonMapper.builder()
                .enable(MapperFeature.SORT_PROPERTIES_ALPHABETICALLY)
                .enable(SerializationFeature.ORDER_MAP_ENTRIES_BY_KEYS)
                .build();
    }

    /**
     * 追加一条决策留痕
     *
     * @return decisionId
     */
    public String append(GateDecision decision, LedgerContext context) {
        String decisionId = decision.result().decisionId().value();
        if (eventRepository.existsById(decisionId)) {
            return decisionId;
        }
        try {
            writeTransaction.executeWithoutResult(status -> writeDecision(decision, context, decisionId));
            return decisionId;
        } catch (DataIntegrityViolationException e) {
            // 并发重复写入：另一个事务已成功，按幂等处理
            if (eventRepository.existsById(decisionId)) {
                return decisionId;
            }
            throw e;
        }
    }

    private void writeDecision(GateDecision decision, LedgerContext context, String decisionId) {
        String snapshotJson = writeJson(context.snapshot());
        // 命中片段可能含通话原文（事中稽查），落库前统一脱敏
        String hitsJson = writeJson(decision.hits().stream().map(DecisionLedgerService::maskSnippet).toList());
        String ruleIds = decision.hits().stream().map(RuleHit::ruleId).distinct()
                .reduce((a, b) -> a + "," + b).orElse(null);

        eventRepository.save(new DecisionEventEntity(
                decisionId,
                context.tenantId(),
                context.subjectType(),
                context.subjectId(),
                decision.ruleVersion(),
                contentHashOf(decision.ruleVersion()),
                context.stage(),
                resultCode(decision.result()),
                highestSeverity(decision.hits()),
                ruleIds == null ? null : ruleIds.substring(0, Math.min(ruleIds.length(), 256)),
                sha256(canonicalJson(snapshotJson)),
                snapshotJson,
                hitsJson,
                (int) Math.min(context.costMs(), Integer.MAX_VALUE),
                decision.result().decidedAt()));

        outboxRepository.save(new DecisionOutboxEntity(
                decisionId, outboxPayload(decision, context), Instant.now()));
    }

    /**
     * 本次判定所用规则版本的内容哈希（E-3）；没有规则目录或该版本未算哈希时返回 null
     */
    private String contentHashOf(String ruleVersion) {
        return ruleBaseCatalog == null ? null : ruleBaseCatalog.contentHash(ruleVersion).orElse(null);
    }

    /**
     * 命中片段脱敏：超过 12 个字符即截断为"前 8 + … + 后 8"
     *
     * 阈值取 12 是为了保证"任何足够长、可能含客户信息的原话"都不会被完整入库；
     * 短片段（如纯关键词）保留原样，否则审计时无法判断命中上下文。
     */
    private static RuleHit maskSnippet(RuleHit hit) {
        String masked = SnippetMasker.mask(hit.snippet());
        if (masked == null || masked.equals(hit.snippet())) {
            return hit;
        }
        return new RuleHit(hit.ruleId(), hit.severity(), hit.message(), hit.legalBasis(),
                hit.actions(), masked);
    }

    private String outboxPayload(GateDecision decision, LedgerContext context) {
        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("decisionId", decision.result().decisionId().value());
        payload.put("tenantId", context.tenantId());
        payload.put("subjectType", context.subjectType());
        payload.put("subjectId", context.subjectId());
        payload.put("stage", context.stage());
        payload.put("result", resultCode(decision.result()));
        payload.put("ruleVersion", decision.ruleVersion());
        payload.put("ruleIds", decision.hits().stream().map(RuleHit::ruleId).distinct().toList());
        payload.put("occurredAt", decision.result().decidedAt().toString());
        return writeJson(payload);
    }

    private static String resultCode(DecisionResult result) {
        return switch (result) {
            case Pass ignored -> "PASS";
            case Block ignored -> "BLOCK";
            case Warn ignored -> "WARN";
            case AllowDegraded ignored -> "ALLOW_DEGRADED";
        };
    }

    /** 命中里最高的严重程度；无命中返回 null */
    private static String highestSeverity(List<RuleHit> hits) {
        return hits.stream()
                .map(RuleHit::severity)
                .max(Comparator.comparingInt(Enum::ordinal))
                .map(Severity::name)
                .orElse(null);
    }

    private String canonicalJson(String rawJson) {
        try {
            return canonicalJson.writeValueAsString(canonicalJson.readTree(rawJson));
        } catch (JsonProcessingException e) {
            // 快照不可序列化属编程错误，直接失败（不要写入无法复现的留痕）
            throw new IllegalStateException("Failed to canonicalize snapshot", e);
        }
    }

    private String writeJson(Object value) {
        try {
            return json.writeValueAsString(value);
        } catch (JsonProcessingException e) {
            throw new IllegalStateException("Failed to serialize ledger payload", e);
        }
    }

    private static String sha256(String value) {
        try {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            return HexFormat.of().formatHex(digest.digest(value.getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException("SHA-256 not available", e);
        }
    }
}
