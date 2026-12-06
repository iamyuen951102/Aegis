package com.aegis.api;

import com.aegis.agent.gate.GateDecision;
import com.aegis.agent.gate.PrecheckService;
import com.aegis.agent.gate.PrecheckCommand;
import com.aegis.api.dto.PrecheckRequest;
import com.aegis.api.dto.PrecheckResponse;
import com.aegis.security.TenantAccessGuard;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * 事前闸门接口
 *
 * 判定耗时预算 {@code aegis.agent.gate.max-latency-ms} = 50ms；
 * 判定为纯规则执行（无 RPC / 无 LLM），实测单次 p50 约 5µs。
 */
@RestController
@RequestMapping("/api/v1")
@Tag(name = "Precheck", description = "事前闸门：外呼前合规判定")
public class PrecheckController {

    private final PrecheckService precheckService;
    private final TenantAccessGuard tenantAccessGuard;

    public PrecheckController(PrecheckService precheckService, TenantAccessGuard tenantAccessGuard) {
        this.precheckService = precheckService;
        this.tenantAccessGuard = tenantAccessGuard;
    }

    @PostMapping("/precheck")
    @Operation(summary = "外呼前合规判定", description = "返回 PASS/BLOCK/WARN 与命中规则明细")
    public PrecheckResponse precheck(@Valid @RequestBody PrecheckRequest request) {
        // 租户边界以服务端凭证为准：请求体 tenantId 必须落在凭证允许范围内（H-01）
        tenantAccessGuard.verifyTenant(request.tenantId());
        PrecheckCommand command = new PrecheckCommand(
                request.tenantId(),
                request.caseId(),
                request.agentId(),
                // Request 已 @Valid + @NotNull，此处取值安全；用包装类型是为了
                // 让"字段缺失"在 400 阶段被拒，而不是被 Jackson 默认成 0
                request.localHour().intValue(),
                request.todayCallCount().intValue(),
                request.ruleVersion(),
                request.debtorName(),
                request.phone());
        PrecheckService.PrecheckOutcome outcome = precheckService.precheckWithReservation(command);
        return PrecheckResponse.from(outcome.decision(), outcome.cooldownToken());
    }
}
