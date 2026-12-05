package com.aegis.agent.audit;

import java.time.Instant;
import java.util.Optional;

/**
 * 质检报告持久化端口（M-02 返工）
 *
 * 抽成接口的原因：
 * - 生产用 JPA 实现（重启/多实例可查）；
 * - 单测用 no-op，避免为了测规则编排去起数据库；
 * - 以后换 Redis/对象存储只改实现。
 */
public interface AuditJobPersister {

    void save(AuditJob job);

    Optional<AuditJob> find(String jobId);

    /**
     * 回收执行器丢失的任务（租约过期）。
     *
     * @return 回收条数
     */
    default int expireLeases(Instant now) {
        return 0;
    }

    /** 单测/轻量装配：不持久化（明确标注，避免误以为生产也只在内存） */
    static AuditJobPersister noop() {
        return new AuditJobPersister() {
            @Override
            public void save(AuditJob job) {
                // no-op
            }

            @Override
            public Optional<AuditJob> find(String jobId) {
                return Optional.empty();
            }
        };
    }
}
