package com.aegis.domain.rule.yaml;

import com.aegis.domain.decision.Action;
import com.aegis.domain.decision.Severity;
import com.aegis.domain.rule.AllExpr;
import com.aegis.domain.rule.AnyExpr;
import com.aegis.domain.rule.Category;
import com.aegis.domain.rule.Expression;
import com.aegis.domain.rule.FieldExpr;
import com.aegis.domain.rule.NotExpr;
import com.aegis.domain.rule.Operator;
import com.aegis.domain.rule.ParsedRulePackage;
import com.aegis.domain.rule.Rule;
import com.aegis.domain.rule.RulePackageMeta;
import com.aegis.domain.rule.RuleSet;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.dataformat.yaml.YAMLFactory;
import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * YAML 规则包解析器：YAML -> RulePackageMeta + RuleSet
 *
 * 设计要点：
 * 1. 解析阶段做完整校验（必填字段、操作符、规则ID唯一），坏规则在加载时失败而不是在呼叫中失败
 * 2. 只产出纯数据（Expression / Rule），谓词编译交给 ExpressionCompiler
 * 3. 错误信息带定位（package / rules[i].id），便于规则运营排查
 */
public final class YamlRuleParser {

    private static final ObjectMapper MAPPER = new ObjectMapper(new YAMLFactory());

    /**
     * 解析 YAML 文本
     */
    public ParsedRulePackage parse(String yaml) {
        if (yaml == null || yaml.isBlank()) {
            throw new IllegalArgumentException("yaml content cannot be blank");
        }
        try {
            return parseNode(MAPPER.readTree(yaml));
        } catch (IOException e) {
            throw new UncheckedIOException("Failed to parse YAML rule package", e);
        }
    }

    /**
     * 解析 YAML 输入流（调用方负责关闭）
     */
    public ParsedRulePackage parse(InputStream in) {
        if (in == null) {
            throw new IllegalArgumentException("input stream cannot be null");
        }
        try {
            JsonNode root = MAPPER.readTree(in);
            return parseNode(root);
        } catch (IOException e) {
            throw new UncheckedIOException("Failed to parse YAML rule package", e);
        }
    }

    /**
     * 从 classpath 加载规则包（如 rules/collection-compliance-v2.3.0.yml）
     */
    public ParsedRulePackage parseClasspath(String resourcePath) {
        if (resourcePath == null || resourcePath.isBlank()) {
            throw new IllegalArgumentException("resourcePath cannot be blank");
        }
        String normalized = resourcePath.startsWith("/") ? resourcePath.substring(1) : resourcePath;
        ClassLoader loader = Thread.currentThread().getContextClassLoader();
        if (loader == null) {
            loader = YamlRuleParser.class.getClassLoader();
        }
        try (InputStream in = loader.getResourceAsStream(normalized)) {
            if (in == null) {
                throw new IllegalArgumentException("Rule package not found on classpath: " + normalized);
            }
            return parse(in);
        } catch (IOException e) {
            throw new UncheckedIOException("Failed to read rule package: " + normalized, e);
        }
    }

    // ==================== 解析实现 ====================

    private ParsedRulePackage parseNode(JsonNode root) {
        if (root == null || !root.isObject()) {
            throw new IllegalArgumentException("Rule package root must be a YAML mapping");
        }
        JsonNode packageNode = root.get("package");
        if (packageNode == null || !packageNode.isObject()) {
            throw new IllegalArgumentException("Rule package is missing 'package' section");
        }
        RulePackageMeta meta = new RulePackageMeta(
                requiredText(packageNode, "key", "package"),
                requiredText(packageNode, "version", "package"),
                requiredText(packageNode, "tenant", "package"),
                optionalText(packageNode, "description")
        );

        JsonNode rulesNode = root.get("rules");
        if (rulesNode == null || !rulesNode.isArray() || rulesNode.isEmpty()) {
            throw new IllegalArgumentException("Rule package is missing non-empty 'rules' list");
        }
        List<Rule> rules = new ArrayList<>(rulesNode.size());
        Map<String, Integer> seen = new LinkedHashMap<>();
        int index = 0;
        for (JsonNode ruleNode : rulesNode) {
            Rule rule = parseRule(ruleNode, index);
            Integer previous = seen.putIfAbsent(rule.id(), index);
            if (previous != null) {
                // 重复 ID 也带上定位：RuleSet 的兜底校验只能给出 ID，没有下标
                throw new IllegalArgumentException(
                        "rules[" + index + "] (" + rule.id() + ") duplicates rules[" + previous + "]");
            }
            rules.add(rule);
            index++;
        }
        return new ParsedRulePackage(meta, new RuleSet(rules));
    }

