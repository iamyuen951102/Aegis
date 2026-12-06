package com.aegis.rule;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.fail;

import com.aegis.agent.gate.DecisionAggregator;
import com.aegis.domain.decision.Block;
import com.aegis.domain.decision.DecisionResult;
import com.aegis.domain.decision.Pass;
import com.aegis.domain.decision.RuleHit;
import com.aegis.domain.decision.Severity;
import com.aegis.domain.decision.Warn;
import com.aegis.infrastructure.cache.BlacklistState;
import com.aegis.rule.fact.AuditFact;
import com.aegis.rule.fact.PrecheckFact;
import com.aegis.rule.fact.WindowFact;
import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.TreeSet;
import java.util.stream.Stream;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.MethodSource;
import org.kie.api.KieBase;
import org.springframework.core.io.Resource;
import org.springframework.core.io.support.PathMatchingResourcePatternResolver;
import org.yaml.snakeyaml.LoaderOptions;
import org.yaml.snakeyaml.Yaml;
import org.yaml.snakeyaml.constructor.SafeConstructor;

/**
 * K-3 黄金用例集：跑**真实规则库**（classpath:rules/*.drl）回归固定金标准。
 *
 * <p>用例存放在 {@code src/test/resources/golden/*.yml}，每份文件按阶段分组，字段：
 * {@code id / stage / input / expected_result / expected_rule_ids / basis / severity / reason}。
 * 这里是发布门禁：规则包任何改动导致某条金标准结论或规则号变化，都必须先改用例并说明理由。
 *
 * <p><b>结论口径</b>（不是测试自己发明的，尽量复用生产实现）：
 * <ul>
 *   <li>precheck / guard：直接复用 {@link DecisionAggregator}（{@code GateAgent} 的生产路径），
 *       BLOCK 命中 -> BLOCK；否则 HIGH 命中 -> WARN（转人工）；其余 -> PASS。
 *       所以 MEDIUM/LOW 命中会在 {@code expected_rule_ids} 里出现，但 {@code expected_result} 仍是 PASS。</li>
 *   <li>quality：事后质检没有闸门结论（命中直接落 AuditFinding），按 K-2 口径折算：
 *       BLOCK/HIGH -> BLOCK；MEDIUM -> WARN（待复核）；LOW 或零命中 -> PASS（仅留痕）。</li>
 * </ul>
 *
 * <p>为什么用 snakeyaml 而不是 jackson-dataformat-yaml：后者在 P2 已随自研 YAML 规则引擎移除
 * （见 pom.xml 注释），而 snakeyaml 由 spring-boot-starter 传递引入，是现成可用的依赖，
 * 为读测试数据新增依赖不划算。
 *
 * <p>YAML 解析用 {@link SafeConstructor}，不允许自定义 tag / 类实例化：测试数据是数据，不是代码。
 */
class GoldenCaseTest {

    private static final String RULE_LOCATION = "classpath*:rules/**/*.drl";
    private static final String GOLDEN_LOCATION = "classpath*:golden/*.yml";

    private static final String TENANT = "golden-tenant";
    private static final String CASE = "golden-case";
    private static final String AGENT = "golden-agent";
    private static final String SESSION = "golden-session";

    private static RuleExecutionService service;
    private static Set<String> loadedRuleIds;
    private static List<GoldenCase> goldenCases;

    @BeforeAll
    static void loadRuleBase() {
        KieBase kieBase = DrlRuleBaseFactory.fromClasspath(RULE_LOCATION);
        new RuleMetadataResolver().validateAll(kieBase);
        service = new RuleExecutionService(kieBase, new RuleMetadataResolver());
        loadedRuleIds = kieBase.getKiePackages().stream()
                .flatMap(pkg -> pkg.getRules().stream())
                .map(rule -> String.valueOf(rule.getMetaData().get("ruleId")))
                .collect(TreeSet::new, Set::add, Set::addAll);
    }

    static Stream<GoldenCase> goldenCases() {
        return cases().stream();
    }

