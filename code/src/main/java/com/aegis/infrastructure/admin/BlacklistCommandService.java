package com.aegis.infrastructure.admin;

import com.aegis.infrastructure.cache.BlacklistCache;
import java.time.Instant;
import java.util.List;
import java.util.Objects;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * 黑名单变更命令服务（M-03 返工）
 *
 * 写入顺序：**同一事务**写不可变审计（blacklist_change_log）+ 可执行命令（blacklist_command），
 * 然后逐条应用到 Redis：
 * - 成功：命令 -> APPLIED，接口返回最新名单；
 * - 失败：命令 -> PENDING（带退避），接口 503，后台 worker 重试；
 * - 重试耗尽：FAILED，等人工介入。
 *
 * Redis 的 add/remove 本身是幂等的，因此"已应用但未来得及标记"的重复执行是安全的。
 */
@Service
public class BlacklistCommandService {

    private static final Logger log = LoggerFactory.getLogger(BlacklistCommandService.class);
    private static final int MAX_BACKOFF_SHIFT = 6;

    private final BlacklistCommandRepository commandRepository;
    private final BlacklistChangeLogRepository changeLogRepository;
    private final int maxAttempts;
    private final int batchSize;

    public BlacklistCommandService(
            BlacklistCommandRepository commandRepository,
            BlacklistChangeLogRepository changeLogRepository,
            @Value("${aegis.blacklist.max-attempts:5}") int maxAttempts,
            @Value("${aegis.blacklist.retry-batch-size:100}") int batchSize) {
        this.commandRepository = Objects.requireNonNull(commandRepository, "commandRepository cannot be null");
        this.changeLogRepository = Objects.requireNonNull(changeLogRepository, "changeLogRepository cannot be null");
        if (maxAttempts <= 0) {
            throw new IllegalArgumentException("blacklist max-attempts must be positive");
        }
        if (batchSize <= 0) {
            throw new IllegalArgumentException("blacklist retry-batch-size must be positive");
        }
        this.maxAttempts = maxAttempts;
        this.batchSize = batchSize;
    }

    /**
     * 记录审计意图 + 可执行命令，返回命令 ID（供调用方立即尝试应用）。
     */
    @Transactional
    public List<String> submit(String tenantId, List<String> subjects,
                               BlacklistChangeLogEntity.Action action, String operator) {
        List<String> normalized = subjects == null ? List.of() : subjects.stream()
                .filter(Objects::nonNull)
                .map(String::trim)
                .filter(subject -> !subject.isEmpty())
                .toList();
        if (normalized.isEmpty()) {
            return List.of();
        }
        changeLogRepository.saveAll(normalized.stream()
                .map(subject -> new BlacklistChangeLogEntity(tenantId, subject, action, operator))
                .toList());
        List<BlacklistCommandEntity> commands = normalized.stream()
                .map(subject -> new BlacklistCommandEntity(tenantId, subject, action, operator))
                .toList();
        commandRepository.saveAll(commands);
        return commands.stream().map(BlacklistCommandEntity::getCommandId).toList();
    }

    /**
     * 立即应用给定命令。
     *
     * @return 成功应用条数；不足 ids.size() 表示部分/全部失败（失败命令已安排重试）
     */
    public int applyNow(List<String> commandIds, BlacklistCache cache) {
        int applied = 0;
        for (String commandId : commandIds) {
            if (applyOne(commandId, cache)) {
                applied++;
            }
        }
        return applied;
    }

    /**
     * 后台重试到期的 PENDING 命令。
     *
     * @return 成功应用条数
     */
    public int applyPending(BlacklistCache cache) {
        // +1s 容忍数据库时间精度（timestamp(6) 对纳秒四舍五入）与微小时钟偏差：
        // 新命令的 next_attempt_at = created_at，若立即查询可能因舍入差几百纳秒而漏掉
        List<BlacklistCommandEntity> due = commandRepository
                .findTop100ByStatusAndNextAttemptAtLessThanEqualOrderByCreatedAtAsc(
                        BlacklistCommandEntity.Status.PENDING, Instant.now().plusSeconds(1));
        int applied = 0;
        int limit = Math.min(due.size(), batchSize);
        for (int i = 0; i < limit; i++) {
            if (applyOne(due.get(i).getCommandId(), cache)) {
                applied++;
            }
        }
        return applied;
    }

    public long pendingCount() {
        return commandRepository.countByStatus(BlacklistCommandEntity.Status.PENDING);
    }

    public long failedCount() {
        return commandRepository.countByStatus(BlacklistCommandEntity.Status.FAILED);
    }

    private boolean applyOne(String commandId, BlacklistCache cache) {
        BlacklistCommandEntity command = commandRepository.findById(commandId).orElse(null);
        if (command == null || command.getStatus() == BlacklistCommandEntity.Status.APPLIED) {
            return false;
        }
        try {
            if (command.getAction() == BlacklistChangeLogEntity.Action.ADD) {
                cache.add(command.getTenantId(), List.of(command.getSubject()));
            } else {
                cache.remove(command.getTenantId(), List.of(command.getSubject()));
            }
            command.markApplied(Instant.now());
            commandRepository.save(command);
            return true;
        } catch (RuntimeException e) {
            command.markRetry(e.getMessage(), maxAttempts, nextAttemptAt(command.getAttempts()));
            commandRepository.save(command);
            log.warn("黑名单命令应用失败：command={} tenant={} subject={} attempt={} status={}",
                    commandId, command.getTenantId(), command.getSubject(),
                    command.getAttempts(), command.getStatus(), e);
            return false;
        }
    }

    /** 指数退避：2,4,8,16,32,64 秒封顶 */
    private static Instant nextAttemptAt(int attempts) {
        long seconds = 1L << Math.min(attempts + 1, MAX_BACKOFF_SHIFT);
        return Instant.now().plusSeconds(seconds);
    }
}
