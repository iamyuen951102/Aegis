package com.aegis.infrastructure.retention;

import java.time.Duration;
import org.springframework.boot.context.properties.ConfigurationProperties;

/**
 * 清理策略配置（C-2/C-6/C-7）
 *
 * 默认值与 `doc/决策清单.md` C 节一致：违规/质检 1 年、决策事件 90 天、会话元数据 30 天。
 * **默认关闭**（`enabled=false`），破坏性任务必须显式开启（Z-6）。
 *
 * @param enabled             总开关
 * @param dryRun              只统计不修改
 * @param anonymizationSecret HMAC 密钥（建议来自环境变量 AEGIS_RETENTION_SECRET）；缺失则不执行
 * @param sessionRetention    会话元数据保留期
 * @param violationRetention  违规/质检保留期
 * @param decisionEventRetention 决策事件保留期
 * @param purgeAfterAnonymizedDays 匿名化后多久物理删除（默认 365 天）
 * @param batchSize           单批行数
 */
@ConfigurationProperties(prefix = "aegis.retention")
public record RetentionProperties(
        boolean enabled,
        boolean dryRun,
        String anonymizationSecret,
        Duration sessionRetention,
        Duration violationRetention,
        Duration decisionEventRetention,
        Duration purgeAfterAnonymizedDays,
        Integer batchSize
) {

    public RetentionProperties {
        sessionRetention = sessionRetention == null ? Duration.ofDays(30) : sessionRetention;
        violationRetention = violationRetention == null ? Duration.ofDays(365) : violationRetention;
        decisionEventRetention = decisionEventRetention == null ? Duration.ofDays(90) : decisionEventRetention;
        purgeAfterAnonymizedDays = purgeAfterAnonymizedDays == null ? Duration.ofDays(365) : purgeAfterAnonymizedDays;
        batchSize = batchSize == null ? 500 : batchSize;
    }

    public RetentionPolicy toPolicy() {
        return new RetentionPolicy(enabled, dryRun, anonymizationSecret, sessionRetention,
                violationRetention, decisionEventRetention, purgeAfterAnonymizedDays, batchSize);
    }
}
