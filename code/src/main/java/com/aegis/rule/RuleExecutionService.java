package com.aegis.rule;

import com.aegis.domain.decision.RuleHit;
import com.aegis.rule.fact.AuditFact;
import com.aegis.rule.fact.PrecheckFact;
import com.aegis.rule.fact.WindowFact;
import java.util.List;
import java.util.Objects;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentMap;
import org.kie.api.KieBase;
import org.kie.api.event.rule.AfterMatchFiredEvent;
import org.kie.api.event.rule.DefaultAgendaEventListener;
import org.kie.api.runtime.StatelessKieSession;

/**
 * 规则执行服务：Fact -> 命中列表（RuleHit）
 *
 * 关键设计：
 * 1. **版本化**：调用方按会话固化的 ruleVersion 取对应 KieBase，保证整通会话判定口径一致
 *    （{@link #evaluate(String, Object)}）；不传版本时用目录默认版本。
 * 2. **线程安全**：StatelessKieSession 按版本缓存并共享；命中结果由 {@link HitCollector}
 *    按调用线程隔离收集（虚拟线程各持独立副本），无需加锁。
 * 3. **热更新安全**：缓存项记录构建它的 KieBase 身份；目录里同版本被替换后，
 *    下一次判定会自动重建会话，不会继续用旧规则。
 */
public final class RuleExecutionService {

    private final RuleBaseCatalog catalog;
    private final RuleMetadataResolver resolver;
    private final HitCollector collector = new HitCollector();
    private final ConcurrentMap<String, SessionHolder> sessions = new ConcurrentHashMap<>();

    /** 单版本便捷构造（测试与简单场景） */
    public RuleExecutionService(KieBase kieBase, RuleMetadataResolver resolver) {
        this(new RuleBaseCatalog("default", kieBase), resolver);
    }

    public RuleExecutionService(RuleBaseCatalog catalog, RuleMetadataResolver resolver) {
        this.catalog = Objects.requireNonNull(catalog, "catalog cannot be null");
        this.resolver = Objects.requireNonNull(resolver, "resolver cannot be null");
    }

    /**
     * 启动预热：为目录中每个版本预建 StatelessKieSession 并跑一次"不命中"的判定
     *
     * 实测：首次 evaluate 因 KieBase 运行时初始化会出现 60-70ms 尖峰，预热后热调用 <1ms。
     * 事前闸门预算 50ms，因此必须把尖峰挪到启动期。
     * 预热输入（12 点、空窗口、60 秒正常通话）不会命中任何规则，不产生副作用。
     */
    public void warmUp() {
        for (String version : catalog.versions()) {
            evaluate(version, new PrecheckFact("warmup", "warmup", null, 12, 0, false));
            evaluate(version, new WindowFact("warmup", "", List.of(), 0L));
            evaluate(version, new AuditFact("warmup", null, null, 60, "COMPLETED"));
        }
    }

    /** 用目录默认版本判定 */
    public List<RuleHit> evaluate(Object fact) {
        return evaluate(catalog.defaultVersion(), fact);
    }

    /**
     * 校验版本已注册（提交期 fail-fast）
     *
     * 批量/异步任务的调用方（如事后质检）应在**提交时**校验版本：
     * 否则未知版本会变成"每一通会话都失败"，把配置错误伪装成数据问题。
     * 调用约定：必须在**提交线程内同步调用**（不要在异步闭包里延迟校验），
     * 这样异常才能映射成 4xx 而不是一个"跑完才发现全失败"的任务。
     *
     * @throws IllegalStateException 版本未在目录中注册
     */
    public void requireVersion(String ruleVersion) {
        catalog.require(Objects.requireNonNull(ruleVersion, "ruleVersion cannot be null"));
    }

    /**
     * 用指定规则版本判定（会话级版本固化入口）
     *
     * @throws IllegalStateException 版本未在目录中注册
     */
    public List<RuleHit> evaluate(String ruleVersion, Object fact) {
        Objects.requireNonNull(fact, "fact cannot be null");
        SessionHolder holder = sessionFor(ruleVersion);
        try (HitCollector.Scope scope = collector.open()) {
            holder.session().execute(fact);
            return scope.hits();
        }
    }

    /**
     * 解析版本对应的会话
     *
     * 语义说明（有意为之的"最终一致"）：catalog.require 与 compute 之间存在极小时间窗口，
     * 若恰在此时发生同版本热替换，本次判定可能仍用旧 KieBase；下一次判定即刷新。
     * 合规上可接受（同一次判定不会混用两套规则），也避免了为热更新引入全局锁。
     */
    private SessionHolder sessionFor(String ruleVersion) {
        KieBase current = catalog.require(ruleVersion);
        String key = ruleVersion.trim();
        return sessions.compute(key, (version, existing) -> {
            if (existing != null && existing.kieBase() == current) {
                return existing;
            }
            return newSession(current);
        });
    }

    private SessionHolder newSession(KieBase kieBase) {
        StatelessKieSession session = kieBase.newStatelessKieSession();
        session.addEventListener(new DefaultAgendaEventListener() {
            @Override
            public void afterMatchFired(AfterMatchFiredEvent event) {
                collector.collect(resolver.toRuleHit(event.getMatch().getRule(), snippetOf(event)));
            }
        });
        return new SessionHolder(kieBase, session);
    }

    /** 事中稽查可用 Fact 上的原话作为命中片段；事前/事后闸门无片段 */
    private static String snippetOf(AfterMatchFiredEvent event) {
        for (Object object : event.getMatch().getObjects()) {
            if (object instanceof WindowFact window && window.text() != null) {
                return window.text();
            }
        }
        return null;
    }

    /** 会话缓存项：KieBase 身份用于感知同版本热更新 */
    private record SessionHolder(KieBase kieBase, StatelessKieSession session) {
    }
}
