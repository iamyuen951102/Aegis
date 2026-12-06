package com.aegis.infrastructure.session;

import com.aegis.agent.audit.DegradedAuditTrigger;
import com.aegis.agent.guard.GuardAgent;
import com.aegis.agent.guard.GuardAlert;
import com.aegis.agent.guard.GuardCommand;
import com.aegis.agent.guard.GuardDecision;
import com.aegis.domain.model.AgentId;
import com.aegis.domain.model.CallSession;
import com.aegis.domain.model.CaseId;
import com.aegis.domain.model.SessionStatus;
import com.aegis.domain.model.Speaker;
import com.aegis.domain.model.TenantId;
import com.aegis.infrastructure.violation.ViolationService;
import com.aegis.rule.VersionSelector;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicInteger;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;
import org.springframework.web.server.ResponseStatusException;

/**
 * 会话管理（Task-5.2 的编排层）
 *
 * 职责：
 * - 会话生命周期：创建时固化规则版本，结束时分发终态并回收窗口/预算；
 * - 转写注入：把帧交给 {@link GuardAgent}，对告警做**会话级去重**后落库并推送；
 * - 订阅管理：SSE 等多订阅者风扇出，单通道故障不影响其他通道。
 *
 * 关键取舍：
 * 1. **会话级串行**：同一会话的 `transcript` 在 `synchronized (state)` 内执行。
 *    稽查本身按帧处理，乱序/并发注入只会让窗口内容不可解释；串行化代价是一帧一个锁，
 *    而每会话的帧本来就只有一路音视频流，不存在吞吐损失。
 * 2. **去重按"最近 N 帧"**：威胁句会留在滑动窗口里，每帧都会再次命中同一规则。
 *    按 windowSeq 精确去重挡不住这种情况，因此同一 ruleId 在 `alert-dedupe-frames`
 *    帧内只推一次（默认 3 帧）；去重只影响**推送/落库**，不影响 `GuardDecision.hits`
 *    ——审计仍能看到每一帧的命中。
 *    已知代价：同一规则、不同句子的违规若发生在 N 帧内，只会推送第一条。
 *    这是为避免告警风暴的取舍（坐席看 2 秒内的两条同样的提示没有意义），
 *    漏掉的那条仍在 `hits` 里可审计。
 * 3. **落库即推送**：先拿 violationId 再推送，保证 SSE 里的 violationId 一定能被审计查到。
 * 4. **持锁范围**：`transcript` 在会话锁内完成稽查，包括可能的 LLM 二次确认（≤3s）。
 *    因此单会话的帧处理是串行的，吞吐上限受模型延迟约束；这是有意为之
 *    （乱序处理会让窗口内容不可解释），且同一会话本来只有一路音视频流。
 * 5. **容量有界**：会话表不再是只增不减的无界 Map（历史缺陷 H-03）。
 *    全局会话数、单租户会话数、空闲 TTL 三重限制；超限创建返回 503/429，
 *    空闲会话由后台清理任务回收并同步回收 GuardAgent 窗口与订阅者。
 * 6. **元数据持久化**（P1-4）：create/end/活动节流刷新写 `call_session`；
 *    窗口、订阅者、去重游标仍是实例内状态。内存未命中但库里仍 ACTIVE 的会话返回 410
 *    （在别的实例上，需 sticky routing），避免把"正在通话"误判成 404；
 *    实例崩溃留下的陈旧 ACTIVE 由 `SessionRegistry` 定时回收为 ABORTED。
 */
@Service
public class SessionManager {

    private static final Logger log = LoggerFactory.getLogger(SessionManager.class);

    /**
     * 规则包占位 ID
     *
     * 当前规则按 version 字符串固化，KieBase 没有数据库主键（与 decision_event 同一取舍）；
     * 接入 rule_package 表后改为真实 id。
     */
    private static final long RULE_PACKAGE_PLACEHOLDER = 1L;

    /**
     * 容量不足时的 Retry-After（秒）
     *
     * 取 5 秒：空闲会话回收默认 60 秒一轮、显式 end 通常更快，
     * 5 秒既不会让调用方打空转，也不至于把"刚腾出的槽位"等太久。
     */
    private static final long CAPACITY_RETRY_AFTER_SECONDS = 5L;

