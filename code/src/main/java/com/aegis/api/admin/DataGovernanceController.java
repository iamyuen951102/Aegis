package com.aegis.api.admin;

import com.aegis.infrastructure.retention.LegalHoldService;
import com.aegis.infrastructure.retention.RetentionService;
import com.aegis.security.TenantAccessGuard;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ResponseStatusException;

/**
 * 数据治理管理接口（C-6 法律保全 + C-2 客户同意删除）
 *
 * 权限：ADMIN（`TenantAccessGuard#requireAdmin`）。这两个操作都可能"删掉不该删的东西"，
 * 因此不做成普通业务接口，也不提供批量入口。
 */
@RestController
@RequestMapping("/api/v1/admin")
@Tag(name = "数据治理", description = "法律保全与按客户同意的物理删除")
public class DataGovernanceController {

    private final ObjectProvider<LegalHoldService> legalHoldProvider;
    private final ObjectProvider<RetentionService> retentionProvider;
    private final TenantAccessGuard tenantAccessGuard;

    public DataGovernanceController(ObjectProvider<LegalHoldService> legalHoldProvider,
                                    ObjectProvider<RetentionService> retentionProvider,
                                    TenantAccessGuard tenantAccessGuard) {
        this.legalHoldProvider = legalHoldProvider;
        this.retentionProvider = retentionProvider;
        this.tenantAccessGuard = tenantAccessGuard;
    }

    @PutMapping("/legal-hold/{sessionId}")
    @Operation(summary = "开启法律保全", description = "争议/申诉/调查期间禁止清理任务删除该会话；需 ADMIN")
    public ResponseEntity<Void> hold(@PathVariable String sessionId) {
        tenantAccessGuard.requireAdmin();
        LegalHoldService service = legalHoldProvider.getIfAvailable();
        if (service == null) {
            throw new ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE, "legal hold capability unavailable");
        }
        return toggle(service, sessionId, true);
    }

    @DeleteMapping("/legal-hold/{sessionId}")
    @Operation(summary = "解除法律保全", description = "解除后该会话重新受保留期约束；需 ADMIN")
    public ResponseEntity<Void> release(@PathVariable String sessionId) {
        tenantAccessGuard.requireAdmin();
        LegalHoldService service = legalHoldProvider.getIfAvailable();
        if (service == null) {
            throw new ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE, "legal hold capability unavailable");
        }
        return toggle(service, sessionId, false);
    }

    @DeleteMapping("/sessions/{sessionId}")
    @Operation(summary = "按客户同意物理删除会话",
            description = "不可恢复；会话处于法律保全时拒绝（409）。需 ADMIN")
    public ResponseEntity<Void> purge(@PathVariable String sessionId) {
        tenantAccessGuard.requireAdmin();
        RetentionService service = retentionProvider.getIfAvailable();
        if (service == null) {
            throw new ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE, "retention capability unavailable");
        }
        try {
            int deleted = service.purgeSessionNow(sessionId);
            return deleted == 0 ? ResponseEntity.notFound().build() : ResponseEntity.noContent().build();
        } catch (IllegalStateException e) {
            // 一般法律保全 -> 409；错误信息不回显内部细节以外的内容
            throw new ResponseStatusException(HttpStatus.CONFLICT, e.getMessage());
        }
    }

    private ResponseEntity<Void> toggle(LegalHoldService service, String sessionId, boolean hold) {
        String operator = tenantAccessGuard.currentOperator("admin-api");
        try {
            service.setLegalHold(sessionId, hold, operator);
            return ResponseEntity.noContent().build();
        } catch (IllegalStateException e) {
            throw new ResponseStatusException(HttpStatus.NOT_FOUND, e.getMessage());
        }
    }
}