    @ParameterizedTest(name = "[{index}] {0}")
    @MethodSource("goldenCases")
    void goldenCaseMatchesRealRuleBase(GoldenCase goldenCase) {
        List<RuleHit> hits = service.evaluate(factOf(goldenCase));
        String context = goldenCase.describe();

        List<String> expectedIds = goldenCase.expectedRuleIds().stream().distinct().sorted().toList();
        List<String> actualIds = hits.stream().map(RuleHit::ruleId).distinct().sorted().toList();
        assertEquals(expectedIds, actualIds, "命中规则号不符：" + context);

        assertEquals(goldenCase.expectedResult(), conclusionOf(goldenCase.stage(), hits),
                "结论不符：" + context + "，实际命中 " + hits);

        Set<String> expectedSeverities = goldenCase.severities();
        Set<String> actualSeverities = hits.stream()
                .map(hit -> hit.severity().name())
                .collect(TreeSet::new, Set::add, Set::addAll);
        assertEquals(expectedSeverities, actualSeverities, "严重度不符：" + context);

        for (RuleHit hit : hits) {
            assertNotNull(hit.legalBasis(), "K-1：规则 " + hit.ruleId() + " 必须带依据，用例 " + goldenCase.id());
            assertTrue(!hit.legalBasis().isBlank(), "K-1：规则 " + hit.ruleId() + " 依据为空，用例 " + goldenCase.id());
        }

        if (goldenCase.stage() == Stage.GUARD) {
            // 事中稽查必须带回原话片段，否则审计无法回溯"到底哪句话被判违规"
            for (RuleHit hit : hits) {
                assertEquals(goldenCase.input().get("text"), hit.snippet(), "命中片段应为窗口原文，用例 " + goldenCase.id());
            }
        }
    }

    /**
     * 套件自检：条数下限、阶段覆盖、规则覆盖、id 唯一。
     *
     * <p>规则覆盖用「等于」而不是「包含」：新增规则却没补黄金用例会直接失败，
     * 这是 K-3「规则包发布前必须跑通金标准」的落地方式。
     */
    @Test
    void suiteIsCompleteAndCoversEveryRule() {
        List<GoldenCase> all = cases();

        assertTrue(all.size() >= 12, "黄金用例不少于 12 条，实际 " + all.size());

        Set<String> ids = new HashSet<>();
        for (GoldenCase goldenCase : all) {
            assertTrue(ids.add(goldenCase.id()), "用例 id 重复: " + goldenCase.id());
        }

        for (Stage stage : Stage.values()) {
            long count = all.stream().filter(goldenCase -> goldenCase.stage() == stage).count();
            assertTrue(count > 0, "阶段 " + stage + " 没有任何黄金用例");
        }

        // 正面（有命中且结论非 PASS）与负面（零命中放行）都必须存在，否则金标准只测了一半
        assertTrue(all.stream().anyMatch(goldenCase -> goldenCase.expectedResult() != Expected.PASS),
                "缺少正面命中用例");
        assertTrue(all.stream().anyMatch(goldenCase -> goldenCase.expectedRuleIds().isEmpty()),
                "缺少负面放行用例");

        Set<String> covered = all.stream()
                .flatMap(goldenCase -> goldenCase.expectedRuleIds().stream())
                .collect(TreeSet::new, Set::add, Set::addAll);
        assertEquals(new TreeSet<>(loadedRuleIds), covered,
                "黄金用例必须覆盖规则库中的每一条规则（新增规则请补用例）");

        assertTrue(covered.stream().allMatch(loadedRuleIds::contains),
                "用例引用了规则库里不存在的规则号: " + covered);
    }

    // ------------------------------------------------------------------
    // 结论折算
    // ------------------------------------------------------------------

    private static Expected conclusionOf(Stage stage, List<RuleHit> hits) {
        if (stage == Stage.QUALITY) {
            boolean blocking = hits.stream()
                    .anyMatch(hit -> hit.severity() == Severity.BLOCK || hit.severity() == Severity.HIGH);
            if (blocking) {
                return Expected.BLOCK;
            }
            return hits.stream().anyMatch(hit -> hit.severity() == Severity.MEDIUM)
                    ? Expected.WARN
                    : Expected.PASS;
        }
        // precheck / guard：与 GateAgent 完全同一聚合实现
        DecisionResult result = DecisionAggregator.aggregate(hits);
        return switch (result) {
            case Block ignored -> Expected.BLOCK;
            case Warn ignored -> Expected.WARN;
            case Pass ignored -> Expected.PASS;
            case com.aegis.domain.decision.AllowDegraded ignored -> throw new AssertionError(
                    "AllowDegraded 只属于降级路径，纯规则判定不应产生");
        };
    }

    // ------------------------------------------------------------------
    // Fact 构造
    // ------------------------------------------------------------------

    private static Object factOf(GoldenCase goldenCase) {
        Map<String, Object> input = goldenCase.input();
        return switch (goldenCase.stage()) {
            case PRECHECK -> new PrecheckFact(
                    TENANT,
                    CASE,
                    AGENT,
                    requireInt(input, "localHour", goldenCase),
                    optionalInt(input, "todayCallCount", 0),
                    blacklistStateOf(input, goldenCase),
                    optionalBoolean(input, "frequencyExceeded", false));
            case GUARD -> {
                String text = requireString(input, "text", goldenCase);
                yield new WindowFact(SESSION, text, List.of(text), 1L);
            }
            case QUALITY -> new AuditFact(
                    SESSION,
                    optionalString(input, "head60s"),
                    optionalString(input, "head120s"),
                    optionalLong(input, "durationSeconds", 60L),
                    requireString(input, "status", goldenCase));
        };
    }