    private final GuardAgent guardAgent;
    private final VersionSelector versionSelector;
    private final ViolationService violationService;
    private final int alertDedupeFrames;
    private final int maxSessions;
    private final int maxSessionsPerTenant;
    private final Duration idleTtl;
    /** 可为 null：单元测试的轻量装配不落库 */
    private final SessionRegistry registry;
    /** 可为 null：降级会话的自动补质检（B-7）；缺失时只记录降级标记 */
    private DegradedAuditTrigger degradedAuditTrigger;
    /** 低置信度阈值（L-2）：低于它即标记 DEGRADED，默认 0.7 */
    private double lowConfidenceThreshold = 0.7;
    /** 容量核算锁：只保护计数与 map 增删，不覆盖 transcript 的业务执行 */
    private final Object capacityLock = new Object();
    private final ConcurrentMap<String, AtomicInteger> perTenantCount = new ConcurrentHashMap<>();
    private final ConcurrentMap<String, ManagedSession> sessions = new ConcurrentHashMap<>();

    /** 单测/轻量装配：不启用容量上限（保持旧构造语义） */
    public SessionManager(
            GuardAgent guardAgent,
            VersionSelector versionSelector,
            ViolationService violationService,
            int alertDedupeFrames) {
        this(guardAgent, versionSelector, violationService, alertDedupeFrames,
                Integer.MAX_VALUE, Integer.MAX_VALUE, 3600L, null);
    }

    @Autowired
    public SessionManager(
            GuardAgent guardAgent,
            VersionSelector versionSelector,
            ViolationService violationService,
            @Value("${aegis.agent.guard.alert-dedupe-frames:3}") int alertDedupeFrames,
            @Value("${aegis.session.max-sessions:5000}") int maxSessions,
            @Value("${aegis.session.max-sessions-per-tenant:1000}") int maxSessionsPerTenant,
            @Value("${aegis.session.idle-ttl-seconds:3600}") long idleTtlSeconds,
            SessionRegistry registry) {
        this.guardAgent = Objects.requireNonNull(guardAgent, "guardAgent cannot be null");
        this.versionSelector = Objects.requireNonNull(versionSelector, "versionSelector cannot be null");
        this.violationService = Objects.requireNonNull(violationService, "violationService cannot be null");
        if (alertDedupeFrames < 1) {
            throw new IllegalArgumentException("alert-dedupe-frames must be positive");
        }
        if (maxSessions < 1 || maxSessionsPerTenant < 1) {
            throw new IllegalArgumentException("session limits must be positive");
        }
        if (idleTtlSeconds < 1) {
            throw new IllegalArgumentException("session idle-ttl-seconds must be positive");
        }
        this.alertDedupeFrames = alertDedupeFrames;
        this.maxSessions = maxSessions;
        this.maxSessionsPerTenant = maxSessionsPerTenant;
        this.idleTtl = Duration.ofSeconds(idleTtlSeconds);
        this.registry = registry;
    }

    /**
     * 可选注入：降级会话补质检（B-7）
     *
     * 用 setter 而不是构造参数：轻量装配（单测）不需要它，也不该被迫传 null。
     */
    @Autowired(required = false)
    public void setDegradedAuditTrigger(DegradedAuditTrigger trigger) {
        this.degradedAuditTrigger = trigger;
    }

    /**
     * 低置信度阈值（L-2）
     *
     * 用 setter 而不是构造参数：轻量装配（单测）不需要它，也不该被迫传默认值。
     */
    @Autowired(required = false)
    public void setLowConfidenceThreshold(
            @Value("${aegis.agent.guard.low-confidence-threshold:0.7}") double threshold) {
        if (threshold <= 0 || threshold > 1) {
            throw new IllegalArgumentException("low-confidence-threshold must be in (0,1]");
        }
        this.lowConfidenceThreshold = threshold;
    }

    // ---------------------------------------------------------------- 生命周期

