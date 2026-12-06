package com.aegis.rule;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.util.LinkedHashMap;
import java.util.Map;
import java.util.TreeMap;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/**
 * E-3 规则内容哈希：稳定性、区分度、不可变约束
 */
class RuleContentHashTest {

    @Test
    @DisplayName("同一内容不因插入顺序不同而改变哈希")
    void hashIsOrderIndependent() {
        Map<String, byte[]> first = new LinkedHashMap<>();
        first.put("b.drl", "rule b".getBytes());
        first.put("a.drl", "rule a".getBytes());

        Map<String, byte[]> second = new LinkedHashMap<>();
        second.put("a.drl", "rule a".getBytes());
        second.put("b.drl", "rule b".getBytes());

        assertThat(RuleContentHash.of(first)).isEqualTo(RuleContentHash.of(second));
    }

    @Test
    @DisplayName("内容任一处变化都会改变哈希")
    void hashChangesWithContent() {
        String before = RuleContentHash.ofTexts(Map.of("guard.drl", "rule \"A\" when then end"));
        String after = RuleContentHash.ofTexts(Map.of("guard.drl", "rule \"A\" when then end "));
        String renamed = RuleContentHash.ofTexts(Map.of("guard2.drl", "rule \"A\" when then end"));

        assertThat(before).isNotEqualTo(after);
        assertThat(before).isNotEqualTo(renamed);
    }

    @Test
    @DisplayName("文件边界不同不会被折叠成同一哈希（长度参与折叠）")
    void hashIsBoundarySafe() {
        Map<String, byte[]> a = new TreeMap<>();
        a.put("x", "ab".getBytes());
        a.put("y", "c".getBytes());

        Map<String, byte[]> b = new TreeMap<>();
        b.put("x", "a".getBytes());
        b.put("y", "bc".getBytes());

        assertThat(RuleContentHash.of(a)).isNotEqualTo(RuleContentHash.of(b));
    }

    @Test
    @DisplayName("空规则集有确定的哈希值")
    void emptyHashIsStable() {
        assertThat(RuleContentHash.of(Map.of())).isEqualTo(RuleContentHash.emptyHash());
        assertThat(RuleContentHash.emptyHash()).hasSize(64);
    }

    @Test
    @DisplayName("路径为空白时明确失败，不静默产出无意义哈希")
    void blankPathRejected() {
        assertThatThrownBy(() -> RuleContentHash.of(Map.of(" ", new byte[0])))
                .isInstanceOf(IllegalArgumentException.class);
    }
}
