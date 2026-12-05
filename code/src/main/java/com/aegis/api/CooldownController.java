package com.aegis.api;

import com.aegis.infrastructure.limiter.CallCooldown;
import com.aegis.security.TenantAccessGuard;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ResponseStatusException;

/**
 * 同号码冷却的预约释放（M-05 返工）
 *
 * precheck 通过时会先占位（reservation），避免同一号码被并发重拨。
 * 若这次呼叫最终没有发起（下游拒绝/网络失败/坐席取消），调用方应调用本接口释放占位，
 * 否则只能等 {@code phone.min-interval-minutes} 自然到期。
 *
 * 无 Redis 能力时返回 503，不假装释放成功；存储故障时同样 503（占位保守保留）。
 */
@RestController
@RequestMapping("/api/v1/cooldown")
@Tag(name = "呼叫冷却", description = "释放因呼叫未发起而占用的同号码冷却")
public class CooldownController {

    private final ObjectProvider<CallCooldown> cooldownProvider;
    private final TenantAccessGuard tenantAccessGuard;

    public CooldownController(ObjectProvider<CallCooldown> cooldownProvider,
                              TenantAccessGuard tenantAccessGuard) {
        this.cooldownProvider = cooldownProvider;
        this.tenantAccessGuard = tenantAccessGuard;
    }

    @DeleteMapping("/{tenantId}")
    @Operation(summary = "释放冷却占位", description = "呼叫未真正发起时调用；成功返回 204")
    public ResponseEntity<Void> release(@PathVariable String tenantId,
                                        @RequestParam("phone") String phone) {
        tenantAccessGuard.verifyTenant(tenantId);
        CallCooldown cooldown = cooldownProvider.getIfAvailable();
        if (cooldown == null) {
            throw new ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE,
                    "cooldown capability is not configured (Redis required)");
        }
        if (!cooldown.release(tenantId, phone)) {
            throw new ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE,
                    "cooldown store unavailable, reservation kept");
        }
        return ResponseEntity.noContent().build();
    }
}
