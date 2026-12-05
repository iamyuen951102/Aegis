package com.aegis.api.dto;

import com.aegis.infrastructure.violation.ViolationEntity;
import java.time.Instant;
import java.util.Arrays;
import java.util.List;

/**
 * 违规查询视图（默认脱敏、最小字段）
 *
 * {@code snippet} 在落库前已按 SnippetMasker 脱敏（8 + … + 8），这里不再返回原文。
 * 字段不含输入快照、不在响应里回显其他租户数据。
 */
public record ViolationView(
        String violationId,
        String tenantId,
        String caseId,
        String sessionId,
        String ruleId,
        String severity,
        String message,
        String legalBasis,
        List<String> actions,
        String speaker,
        long windowSeq,
        String snippet,
        Instant occurredAt) {

    public static ViolationView from(ViolationEntity entity) {
        List<String> actions = entity.getActions() == null || entity.getActions().isBlank()
                ? List.of()
                : Arrays.stream(entity.getActions().split(",")).map(String::trim).filter(s -> !s.isEmpty()).toList();
        return new ViolationView(
                entity.getViolationId(),
                entity.getTenantId(),
                entity.getCaseId(),
                entity.getSessionId(),
                entity.getRuleId(),
                entity.getSeverity(),
                entity.getMessage(),
                entity.getLegalBasis(),
                actions,
                entity.getSpeaker(),
                entity.getWindowSeq(),
                entity.getSnippet(),
                entity.getOccurredAt());
    }
}