    public CreatedSession create(String tenantId, String caseId, String agentId, String requestedRuleVersion) {
        String ruleVersion = versionSelector.select(tenantId, requestedRuleVersion);
        CallSession session = CallSession.create(
                new TenantId(tenantId), new CaseId(caseId), new AgentId(agentId),
                RULE_PACKAGE_PLACEHOLDER, ruleVersion);
        List<ManagedSession> expired;
        synchronized (capacityLock) {
            expired = removeExpiredLocked(Instant.now());
            if (sessions.size() >= maxSessions) {
                // B-7：容量不足是"稍后重试"语义，统一 429 + Retry-After；
                // 503 只留给依赖不可用（Redis/外部服务），两者不能混用
                throw SessionCapacityExceededException.globalCapacity(CAPACITY_RETRY_AFTER_SECONDS);
            }
            AtomicInteger tenantCount = perTenantCount.computeIfAbsent(tenantId, key -> new AtomicInteger());
            if (tenantCount.get() >= maxSessionsPerTenant) {
                throw SessionCapacityExceededException.tenantQuota(CAPACITY_RETRY_AFTER_SECONDS);
            }
            sessions.put(session.sessionId().value(), new ManagedSession(session));
            tenantCount.incrementAndGet();
        }
        // 先落元数据再返回：落库失败则创建失败（避免出现"调用方拿到 sessionId 但系统查不到"）
        if (registry != null) {
            registry.created(session);
        }
        // 回收在锁外执行：关闭订阅者/清理 GuardAgent 窗口不阻塞并发创建
        evict(expired);
        log.info("会话创建：session={} tenant={} case={} ruleVersion={}",
                session.sessionId().value(), tenantId, caseId, ruleVersion);
        return new CreatedSession(session.sessionId().value(), ruleVersion, session.startedAt());
    }

    /**
     * 结束会话：分发终态、关闭订阅、回收窗口与 LLM 预算
     */
    public EndedSession end(String sessionId, boolean aborted) {
        // 先更新状态、再移除：并发 transcript 会看到 ACTIVE -> 终态（409），
        // 而不是"会话突然不存在"（404）。两者语义不同，不能互换。
        ManagedSession state = require(sessionId);
        CallSession ended;
        synchronized (state) {
            requireTrackedLocked(sessionId, state);
            ended = aborted ? state.current().abort() : state.current().complete();
            state.update(ended);
            state.closeAll();
        }
        if (sessions.remove(sessionId, state)) {
            releaseTenantSlot(state.tenantId());
        }
        guardAgent.endSession(sessionId);
        persistEnded(sessionId, ended.status());
        // B-7：实时层降级过（转写不可用/积压溢出）的通话，结束后自动补一次离线质检。
        // 放在最后且自吞异常：补质检失败不能把"结束会话"变成失败响应。
        triggerDegradedAudit(state, ended);
        log.info("会话结束：session={} status={} degraded={}",
                sessionId, ended.status(), state.degradedReason() != null);
        return new EndedSession(sessionId, ended.status());
    }

    /**
     * 标记实时稽查降级（B-7 场景 3/4）
     *
     * 语义：**不阻断通话**，但记录"这通电话的实时覆盖不完整"，会话结束时补质检。
     * 与"发现违规"区分开：后者走 violation/告警，不走这里。
     *
     * @param reason 原因（如 transcript-unavailable / backlog-overflow / low-confidence），会被截断到 64 字符
     */
    public void markDegraded(String sessionId, String reason) {
        ManagedSession state = require(sessionId);
        synchronized (state) {
            requireTrackedLocked(sessionId, state);
            state.markDegraded(reason);
        }
        if (registry != null) {
            try {
                registry.markDegraded(sessionId, reason);
            } catch (RuntimeException e) {
                // 降级标记落库失败只影响"重启后能否补质检"，不影响当前会话继续
                log.warn("降级标记落库失败：session={}", sessionId, e);
            }
        }
        log.warn("会话标记为降级（实时稽查覆盖不完整）：session={} reason={}", sessionId, reason);
    }

    private void triggerDegradedAudit(ManagedSession state, CallSession ended) {
        String reason = state.degradedReason();
        if (reason == null || degradedAuditTrigger == null) {
            return;
        }
        try {
            degradedAuditTrigger.onDegradedSessionEnded(
                    ended.tenantId().value(), ended.sessionId().value(), ended.ruleVersion(), reason);
        } catch (RuntimeException e) {
            log.error("降级会话补质检触发失败（忽略）：session={}", ended.sessionId().value(), e);
        }
    }

