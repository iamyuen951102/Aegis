package com.aegis.infrastructure.admin;

import com.aegis.agent.gate.PrecheckLimits;
import com.aegis.agent.gate.PrecheckLimitsHolder;
import java.util.Objects;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * 阈值持久化 + 热更新
 *
 * 启动时：库里有配置就用库里的（运维改过的不该被 yml 覆盖），没有则把 yml 默认值落库。
 * 更新时：先落库再改内存 —— 反过来的话，"库里写失败但内存已生效"会导致重启后配置回退，
 * 且运维以为改成功了。
 */
@Service
public class PrecheckLimitsService {

    private static final Logger log = LoggerFactory.getLogger(PrecheckLimitsService.class);

    private final PrecheckLimitsRepository repository;
    private final PrecheckLimitsHolder holder;

    public PrecheckLimitsService(PrecheckLimitsRepository repository, PrecheckLimits defaults) {
        this.repository = Objects.requireNonNull(repository, "repository cannot be null");
        this.holder = new PrecheckLimitsHolder(loadOrPersistDefaults(Objects.requireNonNull(defaults, "defaults")));
    }

    public PrecheckLimitsHolder holder() {
        return holder;
    }

    public PrecheckLimits current() {
        return holder.current();
    }

    /** 更新并立即生效；返回落库后的值 */
    @Transactional
    public PrecheckLimits update(PrecheckLimits next, String operator) {
        Objects.requireNonNull(next, "next cannot be null");
        PrecheckLimitsEntity entity = repository.findById(PrecheckLimitsEntity.SINGLETON_ID)
                .orElseGet(() -> new PrecheckLimitsEntity(next, operator));
        entity.apply(next, operator == null || operator.isBlank() ? "unknown" : operator.trim());
        repository.save(entity);
        holder.update(entity.toLimits());
        log.info("阈值已持久化并生效：{} operator={}", entity.toLimits(), entity.getUpdatedBy());
        return entity.toLimits();
    }

    @Transactional
    protected PrecheckLimits loadOrPersistDefaults(PrecheckLimits defaults) {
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
