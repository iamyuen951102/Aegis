package com.aegis.domain.rule;

import java.util.Collection;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * 基于 Map 的求值上下文实现
 *
 * 特点：
 * 1. builder().set("callTime.localHour", 22) 自动构建嵌套结构
 * 2. 构造时深拷贝并冻结，规则执行期间数据不可被外部修改（决策可复现的前提）
 * 3. strict 模式下访问缺失字段立即抛错，用于规则自检，防止字段拼写错误静默失效
 *    （已知限制：strict 在第一个缺失字段处即失败，一次只报一个字段）
 */
public final class MapEvalContext implements EvalContext {

    private final Map<String, Object> values;
    private final boolean strict;

    private MapEvalContext(Map<String, Object> values, boolean strict) {
        this.values = freeze(values);
        this.strict = strict;
    }

    public static Builder builder() {
        return new Builder();
    }

    public static MapEvalContext of(Map<String, Object> values) {
        return new MapEvalContext(values, false);
    }

    public static MapEvalContext ofStrict(Map<String, Object> values) {
        return new MapEvalContext(values, true);
    }

    @Override
    public Object get(String field) {
        String[] segments = split(field);
        Object current = values;
        for (String segment : segments) {
            if (!(current instanceof Map<?, ?> map) || !map.containsKey(segment)) {
                return missing(field);
            }
            current = map.get(segment);
        }
        return current;
    }

    @Override
    public boolean has(String field) {
        String[] segments = split(field);
        Object current = values;
        for (String segment : segments) {
            if (!(current instanceof Map<?, ?> map) || !map.containsKey(segment)) {
                return false;
            }
            current = map.get(segment);
        }
        return true;
    }

    private Object missing(String field) {
        if (strict) {
            throw new IllegalArgumentException("EvalContext is missing field: " + field);
        }
        return null;
    }

    private static String[] split(String field) {
        if (field == null || field.isBlank()) {
            throw new IllegalArgumentException("field cannot be blank");
        }
        String[] segments = field.split("\\.", -1);
        for (String segment : segments) {
            // "a." / ".a" / "a..b" 属于配置写法错误，静默取到 a 会掩盖规则拼写问题
            if (segment.isEmpty()) {
                throw new IllegalArgumentException("field path has an empty segment: " + field);
            }
        }
        return segments;
    }

    private static Map<String, Object> freeze(Map<String, Object> source) {
        if (source == null) {
            return Map.of();
        }
        LinkedHashMap<String, Object> copy = new LinkedHashMap<>();
        source.forEach((key, value) -> copy.put(String.valueOf(key), freezeValue(value)));
        return Collections.unmodifiableMap(copy);
    }

    private static Object freezeValue(Object value) {
        if (value instanceof Map<?, ?> map) {
            LinkedHashMap<String, Object> nested = new LinkedHashMap<>();
            map.forEach((key, val) -> nested.put(String.valueOf(key), freezeValue(val)));
            return Collections.unmodifiableMap(nested);
        }
        if (value instanceof Collection<?> collection) {
            return collection.stream().map(MapEvalContext::freezeValue).toList();
        }
        return value;
    }

    /**
     * 上下文构建器：按路径写入，自动创建嵌套 Map
     */
    public static final class Builder {

        private final LinkedHashMap<String, Object> values = new LinkedHashMap<>();

        @SuppressWarnings("unchecked")
        public Builder set(String path, Object value) {
            String[] segments = split(path);
            LinkedHashMap<String, Object> cursor = values;
            for (int i = 0; i < segments.length - 1; i++) {
                Object existing = cursor.get(segments[i]);
                if (existing == null) {
                    LinkedHashMap<String, Object> nested = new LinkedHashMap<>();
                    cursor.put(segments[i], nested);
                    cursor = nested;
                } else if (existing instanceof LinkedHashMap<?, ?> nested) {
                    cursor = (LinkedHashMap<String, Object>) nested;
                } else {
                    throw new IllegalArgumentException(
                            "Path conflict at '" + segments[i] + "' while setting '" + path + "'");
                }
            }
            cursor.put(segments[segments.length - 1], value);
            return this;
        }

        public Builder setAll(Map<String, Object> entries) {
            if (entries != null) {
                entries.forEach(this::set);
            }
            return this;
        }

        public MapEvalContext build() {
            return new MapEvalContext(values, false);
        }

        /** 严格模式：访问缺失字段直接抛错，用于规则自检 */
        public MapEvalContext buildStrict() {
            return new MapEvalContext(values, true);
        }
    }
}
