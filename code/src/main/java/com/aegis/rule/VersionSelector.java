package com.aegis.rule;

import java.util.Arrays;
import java.util.LinkedHashSet;
import java.util.Set;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

/**
 * 规则版本选择器（Gate / Guard / 会话共用口径）
 *
 * 优先级：请求携带的 {@code requestedRuleVersion}（会话已固化）> 租户灰度 > 全量默认版本。
 *
 * **显式版本不是任意可选**：普通业务调用方只能复述服务端**本租户当前会选的版本**，
 * 或者配置在 {@code aegis.rule-engine.client-selectable-versions} 白名单里的版本
 * （用于受控回放/对比）。其它已注册的旧版本一律拒绝，避免调用方绕过灰度/发布策略
 * 自选口径（历史缺陷 H-04）。管理端回放如需指定任意版本，应走独立受控入口。
 *
 * 为什么单独抽出来：事中稽查（GuardAgent）与事前闸门（GateAgent）必须用**同一套**
 * 版本选择口径，否则同一个会话在事中可能换用另一套规则，合规口径会漂移。
 */
@Component
public class VersionSelector {

    private final TenantGrayRouter grayRouter;
    private final String activeVersion;
    private final String grayVersion;
    private final Set<String> clientSelectableVersions;

    @Autowired
    public VersionSelector(
            TenantGrayRouter grayRouter,
            @Value("${aegis.rule-engine.version:2.3.0}") String activeVersion,
            @Value("${aegis.rule-engine.gray-version:}") String grayVersion,
            @Value("${aegis.rule-engine.client-selectable-versions:}") String clientSelectableVersions) {
        this.grayRouter = grayRouter;
        this.activeVersion = activeVersion == null ? "" : activeVersion.trim();
        this.grayVersion = grayVersion == null || grayVersion.isBlank() ? null : grayVersion.trim();
        this.clientSelectableVersions = parseAllowlist(clientSelectableVersions);
    }

    /** 兼容构造（单测/轻量装配）：默认不允许客户端自选其它版本 */
    public VersionSelector(TenantGrayRouter grayRouter, String activeVersion, String grayVersion) {
        this(grayRouter, activeVersion, grayVersion, "");
    }

    /**
     * 业务请求路径（precheck / 创建会话）：显式版本仅允许服务端当前版本或白名单版本。
     *
     * @param tenantId             租户（灰度哈希输入）
     * @param requestedRuleVersion 调用方传入的版本，可为 null/空白
     * @throws RuleVersionNotSelectableException 请求指定了调用方无权选择的版本
     */
    public String select(String tenantId, String requestedRuleVersion) {
        String serverPick = grayRouter.resolve(tenantId, activeVersion, grayVersion);
        if (requestedRuleVersion == null || requestedRuleVersion.isBlank()) {
            return serverPick;
        }
        String requested = requestedRuleVersion.trim();
        // 只允许复述"服务端此刻会选的版本"：这是会话固化后回传的正常路径，
        // 不能让调用方借 active/gray 名称反向选择（灰度租户跳过灰度也是绕过）
        if (requested.equals(serverPick) || clientSelectableVersions.contains(requested)) {
            return requested;
        }
        // 不回显服务端已知版本清单，避免探测未发布版本
        throw new RuleVersionNotSelectableException(
                "请求不允许指定规则版本，请省略 ruleVersion 由服务端按灰度/默认策略选择");
    }

    /**
     * 受控路径（会话已固化的版本 / 事后质检回放）：信任调用方给出的版本，
     * **不做白名单校验**，但后续仍需经 RuleBaseCatalog 校验版本确实存在。
     *
     * 这些路径的"谁能调"由认证/授权控制（H-01），而不是由版本选择器兼管。
     */
    public String selectTrusted(String tenantId, String requestedRuleVersion) {
        if (requestedRuleVersion != null && !requestedRuleVersion.isBlank()) {
            return requestedRuleVersion.trim();
        }
        return grayRouter.resolve(tenantId, activeVersion, grayVersion);
    }

    private static Set<String> parseAllowlist(String raw) {
        if (raw == null || raw.isBlank()) {
            return Set.of();
        }
        Set<String> parsed = new LinkedHashSet<>();
        Arrays.stream(raw.split(","))
                .map(String::trim)
                .filter(value -> !value.isEmpty())
                .forEach(parsed::add);
        return Set.copyOf(parsed);
    }
}
