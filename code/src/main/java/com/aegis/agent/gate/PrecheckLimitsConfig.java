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

    /**
     * 全应用唯一的阈值持有者。
     *
     * 这里只创建"默认值版"，真正的库值由 {@code PrecheckLimitsService} 构造时写入同一个实例。
     * **禁止**在 {@code @Bean} 方法里手工 {@code new PrecheckLimitsService(...)}：
     * 那会造出第二个 Holder，管理端改的与服务端判定读的不是同一个对象（历史缺陷 H-02）。
     */
    @Bean
    public PrecheckLimitsHolder precheckLimitsHolder(PrecheckLimits precheckLimitsDefaults) {
        return new PrecheckLimitsHolder(precheckLimitsDefaults);
    }
}
