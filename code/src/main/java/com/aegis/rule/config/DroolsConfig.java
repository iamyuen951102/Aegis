package com.aegis.rule.config;

import com.aegis.rule.DrlRuleBaseFactory;
import com.aegis.rule.RuleExecutionService;
import com.aegis.rule.RuleMetadataResolver;
import org.kie.api.KieBase;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/**
 * Drools 装配
 *
 * 启动时序：解析 classpath 下全部 DRL -> 编译 KieBase -> 全量校验规则元数据。
 * 任一步失败都会让应用启动失败（fail-fast），避免坏规则在呼叫链路上才暴露。
 *
 * 已知限制：KieBase 仅在启动时构建一次，**不支持运行期热更新**；
 * 多版本并存 / 租户灰度 / 热更新由 P2 的 RuleBaseCatalog + KieContainer.updateToVersion 提供。
 */
@Configuration
public class DroolsConfig {

    /**
     * 默认加载 classpath:rules/ 下所有 DRL（含子目录）
     */
    @Bean
    public KieBase aegisKieBase(
            @Value("${aegis.rule-engine.drl-location:classpath*:rules/**/*.drl}") String drlLocation) {
        KieBase kieBase = DrlRuleBaseFactory.fromClasspath(drlLocation);
        new RuleMetadataResolver().validateAll(kieBase);
        return kieBase;
    }

    @Bean
    public RuleMetadataResolver ruleMetadataResolver() {
        return new RuleMetadataResolver();
    }

    @Bean
    public RuleExecutionService ruleExecutionService(KieBase aegisKieBase, RuleMetadataResolver resolver) {
        return new RuleExecutionService(aegisKieBase, resolver);
    }
}
