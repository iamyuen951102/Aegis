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
 * 说明：
 * 1. MEDIUM/LOW 命中不改变放行结论，但不会丢失——由 {@link GateDecision#hits()} 全量携带，
 *    API 层照常返回。这是有意取舍：{@code Pass} 只表达"无阻断风险"，不承载证据。
 * 2. 先筛出 BLOCK/HIGH 再构造结论，保证不会把空集合传给 Block/Warn（二者要求 hits 非空）。
 */
public final class DecisionAggregator {

    private DecisionAggregator() {
    }

    public static DecisionResult aggregate(List<RuleHit> hits) {
        if (hits == null || hits.isEmpty()) {
            return Pass.now();
        }
        boolean hasBlock = hits.stream().anyMatch(hit -> hit.severity() == Severity.BLOCK);
        if (hasBlock) {
            return Block.now(hits);
        }
        boolean hasHigh = hits.stream().anyMatch(hit -> hit.severity() == Severity.HIGH);
        if (hasHigh) {
            return Warn.now(hits);
        }
        return Pass.now();
    }
}
