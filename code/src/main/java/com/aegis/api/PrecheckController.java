package com.aegis.api;

import com.aegis.agent.gate.GateAgent;
import com.aegis.agent.gate.GateDecision;
import com.aegis.agent.gate.PrecheckCommand;
import com.aegis.api.dto.PrecheckRequest;
import com.aegis.api.dto.PrecheckResponse;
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

    private final GateAgent gateAgent;

    public PrecheckController(GateAgent gateAgent) {
        this.gateAgent = gateAgent;
    }

    @PostMapping("/precheck")
    @Operation(summary = "外呼前合规判定", description = "返回 PASS/BLOCK/WARN 与命中规则明细")
    public PrecheckResponse precheck(@Valid @RequestBody PrecheckRequest request) {
        PrecheckCommand command = new PrecheckCommand(
                request.tenantId(),
                request.caseId(),
                request.agentId(),
                request.localHour(),
                request.todayCallCount(),
                request.inBlacklist(),
                request.ruleVersion());
        GateDecision decision = gateAgent.precheck(command);
        return PrecheckResponse.from(decision);
    }
}
