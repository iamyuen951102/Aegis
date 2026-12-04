package com.aegis.infrastructure.admin;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import java.time.Instant;
import java.util.UUID;

/**
 * 黑名单变更历史
 *
 * 只追加不修改：事后复盘"谁在什么时候把谁拉黑/解除"必须有据可查，
 * 这是合规场景的硬要求（Redis 里的名单本身没有历史）。
 */
@Entity
@Table(name = "blacklist_change_log")
public class BlacklistChangeLogEntity {

    public enum Action {
        ADD, REMOVE
    }

    @Id
    @Column(name = "change_id", length = 36, nullable = false)
    private String changeId;

    @Column(name = "tenant_id", length = 64, nullable = false)
    private String tenantId;

    @Column(name = "subject", length = 128, nullable = false)
    private String subject;

    @Enumerated(EnumType.STRING)
    @Column(name = "action", length = 16, nullable = false)
    private Action action;

    @Column(name = "operator", length = 64)
    private String operator;

    @Column(name = "occurred_at", nullable = false)
    private Instant occurredAt;

    protected BlacklistChangeLogEntity() {
    }

    public BlacklistChangeLogEntity(String tenantId, String subject, Action action, String operator) {
        this.changeId = UUID.randomUUID().toString();
        this.tenantId = tenantId;
        this.subject = subject;
        this.action = action;
        this.operator = operator;
        this.occurredAt = Instant.now();
    }

    public String getChangeId() {
        return changeId;
    }

    public String getTenantId() {
        return tenantId;
    }

    public String getSubject() {
        return subject;
    }

    public Action getAction() {
        return action;
    }

    public String getOperator() {
        return operator;
    }

    public Instant getOccurredAt() {
        return occurredAt;
    }
}
