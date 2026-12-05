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
 * @param todayCallCount 该债务人今日已呼次数（调用方自报，仅作提示；服务端另用 frequencyExceeded）
 * @param frequencyExceeded 服务端限流判定为超限（与调用方自报的 todayCallCount 相互独立）
 * @param blacklistState 黑名单三态：BLOCKED 拦截、CLEAR 放行、UNKNOWN **同样拦截**
 *                       （缓存/存储不可用时不能放行 —— 放行的代价是客诉，拦错的代价是少打一通）
 *
 * 注意：**没有** {@code inBlacklist} 字段。黑名单事实只能来自服务端缓存（{@code blacklistState}），
 * 调用方自报的黑名单状态既不可信，也曾出现"传了 true 但被判 CLEAR"的 fail-open 风险（历史缺陷 H-05）。
 */
public record PrecheckFact(
        String tenantId,
        String caseId,
        String agentId,
        int localHour,
        int todayCallCount,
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

    /** 兼容"三态但无频次结果"的调用 */
    public PrecheckFact(String tenantId, String caseId, String agentId, int localHour,
                        int todayCallCount, BlacklistState blacklistState) {
        this(tenantId, caseId, agentId, localHour, todayCallCount, blacklistState, false);
    }

    /** 未接黑名单能力时的默认事实（预热/纯规则测试）：按 CLEAR 处理，生产路径必须显式传三态 */
    public PrecheckFact(String tenantId, String caseId, String agentId, int localHour,
                        int todayCallCount) {
        this(tenantId, caseId, agentId, localHour, todayCallCount, BlacklistState.CLEAR, false);
    }
}