    private static BlacklistState blacklistStateOf(Map<String, Object> input, GoldenCase goldenCase) {
        String raw = requireString(input, "blacklistState", goldenCase);
        try {
            return BlacklistState.valueOf(raw.trim().toUpperCase(Locale.ROOT));
        } catch (IllegalArgumentException e) {
            throw new IllegalArgumentException(goldenCase.describe() + " blacklistState 非法: " + raw
                    + "（应为 BLOCKED/CLEAR/UNKNOWN）", e);
        }
    }

    // ------------------------------------------------------------------
    // YAML 加载
    // ------------------------------------------------------------------

    private static List<GoldenCase> cases() {
        if (goldenCases == null) {
            goldenCases = loadGoldenCases();
        }
        return goldenCases;
    }

    private static List<GoldenCase> loadGoldenCases() {
        Resource[] resources;
        try {
            resources = new PathMatchingResourcePatternResolver().getResources(GOLDEN_LOCATION);
        } catch (IOException e) {
            throw new UncheckedIOException("无法定位黄金用例 " + GOLDEN_LOCATION, e);
        }
        if (resources.length == 0) {
            fail("没有找到任何黄金用例: " + GOLDEN_LOCATION);
        }
        // 按文件名排序，保证参数化顺序与失败信息稳定
        Arrays.sort(resources, Comparator.comparing(resource -> String.valueOf(resource.getFilename())));

        List<GoldenCase> loaded = new ArrayList<>();
        for (Resource resource : resources) {
            try (InputStream in = resource.getInputStream()) {
                loaded.addAll(parse(resource.getFilename(), in));
            } catch (IOException e) {
                throw new UncheckedIOException("读取黄金用例失败: " + resource.getFilename(), e);
            }
        }
        assertTrue(!loaded.isEmpty(), "黄金用例文件为空: " + GOLDEN_LOCATION);
        return List.copyOf(loaded);
    }

    @SuppressWarnings("unchecked")
    private static List<GoldenCase> parse(String file, InputStream in) {
        LoaderOptions options = new LoaderOptions();
        options.setAllowDuplicateKeys(false);
        Object root = new Yaml(new SafeConstructor(options)).load(in);

        if (!(root instanceof Map<?, ?> document)) {
            throw new IllegalArgumentException(file + " 顶层必须是 mapping（含 cases 列表）");
        }
        Object rawCases = document.get("cases");
        if (!(rawCases instanceof List<?> list) || list.isEmpty()) {
            throw new IllegalArgumentException(file + " 缺少非空的 cases 列表");
        }

        List<GoldenCase> parsed = new ArrayList<>(list.size());
        for (Object element : list) {
            if (!(element instanceof Map<?, ?> raw)) {
                throw new IllegalArgumentException(file + " 的 cases 元素必须是 mapping，实际: " + element);
            }
            parsed.add(toCase(file, (Map<String, Object>) raw));
        }
        return List.copyOf(parsed);
    }

    @SuppressWarnings("unchecked")
    private static GoldenCase toCase(String file, Map<String, Object> raw) {
        String id = requireField(file, raw, "id", null);
        String where = file + "#" + id;

        Stage stage = parseStage(requireField(file, raw, "stage", id), where);
        Expected expected = parseExpected(requireField(file, raw, "expected_result", id), where);

        Object rawInput = raw.get("input");
        if (!(rawInput instanceof Map<?, ?> input) || input.isEmpty()) {
            throw new IllegalArgumentException(where + " 缺少非空的 input");
        }

        List<String> expectedRuleIds = requireRuleIds(file, raw, id);
        String basis = requireField(file, raw, "basis", id);

        Object rawSeverity = raw.get("severity");
        String severity = rawSeverity == null ? "" : String.valueOf(rawSeverity).trim();
        // 零命中的放行用例不需要严重度；其余必须写清（BLOCK/HIGH/MEDIUM/LOW，多个用逗号分隔）
        if (severity.isBlank() && !(expected == Expected.PASS && expectedRuleIds.isEmpty())) {
            throw new IllegalArgumentException(where + " 缺少 severity（有命中时必须写明，多个用逗号分隔）");
        }
        for (String token : splitSeverity(severity)) {
            try {
                Severity.valueOf(token);
            } catch (IllegalArgumentException e) {
                throw new IllegalArgumentException(where + " severity 非法: " + token, e);
            }
        }

        String reason = requireField(file, raw, "reason", id);
        // input 里显式写 null（如 quality 用例的 head120s: null）是合法语义：
        // 表示"该字段缺失"，规则里通常用 != null 判断。Map.copyOf 不接受 null 值，
        // 因此用容忍 null 的不可变副本。
        Map<String, Object> inputCopy = Collections.unmodifiableMap(
                new LinkedHashMap<>((Map<String, Object>) input));
        return new GoldenCase(file, id, stage, inputCopy,
                expected, List.copyOf(expectedRuleIds), basis, severity, reason);
    }

