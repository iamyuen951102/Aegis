package com.aegis.api.dto;

import jakarta.validation.constraints.NotEmpty;
import jakarta.validation.constraints.Size;
import java.util.List;

/**
 * 黑名单增删请求（管理端）
 *
 * @param subjects 名单主体，格式为 {@code case:<caseId>} / {@code name:<姓名>} / {@code phone:<号码>}
 * @param operator 操作人（质检员/法务/运营/项目经理），用于审计日志
 */
public record BlacklistMutationRequest(
        @NotEmpty(message = "subjects cannot be empty")
        @Size(max = 1000, message = "at most 1000 subjects per request")
        List<@Size(max = 128, message = "subject too long") String> subjects,

        @Size(max = 64, message = "operator too long")
        String operator
) {
}
