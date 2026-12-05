package com.aegis.infrastructure.admin;

import com.aegis.agent.gate.PrecheckLimits;
import com.aegis.agent.gate.PrecheckLimitsHolder;
import java.util.Objects;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;

/**
 * 阈值持久化 + 热更新
 *
 * 启动时：库里有配置就用库里的（运维改过的不该被 yml 覆盖），没有则把 yml 默认值落库。
 * 更新时：先落库，**事务提交成功后**再改内存，否则"库写失败但内存已生效"会让运行态和
 * 持久化态不一致（重启后回退，运维却以为改成功了）。
 *
 * Holder 是外部注入的**唯一实例**（由 {@code PrecheckLimitsConfig} 声明），
 * 不能在本类里自行 new —— 否则管理端写的是 A、事前判定读的是 B（历史缺陷 H-02）。
 */
@Service
public class PrecheckLimitsService {

    private static final Logger log = LoggerFactory.getLogger(PrecheckLimitsService.class);

    private final PrecheckLimitsRepository repository;
    private final PrecheckLimitsHolder holder;

    public PrecheckLimitsService(PrecheckLimitsRepository repository, PrecheckLimitsHolder holder,
                                 PrecheckLimits defaults) {
        this.repository = Objects.requireNonNull(repository, "repository cannot be null");
        this.holder = Objects.requireNonNull(holder, "holder cannot be null");
        // 启动即把"库值/默认值"写进共享 Holder：Bean 初始化完成后不存在未加载窗口
        holder.update(loadOrPersistDefaults(Objects.requireNonNull(defaults, "defaults cannot be null")));
    }

    public PrecheckLimitsHolder holder() {
        return holder;
    }

    public PrecheckLimits current() {
        return holder.current();
    }

    /** 更新并在事务提交后生效；返回落库后的值 */
    @Transactional
    public PrecheckLimits update(PrecheckLimits next, String operator) {
        Objects.requireNonNull(next, "next cannot be null");
        PrecheckLimitsEntity entity = repository.findById(PrecheckLimitsEntity.SINGLETON_ID)
                .orElseGet(() -> new PrecheckLimitsEntity(next, operator));
        entity.apply(next, operator == null || operator.isBlank() ? "unknown" : operator.trim());
        repository.save(entity);
        PrecheckLimits saved = entity.toLimits();
        // 提交后再生效：提交失败（约束/连接）时内存保持旧值，与数据库一致
        publishAfterCommit(saved);
        log.info("阈值已持久化，提交后生效：{} operator={}", saved, entity.getUpdatedBy());
        return saved;
    }

    /**
     * 事务内注册 afterCommit 回调；无事务（单测/直接调用）则立即生效。
     */
    private void publishAfterCommit(PrecheckLimits next) {
        if (!TransactionSynchronizationManager.isSynchronizationActive()) {
            holder.update(next);
            return;
        }
        TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
            @Override
            public void afterCommit() {
                holder.update(next);
            }
        });
    }

    private PrecheckLimits loadOrPersistDefaults(PrecheckLimits defaults) {
        return repository.findById(PrecheckLimitsEntity.SINGLETON_ID)
                .map(entity -> {
                    log.info("阈值从数据库加载：{}（yaml 默认值不覆盖运行时配置）", entity.toLimits());
                    return entity.toLimits();
                })
                .orElseGet(() -> {
                    PrecheckLimitsEntity created =
                            repository.save(new PrecheckLimitsEntity(defaults, "system-init"));
                    log.info("阈值初始化入库：{}", created.toLimits());
                    return defaults;
                });
    }
}
