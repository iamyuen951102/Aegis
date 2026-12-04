package com.aegis.api.admin;

import com.aegis.agent.gate.PrecheckLimits;
import com.aegis.agent.gate.PrecheckLimitsHolder;
import com.aegis.api.dto.PrecheckLimitsView;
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
 * 修改的是内存中的 {@link PrecheckLimitsHolder}；下一次事前判定就用新阈值。
 * 重启会回落到 application.yml 的默认值（持久化列在遗留）。
 */
@RestController
@RequestMapping("/api/v1/admin/limits")
@Tag(name = "频次阈值管理", description = "读取/热更新事前闸门阈值")
public class LimitsAdminController {

    private static final Logger log = LoggerFactory.getLogger(LimitsAdminController.class);

    private final PrecheckLimitsHolder holder;

    public LimitsAdminController(PrecheckLimitsHolder holder) {
        this.holder = holder;
    }

    @GetMapping
    @Operation(summary = "读取当前阈值")
    public PrecheckLimitsView current() {
        return view(holder.current());
    }

    @PutMapping
    @Operation(summary = "更新阈值（立即生效）")
    public PrecheckLimitsView update(@Valid @RequestBody PrecheckLimitsView request) {
        PrecheckLimits next = new PrecheckLimits(
                request.caseDaily(), request.caseWindowHours(), request.caseWindowLimit(),
                request.phoneDaily(), request.phoneWindowHours(), request.phoneWindowLimit(),
                request.phoneMinIntervalMinutes(),
                request.agentDaily(), request.agentWindowHours(), request.agentWindowLimit(),
                ZoneId.of(request.zone()), Boolean.TRUE.equals(request.failClosedOnError()));
        holder.update(next);
        log.info("频次阈值已更新：{}", next);
        return view(next);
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
