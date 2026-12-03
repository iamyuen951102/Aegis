package com.aegis.rule;

import java.nio.charset.StandardCharsets;

/**
 * 租户灰度路由：按租户稳定哈希决定用哪个规则版本
 *
 * 关键性质：
 * 1. **稳定**：同一租户永远落在同一桶，不会因为进程重启在版本间来回跳
 * 2. **可复现**：只用 tenantId 计算，不依赖时间/随机数，便于问题复现与审计
 * 3. **可灰度**：grayPercent 0 表示全量使用 active 版本，100 表示全量使用 gray 版本
 *
 * 注：用 FNV-1a 64 位哈希而非 String.hashCode，后者分布偏差更明显且实现未约定。
 */
public final class TenantGrayRouter {

    private static final long FNV_OFFSET_BASIS = 0xcbf29ce484222325L;
    private static final long FNV_PRIME = 0x100000001b3L;

    private final int grayPercent;

    public TenantGrayRouter(int grayPercent) {
        if (grayPercent < 0 || grayPercent > 100) {
            throw new IllegalArgumentException("grayPercent must be within 0-100 but was " + grayPercent);
        }
        this.grayPercent = grayPercent;
    }

    public int grayPercent() {
        return grayPercent;
    }

    /** 租户是否进入灰度 */
    public boolean isGray(String tenantId) {
        return bucket(tenantId) < grayPercent;
    }

    /**
     * 解析租户应使用的版本
     *
     * @param tenantId      租户
     * @param activeVersion 全量版本
     * @param grayVersion   灰度版本；为 null 表示无灰度版本在生效
     */
    public String resolve(String tenantId, String activeVersion, String grayVersion) {
        if (activeVersion == null || activeVersion.isBlank()) {
            throw new IllegalArgumentException("activeVersion cannot be blank");
        }
        if (grayVersion == null || grayVersion.isBlank() || grayPercent == 0) {
            return activeVersion;
        }
        return isGray(tenantId) ? grayVersion : activeVersion;
    }

    /** 租户所属灰度桶（0-99），用于测试分布与排查"为什么这个租户灰度了" */
    public int bucket(String tenantId) {
        if (tenantId == null || tenantId.isBlank()) {
            throw new IllegalArgumentException("tenantId cannot be blank");
        }
        long hash = FNV_OFFSET_BASIS;
        for (byte b : tenantId.getBytes(StandardCharsets.UTF_8)) {
            hash ^= (b & 0xff);
            hash *= FNV_PRIME;
        }
        return (int) Math.floorMod(hash, 100);
    }
}
