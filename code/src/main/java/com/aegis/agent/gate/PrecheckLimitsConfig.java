package com.aegis.agent.gate;

import java.time.ZoneId;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/**
 * 频次阈值装配
 *
 * 单独成 Bean 而不是塞进 PrecheckService 的构造参数：阈值有 11 个，
 * 直接注入会让构造函数难以阅读，单测也不好造。
 */
@Configuration
public class PrecheckLimitsConfig {

    @Bean
    public PrecheckLimits precheckLimitsDefaults(
            @Value("${aegis.limiter.precheck.case.daily-limit:3}") int caseDaily,
            @Value("${aegis.limiter.precheck.case.window-hours:3}") int caseWindowHours,
            @Value("${aegis.limiter.precheck.case.window-limit:2}") int caseWindowLimit,
            @Value("${aegis.limiter.precheck.phone.daily-limit:2}") int phoneDaily,
            @Value("${aegis.limiter.precheck.phone.window-hours:3}") int phoneWindowHours,
            @Value("${aegis.limiter.precheck.phone.window-limit:1}") int phoneWindowLimit,
            @Value("${aegis.limiter.precheck.phone.min-interval-minutes:120}") long phoneMinIntervalMinutes,
            @Value("${aegis.limiter.precheck.agent.daily-limit:60}") int agentDaily,
            @Value("${aegis.limiter.precheck.agent.window-hours:1}") int agentWindowHours,
            @Value("${aegis.limiter.precheck.agent.window-limit:12}") int agentWindowLimit,
            @Value("${aegis.limiter.precheck.zone:Asia/Shanghai}") String zone,
            @Value("${aegis.limiter.precheck.fail-closed-on-error:true}") boolean failClosedOnError) {
        return new PrecheckLimits(caseDaily, caseWindowHours, caseWindowLimit,
                phoneDaily, phoneWindowHours, phoneWindowLimit, phoneMinIntervalMinutes,
                agentDaily, agentWindowHours, agentWindowLimit,
                ZoneId.of(zone), failClosedOnError);
    }

    /** 热更新的阈值持有者（管理端 PUT /api/v1/admin/limits 修改的是它） */
    @Bean
    public PrecheckLimitsHolder precheckLimitsHolder(PrecheckLimits precheckLimitsDefaults) {
        return new PrecheckLimitsHolder(precheckLimitsDefaults);
    }
}
