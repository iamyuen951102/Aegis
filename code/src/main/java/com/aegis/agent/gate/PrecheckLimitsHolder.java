package com.aegis.agent.gate;

import java.util.Objects;
import org.springframework.stereotype.Component;

/**
 * 频次阈值持有者：支持**运行时热更新**（管理端改完立刻生效，无需重启）
 *
 * 用 volatile 而非 AtomicReference：写入的是不可变 record，整体替换即可，
 * 读方拿到的永远是某个完整版本，不会看到"一半新一半旧"。
 *
 * 持久化说明：当前只存在内存里，重启回落到 `application.yml` 的默认值。
 * 要做跨重启保留需要落库/配置中心，已列入遗留。
 */
@Component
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
