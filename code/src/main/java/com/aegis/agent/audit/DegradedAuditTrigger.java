package com.aegis.agent.audit;

import com.aegis.infrastructure.idempotency.IdempotencyService;
import java.util.List;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.stereotype.Component;

/**
 * 降级会话的自动补质检（B-7 场景 3/4）
 *
 * 背景：上游转写不可用或积压超容量时，决策选择"放行 + 标记 DEGRADED"而不是阻断通话
 * （追溯优先）。但"放行"不能等于"不管"，否则这通电话的违规永远不会被发现。
 * 因此在会话结束时自动补一次离线质检，把实时层的缺口补上。
 *
 * 幂等：按 `(租户, 会话, 规则版本)` 去重。会话结束可能被重试/并发触发，
 * 没有去重就会重复提交质检，白烧算力还会让 audit_job 里出现重复报告。
 * 去重依赖 H-5 的幂等设施；没有 Redis 时降级为"不做去重但只尝试一次"，
 * 并明确记录日志，而不是假装已经去重。
 */
@Component
public class DegradedAuditTrigger {

    private static final Logger log = LoggerFactory.getLogger(DegradedAuditTrigger.class);

    private final ObjectProvider<AuditService> auditService;
    private final ObjectProvider<IdempotencyService> idempotency;

    public DegradedAuditTrigger(ObjectProvider<AuditService> auditService,
                                ObjectProvider<IdempotencyService> idempotency) {
        this.auditService = auditService;
        this.idempotency = idempotency;
    }

    /**
     * 会话结束且处于降级状态时调用
     *
     * 任何异常都不得冒泡：会话结束是主流程，补质检失败不能把"结束"变成 500。
     *
     * @param reason 降级原因（仅用于日志）
     * @return true = 本次真的提交了质检；false = 跳过（已提交过/能力缺失/失败）
     */
    public boolean onDegradedSessionEnded(String tenantId, String sessionId, String ruleVersion, String reason) {
        AuditService audit = auditService.getIfAvailable();
        if (audit == null) {
            log.warn("降级会话未补质检：质检能力未装配 tenant={} session={} reason={}",
                    tenantId, sessionId, reason);
            return false;
        }
        String key = "degraded-audit:" + tenantId + ":" + sessionId + ":" + ruleVersion;
        IdempotencyService dedupe = idempotency.getIfAvailable();
        if (dedupe == null) {
            log.warn("降级会话补质检未去重（幂等存储未装配）：tenant={} session={}", tenantId, sessionId);
        } else {
            try {
                if (dedupe.begin(key).isPresent()) {
                    log.debug("降级会话已提交过质检，跳过：session={}", sessionId);
                    return false;
                }
            } catch (IdempotencyService.IdempotencyUnavailableException e) {
                // 判不了重就不提交：重复质检会污染 audit_job，且事后可人工补
                log.error("幂等存储不可用，降级会话补质检跳过：session={}", sessionId);
                return false;
            }
        }
        try {
            audit.submit(new AuditRequest(tenantId,
                    List.of(new AuditSessionInput(sessionId, null, null, 0, "COMPLETED")),
                    ruleVersion));
            if (dedupe != null) {
                dedupe.complete(key, 202, "application/json", new byte[0]);
            }
            log.info("降级会话已自动提交质检：tenant={} session={} ruleVersion={}",
                    tenantId, sessionId, ruleVersion);
            return true;
        } catch (RuntimeException e) {
            if (dedupe != null) {
                dedupe.abort(key);
            }
            log.error("降级会话补质检失败（不影响会话结束）：session={}", sessionId, e);
            return false;
        }
    }
}
