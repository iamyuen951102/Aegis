package com.aegis.infrastructure.limiter;

/**
 * 计数器存储（频次限流的唯一下游依赖）
 *
 * 单独抽出来的目的：把"Redis 怎么计数"与"多维度怎么判定"解耦 ——
 * 判定逻辑可以用内存替身穷举测试，Redis 适配器的细节（Lua/INCR+EXPIRE）单独测。
 */
interface CounterStore {

    /**
     * 计数 +1 并保证键在 {@code ttlSeconds} 后过期
     *
     * 实现必须保证"计数"与"过期设置"是原子/幂等的：只要计数成功，键就不能变成
     * 永不过期（否则窗口边界过后计数仍累积，限流会永久误拒）。
     *
     * @return 自增后的计数（自 1 开始）
     */
    long incrementAndExpire(String key, long ttlSeconds);
}
