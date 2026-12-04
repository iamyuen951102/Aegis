package com.aegis.infrastructure.session;

/**
 * 告警推送通道（与传输协议解耦）
 *
 * 实现方当前只有 SSE（{@code api/stream/SseAlertStream}），但会话管理只依赖这个接口：
 * 换成 WebSocket / 消息队列时不需要改 {@link SessionManager}，
 * 单测也不必启动 Web 容器就能验证"谁收到了哪些告警"。
 *
 * 契约：**send 抛异常表示通道已断**，由 SessionManager 负责摘除该订阅者，
 * 一个通道故障不影响其他订阅者，也不影响本帧稽查结果。
 */
public interface AlertStream {

    void send(PublishedAlert alert);

    /** 正常关闭（会话结束） */
    void complete();

    /** 异常关闭（会话异常终止） */
    void error(Throwable cause);
}
