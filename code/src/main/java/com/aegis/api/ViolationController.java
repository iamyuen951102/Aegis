package com.aegis.api;

import com.aegis.api.dto.ViolationPage;
import com.aegis.api.dto.ViolationView;
import com.aegis.infrastructure.violation.ViolationEntity;
import com.aegis.infrastructure.violation.ViolationService;
import com.aegis.security.TenantAccessGuard;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;
import java.time.Instant;
import java.util.List;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Sort;
import org.springframework.format.annotation.DateTimeFormat;
import org.springframework.http.HttpStatus;
import org.springframework.validation.annotation.Validated;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ResponseStatusException;

/**
 * 违规/审计查询（M-08 返工）
 *
 * 授权：租户边界由 TenantAccessGuard 校验（凭证范围）；单条查询按记录所属租户校验，
 * 防止用 ID 跨租户探测。返回字段默认脱敏（snippet 已在落库前掩码），并记录访问日志。
 *
 * 分页上限 100：审计页面一次拉太多既慢又容易把敏感数据放大到前端日志。
 */
@RestController
@RequestMapping("/api/v1/violations")
@Validated
@Tag(name = "违规查询", description = "按 ID / 租户 + 时间范围检索违规记录（脱敏）")
public class ViolationController {

    private static final Logger log = LoggerFactory.getLogger(ViolationController.class);

    private final ViolationService violationService;
    private final TenantAccessGuard tenantAccessGuard;

    public ViolationController(ViolationService violationService, TenantAccessGuard tenantAccessGuard) {
        this.violationService = violationService;
        this.tenantAccessGuard = tenantAccessGuard;
    }

    @GetMapping("/{violationId}")
    @Operation(summary = "按 ID 查询违规", description = "返回脱敏后的单条记录；不存在 404，跨租户 403")
    public ViolationView find(@PathVariable String violationId) {
        ViolationEntity entity = violationService.find(violationId)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "violation not found"));
        tenantAccessGuard.verifyTenant(entity.getTenantId());
        log.info("违规记录查询：violationId={} tenant={} operator={}",
                violationId, entity.getTenantId(), tenantAccessGuard.currentOperator(null));
        return ViolationView.from(entity);
    }

    @GetMapping
    @Operation(summary = "按租户检索违规", description = "可选 caseId 与时间范围；按时间倒序分页（size<=100）")
    public ViolationPage search(
            @RequestParam @NotBlank(message = "tenantId is required")
            @Size(max = 64, message = "tenantId too long") String tenantId,
            @RequestParam(required = false) @Size(max = 64, message = "caseId too long") String caseId,
            @RequestParam(required = false)
            @DateTimeFormat(iso = DateTimeFormat.ISO.DATE_TIME) Instant from,
            @RequestParam(required = false)
            @DateTimeFormat(iso = DateTimeFormat.ISO.DATE_TIME) Instant to,
            @RequestParam(defaultValue = "0") @Min(value = 0, message = "page must be >= 0") int page,
            @RequestParam(defaultValue = "20") @Min(value = 1, message = "size must be >= 1")
            @Max(value = 100, message = "size must be <= 100") int size) {

        tenantAccessGuard.verifyTenant(tenantId);
        if (from != null && to != null && from.isAfter(to)) {
            throw new IllegalArgumentException("from must not be after to");
        }
        // 时间倒序 + ID 倒序保证同一时刻的记录顺序稳定
        Sort sort = Sort.by(Sort.Direction.DESC, "occurredAt")
                .and(Sort.by(Sort.Direction.DESC, "violationId"));
        Page<ViolationEntity> result = violationService.search(
                tenantId, caseId, from, to, PageRequest.of(page, size, sort));
        List<ViolationView> items = result.getContent().stream().map(ViolationView::from).toList();
        log.info("违规检索：tenant={} case={} from={} to={} page={} size={} hits={} operator={}",
                tenantId, caseId, from, to, page, size, result.getTotalElements(),
                tenantAccessGuard.currentOperator(null));
        return new ViolationPage(items, result.getTotalElements(), page, size);
    }
}
