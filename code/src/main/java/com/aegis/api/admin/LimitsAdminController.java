package com.aegis.api.admin;

import com.aegis.agent.gate.PrecheckLimits;
import com.aegis.agent.gate.PrecheckLimitsHolder;
import com.aegis.infrastructure.admin.PrecheckLimitsService;
import com.aegis.api.dto.PrecheckLimitsView;
import com.aegis.security.TenantAccessGuard;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import java.time.ZoneId;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * 频次阈值管理（实时生效，无需重启）
 *
 * 修改会先落库，事务提交后更新全应用唯一的 {@link PrecheckLimitsHolder}；
 * 下一次事前判定即用新阈值。管理端接口要求 ADMIN 角色（SecurityConfig）。
 */
@RestController
@RequestMapping("/api/v1/admin/limits")
@Tag(name = "频次阈值管理", description = "读取/热更新事前闸门阈值")
public class LimitsAdminController {

    private static final Logger log = LoggerFactory.getLogger(LimitsAdminController.class);

    private final PrecheckLimitsHolder holder;
    private final PrecheckLimitsService service;
    private final TenantAccessGuard tenantAccessGuard;

    public LimitsAdminController(PrecheckLimitsHolder holder, PrecheckLimitsService service,
                                 TenantAccessGuard tenantAccessGuard) {
        this.holder = holder;
        this.service = service;
        this.tenantAccessGuard = tenantAccessGuard;
    }

    @GetMapping
    @Operation(summary = "读取当前阈值")
    public PrecheckLimitsView current() {
        return view(holder.current());
    }

    @PutMapping
    @Operation(summary = "更新阈值（立即生效）")
    public PrecheckLimitsView update(@Valid @RequestBody PrecheckLimitsView request,
                                     @org.springframework.web.bind.annotation.RequestHeader(
                                             value = "X-Operator", required = false) String operator) {
        PrecheckLimits next = new PrecheckLimits(
                request.caseDaily(), request.caseWindowHours(), request.caseWindowLimit(),
                request.phoneDaily(), request.phoneWindowHours(), request.phoneWindowLimit(),
                request.phoneMinIntervalMinutes(),
                request.agentDaily(), request.agentWindowHours(), request.agentWindowLimit(),
                ZoneId.of(request.zone()), Boolean.TRUE.equals(request.failClosedOnError()));
        // 审计身份取服务端认证主体；X-Operator 只在 mode=off 下作为不可信 fallback（H-01 返工）
        String actor = tenantAccessGuard.currentOperator(operator);
        PrecheckLimits applied = service.update(next, actor);
        log.info("频次阈值已更新：{} operator={} clientClaimed={}", applied, actor, operator);
        return view(applied);
    }

    private static PrecheckLimitsView view(PrecheckLimits limits) {
        return new PrecheckLimitsView(
                limits.caseDaily(), limits.caseWindowHours(), limits.caseWindowLimit(),
                limits.phoneDaily(), limits.phoneWindowHours(), limits.phoneWindowLimit(),
                limits.phoneMinIntervalMinutes(),
                limits.agentDaily(), limits.agentWindowHours(), limits.agentWindowLimit(),
                limits.zone().getId(), limits.failClosedOnError());
    }
}
