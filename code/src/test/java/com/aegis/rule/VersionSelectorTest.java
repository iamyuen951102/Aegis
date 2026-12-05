package com.aegis.rule;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import org.junit.jupiter.api.Test;

/**
 * 显式规则版本的可选性策略（H-04）
 *
 * 业务请求只能复述服务端当前版本或白名单版本；受控回放（会话固化/质检）走 selectTrusted。
 */
class VersionSelectorTest {

    @Test
    void omittedVersionFallsBackToGrayThenDefault() {
        VersionSelector selector = new VersionSelector(new TenantGrayRouter(0), "2.3.0", null);

        assertEquals("2.3.0", selector.select("tenant-a", null));
        assertEquals("2.3.0", selector.select("tenant-a", " "));
    }

    @Test
    void serverSelectedVersionMayBeEchoedBack() {
        VersionSelector selector = new VersionSelector(new TenantGrayRouter(100), "2.3.0", "2.4.0");

        // 灰度租户拿到 2.4.0 后，创建会话时把同一版本传回来是正常路径
        assertEquals("2.4.0", selector.select("tenant-a", "2.4.0"));
        // 但把默认（旧）版本传回来试图绕开灰度：拒绝
        assertThrows(RuleVersionNotSelectableException.class,
                () -> selector.select("tenant-b", "2.3.0"));
    }

    @Test
    void arbitraryRegisteredVersionIsRejectedByDefault() {
        VersionSelector selector = new VersionSelector(new TenantGrayRouter(0), "2.3.0", null);

        assertThrows(RuleVersionNotSelectableException.class,
                () -> selector.select("tenant-a", "2.0.0-old"));
    }

    @Test
    void grayTenantCannotOptOutByPinningActiveVersion() {
        VersionSelector selector = new VersionSelector(new TenantGrayRouter(100), "2.3.0", "2.4.0");

        // 灰度租户把默认（旧）版本传回来试图绕开灰度：必须拒绝
        assertThrows(RuleVersionNotSelectableException.class,
                () -> selector.select("tenant-a", "2.3.0"));
    }

    @Test
    void allowlistEnablesControlledSelection() {        VersionSelector selector = new VersionSelector(new TenantGrayRouter(0), "2.3.0", null, "2.0.0-old, 2.1.0");

        assertEquals("2.0.0-old", selector.select("tenant-a", "2.0.0-old"));
        assertEquals("2.1.0", selector.select("tenant-a", " 2.1.0 "));
    }

    @Test
    void trustedPathsDoNotApplyAllowlist() {
        VersionSelector selector = new VersionSelector(new TenantGrayRouter(0), "2.3.0", null);

        // 会话已固化/事后回放：由目录校验版本是否存在，不再要求白名单
        assertEquals("2.0.0-old", selector.selectTrusted("tenant-a", "2.0.0-old"));
        assertEquals("2.3.0", selector.selectTrusted("tenant-a", null));
    }
}
