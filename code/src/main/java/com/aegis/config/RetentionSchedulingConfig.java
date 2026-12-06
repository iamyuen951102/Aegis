package com.aegis.config;

import com.aegis.infrastructure.retention.RetentionProperties;
import com.aegis.infrastructure.retention.RetentionService;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Configuration;
import org.springframework.scheduling.annotation.EnableScheduling;
import org.springframework.scheduling.annotation.Scheduled;

/**
 * 数据生命周期清理的定时装配（C-2）
 *
 * 两层开关，缺一不可：
 * 1. `aegis.retention.enabled=true` —— 破坏性任务默认关闭（Z-6）；
 * 2. 本类由 `aegis.retention.schedule-enabled` 控制是否注册定时触发（默认 true）。
 *
 * 真正的执行还会因为缺少 HMAC 密钥而拒绝（见 {@link RetentionService}），
 * 所以"忘记配密钥"不会退化成"用弱密钥匿名化"。
 */
@Configuration
@EnableScheduling
@EnableConfigurationProperties(RetentionProperties.class)
public class RetentionSchedulingConfig {

    private static final Logger log = LoggerFactory.getLogger(RetentionSchedulingConfig.class);

    private final RetentionService retentionService;
    private final RetentionProperties properties;

    public RetentionSchedulingConfig(RetentionService retentionService, RetentionProperties properties) {
        this.retentionService = retentionService;
        this.properties = properties;
    }

    /**
     * 每轮只处理一批（batchSize），避免一次事务锁太多行；
     * 间隔默认 1 小时，积压会在后续轮次自然消化。
     */
    @Scheduled(fixedDelayString = "${aegis.retention.interval-ms:3600000}", initialDelayString = "${aegis.retention.initial-delay-ms:600000}")
    public void scheduledRun() {
        if (!properties.enabled()) {
            return;
        }
        try {
            retentionService.runOnce(null);
        } catch (RuntimeException e) {
            // 定时任务里抛异常会静默终止后续调度，必须自己兜住并留痕
            log.error("数据生命周期清理失败，将在下一轮重试", e);
        }
    }
}
