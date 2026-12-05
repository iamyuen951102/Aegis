package com.aegis.infrastructure.admin;

import com.aegis.infrastructure.cache.BlacklistCache;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/**
 * 黑名单命令重试 worker（M-03 返工）
 *
 * 无 Redis 能力时直接跳过（命令保持 PENDING，等能力接入后重试），
 * 不把"能力未部署"误记成应用失败。
 */
@Component
public class BlacklistRetryWorker {

    private static final Logger log = LoggerFactory.getLogger(BlacklistRetryWorker.class);

    private final BlacklistCommandService commandService;
    private final ObjectProvider<BlacklistCache> cacheProvider;

    public BlacklistRetryWorker(BlacklistCommandService commandService,
                                ObjectProvider<BlacklistCache> cacheProvider) {
        this.commandService = commandService;
        this.cacheProvider = cacheProvider;
    }

    @Scheduled(fixedDelayString = "${aegis.blacklist.retry-interval-ms:30000}")
    public void retryPending() {
        BlacklistCache cache = cacheProvider.getIfAvailable();
        if (cache == null) {
            return;
        }
        try {
            int applied = commandService.applyPending(cache);
            if (applied > 0) {
                log.info("黑名单命令重试成功：count={} pending={}",
                        applied, commandService.pendingCount());
            }
        } catch (RuntimeException e) {
            // 调度线程不能因单轮异常终止
            log.error("黑名单命令重试轮次失败", e);
        }
    }
}
