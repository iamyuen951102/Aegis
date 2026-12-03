package com.aegis.domain.rule;

/**
 * 求值上下文：规则与输入数据的唯一接触面
 *
 * 约定：字段不存在时 {@link #get(String)} 返回 null（严格模式下抛异常），
 * 用户应通过 {@link #has(String)} 显式判断，避免把"缺失"误读为"null 值"。
 */
public interface EvalContext {

    /**
     * 按路径取值，支持 a.b.c 形式的嵌套访问
     *
     * @return 字段值；不存在时返回 null（严格模式下抛出异常）
     */
    Object get(String field);

    /**
     * 字段是否存在（值为 null 但键存在也算存在）
     */
    boolean has(String field);

    /**
     * 类型化取值
     *
     * @throws IllegalArgumentException 值无法转换为目标类型
     */
    default <T> T get(String field, Class<T> type) {
        Object value = get(field);
        if (value == null) {
            return null;
        }
        if (type.isInstance(value)) {
            return type.cast(value);
        }
        throw new IllegalArgumentException(
                "Field '" + field + "' is " + value.getClass().getName() + " but " + type.getName() + " is required");
    }
}
