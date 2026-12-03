package com.aegis.agent.gate;

import com.aegis.domain.decision.DecisionResult;
import com.aegis.domain.decision.RuleHit;
import com.aegis.rule.RuleExecutionService;
import com.aegis.rule.TenantGrayRouter;
import com.aegis.rule.fact.PrecheckFact;
import java.util.List;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

/**
 * 事前闸门 Agent
 *
 * 职责：输入校验后的命令 -> 规则判定 -> 策略结论（不做 RPC/LLM 调用，保持 ≤50ms 预算）
 *
 * 版本选择优先级：
 * 1. 请求携带的 {@code requestedRuleVersion}（会话已固化，保证整通电话口径一致）
 * 2. 租户灰度路由结果
 * 3. {@code aegis.rule-engine.version}（全量默认版本）
 *
 * 未知版本不会回退默认版本，而是直接失败（见 RuleBaseCatalog#require），避免静默换口径。
 */
@Component
public class GateAgent {

    private final RuleExecutionService ruleExecutionService;
    private final TenantGrayRouter grayRouter;
    private final String activeVersion;
    private final String grayVersion;

    public GateAgent(
            RuleExecutionService ruleExecutionService,
            TenantGrayRouter grayRouter,
            @Value("${aegis.rule-engine.version:2.3.0}") String activeVersion,
            @Value("${aegis.rule-engine.gray-version:}") String grayVersion) {
        this.ruleExecutionService = ruleExecutionService;
        this.grayRouter = grayRouter;
        this.activeVersion = activeVersion;
        this.grayVersion = grayVersion == null || grayVersion.isBlank() ? null : grayVersion.trim();
    }

    public GateDecision precheck(PrecheckCommand command) {
        String version = resolveVersion(command.tenantId(), command.requestedRuleVersion());
        PrecheckFact fact = new PrecheckFact(
                command.tenantId(),
                command.caseId(),
                command.agentId(),
                command.localHour(),
                command.todayCallCount(),
                command.inBlacklist());

        List<RuleHit> hits = ruleExecutionService.evaluate(version, fact);
        DecisionResult result = DecisionAggregator.aggregate(hits);
        return new GateDecision(result, hits, version);
    }

    /** 会话固化版本优先，其次租户灰度，最后全量默认版本 */
    public String resolveVersion(String tenantId, String requestedRuleVersion) {
        if (requestedRuleVersion != null && !requestedRuleVersion.isBlank()) {
            return requestedRuleVersion.trim();
        }
        return grayRouter.resolve(tenantId, activeVersion, grayVersion);
    }
}
