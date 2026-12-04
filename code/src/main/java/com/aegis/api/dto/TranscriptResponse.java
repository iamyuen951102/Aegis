package com.aegis.api.dto;

import com.aegis.infrastructure.matcher.MatchResult;
import com.aegis.infrastructure.session.SessionManager;
import java.util.List;

/**
 * POST /api/v1/sessions/{sessionId}/transcript 响应
 *
 * 三层口径与 {@code GuardDecision} 对齐，但**每个字段的用途不同，不要混用**：
 * - {@code alerts}：本次真正推送/落库的告警（已去重，SSE 里也是这一批）；
 * - {@code hitRuleIds}：本帧规则全量命中（含被去重/被 LLM 否决的），审计用；
 * - {@code hotwordHits}：禁语词位置，仅高亮，不代表违规。
 */
public record TranscriptResponse(
        String sessionId,
        String ruleVersion,
        long windowSeq,
        String confirmation,
        List<AlertEvent> alerts,
        List<String> hitRuleIds,
        List<HotwordView> hotwordHits,
        List<String> actions,
        long costMs) {

    /** 禁语词定位（字符下标，对应窗口快照文本） */
    public record HotwordView(String pattern, int startPos, int endPos) {

        static HotwordView from(MatchResult match) {
            return new HotwordView(match.pattern(), match.startPos(), match.endPos());
        }
    }

    public static TranscriptResponse from(SessionManager.TranscriptOutcome outcome) {
        return new TranscriptResponse(
                outcome.decision().sessionId(),
                outcome.decision().ruleVersion(),
                outcome.decision().windowSeq(),
                outcome.decision().confirmation().name(),
                outcome.published().stream().map(AlertEvent::from).toList(),
                outcome.decision().hits().stream().map(hit -> hit.ruleId()).distinct().toList(),
                outcome.decision().hotwordHits().stream().map(HotwordView::from).toList(),
                outcome.decision().actions().stream().map(Enum::name).toList(),
                outcome.decision().costMs());
    }
}