    private static String requireField(String file, Map<String, Object> raw, String key, String id) {
        Object value = raw.get(key);
        if (value == null || String.valueOf(value).isBlank()) {
            throw new IllegalArgumentException(file + (id == null ? "" : "#" + id) + " 缺少字段 " + key);
        }
        return String.valueOf(value).trim();
    }

    private static List<String> requireRuleIds(String file, Map<String, Object> raw, String id) {
        Object value = raw.get("expected_rule_ids");
        if (value == null) {
            throw new IllegalArgumentException(file + "#" + id + " 缺少字段 expected_rule_ids（零命中写 []）");
        }
        if (!(value instanceof List<?> list)) {
            throw new IllegalArgumentException(file + "#" + id + " expected_rule_ids 必须是列表");
        }
        List<String> ids = new ArrayList<>(list.size());
        for (Object element : list) {
            String ruleId = String.valueOf(element).trim();
            if (ruleId.isBlank()) {
                throw new IllegalArgumentException(file + "#" + id + " expected_rule_ids 含空值");
            }
            ids.add(ruleId);
        }
        return ids;
    }

    private static Stage parseStage(String raw, String where) {
        try {
            return Stage.valueOf(raw.trim().toUpperCase(Locale.ROOT));
        } catch (IllegalArgumentException e) {
            throw new IllegalArgumentException(where + " stage 非法: " + raw + "（应为 precheck/guard/quality）", e);
        }
    }

    private static Expected parseExpected(String raw, String where) {
        try {
            return Expected.valueOf(raw.trim().toUpperCase(Locale.ROOT));
        } catch (IllegalArgumentException e) {
            throw new IllegalArgumentException(where + " expected_result 非法: " + raw + "（应为 PASS/BLOCK/WARN）", e);
        }
    }

    private static int requireInt(Map<String, Object> input, String key, GoldenCase goldenCase) {
        Object value = input.get(key);
        if (!(value instanceof Number number)) {
            throw new IllegalArgumentException(goldenCase.describe() + " input." + key + " 必须是整数");
        }
        return number.intValue();
    }

    private static int optionalInt(Map<String, Object> input, String key, int defaultValue) {
        Object value = input.get(key);
        return value instanceof Number number ? number.intValue() : defaultValue;
    }

    private static long optionalLong(Map<String, Object> input, String key, long defaultValue) {
        Object value = input.get(key);
        return value instanceof Number number ? number.longValue() : defaultValue;
    }

    private static boolean optionalBoolean(Map<String, Object> input, String key, boolean defaultValue) {
        Object value = input.get(key);
        return value instanceof Boolean flag ? flag : defaultValue;
    }

    private static String requireString(Map<String, Object> input, String key, GoldenCase goldenCase) {
        String value = optionalString(input, key);
        if (value == null || value.isBlank()) {
            throw new IllegalArgumentException(goldenCase.describe() + " input." + key + " 必填");
        }
        return value;
    }

    private static String optionalString(Map<String, Object> input, String key) {
        Object value = input.get(key);
        return value == null ? null : String.valueOf(value);
    }

    private static List<String> splitSeverity(String severity) {
        return Arrays.stream(severity.split(","))
                .map(String::trim)
                .filter(token -> !token.isEmpty())
                .toList();
    }

    // ------------------------------------------------------------------
    // 数据模型
    // ------------------------------------------------------------------

    enum Stage {
        PRECHECK, GUARD, QUALITY
    }

    enum Expected {
        PASS, BLOCK, WARN
    }

    record GoldenCase(
            String file,
            String id,
            Stage stage,
            Map<String, Object> input,
            Expected expectedResult,
            List<String> expectedRuleIds,
            String basis,
            String severity,
            String reason
    ) {

        Set<String> severities() {
            return splitSeverity(severity).stream().collect(TreeSet::new, Set::add, Set::addAll);
        }

        String describe() {
            return file + " / " + id + " [" + stage + "] 输入=" + input
                    + "，期望=" + expectedResult + " " + expectedRuleIds + "（" + reason + "，依据 " + basis + "）";
        }

        @Override
        public String toString() {
            return id;
        }

        GoldenCase {
            Objects.requireNonNull(file);
            Objects.requireNonNull(id);
            Objects.requireNonNull(stage);
            Objects.requireNonNull(input);
            Objects.requireNonNull(expectedResult);
            Objects.requireNonNull(expectedRuleIds);
            Objects.requireNonNull(basis);
            Objects.requireNonNull(severity);
            Objects.requireNonNull(reason);
        }
    }
}
