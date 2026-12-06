package com.aegis.api.dto;

import com.aegis.domain.model.Speaker;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;

/**
 * POST /api/v1/sessions/{sessionId}/transcript 请求
 *
 * @param speaker    说话人；缺省视为 UNKNOWN（DRL 目前用文本启发式做语境排除，不依赖该字段）
 * @param text       本帧转写文本
 * @param confidence 上游转写置信度（0~1）；缺省表示上游没有提供
 * @param language   上游识别到的语种（如 zh-CN）；缺省表示未知
 *
 * confidence/language 的语义（L-2/L-4）：**不阻断通话**，但低于阈值或非普通话时
 * 会把会话标记为 DEGRADED，结束后自动补一次离线质检。
 * 静默放行才是真正的风险：坐席含糊其辞或说方言时，实时规则会"看起来通过"。
 */
public record TranscriptRequest(
        Speaker speaker,

        @NotBlank(message = "text is required")
        @Size(max = 2000, message = "text too long")
        String text,

        Double confidence,

        @Size(max = 16, message = "language tag too long")
        String language) {

    /** 兼容旧调用（不带置信度/语种） */
    public TranscriptRequest(Speaker speaker, String text) {
        this(speaker, text, null, null);
    }
}
