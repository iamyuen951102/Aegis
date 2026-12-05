package com.aegis.rule;

import com.aegis.domain.decision.RuleHit;
import com.aegis.rule.fact.AuditFact;
import com.aegis.rule.fact.PrecheckFact;
import com.aegis.rule.fact.WindowFact;
import java.util.List;
import java.util.Objects;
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
 * 2. **线程安全**：每次判定新建一个 StatelessKieSession，KieBase 本身是线程安全且
 *    创建会话开销很小。**不共享会话**：Drools 的 KieSession/StatelessKieSession 不是
 *    线程安全对象，跨线程复用会让监听器状态与命中结果串线（历史缺陷 M-01）。
 *    命中结果由 {@link HitCollector} 按调用线程隔离收集，无需加锁。
 * 3. **热更新安全**：每次判定都按当前目录取 KieBase，同版本被替换后下一次判定即生效。
 */
public final class RuleExecutionService {

    private final RuleBaseCatalog catalog;
    private final RuleMetadataResolver resolver;
    private final HitCollector collector = new HitCollector();

    /** 单版本便捷构造（测试与简单场景） */
    public RuleExecutionService(KieBase kieBase, RuleMetadataResolver resolver) {
        this(new RuleBaseCatalog("default", kieBase), resolver);
    }

    public RuleExecutionService(RuleBaseCatalog catalog, RuleMetadataResolver resolver) {
        this.catalog = Objects.requireNonNull(catalog, "catalog cannot be null");
        this.resolver = Objects.requireNonNull(resolver, "resolver cannot be null");
    }

    /**
     * 启动预热：为目录中每个版本预建会话并跑一次"不命中"的判定
     *
     * 实测：首次 evaluate 因 KieBase 运行时初始化会出现 60-70ms 尖峰，预热后热调用 <1ms。
     * 事前闸门预算 50ms，因此必须把尖峰挪到启动期。
     * 预热输入（12 点、空窗口、60 秒正常通话）不会命中任何规则，不产生副作用。
     */
    public void warmUp() {
        for (String version : catalog.versions()) {
            evaluate(version, new PrecheckFact("warmup", "warmup", null, 12, 0));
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
        KieBase kieBase = catalog.require(ruleVersion);
        StatelessKieSession session = newSession(kieBase);
        try (HitCollector.Scope scope = collector.open()) {
            session.execute(fact);
            return scope.hits();
        }
    }

    /**
     * 每次判定独立会话：Drools 会话非线程安全，且会话创建绑定 KieBase 运行时，
     * 开销远小于一次规则执行（预热已消除首次初始化尖峰）。
     */
    private StatelessKieSession newSession(KieBase kieBase) {
        StatelessKieSession session = kieBase.newStatelessKieSession();
        session.addEventListener(new DefaultAgendaEventListener() {
            @Override
            public void afterMatchFired(AfterMatchFiredEvent event) {
                collector.collect(resolver.toRuleHit(event.getMatch().getRule(), snippetOf(event)));
            }
        });
        return session;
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
}