    private Rule parseRule(JsonNode node, int index) {
        if (!node.isObject()) {
            throw new IllegalArgumentException("rules[" + index + "] must be a mapping");
        }
        String id = requiredText(node, "id", "rules[" + index + "]");
        String where = "rules[" + index + "] (" + id + ")";
        String name = requiredText(node, "name", where);
        Category category = Category.fromToken(requiredText(node, "category", where));
        Severity severity = parseSeverity(requiredText(node, "severity", where), where);
        JsonNode whenNode = node.get("when");
        if (whenNode == null) {
            throw new IllegalArgumentException(where + " is missing 'when' condition");
        }
        Expression when = parseExpression(whenNode, where + ".when");
        String message = requiredText(node, "message", where);
        String legalBasis = optionalText(node, "legalBasis");
        List<Action> actions = parseActions(node.get("actions"), where);
        List<String> contextDeny = parseTextList(node.get("contextDeny"), where + ".contextDeny");
        String suggestScript = optionalText(node, "suggestScript");

        return new Rule(id, name, category, severity, when, message, legalBasis,
                actions, contextDeny, suggestScript);
    }

    private Expression parseExpression(JsonNode node, String where) {
        if (node == null || !node.isObject()) {
            throw new IllegalArgumentException(where + " must be a mapping");
        }
        if (node.has("all")) {
            return new AllExpr(parseChildren(node.get("all"), where + ".all"));
        }
        if (node.has("any")) {
            return new AnyExpr(parseChildren(node.get("any"), where + ".any"));
        }
        if (node.has("not")) {
            return new NotExpr(parseExpression(node.get("not"), where + ".not"));
        }

        String field = requiredText(node, "field", where);
        String opToken = requiredText(node, "op", where);
        Operator operator;
        try {
            operator = Operator.fromToken(opToken);
        } catch (IllegalArgumentException e) {
            // 补上规则定位：坏规则在加载期失败，而不是在呼叫中静默不生效
            throw new IllegalArgumentException(where + " has " + e.getMessage(), e);
        }
        JsonNode valueNode = node.get("value");
        if (valueNode == null) {
            throw new IllegalArgumentException(where + " is missing 'value' for operator " + operator);
        }
        try {
            return new FieldExpr(field, operator, toJavaValue(valueNode));
        } catch (IllegalArgumentException e) {
            throw new IllegalArgumentException(where + " (field " + field + ") is invalid: " + e.getMessage(), e);
        }
    }

    private List<Expression> parseChildren(JsonNode node, String where) {
        if (node == null || !node.isArray() || node.isEmpty()) {
            throw new IllegalArgumentException(where + " must be a non-empty list");
        }
        List<Expression> children = new ArrayList<>(node.size());
        for (JsonNode child : node) {
            children.add(parseExpression(child, where + "[" + children.size() + "]"));
        }
        return children;
    }

    private static Object toJavaValue(JsonNode node) {
        if (node.isArray()) {
            List<Object> values = new ArrayList<>(node.size());
            node.forEach(child -> values.add(toJavaValue(child)));
            return values;
        }
        if (node.isObject()) {
            Map<String, Object> map = new LinkedHashMap<>();
            node.fields().forEachRemaining(entry -> map.put(entry.getKey(), toJavaValue(entry.getValue())));
            return map;
        }
        if (node.isNull()) {
            return null;
        }
        if (node.isBoolean()) {
            return node.booleanValue();
        }
        if (node.isNumber()) {
            return node.numberValue();
        }
        return node.asText();
    }

    private static Severity parseSeverity(String token, String where) {
        try {
            return Severity.valueOf(token.trim().toUpperCase(Locale.ROOT));
        } catch (IllegalArgumentException e) {
            throw new IllegalArgumentException(where + " has unknown severity: '" + token + "'", e);
        }
    }

    private static List<Action> parseActions(JsonNode node, String where) {
        if (node == null || !node.isArray() || node.isEmpty()) {
            throw new IllegalArgumentException(where + " must declare at least one action");
        }
        List<Action> actions = new ArrayList<>(node.size());
        for (JsonNode actionNode : node) {
            String token = actionNode.asText();
            try {
                actions.add(Action.valueOf(token.trim().toUpperCase(Locale.ROOT)));
            } catch (IllegalArgumentException e) {
                throw new IllegalArgumentException(where + " has unknown action: '" + token + "'", e);
            }
        }
        return actions;
    }

    private static List<String> parseTextList(JsonNode node, String where) {
        if (node == null || node.isNull()) {
            return List.of();
        }
        if (!node.isArray()) {
            throw new IllegalArgumentException(where + " must be a list of strings");
        }
        List<String> values = new ArrayList<>(node.size());
        for (JsonNode entry : node) {
            if (!entry.isTextual()) {
                throw new IllegalArgumentException(where + " must contain only strings");
            }
            values.add(entry.asText());
        }
        return values;
    }

    private static String requiredText(JsonNode node, String field, String where) {
        JsonNode value = node.get(field);
        if (value == null || !value.isTextual() || value.asText().isBlank()) {
            throw new IllegalArgumentException(where + " is missing required text field '" + field + "'");
        }
        return value.asText().trim();
    }

    private static String optionalText(JsonNode node, String field) {
        JsonNode value = node.get(field);
        if (value == null || value.isNull()) {
            return null;
        }
        String text = value.asText();
        return text == null ? null : text;
    }
}