    // ---------------------------------------------------------------- 转写注入

    public TranscriptOutcome transcript(String sessionId, Speaker speaker, String text) {
        return transcript(sessionId, speaker, text, null, null);
    }

    /**
     * 注入一帧转写，并带上上游的置信度与语种（L-2 / L-4）
     *
     * 低置信度或非普通话**不阻断**（追溯优先，B-7 同口径），但会把会话标记 DEGRADED，
     * 结束后自动补质检。判定本身仍然照常执行：标记的是"这一帧可能听错了"，
     * 不是"这一帧不算数"。
     */
    public TranscriptOutcome transcript(String sessionId, Speaker speaker, String text,
                                        Double confidence, String language) {
        if (confidence != null && confidence < lowConfidenceThreshold) {
            markDegraded(sessionId, "low-confidence");
        }
        if (language != null && !language.isBlank() && !language.toLowerCase(java.util.Locale.ROOT)
                .startsWith("zh")) {
            // L-4：仅声明支持普通话简体；其它语种靠事后质检兜底，而不是假装支持
            markDegraded(sessionId, "unsupported-language");
        }
        ManagedSession state = require(sessionId);
        synchronized (state) {
            requireTrackedLocked(sessionId, state);
            state.touch();
            persistActivity(state, sessionId);
            CallSession session = state.current();
            if (session.status() != SessionStatus.ACTIVE) {
                throw new ResponseStatusException(HttpStatus.CONFLICT,
                        "session is not active: " + session.status());
            }
            GuardDecision decision = guardAgent.inspect(new GuardCommand(
                    session.tenantId().value(),
                    session.caseId().value(),
                    sessionId,
                    speaker,
                    text,
                    session.ruleVersion()));

            List<GuardAlert> fresh = state.filterDuplicates(decision.alerts(), alertDedupeFrames);
            List<PublishedAlert> published = List.of();
            if (!fresh.isEmpty()) {
                List<String> violationIds = violationService.record(
                        session.tenantId().value(), session.caseId().value(), sessionId, fresh);
                published = new ArrayList<>(fresh.size());
                for (int i = 0; i < fresh.size(); i++) {
                    published.add(new PublishedAlert(violationIds.get(i), fresh.get(i)));
                }
                published = List.copyOf(published);
                state.publish(published);
            }
            return new TranscriptOutcome(decision, published);
        }
    }

    // ---------------------------------------------------------------- 订阅

    /**
     * 订阅告警
     *
     * 必须在同一把会话锁内完成"状态检查 + 加入"：否则与 {@link #end} 的 closeAll 竞态时，
     * 新订阅者会被加到一个已经关闭的会话上，永远收不到 complete。
     *
     * @throws ResponseStatusException 404 会话不存在或已结束（已结束的会话不会再有新告警）
     */
    public void subscribe(String sessionId, AlertStream stream) {
        Objects.requireNonNull(stream, "stream cannot be null");
        ManagedSession state = require(sessionId);
        synchronized (state) {
            requireTrackedLocked(sessionId, state);
            if (state.current().status() != SessionStatus.ACTIVE) {
                throw notFound(sessionId);
            }
            state.touch();
            persistActivity(state, sessionId);
            state.subscribers().add(stream);
        }
    }

    /**
     * 取消订阅
     *
     * 会话已结束时静默忽略（断开 SSE/超时后会重试到这里），只留 debug 日志以便排查
     * "客户端声称订阅但收不到告警"这类问题。
     */
    public void unsubscribe(String sessionId, AlertStream stream) {
        ManagedSession state = sessions.get(sessionId);
        if (state == null) {
            log.debug("取消订阅时会话已不存在：session={}", sessionId);
            return;
        }
        state.subscribers().remove(stream);
    }

    /** 当前活跃会话数（指标/测试用） */
    public int activeSessionCount() {
        return sessions.size();
    }

    /**
     * 会话所属租户（对象级授权用）
     *
     * @throws ResponseStatusException 404 会话不存在
     */
    public String tenantOf(String sessionId) {
        return require(sessionId).tenantId();
    }

