package com.aegis.agent.audit;

import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/**
 * 事后质检装配
 *
 * 批量质检是典型的"阻塞 + IO/规则混跑"，用虚拟线程执行器：一批 500 通电话时，
 * 每个会话一个虚拟线程，语义上仍是"每通独立判定"，不必手工调线程池大小。
 * 容器关闭时一并关闭。
 */
@Configuration
public class AuditConfig {

    @Bean(name = "auditExecutor", destroyMethod = "close")
    public ExecutorService auditExecutor() {
        return Executors.newVirtualThreadPerTaskExecutor();
    }
}
