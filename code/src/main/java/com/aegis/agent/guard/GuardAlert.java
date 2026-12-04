package com.aegis.agent.guard;

import com.aegis.domain.decision.Action;
import com.aegis.domain.decision.Severity;
import com.aegis.domain.model.Speaker;
import java.util.List;
import java.util.Objects;

/**
 * 一条事中告警（推送单元）
 *
 * 与 {@code RuleHit} 的区别：RuleHit 是"规则命中了"，GuardAlert 是"要对人喊话了"——
 * 带上说话人、窗口序号与窗口原文，SSE 推送侧无需再回查上下文。
 *
 * @param ruleId     规则
 * @param severity   严重度
 * @param message    给坐席看的提示
 * @param legalBasis 法律依据（可为 null）
 * @param actions    该规则要求的处置动作
 * @param speaker    说话人（谁说的这句话）
 * @param windowSeq  窗口序号（同一会话内递增，用于幂等与排序）
 * @param snippet    窗口原文（已由规则层截取；持久化前仍需脱敏）
 */
public record GuardAlert(
        String ruleId,
        Severity severity,
        String message,
        String legalBasis,
        List<Action> actions,
        Speaker speaker,
        long windowSeq,
        String snippet) {

    public GuardAlert {
        Objects.requireNonNull(ruleId, "ruleId cannot be null");
        Objects.requireNonNull(severity, "severity cannot be null");
        Objects.requireNonNull(message, "message cannot be null");
        Objects.requireNonNull(actions, "actions cannot be null");
        speaker = speaker == null ? Speaker.UNKNOWN : speaker;
        actions = List.copyOf(actions);
    }
}
