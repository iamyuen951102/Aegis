package com.aegis.domain.rule;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

class MapEvalContextTest {

    @Test
    void builderCreatesNestedPaths() {
        MapEvalContext ctx = MapEvalContext.builder()
                .set("callTime.localHour", 22)
                .set("window.text", "你好")
                .build();

        assertEquals(22, ctx.get("callTime.localHour"));
        assertEquals("你好", ctx.get("window.text"));
        assertTrue(ctx.has("callTime.localHour"));
    }

    @Test
    void missingFieldReturnsNullInLenientMode() {
        MapEvalContext ctx = MapEvalContext.builder().build();

        assertNull(ctx.get("todayCallCount"));
        assertFalse(ctx.has("todayCallCount"));
    }

    @Test
    void strictModeFailsFastOnMissingField() {
        MapEvalContext ctx = MapEvalContext.builder()
                .set("todayCallCount", 2)
                .buildStrict();

        assertThrows(IllegalArgumentException.class, () -> ctx.get("todayCallCounts"));
    }

    @Test
    void freezesSourceDataDefensively() {
        Map<String, Object> source = new HashMap<>();
        source.put("todayCallCount", 1);
        List<Object> tokens = new ArrayList<>(List.of("上门"));
        source.put("tokens", tokens);
        MapEvalContext ctx = MapEvalContext.of(source);

        source.put("todayCallCount", 99);
        tokens.add("抓你");

        assertEquals(1, ctx.get("todayCallCount"));
        assertEquals(List.of("上门"), ctx.get("tokens"));

        @SuppressWarnings("unchecked")
        List<Object> frozenView = (List<Object>) ctx.get("tokens");
        assertThrows(UnsupportedOperationException.class, () -> frozenView.add("抓你"));
    }

    @Test
    void rejectsPathConflict() {
        assertThrows(IllegalArgumentException.class, () -> MapEvalContext.builder()
                .set("window", "纯文本")
                .set("window.text", "冲突"));
    }

    @Test
    void typedAccessRejectsWrongType() {
        MapEvalContext ctx = MapEvalContext.builder().set("duration", 20).build();

        assertEquals(Integer.valueOf(20), ctx.get("duration", Integer.class));
        assertThrows(IllegalArgumentException.class, () -> ctx.get("duration", String.class));
    }

    @Test
    void rejectsEmptyPathSegment() {
        MapEvalContext ctx = MapEvalContext.builder().set("window.text", "x").build();

        assertThrows(IllegalArgumentException.class, () -> ctx.get("window."));
        assertThrows(IllegalArgumentException.class, () -> ctx.get(".window"));
        assertThrows(IllegalArgumentException.class, () -> ctx.get("window..text"));
        assertThrows(IllegalArgumentException.class, () -> MapEvalContext.builder().set("a..b", 1));
    }

    @Test
    void rejectsBlankFieldPath() {
        MapEvalContext ctx = MapEvalContext.builder().build();

        assertThrows(IllegalArgumentException.class, () -> ctx.get(" "));
    }
}