    /**
     * 空闲会话回收
     *
     * 只移除超过 idle-ttl 的会话：正常结束仍以 {@link #end} 为准，清理任务只是兜底，
     * 防止调用方只创建不结束把堆内存/订阅者拖满（H-03）。
     */
    @Scheduled(fixedDelayString = "${aegis.session.cleanup-interval-ms:60000}")
    public void evictIdleSessions() {
        List<ManagedSession> expired;
        synchronized (capacityLock) {
            expired = removeExpiredLocked(Instant.now());
        }
        evict(expired);
    }

    /**
     * 调用方必须持有 {@link #capacityLock}。
     *
     * 移除前先拿会话锁，并在锁内**重新判定空闲**：否则"判断空闲 -> 等待锁 -> 移除"
     * 期间新到的 transcript/subscribe 会操作一个已经脱离 Map 的会话（返工项：回收竞态）。
     * 锁顺序固定为 capacityLock -> state，transcript/subscribe 只拿 state，不会反向加锁。
     */
    private List<ManagedSession> removeExpiredLocked(Instant now) {
        List<ManagedSession> expired = new ArrayList<>();
        for (Map.Entry<String, ManagedSession> entry : sessions.entrySet()) {
            ManagedSession state = entry.getValue();
            if (state.idleFor(now).compareTo(idleTtl) < 0) {
                continue;
            }
            synchronized (state) {
                // 等锁期间可能已有新帧/订阅把它续活，重新判定后再移除
                if (state.idleFor(Instant.now()).compareTo(idleTtl) < 0) {
                    continue;
                }
                if (sessions.remove(entry.getKey(), state)) {
                    releaseTenantSlot(state.tenantId());
                    expired.add(state);
                }
            }
        }
        return expired;
    }

    /** 会话锁内的 Map 身份确认：被并发回收到 Map 之外的会话一律按 404 处理 */
    private void requireTrackedLocked(String sessionId, ManagedSession state) {
        if (sessions.get(sessionId) != state) {
            throw notFound(sessionId);
        }
    }

    private void evict(List<ManagedSession> expired) {
        for (ManagedSession state : expired) {
            String sessionId = state.current().sessionId().value();
            try {
                synchronized (state) {
                    state.closeAll();
                }
            } catch (RuntimeException e) {
                log.warn("空闲会话关闭订阅者失败（忽略）：session={}", sessionId, e);
            }
            guardAgent.endSession(sessionId);
            persistEnded(sessionId, SessionStatus.ABORTED);
            log.info("空闲会话已回收：session={} tenant={} idleSeconds={}",
                    sessionId, state.tenantId(), state.idleSeconds(Instant.now()));
        }
    }

    private void releaseTenantSlot(String tenantId) {
        synchronized (capacityLock) {
            perTenantCount.computeIfPresent(tenantId,
                    (key, count) -> count.decrementAndGet() <= 0 ? null : count);
        }
    }

    private ManagedSession require(String sessionId) {
        ManagedSession state = sessionId == null ? null : sessions.get(sessionId);
        if (state != null) {
            return state;
        }
        // 内存没有但库里仍 ACTIVE：会话在别的实例上（多实例需 sticky routing），明确 410 而不是 404
        if (registry != null && registry.activeElsewhere(sessionId)) {
            throw new ResponseStatusException(HttpStatus.GONE,
                    "session is active on another instance; use sticky routing");
        }
        throw notFound(sessionId);
    }

    /** 活动时间落库（节流 5 秒，避免每帧一次写） */
    private void persistActivity(ManagedSession state, String sessionId) {
        if (registry == null) {
            return;
        }
        Instant now = Instant.now();
        if (state.markPersisted(now)) {
            try {
                registry.touched(sessionId, now);
            } catch (RuntimeException e) {
                // 活动刷新是尽力而为：失败不回滚本帧稽查结果
                log.warn("会话活动时间落库失败：session={}", sessionId, e);
            }
        }
    }

    /** 终态落库（尽力而为；失败保留内存终态并记录错误） */
    private void persistEnded(String sessionId, SessionStatus status) {
        if (registry == null) {
            return;
        }
        try {
            registry.ended(sessionId, status);
        } catch (RuntimeException e) {
            log.error("会话终态落库失败：session={} status={}", sessionId, status, e);
        }
    }

