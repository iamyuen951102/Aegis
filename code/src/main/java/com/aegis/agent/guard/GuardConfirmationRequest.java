package com.aegis.agent.guard;

import com.aegis.domain.decision.RuleHit;
import java.util.List;
import java.util.Objects;

/**
 * 二次确认请求（一次稽查帧一次调用）
 *
 * @param sessionId  会话
 * @param windowText 滑动窗口快照（模型判断语境所需的上下文）
 * @param hits       规则命中（作为"候选违规"，避免模型自由发挥）
 */
public record GuardConfirmationRequest(String sessionId, String windowText, List<RuleHit> hits) {

    public GuardConfirmationRequest {
        Objects.requireNonNull(sessionId, "sessionId cannot be null");
        Objects.requireNonNull(windowText, "windowText cannot be null");
        Objects.requireNonNull(hits, "hits cannot be null");
        hits = List.copyOf(hits);
    }
}
