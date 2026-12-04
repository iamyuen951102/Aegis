package com.aegis.rule;

import com.aegis.rule.TenantGrayRouter;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

/**
 * 规则版本选择器（Gate / Guard 共用口径）
 *
 * 优先级：请求携带的 {@code requestedRuleVersion}（会话已固化）> 租户灰度 > 全量默认版本。
 *
 * 为什么单独抽出来：事中稽查（GuardAgent）与事前闸门（GateAgent）必须用**同一套**
 * 版本选择口径，否则同一个会话在事中可能换用另一套规则，合规口径会漂移。
 */
@Component
public class VersionSelector {

    private final TenantGrayRouter grayRouter;
    private final String activeVersion;
    private final String grayVersion;

    public VersionSelector(
            TenantGrayRouter grayRouter,
            @Value("${aegis.rule-engine.version:2.3.0}") String activeVersion,
            @Value("${aegis.rule-engine.gray-version:}") String grayVersion) {
        this.grayRouter = grayRouter;
        this.activeVersion = activeVersion;
        this.grayVersion = grayVersion == null || grayVersion.isBlank() ? null : grayVersion.trim();
    }

    /**
     * @param tenantId            租户（灰度哈希输入）
     * @param requestedRuleVersion 会话固化的版本，可为 null/空白
     */
    public String select(String tenantId, String requestedRuleVersion) {
        if (requestedRuleVersion != null && !requestedRuleVersion.isBlank()) {
            return requestedRuleVersion.trim();
        }
        return grayRouter.resolve(tenantId, activeVersion, grayVersion);
    }
}
