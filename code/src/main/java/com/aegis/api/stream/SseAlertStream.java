package com.aegis.api.stream;

import com.aegis.api.dto.AlertEvent;
import com.aegis.infrastructure.session.AlertStream;
import com.aegis.infrastructure.session.PublishedAlert;
import java.io.IOException;
import java.io.UncheckedIOException;
import org.springframework.http.MediaType;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;

/**
 * SSE 告警通道
 *
 * 事件名固定为 {@code alert}，data 为 {@link AlertEvent}（不含通话原文，只给定位与提示）。
 * 发送失败包装成 {@link UncheckedIOException} 抛出：会话管理据此把该订阅者摘掉，
 * 断线客户端不会拖累其他订阅者。
 */
public final class SseAlertStream implements AlertStream {

    private final SseEmitter emitter;

    public SseAlertStream(SseEmitter emitter) {
        this.emitter = emitter;
    }

    public SseEmitter emitter() {
        return emitter;
    }

    @Override
    public void send(PublishedAlert alert) {
        try {
            emitter.send(SseEmitter.event()
                    .name("alert")
                    .data(AlertEvent.from(alert), MediaType.APPLICATION_JSON));
        } catch (IOException e) {
            throw new UncheckedIOException("SSE send failed", e);
        }
    }

    @Override
    public void complete() {
        emitter.complete();
    }

    @Override
    public void error(Throwable cause) {
        emitter.completeWithError(cause);
    }
}