    private static ResponseStatusException notFound(String sessionId) {
        // 错误响应体不回显 sessionId（调用方已从路径知道它；避免把可用作枚举探测的响应体放大）
        return new ResponseStatusException(HttpStatus.NOT_FOUND, "session not found");
    }

    // ---------------------------------------------------------------- 值对象

    public record CreatedSession(String sessionId, String ruleVersion, Instant startedAt) {
    }

    public record EndedSession(String sessionId, SessionStatus status) {
    }

    public record TranscriptOutcome(GuardDecision decision, List<PublishedAlert> published) {

        public TranscriptOutcome {
            Objects.requireNonNull(decision, "decision cannot be null");
            published = published == null ? List.of() : List.copyOf(published);
        }
    }

    /** 单会话状态：聚合根 + 订阅者 + 去重游标 */
    private static final class ManagedSession {

        private CallSession current;
        private final List<AlertStream> subscribers = new CopyOnWriteArrayList<>();
        /** ruleId -> 最近一次推送的窗口序号 */
        private final Map<String, Long> lastAlertSeq = new HashMap<>();
        /** 最近一次活动时间：创建/注入/订阅都会刷新，供空闲回收判断 */
        private volatile Instant lastActivityAt;
        /** 最近一次活动时间落库时间（节流 5 秒） */
        private volatile Instant lastPersistedAt;
        /** 降级原因（B-7）；null 表示实时稽查正常 */
        private volatile String degradedReason;

        private ManagedSession(CallSession session) {
            this.current = session;
            this.lastActivityAt = Instant.now();
            this.lastPersistedAt = this.lastActivityAt;
        }

        /** @return true 表示本次需要落库（距上次落库 >= 5 秒） */
        private boolean markPersisted(Instant now) {
            Instant last = lastPersistedAt;
            if (now.isBefore(last.plusSeconds(5))) {
                return false;
            }
            lastPersistedAt = now;
            return true;
        }

        private String tenantId() {
            return current.tenantId().value();
        }

        private void touch() {
            this.lastActivityAt = Instant.now();
        }

        /** 只记录第一条原因：首个故障通常才是根因，后面的多是它的连锁反应 */
        private void markDegraded(String reason) {
            if (this.degradedReason == null) {
                this.degradedReason = reason;
            }
        }

        private String degradedReason() {
            return degradedReason;
        }

        private Duration idleFor(Instant now) {
            return Duration.between(lastActivityAt, now);
        }

        private long idleSeconds(Instant now) {
            return Math.max(0L, idleFor(now).toSeconds());
        }

        private CallSession current() {
            return current;
        }

        private void update(CallSession session) {
            this.current = session;
        }

        private List<AlertStream> subscribers() {
            return subscribers;
        }

        /**
         * 按"最近 N 帧"去重：同一 ruleId 在 N 帧内只推一次。
         *
         * 先更新游标再返回，保证同一帧内重复出现的同一 ruleId 也只推一次。
         */
        private List<GuardAlert> filterDuplicates(List<GuardAlert> alerts, int dedupeFrames) {
            List<GuardAlert> fresh = new ArrayList<>(alerts.size());
            for (GuardAlert alert : alerts) {
                long seq = alert.windowSeq();
                Long last = lastAlertSeq.get(alert.ruleId());
                if (last != null && seq - last < dedupeFrames) {
                    continue;
                }
                lastAlertSeq.put(alert.ruleId(), seq);
                fresh.add(alert);
            }
            return fresh;
        }

        private void publish(List<PublishedAlert> alerts) {
            for (PublishedAlert alert : alerts) {
                for (AlertStream subscriber : subscribers) {
                    try {
                        subscriber.send(alert);
                    } catch (RuntimeException e) {
                        // 单通道故障：摘除后继续，不能影响其他订阅者与本帧稽查结果
                        log.warn("告警推送通道异常，摘除订阅者：session={} ruleId={}",
                                current.sessionId().value(), alert.alert().ruleId(), e);
                        subscribers.remove(subscriber);
                    }
                }
            }
        }

        private void closeAll() {
            for (AlertStream subscriber : subscribers) {
                try {
                    subscriber.complete();
                } catch (RuntimeException e) {
                    log.debug("关闭订阅者失败（忽略）：session={}", current.sessionId().value(), e);
                }
            }
            subscribers.clear();
        }
    }
}
