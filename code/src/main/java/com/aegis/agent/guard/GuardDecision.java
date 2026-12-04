package com.aegis.agent.guard;

import com.aegis.domain.decision.Action;
import com.aegis.domain.decision.RuleHit;
import com.aegis.domain.decision.Severity;
import com.aegis.infrastructure.matcher.MatchResult;
import java.util.List;
import java.util.Objects;

/**
 * 事中稽查结论
 *
 * 三层信息，缺一不可：
 * 1. {@code hits}：规则全量命中 —— **审计口径**。即使被 LLM 否决也不会从这里消失，
 *    否则"为什么没告警"将无法回溯；
 * 2. {@code alerts}：本次要推送的告警 —— **处置口径**（LLM 否决的中等严重度不在此列）；
 * 3. {@code hotwordHits}：禁语词在窗口内的位置 —— **定位口径**，只做前端高亮，
 *    不代表违规（真正的判定在 hits）。
 *
 * @param sessionId      会话
 * @param windowSeq      窗口序号
 * @param ruleVersion    本次使用的规则版本（会话固化口径）
 * @param hits           规则全量命中
 * @param alerts         待推送告警（按严重度降序）
 * @param hotwordHits    禁语词命中位置（AC 自动机，仅供高亮）
 * @param actions        聚合处置动作（按告警顺序去重）
 * @param highestSeverity 最高严重度（无告警为 null）
 * @param confirmation   LLM 二次确认的实际状态
 * @param costMs         本帧稽查耗时（毫秒）
 */
public record GuardDecision(
        String sessionId,
        long windowSeq,
        String ruleVersion,
        List<RuleHit> hits,
        List<GuardAlert> alerts,
        List<MatchResult> hotwordHits,
        List<Action> actions,
        Severity highestSeverity,
        ConfirmationStatus confirmation,
        long costMs) {

    public GuardDecision {
        Objects.requireNonNull(sessionId, "sessionId cannot be null");
        Objects.requireNonNull(ruleVersion, "ruleVersion cannot be null");
        Objects.requireNonNull(confirmation, "confirmation cannot be null");
        hits = List.copyOf(hits);
        alerts = List.copyOf(alerts);
        hotwordHits = List.copyOf(hotwordHits);
        actions = List.copyOf(actions);
        if (costMs < 0) {
            throw new IllegalArgumentException("costMs cannot be negative");
        }
    }

    /** 本帧是否需要推送告警 */
    public boolean hasAlerts() {
        return !alerts.isEmpty();
    }
}
