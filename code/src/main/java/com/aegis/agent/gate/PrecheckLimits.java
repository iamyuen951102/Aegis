package com.aegis.agent.gate;

import java.time.Duration;
import java.time.ZoneId;

/**
 * 事前闸门的频次/冷却阈值（一个对象装下，避免构造函数膨胀）
 *
 * 三档维度，每档两条窗口规则：自然日 N 次 + 每 M 小时 K 次。
 * 「M 小时」是**分区窗口**（按本地零点对齐切分，如 00-03、03-06），不是滚动窗口 ——
 * 滚动窗口需要跨桶读取，代价更高；分区窗口在催收场景已足够（并在文档中注明）。
 *
 * @param caseDaily         同一案件每日上限
 * @param caseWindowHours   案件窗口长度（小时）
 * @param caseWindowLimit   案件窗口内上限
 * @param phoneDaily        同一号码每日上限
 * @param phoneWindowHours  号码窗口长度
 * @param phoneWindowLimit  号码窗口内上限
 * @param phoneMinIntervalMinutes 同号码两次外呼的最小间隔（分钟），0 表示不启用
 * @param agentDaily        同一坐席每日上限
 * @param agentWindowHours  坐席窗口长度
 * @param agentWindowLimit  坐席窗口内上限
 * @param zone              业务时区（日界/窗口按本地时间切分）
 * @param failClosedOnError 限流存储故障时是否也拦截
 */
public record PrecheckLimits(
        int caseDaily, int caseWindowHours, int caseWindowLimit,
        int phoneDaily, int phoneWindowHours, int phoneWindowLimit, long phoneMinIntervalMinutes,
        int agentDaily, int agentWindowHours, int agentWindowLimit,
        ZoneId zone, boolean failClosedOnError) {

    public PrecheckLimits {
        requirePositive(caseDaily, "caseDaily");
        requirePositive(caseWindowHours, "caseWindowHours");
        requirePositive(caseWindowLimit, "caseWindowLimit");
        requirePositive(phoneDaily, "phoneDaily");
        requirePositive(phoneWindowHours, "phoneWindowHours");
        requirePositive(phoneWindowLimit, "phoneWindowLimit");
        requirePositive(agentDaily, "agentDaily");
        requirePositive(agentWindowHours, "agentWindowHours");
        requirePositive(agentWindowLimit, "agentWindowLimit");
        if (phoneMinIntervalMinutes < 0) {
            throw new IllegalArgumentException("phoneMinIntervalMinutes cannot be negative");
        }
        if (zone == null) {
            throw new IllegalArgumentException("zone cannot be null");
        }
    }

    public Duration phoneMinInterval() {
        return Duration.ofMinutes(phoneMinIntervalMinutes);
    }

    private static void requirePositive(int value, String name) {
        if (value <= 0) {
            throw new IllegalArgumentException(name + " must be positive but was " + value);
        }
    }
}
