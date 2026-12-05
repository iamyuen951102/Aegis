package com.aegis.infrastructure.ledger;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Index;
import jakarta.persistence.Lob;
import jakarta.persistence.Table;
import java.time.Instant;

/**
 * Transactional Outbox 记录（技术方案 §4.2.2）
 *
 * 决策与待投递事件在**同一事务**落库：业务写成功但消息丢失的情况被消除，
 * 由后台轮询按状态重投，保证"至少一次"。
 */
@Entity
@Table(name = "decision_outbox", indexes = {
        @Index(name = "idx_outbox_status", columnList = "status,next_retry_at"),
        @Index(name = "idx_outbox_lease", columnList = "status,lease_until")
})
public class DecisionOutboxEntity {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(name = "decision_id", length = 26, nullable = false)
    private String decisionId;

    @Lob
    @Column(name = "payload", length = 1000000, nullable = false)
    private String payload;

    @Enumerated(EnumType.STRING)
    @Column(name = "status", length = 16, nullable = false)
    private OutboxStatus status;

    @Column(name = "retry_count", nullable = false)
    private int retryCount;

    @Column(name = "next_retry_at")
    private Instant nextRetryAt;

    @Column(name = "created_at", nullable = false)
    private Instant createdAt;

    @Column(name = "sent_at")
    private Instant sentAt;

    @Column(name = "last_error", length = 512)
    private String lastError;

    /** 领取实例标识（排障用，不参与业务） */
    @Column(name = "lease_owner", length = 64)
    private String leaseOwner;

    /** 租约到期时间：过期后其它实例可回收重投（进程崩溃的自愈路径） */
    @Column(name = "lease_until")
    private Instant leaseUntil;

    protected DecisionOutboxEntity() {
        // JPA
    }

    public DecisionOutboxEntity(String decisionId, String payload, Instant createdAt) {
        this.decisionId = decisionId;
        this.payload = payload;
        this.status = OutboxStatus.NEW;
        this.retryCount = 0;
        this.createdAt = createdAt;
    }

    public void markSent(Instant now) {
        this.status = OutboxStatus.SENT;
        this.sentAt = now;
        this.lastError = null;
        this.nextRetryAt = null;
        this.leaseOwner = null;
        this.leaseUntil = null;
    }

    /** 领取成功后的内存状态同步（数据库端由原子 UPDATE 完成） */
    public void markProcessing(String owner, Instant leaseUntil) {
        this.status = OutboxStatus.PROCESSING;
        this.leaseOwner = owner;
        this.leaseUntil = leaseUntil;
    }

    /**
     * 投递失败：未超过上限则回到 NEW 并安排退避重试，超过则转 FAILED 等人工处理。
     */
    public void markFailed(String error, int maxRetries, Instant nextAttemptAt) {
        this.retryCount = retryCount + 1;
        this.lastError = error == null ? null : error.substring(0, Math.min(error.length(), 512));
        this.leaseOwner = null;
        this.leaseUntil = null;
        if (this.retryCount >= maxRetries) {
            this.status = OutboxStatus.FAILED;
            this.nextRetryAt = null;
        } else {
            this.status = OutboxStatus.NEW;
            this.nextRetryAt = nextAttemptAt;
        }
    }

    public Long getId() {
        return id;
    }

    public String getDecisionId() {
        return decisionId;
    }

    public String getPayload() {
        return payload;
    }

    public OutboxStatus getStatus() {
        return status;
    }

    public int getRetryCount() {
        return retryCount;
    }

    public Instant getNextRetryAt() {
        return nextRetryAt;
    }

    public Instant getCreatedAt() {
        return createdAt;
    }

    public Instant getSentAt() {
        return sentAt;
    }

    public String getLastError() {
        return lastError;
    }

    public String getLeaseOwner() {
        return leaseOwner;
    }

    public Instant getLeaseUntil() {
        return leaseUntil;
    }
}
