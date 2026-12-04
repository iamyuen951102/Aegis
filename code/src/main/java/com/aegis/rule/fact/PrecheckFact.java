package com.aegis.rule.fact;

import com.aegis.infrastructure.cache.BlacklistState;
import java.util.Objects;

/**
 * 事前闸门事实（Drools Fact）
 *
 * 用 record 而非 Map：
 * 1. 字段类型在编译期确定，DRL 约束里的拼写错误在 KieBase 构建期即报错
 * 2. RETE 网络按类型索引，比 Map 取值更快
 * 3. 不可变，可安全地被多个虚拟线程共享
 *
 * @param tenantId       租户
 * @param caseId         案件
 * @param agentId        坐席（系统自动外呼场景可为 null，故不做非空校验）
 * @param localHour      本地小时（0-23）
 * @param todayCallCount 该债务人今日已呼次数
 * @param inBlacklist    是否在禁呼名单（**已废弃**：由 {@code blacklistState} 取代，仅兼容旧调用）
 * @param frequencyExceeded 服务端限流判定为超限（与调用方自报的 todayCallCount 相互独立）
 * @param blacklistState 黑名单三态：BLOCKED 拦截、CLEAR 放行、UNKNOWN **同样拦截**
 *                       （缓存/存储不可用时不能放行 —— 放行的代价是客诉，拦错的代价是少打一通）
 */
public record PrecheckFact(
        String tenantId,
        String caseId,
        String agentId,
        int localHour,
        int todayCallCount,
        boolean inBlacklist,
        BlacklistState blacklistState,
        boolean frequencyExceeded
) {

    public PrecheckFact {
        Objects.requireNonNull(tenantId, "tenantId cannot be null");
        if (tenantId.isBlank()) {
            throw new IllegalArgumentException("tenantId cannot be blank");
        }
        Objects.requireNonNull(caseId, "caseId cannot be null");
        if (caseId.isBlank()) {
            throw new IllegalArgumentException("caseId cannot be blank");
        }
        if (localHour < 0 || localHour > 23) {
            throw new IllegalArgumentException("localHour must be within 0-23 but was " + localHour);
        }
        if (todayCallCount < 0) {
            throw new IllegalArgumentException("todayCallCount cannot be negative");
        }
        Objects.requireNonNull(blacklistState, "blacklistState cannot be null");
    }

    /** 兼容旧调用：true -> BLOCKED，false -> CLEAR（无法表达 UNKNOWN，勿用于新代码） */
    public PrecheckFact(String tenantId, String caseId, String agentId, int localHour,
                        int todayCallCount, boolean inBlacklist) {
        this(tenantId, caseId, agentId, localHour, todayCallCount, inBlacklist,
                inBlacklist ? BlacklistState.BLOCKED : BlacklistState.CLEAR, false);
    }

    /** 兼容"三态但无频次结果"的调用 */
    public PrecheckFact(String tenantId, String caseId, String agentId, int localHour,
                        int todayCallCount, boolean inBlacklist, BlacklistState blacklistState) {
        this(tenantId, caseId, agentId, localHour, todayCallCount, inBlacklist, blacklistState, false);
    }
}
