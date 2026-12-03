package com.aegis.rule.probe;

/**
 * 测试专用 Fact：accessor 抛异常，用于验证非正常路径下命中收集作用域会被恢复
 */
public record BoomProbeFact(boolean boom) {

    @Override
    public boolean boom() {
        if (boom) {
            throw new IllegalStateException("probe boom");
        }
        return false;
    }
}
