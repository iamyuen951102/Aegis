package com.aegis.rule;

import com.aegis.domain.decision.Action;
import com.aegis.domain.decision.RuleHit;
import com.aegis.domain.decision.Severity;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import org.kie.api.KieBase;
import org.kie.api.definition.rule.Rule;

/**
 * DRL 规则元数据 -> 审计模型（RuleHit）
 *
 * 审计字段与规则写在同一个 DRL 文件里（@ruleId/@severity/@message/@legalBasis/@actions），
 * 避免"规则在一处、元数据在另一处"的漂移。
 *
 * 加载期通过 {@link #validateAll(KieBase)} 全量校验：缺字段、枚举非法、ruleId 重复都会让启动失败。
 */
public final class RuleMetadataResolver {

    private static final String META_RULE_ID = "ruleId";
    private static final String META_SEVERITY = "severity";
    private static final String META_MESSAGE = "message";
    private static final String META_LEGAL_BASIS = "legalBasis";
    private static final String META_ACTIONS = "actions";

    /**
     * 把 Drools 规则元数据转成审计模型
     *
     * @param snippet 命中片段（事中稽查用原话，事前闸门可为 null）
     */
    public RuleHit toRuleHit(Rule droolsRule, String snippet) {
        Map<String, Object> meta = droolsRule.getMetaData();
        String ruleId = requireText(meta, META_RULE_ID, droolsRule);
        Severity severity = parseSeverity(requireText(meta, META_SEVERITY, droolsRule), droolsRule);
        String message = requireText(meta, META_MESSAGE, droolsRule);
        String legalBasis = optionalText(meta, META_LEGAL_BASIS);
        List<Action> actions = parseActions( requireText(meta, META_ACTIONS, droolsRule), droolsRule);

        return new RuleHit(ruleId, severity, message, legalBasis, actions, snippet);
    }

    /**
     * 启动期全量校验：任何一条规则元数据不合法都视为部署错误
     */
    public void validateAll(KieBase kieBase) {
        Set<String> seen = new HashSet<>();
        int ruleCount = 0;
        for (var pkg : kieBase.getKiePackages()) {
            for (Rule rule : pkg.getRules()) {
                RuleHit hit = toRuleHit(rule, null);
                if (!seen.add(hit.ruleId())) {
                    throw new IllegalStateException("Duplicate ruleId '" + hit.ruleId()
                            + "' found in DRL packages (rule: " + rule.getName() + ")");
                }
                ruleCount++;
            }
        }
        if (ruleCount == 0) {
            throw new IllegalStateException("No rules loaded into KieBase");
        }
    }

    private static String requireText(Map<String, Object> meta, String key, Rule rule) {
        Object value = meta.get(key);
        if (value == null || value.toString().isBlank()) {
            throw new IllegalStateException("Rule '" + rule.getName() + "' (" + rule.getPackageName()
                    + ") is missing required metadata @" + key);
        }
        return value.toString().trim();
    }

    private static String optionalText(Map<String, Object> meta, String key) {
        Object value = meta.get(key);
        if (value == null) {
            return null;
        }
        String text = value.toString().trim();
        return text.isEmpty() ? null : text;
    }

    private static Severity parseSeverity(String token, Rule rule) {
        try {
            return Severity.valueOf(token.toUpperCase(Locale.ROOT));
        } catch (IllegalArgumentException e) {
            throw new IllegalStateException("Rule '" + rule.getName() + "' has unknown @severity: '" + token + "'", e);
        }
    }

    private static List<Action> parseActions(String token, Rule rule) {
        List<Action> actions = new ArrayList<>();
        for (String part : token.split(",")) {
            String trimmed = part.trim();
            if (trimmed.isEmpty()) {
                continue;
            }
            try {
                actions.add(Action.valueOf(trimmed.toUpperCase(Locale.ROOT)));
            } catch (IllegalArgumentException e) {
                throw new IllegalStateException(
                        "Rule '" + rule.getName() + "' has unknown action in @actions: '" + trimmed + "'", e);
            }
        }
        if (actions.isEmpty()) {
            // 带上原始输入：@actions(" , , ") 这类"全空分段"光看结果无法定位
            throw new IllegalStateException(
                    "Rule '" + rule.getName() + "' has empty @actions metadata (raw: '" + token + "')");
        }
        return List.copyOf(actions);
    }
}
