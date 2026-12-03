package com.aegis.rule;

import com.aegis.domain.decision.RuleHit;
import java.util.ArrayList;
import java.util.List;

/**
 * 命中收集器（线程隔离 + 可嵌套）
 *
 * 为什么需要它：
 * 1. {@link org.kie.api.runtime.StatelessKieSession} 的 AgendaEventListener 只能全局注册，
 *    多个请求共享同一个会话，因此命中结果必须按调用线程隔离 —— 用 ThreadLocal 实现，
 *    虚拟线程各自持有独立副本，无需加锁。
 * 2. 支持嵌套调用：内层 evaluate 结束后必须恢复外层收集器，否则外层后续命中会丢失
 *    （曾用"inner 用完直接 remove()"的写法，嵌套时外层命中被静默吞掉）。
 * 3. 用 try-with-resources 的 Scope 保证异常路径也会恢复，不会污染线程后续请求。
 */
final class HitCollector {

    private final ThreadLocal<List<RuleHit>> current = new ThreadLocal<>();

    /**
     * 开启一次收集作用域；必须在 try-with-resources 中使用
     */
    Scope open() {
        List<RuleHit> outer = current.get();
        List<RuleHit> sink = new ArrayList<>(4);
        current.set(sink);
        return new Scope(outer, sink);
    }

    /**
     * 当前作用域收集一条命中；没有开启作用域时静默忽略（例如会话被外部直接使用）
     */
    void collect(RuleHit hit) {
        List<RuleHit> sink = current.get();
        if (sink != null) {
            sink.add(hit);
        }
    }

    /**
     * 一次收集作用域：关闭时恢复上一层收集器（没有上一层则清理 ThreadLocal）
     */
    final class Scope implements AutoCloseable {

        private final List<RuleHit> outer;
        private final List<RuleHit> sink;

        private Scope(List<RuleHit> outer, List<RuleHit> sink) {
            this.outer = outer;
            this.sink = sink;
        }

        List<RuleHit> hits() {
            return List.copyOf(sink);
        }

        @Override
        public void close() {
            if (outer == null) {
                current.remove();
            } else {
                current.set(outer);
            }
        }
    }
}
