package com.aegis.agent.audit;

import com.aegis.infrastructure.time.ClockSource;
import java.time.Instant;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/**
 * 质检任务租约回收（P1-7）
 *
 * 执行器崩溃/重启后，任务会停留在 RUNNING/PENDING 且租约过期。原始转写不落库，
 * 因此不尝试跨实例重放，而是明确置 FAILED（"executor lost; resubmit"），
 * 避免任务永久卡住、调用方无限轮询。
 */
@Component
public class AuditLeaseReaper {

    private static final Logger log = LoggerFactory.getLogger(AuditLeaseReaper.class);

    private final AuditJobPersister persister;
    /** 过期判断用数据库时钟（N-1）：多个执行器必须对"什么时候算过期"有同一答案 */
    private final ClockSource clock;

    public AuditLeaseReaper(AuditJobPersister persister, ClockSource clock) {
        this.persister = persister;
        this.clock = java.util.Objects.requireNonNull(clock, "clock cannot be null");
    }

    @Scheduled(fixedDelayString = "${aegis.agent.audit.lease-check-interval-ms:60000}")
    public void reap() {
        try {
            int expired = persister.expireLeases(clock.now());
            if (expired > 0) {
                log.warn("质检任务执行器租约过期，已标记 FAILED：count={}", expired);
            }
        } catch (RuntimeException e) {
            // 调度线程不能因单轮异常终止
            log.error("质检租约回收失败", e);
        }
    }
}
