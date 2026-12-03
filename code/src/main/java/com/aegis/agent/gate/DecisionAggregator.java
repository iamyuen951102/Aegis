package com.aegis.agent.gate;

import com.aegis.domain.decision.Block;
import com.aegis.domain.decision.DecisionResult;
import com.aegis.domain.decision.Pass;
import com.aegis.domain.decision.RuleHit;
import com.aegis.domain.decision.Severity;
import com.aegis.domain.decision.Warn;
import java.util.List;

/**
 * 命中 -> 策略结论 的聚合规则（纯函数，便于穷举测试）
 *
 * 事前闸门口径：
 * - 任一 BLOCK 命中 -> {@link Block}
 * - 否则任一 HIGH 命中 -> {@link Warn}（转人工确认后再外呼）
 * - 其余（MEDIUM/LOW 或零命中）-> {@link Pass}
 *
 * 说明：MEDIUM/LOW 命中不改变放行结论，但仍由 {@link GateDecision#hits()} 返回，供留痕与质检使用。
 */
public final class DecisionAggregator {

    private DecisionAggregator() {
    }

    public static DecisionResult aggregate(List<RuleHit> hits) {
        if (hits == null || hits.isEmpty()) {
            return Pass.now();
        }
        if (hits.stream().anyMatch(hit -> hit.severity() == Severity.BLOCK)) {
            return Block.now(hits);
        }
        if (hits.stream().anyMatch(hit -> hit.severity() == Severity.HIGH)) {
            return Warn.now(hits);
        }
        return Pass.now();
    }
}
