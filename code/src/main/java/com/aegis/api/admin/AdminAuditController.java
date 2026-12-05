package com.aegis.api.admin;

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
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * 受控回放（ADMIN）
 *
 * 与业务质检（/api/v1/audit）分开：业务方只能使用服务端当前版本，
 * 显式指定任意**已注册**版本必须走这里，并由 URL 规则要求 ADMIN 角色（H-04 返工）。
 */
@RestController
@RequestMapping("/api/v1/admin/audit")
@Tag(name = "质检回放", description = "管理员指定规则版本的受控回放")
public class AdminAuditController {

    private final AuditService auditService;
    private final TenantAccessGuard tenantAccessGuard;

    public AdminAuditController(AuditService auditService, TenantAccessGuard tenantAccessGuard) {
        this.auditService = auditService;
        this.tenantAccessGuard = tenantAccessGuard;
    }

    @PostMapping("/replay")
    @Operation(summary = "受控回放", description = "允许指定已注册版本；要求 ADMIN 角色与租户边界")
    public ResponseEntity<AuditJobResponse> replay(@Valid @RequestBody AuditSubmitRequest request) {
        tenantAccessGuard.verifyTenant(request.tenantId());
        AuditJob job = auditService.submitReplay(request.toCommand());
        return ResponseEntity.status(HttpStatus.ACCEPTED).body(AuditJobResponse.from(job));
    }
}
