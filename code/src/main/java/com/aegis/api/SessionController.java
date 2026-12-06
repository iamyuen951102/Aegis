package com.aegis.api;

import com.aegis.api.dto.CreateSessionRequest;
import com.aegis.api.dto.CreateSessionResponse;
import com.aegis.api.dto.EndSessionResponse;
import com.aegis.api.dto.TranscriptRequest;
import com.aegis.api.dto.TranscriptResponse;
import com.aegis.api.stream.SseAlertStream;
import com.aegis.domain.model.Speaker;
import com.aegis.infrastructure.session.SessionManager;
import com.aegis.security.TenantAccessGuard;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import java.util.concurrent.atomic.AtomicBoolean;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;

/**
 * 会话与事中稽查接口
 *
 * 与事前闸门（{@code /api/v1/precheck}）的分工：这里管"一通电话内"的转写注入与告警推送。
 *
 * 生命周期：创建（固化规则版本）-> 逐帧注入 transcript -> 订阅 SSE 收告警 -> 结束（COMPLETED/ABORTED）。
 * 会话结束后再注入返回 404（会话已回收）；与结束并发的帧会拿到 409（会话非 ACTIVE），
 * 两者语义不同：404 = 会话不存在，409 = 会话存在但已不可写入。
 *
 * SSE 不做历史重放：只在订阅之后的帧上推送告警。前端必须在开始注入 transcript 前建连；
 * 错过的告警只能从 transcript 响应的 `alerts` 或落库记录（violation）补齐。 —— 已关闭的会话不会"诈尸"产生新告警。
 */
@RestController
@RequestMapping("/api/v1/sessions")
@Tag(name = "Session", description = "事中稽查：会话管理、转写注入、SSE 告警推送")
public class SessionController {

    /** SSE 连接上限：一通电话通常 < 30 分钟；超时后客户端应重新订阅（会话仍可继续注入） */
    private static final long SSE_TIMEOUT_MS = 30 * 60 * 1000L;

    private final SessionManager sessionManager;
    private final TenantAccessGuard tenantAccessGuard;

    public SessionController(SessionManager sessionManager, TenantAccessGuard tenantAccessGuard) {
        this.sessionManager = sessionManager;
        this.tenantAccessGuard = tenantAccessGuard;
    }

    @PostMapping
    @Operation(summary = "创建会话", description = "创建时固化规则版本，返回 sessionId")
    public org.springframework.http.ResponseEntity<CreateSessionResponse> create(
            @Valid @RequestBody CreateSessionRequest request) {
        tenantAccessGuard.verifyTenant(request.tenantId());
        SessionManager.CreatedSession created = sessionManager.create(
                request.tenantId(), request.caseId(), request.agentId(), request.ruleVersion());
        return org.springframework.http.ResponseEntity.status(HttpStatus.CREATED)
                .body(CreateSessionResponse.from(created));
    }

    @PostMapping("/{sessionId}/transcript")
    @Operation(summary = "注入转写帧", description = "追加到滑动窗口并稽查；返回本帧推送的告警与命中明细")
    public TranscriptResponse transcript(
            @PathVariable String sessionId,
            @Valid @RequestBody TranscriptRequest request) {
        tenantAccessGuard.verifyTenant(sessionManager.tenantOf(sessionId));
        Speaker speaker = request.speaker() == null ? Speaker.UNKNOWN : request.speaker();
        SessionManager.TranscriptOutcome outcome =
                sessionManager.transcript(sessionId, speaker, request.text(),
                        request.confidence(), request.language());
        return TranscriptResponse.from(outcome);
    }

    /**
     * SSE 订阅
     *
     * 订阅必须先于告警产生（前端在开始推流前建连）。断线/超时只摘除该订阅者，
     * 不影响会话本身；会话结束时服务端主动 complete。
     */
    @org.springframework.web.bind.annotation.GetMapping(
            value = "/{sessionId}/stream", produces = MediaType.TEXT_EVENT_STREAM_VALUE)
    @Operation(summary = "订阅告警（SSE）", description = "事件名 alert，data 为 AlertEvent JSON")
    public SseEmitter stream(@PathVariable String sessionId) {
        tenantAccessGuard.verifyTenant(sessionManager.tenantOf(sessionId));
        SseEmitter emitter = new SseEmitter(SSE_TIMEOUT_MS);
        SseAlertStream stream = new SseAlertStream(emitter);
        // 未知会话直接 404：放在创建 emitter 之后，避免为不存在的会话占用异步资源
        sessionManager.subscribe(sessionId, stream);

        // onCompletion 与 onTimeout 可能都触发，用原子标记保证只摘除一次
        AtomicBoolean detached = new AtomicBoolean();
        Runnable detach = () -> {
            if (detached.compareAndSet(false, true)) {
                sessionManager.unsubscribe(sessionId, stream);
            }
        };
        emitter.onCompletion(detach);
        emitter.onTimeout(() -> {
            detach.run();
            emitter.complete();
        });
        emitter.onError(e -> detach.run());
        return emitter;
    }

    @PostMapping("/{sessionId}/end")
    @Operation(summary = "结束会话", description = "aborted=true 记为 ABORTED（异常中止），否则 COMPLETED")
    public EndSessionResponse end(
            @PathVariable String sessionId,
            @org.springframework.web.bind.annotation.RequestParam(defaultValue = "false") boolean aborted) {
        tenantAccessGuard.verifyTenant(sessionManager.tenantOf(sessionId));
        return EndSessionResponse.from(sessionManager.end(sessionId, aborted));
    }
}
