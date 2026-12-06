package com.aegis.rule.config;

import com.aegis.rule.DrlRuleBaseFactory;
import com.aegis.rule.RuleBaseCatalog;
import com.aegis.rule.RuleExecutionService;
import com.aegis.rule.RuleMetadataResolver;
import com.aegis.rule.TenantGrayRouter;
import org.kie.api.KieBase;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/**
 * Drools 装配
 *
 * 启动时序：解析 classpath 下全部 DRL -> 编译 KieBase -> 全量校验规则元数据 -> 注册到版本目录。
 * 任一步失败都会让应用启动失败（fail-fast），避免坏规则在呼叫链路上才暴露。
 *
 * 版本与灰度：
 * - 启动时加载的 KieBase 注册为 {@code aegis.rule-engine.version}（默认 2.3.0）
 * - {@link TenantGrayRouter} 按租户稳定哈希决定灰度版本；热更新通过
 *   {@link RuleBaseCatalog#register(String, KieBase)} 原子替换，执行服务会自动感知。
 */
@Configuration
public class DroolsConfig {

    /**
     * 默认加载 classpath:rules/ 下所有 DRL（含子目录），**一次编译同时得到内容哈希**
     *
     * 只编译一次：哈希与 KieBase 必须来自同一批字节，否则哈希描述的就不是实际生效的规则。
     */
    @Bean
    public DrlRuleBaseFactory.LoadedRuleBase aegisLoadedRuleBase(
            @Value("${aegis.rule-engine.drl-location:classpath*:rules/**/*.drl}") String drlLocation) {
        DrlRuleBaseFactory.LoadedRuleBase loaded = DrlRuleBaseFactory.fromClasspathWithHash(drlLocation);
        new RuleMetadataResolver().validateAll(loaded.kieBase());
        return loaded;
    }

    @Bean
    public KieBase aegisKieBase(DrlRuleBaseFactory.LoadedRuleBase aegisLoadedRuleBase) {
        return aegisLoadedRuleBase.kieBase();
    }

    @Bean
    public RuleMetadataResolver ruleMetadataResolver() {
        return new RuleMetadataResolver();
    }

    @Bean
    public RuleBaseCatalog ruleBaseCatalog(
            DrlRuleBaseFactory.LoadedRuleBase aegisLoadedRuleBase,
            @Value("${aegis.rule-engine.version:2.3.0}") String activeVersion) {
        return new RuleBaseCatalog(activeVersion, aegisLoadedRuleBase.kieBase(),
                aegisLoadedRuleBase.contentHash());
    }

    @Bean
    public RuleExecutionService ruleExecutionService(RuleBaseCatalog ruleBaseCatalog, RuleMetadataResolver resolver) {
        RuleExecutionService service = new RuleExecutionService(ruleBaseCatalog, resolver);
        // 启动预热：把首次判定 60-70ms 的冷启动尖峰挪到启动期（闸门预算 50ms）
        service.warmUp();
        return service;
    }

    /**
     * 租户灰度路由
     *
     * 当前仅完成"路由能力 + 稳定性验证"，调用方（Gate/Guard Agent）在 P3 接入；
     * 在此之前 gray-percent 默认 0，不影响线上判定口径。
     */
    @Bean
    public TenantGrayRouter tenantGrayRouter(
            @Value("${aegis.rule-engine.gray-percent:0}") int grayPercent) {
        return new TenantGrayRouter(grayPercent);
    }
}
