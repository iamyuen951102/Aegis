package com.aegis.api.admin;

import com.aegis.infrastructure.review.DecisionReviewEntity;
import com.aegis.infrastructure.review.DecisionReviewService;
import com.aegis.security.TenantAccessGuard;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import java.time.Instant;
import java.util.List;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ResponseStatusException;

/**
 * 误判复核接口（M-3）
 *
 * 只追加：复核不会改写原判定。调用方拿到的"生效结论"由查询侧组合
 * （原判 + 最近一次复核），审计仍能看到原始判定与规则版本（可复现）。
 *
 * 权限：ADMIN。AUDITOR 角色尚未实现（决策 A-2 延后），因此当前不开放给质检员身份。
 */
@RestController
@RequestMapping("/api/v1/admin/reviews")
@Tag(name = "误判复核", description = "人工复核结论（只追加，不覆盖原判）")
public class DecisionReviewController {

    private final DecisionReviewService service;
    private final TenantAccessGuard tenantAccessGuard;

    public DecisionReviewController(DecisionReviewService service, TenantAccessGuard tenantAccessGuard) {
        this.service = service;
        this.tenantAccessGuard = tenantAccessGuard;
    }

    @PostMapping
    @Operation(summary = "提交复核结论", description = "需 ADMIN；结论 CONFIRMED 维持原判 / OVERTURNED 判定为误判")
    public ResponseEntity<ReviewView> append(@Valid @RequestBody AppendRequest request) {
        tenantAccessGuard.verifyTenant(request.tenantId());
        tenantAccessGuard.requireAdmin();
        try {
            DecisionReviewEntity saved = service.append(
                    request.tenantId(),
                    request.sessionId(),
                    request.targetType(),
                    request.targetId(),
                    request.conclusion(),
                    request.reason(),
                    tenantAccessGuard.currentOperator(null));
            return ResponseEntity.status(HttpStatus.CREATED).body(ReviewView.from(saved));
        } catch (IllegalArgumentException e) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, e.getMessage());
        }
    }

    @GetMapping
    @Operation(summary = "查询会话的复核记录", description = "按时间倒序；需 ADMIN")
    public List<ReviewView> list(@RequestParam("sessionId") String sessionId) {
        tenantAccessGuard.requireAdmin();
        return service.findBySession(sessionId).stream().map(ReviewView::from).toList();
    }

    /**
     * 复核请求体
     *
     * @param targetType VIOLATION / DECISION
     * @param conclusion CONFIRMED / OVERTURNED
     */
    public record AppendRequest(
            @NotBlank String tenantId,
            @NotBlank String sessionId,
            @NotBlank String targetType,
            @NotBlank String targetId,
            @NotBlank String conclusion,
            String reason
    ) {
    }

    /**
     * 复核记录视图
     *
     * @param reviewedAt 提交时间
     */
    public record ReviewView(
            String reviewId,
            String tenantId,
            String sessionId,
            String targetType,
            String targetId,
            String conclusion,
            String reviewer,
            String reason,
            Instant reviewedAt
    ) {
        static ReviewView from(DecisionReviewEntity entity) {
            return new ReviewView(entity.getReviewId(), entity.getTenantId(), entity.getSessionId(),
                    entity.getTargetType(), entity.getTargetId(), entity.getConclusion(),
                    entity.getReviewer(), entity.getReason(), entity.getReviewedAt());
        }
    }
}
