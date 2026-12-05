package com.aegis.infrastructure.admin;

import java.util.List;
import java.util.Objects;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

/**
 * 黑名单变更审计的写入/补偿（返工项 M-03）
 *
 * 顺序从"先改 Redis 再写审计"改为"先落审计意图 -> 改 Redis -> 失败则撤销审计"：
 * - Redis 成功、审计失败：接口报错但名单已生效且无审计（原缺陷）；
 * - 现在若 Redis 失败，会把刚写入的审计行按 changeId 删除，避免"没生效却有记录"。
 *
 * 仍存在的窗口（已写入文档）：审计提交后、Redis 调用前进程崩溃，会留下一条未生效的审计行；
 * 彻底解决需要"变更命令表 + 可重试消费者"，本轮先消除最常见的不一致方向。
 *
 * 每个方法独立短事务：控制器不是事务上下文，补偿必须是独立提交。
 */
@Service
public class BlacklistChangeLogService {

    private static final Logger log = LoggerFactory.getLogger(BlacklistChangeLogService.class);

    private final BlacklistChangeLogRepository repository;

    public BlacklistChangeLogService(BlacklistChangeLogRepository repository) {
        this.repository = Objects.requireNonNull(repository, "repository cannot be null");
    }

    /**
     * 记录变更意图，返回 changeId 列表供失败补偿。
     */
    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public List<String> record(String tenantId, List<String> subjects,
                               BlacklistChangeLogEntity.Action action, String operator) {
        List<BlacklistChangeLogEntity> entities = subjects.stream()
                .filter(Objects::nonNull)
                .filter(subject -> !subject.isBlank())
                .map(subject -> new BlacklistChangeLogEntity(tenantId, subject.trim(), action, operator))
                .toList();
        if (entities.isEmpty()) {
            return List.of();
        }
        repository.saveAll(entities);
        return entities.stream().map(BlacklistChangeLogEntity::getChangeId).toList();
    }

    /**
     * 补偿：Redis 写失败时撤销审计意图，保证"没生效就没有变更记录"。
     */
    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public void discard(List<String> changeIds) {
        if (changeIds == null || changeIds.isEmpty()) {
            return;
        }
        repository.deleteAllById(changeIds);
        log.warn("黑名单变更审计已回滚（存储侧失败）：count={}", changeIds.size());
    }
}
