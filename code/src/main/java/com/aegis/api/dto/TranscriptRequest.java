package com.aegis.api.dto;

import com.aegis.domain.model.Speaker;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;

/**
 * POST /api/v1/sessions/{sessionId}/transcript 请求
 *
 * @param speaker 说话人；缺省视为 UNKNOWN（DRL 目前用文本启发式做语境排除，不依赖该字段）
 * @param text    本帧转写文本
 */
public record TranscriptRequest(
        Speaker speaker,

        @NotBlank(message = "text is required")
        @Size(max = 2000, message = "text too long")
        String text) {
}
