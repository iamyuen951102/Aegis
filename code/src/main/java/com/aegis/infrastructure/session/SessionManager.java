package com.aegis.infrastructure.session;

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
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentMap;
import java.util.concurrent.CopyOnWriteArrayList;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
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

    private final GuardAgent guardAgent;
    private final VersionSelector versionSelector;
    private final ViolationService violationService;
    private final int alertDedupeFrames;
    private final ConcurrentMap<String, ManagedSession> sessions = new ConcurrentHashMap<>();

    public SessionManager(
            GuardAgent guardAgent,
            VersionSelector versionSelector,
            ViolationService violationService,
            @Value("${aegis.agent.guard.alert-dedupe-frames:3}") int alertDedupeFrames) {
        this.guardAgent = Objects.requireNonNull(guardAgent, "guardAgent cannot be null");
        this.versionSelector = Objects.requireNonNull(versionSelector, "versionSelector cannot be null");
        this.violationService = Objects.requireNonNull(violationService, "violationService cannot be null");
        if (alertDedupeFrames < 1) {
            throw new IllegalArgumentException("alert-dedupe-frames must be positive");
        }
        this.alertDedupeFrames = alertDedupeFrames;
    }

    // ---------------------------------------------------------------- 生命周期

    public CreatedSession create(String tenantId, String caseId, String agentId, String requestedRuleVersion) {
        String ruleVersion = versionSelector.select(tenantId, requestedRuleVersion);
        CallSession session = CallSession.create(
                new TenantId(tenantId), new CaseId(caseId), new AgentId(agentId),
                RULE_PACKAGE_PLACEHOLDER, ruleVersion);
        sessions.put(session.sessionId().value(), new ManagedSession(session));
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
            ended = aborted ? state.current().abort() : state.current().complete();
            state.update(ended);
            state.closeAll();
        }
        sessions.remove(sessionId, state);
        guardAgent.endSession(sessionId);
        log.info("会话结束：session={} status={}", sessionId, ended.status());
        return new EndedSession(sessionId, ended.status());
    }

    // ---------------------------------------------------------------- 转写注入

    public TranscriptOutcome transcript(String sessionId, Speaker speaker, String text) {
        ManagedSession state = require(sessionId);
        synchronized (state) {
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
            if (state.current().status() != SessionStatus.ACTIVE) {
                throw notFound(sessionId);
            }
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

    private ManagedSession require(String sessionId) {
        ManagedSession state = sessionId == null ? null : sessions.get(sessionId);
        if (state == null) {
            throw notFound(sessionId);
        }
        return state;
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

        private ManagedSession(CallSession session) {
            this.current = session;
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
