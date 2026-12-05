package com.aegis.agent.gate;

import java.util.Objects;

/**
 * 频次阈值持有者：支持**运行时热更新**（管理端改完立刻生效，无需重启）
 *
 * 用 volatile 而非 AtomicReference：写入的是不可变 record，整体替换即可，
 * 读方拿到的永远是某个完整版本，不会看到"一半新一半旧"。
 *
 * **全应用只能有一个实例**：管理端写入和事前判定读取必须是同一个 Holder，
 * 否则会出现"PUT 返回成功但判定仍用旧阈值"。因此本类不加 {@code @Component}，
 * 由 {@code PrecheckLimitsConfig} 只声明一个 Bean，{@code PrecheckLimitsService} 注入它。
 *
 * 持久化：由 {@code PrecheckLimitsService} 在构造时从数据库加载/初始化，
 * 重启沿用库里的值，不会被 yml 默认值覆盖。
 */
public class PrecheckLimitsHolder {

    private volatile PrecheckLimits limits;

    public PrecheckLimitsHolder(PrecheckLimits limits) {
        this.limits = Objects.requireNonNull(limits, "limits cannot be null");
    }

    public PrecheckLimits current() {
        return limits;
    }

    public void update(PrecheckLimits next) {
        this.limits = Objects.requireNonNull(next, "next cannot be null");
    }
}
