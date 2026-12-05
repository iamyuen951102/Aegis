package com.aegis.infrastructure.admin;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.Id;
import jakarta.persistence.Index;
import jakarta.persistence.Table;
import java.time.Instant;
import java.util.UUID;

/**
 * 黑名单变更命令（M-03 返工：命令表 + 可重试消费者）
 *
 * 与 `blacklist_change_log` 的分工：
 * - change_log 是**不可变审计**（谁在什么时候要对谁做什么）；
 * - command 是**可执行意图**（是否已应用到 Redis、失败原因、下次重试时间）。
 *
 * 命令按 subject 拆行：Redis 写是逐主体的，拆开后失败重试粒度更细，
 * 不需要把整批回滚。
 */
@Entity
@Table(name = "blacklist_command", indexes = {
        @Index(name = "idx_blacklist_cmd_retry", columnList = "status,next_attempt_at")
})
public class BlacklistCommandEntity {

    public enum Status {
        /** 待应用/待重试 */
        PENDING,
        /** 已应用 */
        APPLIED,
        /** 重试耗尽，需人工介入 */
        FAILED
    }

    @Id
    @Column(name = "command_id", length = 36, nullable = false)
    private String commandId;

    @Column(name = "tenant_id", length = 64, nullable = false)
    private String tenantId;

    @Column(name = "subject", length = 128, nullable = false)
    private String subject;

    @Enumerated(EnumType.STRING)
    @Column(name = "action", length = 16, nullable = false)
    private BlacklistChangeLogEntity.Action action;

    @Column(name = "operator", length = 64)
    private String operator;

    @Enumerated(EnumType.STRING)
    @Column(name = "status", length = 16, nullable = false)
    private Status status;

    @Column(name = "attempts", nullable = false)
    private int attempts;

    @Column(name = "next_attempt_at")
    private Instant nextAttemptAt;

    @Column(name = "created_at", nullable = false)
    private Instant createdAt;

    @Column(name = "applied_at")
    private Instant appliedAt;

    @Column(name = "last_error", length = 512)
    private String lastError;

    protected BlacklistCommandEntity() {
        // JPA
    }

    public BlacklistCommandEntity(String tenantId, String subject,
                                  BlacklistChangeLogEntity.Action action, String operator) {
        this.commandId = UUID.randomUUID().toString();
        this.tenantId = tenantId;
        this.subject = subject;
        this.action = action;
        this.operator = operator;
        this.status = Status.PENDING;
        this.attempts = 0;
        this.createdAt = Instant.now();
        this.nextAttemptAt = this.createdAt;
    }

    public void markApplied(Instant now) {
        this.status = Status.APPLIED;
        this.appliedAt = now;
        this.nextAttemptAt = null;
        this.lastError = null;
    }

    /**
     * 应用失败：未超过上限回到 PENDING 并安排退避，超过则 FAILED 等人工处理。
     */
    public void markRetry(String error, int maxAttempts, Instant nextAttemptAt) {
        this.attempts = attempts + 1;
        this.lastError = error == null ? null : error.substring(0, Math.min(error.length(), 512));
        if (this.attempts >= maxAttempts) {
            this.status = Status.FAILED;
            this.nextAttemptAt = null;
        } else {
            this.status = Status.PENDING;
            this.nextAttemptAt = nextAttemptAt;
        }
    }

    public String getCommandId() {
        return commandId;
    }

    public String getTenantId() {
        return tenantId;
    }

    public String getSubject() {
        return subject;
    }

    public BlacklistChangeLogEntity.Action getAction() {
        return action;
    }

    public String getOperator() {
        return operator;
    }

    public Status getStatus() {
        return status;
    }

    public int getAttempts() {
        return attempts;
    }

    public Instant getNextAttemptAt() {
        return nextAttemptAt;
    }

    public Instant getCreatedAt() {
        return createdAt;
    }

    public Instant getAppliedAt() {
        return appliedAt;
    }

    public String getLastError() {
        return lastError;
    }
}
