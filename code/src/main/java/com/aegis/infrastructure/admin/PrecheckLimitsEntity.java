package com.aegis.infrastructure.admin;

import com.aegis.agent.gate.PrecheckLimits;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import java.time.Instant;
import java.time.ZoneId;

/**
 * 事前闸门阈值（单行配置表，id 固定为 1）
 *
 * 为什么单行而不是"按租户多行"：当前阈值是全局默认值，租户级覆盖还没定业务口径；
 * 先落库解决"重启丢配置"，多租户等口径明确再加 tenant_id 维度。
 */
@Entity
@Table(name = "precheck_limits_config")
public class PrecheckLimitsEntity {

    public static final String SINGLETON_ID = "default";

    @Id
    @Column(name = "config_id", length = 32, nullable = false)
    private String configId;

    @Column(name = "case_daily", nullable = false)
    private int caseDaily;
    @Column(name = "case_window_hours", nullable = false)
    private int caseWindowHours;
    @Column(name = "case_window_limit", nullable = false)
    private int caseWindowLimit;
    @Column(name = "phone_daily", nullable = false)
    private int phoneDaily;
    @Column(name = "phone_window_hours", nullable = false)
    private int phoneWindowHours;
    @Column(name = "phone_window_limit", nullable = false)
    private int phoneWindowLimit;
    @Column(name = "phone_min_interval_minutes", nullable = false)
    private long phoneMinIntervalMinutes;
    @Column(name = "agent_daily", nullable = false)
    private int agentDaily;
    @Column(name = "agent_window_hours", nullable = false)
    private int agentWindowHours;
    @Column(name = "agent_window_limit", nullable = false)
    private int agentWindowLimit;
    @Column(name = "zone_id", length = 64, nullable = false)
    private String zoneId;
    @Column(name = "fail_closed_on_error", nullable = false)
    private boolean failClosedOnError;

    @Column(name = "updated_at", nullable = false)
    private Instant updatedAt;
    @Column(name = "updated_by", length = 64)
    private String updatedBy;

    protected PrecheckLimitsEntity() {
    }

    public PrecheckLimitsEntity(PrecheckLimits limits, String updatedBy) {
        this.configId = SINGLETON_ID;
        apply(limits, updatedBy);
    }

    /** 覆盖业务字段（保留 id，供单行 upsert 使用） */
    public void apply(PrecheckLimits limits, String updatedBy) {
        this.caseDaily = limits.caseDaily();
        this.caseWindowHours = limits.caseWindowHours();
        this.caseWindowLimit = limits.caseWindowLimit();
        this.phoneDaily = limits.phoneDaily();
        this.phoneWindowHours = limits.phoneWindowHours();
        this.phoneWindowLimit = limits.phoneWindowLimit();
        this.phoneMinIntervalMinutes = limits.phoneMinIntervalMinutes();
        this.agentDaily = limits.agentDaily();
        this.agentWindowHours = limits.agentWindowHours();
        this.agentWindowLimit = limits.agentWindowLimit();
        this.zoneId = limits.zone().getId();
        this.failClosedOnError = limits.failClosedOnError();
        this.updatedAt = Instant.now();
        this.updatedBy = updatedBy;
    }

    public PrecheckLimits toLimits() {
        return new PrecheckLimits(caseDaily, caseWindowHours, caseWindowLimit,
                phoneDaily, phoneWindowHours, phoneWindowLimit, phoneMinIntervalMinutes,
                agentDaily, agentWindowHours, agentWindowLimit,
                ZoneId.of(zoneId), failClosedOnError);
    }

    public String getConfigId() {
        return configId;
    }

    public Instant getUpdatedAt() {
        return updatedAt;
    }

    public String getUpdatedBy() {
        return updatedBy;
    }
}
