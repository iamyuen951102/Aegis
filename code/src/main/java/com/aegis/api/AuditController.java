package com.aegis.api;

import com.aegis.agent.audit.AuditJob;
import com.aegis.agent.audit.AuditService;
import com.aegis.api.dto.AuditJobResponse;
import com.aegis.api.dto.AuditSubmitRequest;
import com.aegis.security.TenantAccessGuard;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ResponseStatusException;

/**
 * 事后质检接口
 *
 * 提交是**异步**的（202 + jobId）：一批 500 通电话的质检可能持续数秒，
 * 同步接口会把调用方（通常是离线任务）挂死。查询接口返回不可变快照，
 * 可直接用于报告落盘/前端轮询。
 *
 * 报告落 {@code audit_job}：本实例优先读热缓存，否则读库（重启/多实例可查）；
 * 执行仍在本实例虚拟线程上，不保证任务跨实例迁移。
 * 业务提交不允许自选版本；指定任意已注册版本请用 {@code /api/v1/admin/audit/replay}（ADMIN）。
 */
@RestController
@RequestMapping("/api/v1/audit")
@Tag(name = "Audit", description = "事后质检：批量规则扫描与审计报告")
public class AuditController {

    private final AuditService auditService;
    private final TenantAccessGuard tenantAccessGuard;

    public AuditController(AuditService auditService, TenantAccessGuard tenantAccessGuard) {
        this.auditService = auditService;
        this.tenantAccessGuard = tenantAccessGuard;
    }

    @PostMapping
    @Operation(summary = "提交批量质检", description = "异步执行，返回 jobId；用 GET /audit/{jobId} 轮询结果")
    public ResponseEntity<AuditJobResponse> submit(@Valid @RequestBody AuditSubmitRequest request) {
        tenantAccessGuard.verifyTenant(request.tenantId());
        AuditJob job = auditService.submit(request.toCommand());
        return ResponseEntity.status(HttpStatus.ACCEPTED).body(AuditJobResponse.from(job));
    }

    @GetMapping("/{jobId}")
    @Operation(summary = "查询质检报告", description = "PENDING/RUNNING 时 results 可能不完整；COMPLETED 后稳定")
    public AuditJobResponse find(@PathVariable String jobId) {
        AuditJob job = auditService.find(jobId)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "audit job not found"));
        tenantAccessGuard.verifyTenant(job.tenantId());
        return AuditJobResponse.from(job);
    }
}
