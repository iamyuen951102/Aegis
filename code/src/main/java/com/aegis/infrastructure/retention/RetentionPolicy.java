package com.aegis.infrastructure.retention;

import java.time.Duration;

/**
 * 数据保留策略（C-2 / C-6 / C-7）
 *
 * 默认值取决策清单 C 节的建议值；真实保留期应由合同与法规确认后覆盖。
 *
 * @param enabled                  清理任务总开关（默认 false：破坏性任务默认关闭，Z-6）
 * @param dryRun                   true = 只统计不修改（上线前的演练模式）
 * @param anonymizationSecret      HMAC 密钥（坐席 ID 伪名化）；缺失则拒绝执行，禁止硬编码
 * @param sessionRetention         会话元数据保留期
 * @param violationRetention       违规/质检发现保留期
 * @param decisionEventRetention   决策事件保留期
 * @param purgeAfterAnonymizedDays 匿名化软删除后过多久物理删除（C-2：默认 365 天）
 * @param batchSize                单批处理行数（避免一次事务锁太多行）
 */
public record RetentionPolicy(
        boolean enabled,
        boolean dryRun,
        String anonymizationSecret,
        Duration sessionRetention,
        Duration violationRetention,
        Duration decisionEventRetention,
        Duration purgeAfterAnonymizedDays,
        int batchSize
) {

    public RetentionPolicy {
        if (sessionRetention == null || sessionRetention.isNegative() || sessionRetention.isZero()) {
            throw new IllegalArgumentException("sessionRetention must be positive");
        }
        if (violationRetention == null || violationRetention.isNegative() || violationRetention.isZero()) {
            throw new IllegalArgumentException("violationRetention must be positive");
        }
        if (decisionEventRetention == null || decisionEventRetention.isNegative() || decisionEventRetention.isZero()) {
            throw new IllegalArgumentException("decisionEventRetention must be positive");
        }
        if (purgeAfterAnonymizedDays == null || purgeAfterAnonymizedDays.isNegative()) {
            throw new IllegalArgumentException("purgeAfterAnonymizedDays cannot be negative");
        }
        if (batchSize < 1) {
            throw new IllegalArgumentException("batchSize must be positive");
        }
    }

    /** 决策清单 C 节的默认值 + 默认关闭 */
    public static RetentionPolicy defaults() {
        return new RetentionPolicy(
                false,
                false,
                null,
                Duration.ofDays(30),
                Duration.ofDays(365),
                Duration.ofDays(90),
                Duration.ofDays(365),
                500);
    }

    public RetentionPolicy withEnabled(boolean value) {
        return new RetentionPolicy(value, dryRun, anonymizationSecret, sessionRetention, violationRetention,
                decisionEventRetention, purgeAfterAnonymizedDays, batchSize);
    }

    public RetentionPolicy withDryRun(boolean value) {
        return new RetentionPolicy(enabled, value, anonymizationSecret, sessionRetention, violationRetention,
                decisionEventRetention, purgeAfterAnonymizedDays, batchSize);
    }

    public RetentionPolicy withSecret(String value) {
        return new RetentionPolicy(enabled, dryRun, value, sessionRetention, violationRetention,
                decisionEventRetention, purgeAfterAnonymizedDays, batchSize);
    }

    public RetentionPolicy withBatchSize(int value) {
        return new RetentionPolicy(enabled, dryRun, anonymizationSecret, sessionRetention, violationRetention,
                decisionEventRetention, purgeAfterAnonymizedDays, value);
    }
}
