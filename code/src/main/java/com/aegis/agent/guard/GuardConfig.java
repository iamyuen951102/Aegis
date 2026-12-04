package com.aegis.agent.guard;

import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/**
 * 事中稽查装配
 *
 * 两个职责：
 * 1. **LLM 未接入时的兜底**：{@code aegis.llm.api-key} 为空即未配置，默认使用不确认实现，
 *    命中全部采信规则。后续接入真实模型只需新增 {@link GuardConfirmer} 实现并注册 Bean。
 * 2. **超时执行器**：二次确认跑在独立虚拟线程执行器上，3 秒超时才有意义
 *    （同步执行器会让"超时"退化成"等它跑完"）。不直接复用 Spring 的
 *    {@code applicationTaskExecutor}，是为了避免与 {@code taskScheduler} 双 Executor 歧义，
 *    同时这里都是阻塞调用，独立池更容易观测。
 */
@Configuration
public class GuardConfig {

    @Bean
    @ConditionalOnMissingBean(GuardConfirmer.class)
    public GuardConfirmer passthroughGuardConfirmer() {
        return new PassthroughGuardConfirmer();
    }

    /** 虚拟线程执行器：阻塞等待模型响应，不占平台线程；容器关闭时一并关闭 */
    @Bean(name = "guardConfirmationExecutor", destroyMethod = "close")
    public ExecutorService guardConfirmationExecutor() {
        return Executors.newVirtualThreadPerTaskExecutor();
    }
}
