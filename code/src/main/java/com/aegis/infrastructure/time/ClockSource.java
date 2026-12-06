package com.aegis.infrastructure.time;

import java.time.Instant;

/**
 * 时间来源（N-1）
 *
 * 为什么单独抽象：租约/过期的判断必须来自**单一权威时钟**。
 * 应用时钟在多个实例之间会漂移（NTP 校正、虚拟机暂停、容器节流），
 * 用它的后果是"一个实例认为租约还没到期，另一个已经判定过期"，
 * 于是出现重复执行，或者任务永久卡在 RUNNING。
 *
 * 生产实现是 {@link DatabaseClock}（读数据库 `CURRENT_TIMESTAMP`）；
 * 单测注入固定时间，不必 sleep 等过期。
 */
public interface ClockSource {

    /** 当前时间（UTC） */
    Instant now();
}
