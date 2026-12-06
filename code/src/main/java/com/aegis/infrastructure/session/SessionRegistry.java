package com.aegis.infrastructure.session;

import com.aegis.domain.model.CallSession;
import com.aegis.domain.model.SessionStatus;
import com.aegis.rule.RuleBaseCatalog;
import java.time.Instant;
import java.util.Objects;
import java.util.Optional;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * 会话元数据的持久化入口（P1-4）
 *
 * 写入发生在 create/end/活动刷新；读取只在内存未命中时用于区分
 * "不存在（404）"与"在别的实例上 ACTIVE（410）"。
 * 陈旧的 ACTIVE（实例崩溃/重启）由定时任务按 updated_at 回收为 ABORTED。
 */
@Service
public class SessionRegistry {

    private static final Logger log = LoggerFactory.getLogger(SessionRegistry.class);

    private final CallSessionRepository repository;
    private final long idleTtlSeconds;
    /** 可为 null：只做持久化的轻量装配不提供规则目录，此时哈希字段留空 */
    private final RuleBaseCatalog ruleBaseCatalog;

    /** 轻量装配（单测）：不写规则内容哈希 */
    public SessionRegistry(CallSessionRepository repository,
                           @Value("${aegis.session.idle-ttl-seconds:3600}") long idleTtlSeconds) {
        this(repository, idleTtlSeconds, null);
    }

    @Autowired
    public SessionRegistry(CallSessionRepository repository,
                           @Value("${aegis.session.idle-ttl-seconds:3600}") long idleTtlSeconds,
                           RuleBaseCatalog ruleBaseCatalog) {
        this.repository = Objects.requireNonNull(repository, "repository cannot be null");
        if (idleTtlSeconds < 1) {
            throw new IllegalArgumentException("session idle-ttl-seconds must be positive");
        }
        this.idleTtlSeconds = idleTtlSeconds;
        this.ruleBaseCatalog = ruleBaseCatalog;
    }

    @Transactional
    public void created(CallSession session) {
        // 固化规则内容哈希（E-3）：版本号字符串不够，同版本号被热改内容后字符串不变
        String contentHash = ruleBaseCatalog == null
                ? null
                : ruleBaseCatalog.contentHash(session.ruleVersion()).orElse(null);
        repository.save(new CallSessionEntity(session, Instant.now(), contentHash));
    }

    @Transactional
    public void touched(String sessionId, Instant now) {
        repository.findById(sessionId).ifPresent(entity -> {
            entity.touch(now);
            repository.save(entity);
        });
    }

    /**
     * 记录降级标记（B-7）
     *
     * 落库而不只留在内存：多实例下"这通电话实时覆盖不完整"必须能被别的实例/事后任务看到，
     * 否则重启后自动补质检的依据就丢了。
     */
    @Transactional
    public void markDegraded(String sessionId, String reason) {
        if (sessionId == null) {
            return;
        }
        repository.findById(sessionId).ifPresent(entity -> {
            entity.markDegraded(reason, Instant.now());
            repository.save(entity);
        });
    }

    @Transactional
    public void ended(String sessionId, SessionStatus finalStatus) {
        repository.findById(sessionId).ifPresent(entity -> {
            entity.end(finalStatus, Instant.now());
            repository.save(entity);
        });
    }

    @Transactional(readOnly = true)
    public Optional<CallSessionEntity> find(String sessionId) {
        return sessionId == null ? Optional.empty() : repository.findById(sessionId);
    }

    /** 该会话是否在别处（未结束）：用于 410 语义 */
    @Transactional(readOnly = true)
    public boolean activeElsewhere(String sessionId) {
        return find(sessionId)
                .filter(entity -> entity.getStatus() == SessionStatus.ACTIVE)
                .isPresent();
    }

    /**
     * 回收陈旧 ACTIVE。
     *
     * @return 回收条数
     */
    @Transactional
    public int expireStale(Instant now, Instant cutoff) {
        int expired = repository.expireStale(SessionStatus.ACTIVE, SessionStatus.ABORTED, cutoff, now);
        if (expired > 0) {
            log.warn("回收陈旧 ACTIVE 会话：count={} cutoff={}", expired, cutoff);
        }
        return expired;
    }

    @Scheduled(fixedDelayString = "${aegis.session.stale-check-interval-ms:60000}")
    public void expireStaleOnSchedule() {
        Instant now = Instant.now();
        expireStale(now, now.minusSeconds(idleTtlSeconds));
    }
}
