package com.aegis.rule;

import java.util.Collections;
import java.util.Objects;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentMap;
import org.kie.api.KieBase;

/**
 * 规则版本目录：version -> KieBase
 *
 * 为什么需要它：
 * 1. 会话创建时固化 ruleVersion（见 CallSession），整个会话周期必须用同一个 KieBase 判定，
 *    否则同一通电话前后判定口径不一致，审计无法复现。
 * 2. 灰度/回滚要能新旧版本并存，因此不能只保留一个 KieBase。
 * 3. 热更新通过 {@link #register(String, KieBase)} 原子替换；正在使用旧版本的服务实例
 *    会在下一次判定时按 KieBase 身份感知到替换（见 RuleExecutionService 的会话缓存）。
 */
public final class RuleBaseCatalog {

    private final ConcurrentMap<String, KieBase> rulesByVersion = new ConcurrentHashMap<>();
    private volatile String defaultVersion;

    public RuleBaseCatalog(String defaultVersion, KieBase defaultKieBase) {
        this.defaultVersion = requireVersion(defaultVersion);
        rulesByVersion.put(this.defaultVersion, Objects.requireNonNull(defaultKieBase, "defaultKieBase cannot be null"));
    }

    /**
     * 注册（或原子替换）某版本的 KieBase
     *
     * @throws IllegalArgumentException version 为空
     * @throws NullPointerException     kieBase 为 null
     */
    public void register(String version, KieBase kieBase) {
        rulesByVersion.put(requireVersion(version), Objects.requireNonNull(kieBase, "kieBase cannot be null"));
    }

    /** 取指定版本的 KieBase；版本不存在时立即失败并列出已知版本，避免静默回退到默认版本 */
    /**
     * 取指定版本的 KieBase；版本不存在时立即失败，绝不静默回退默认版本。
     *
     * 异常信息**不回显已知版本列表**：该消息会经 API 原样返回调用方，
     * 等于把未发布的灰度/预发版本号暴露出去（可被用来探测规则差异）。
     * 运维需要版本清单时读 {@link #versions()}。
     */
    public KieBase require(String version) {
        String key = requireVersion(version);
        KieBase kieBase = rulesByVersion.get(key);
        if (kieBase == null) {
            throw new IllegalStateException("Unknown rule version '" + key + "'");
        }
        return kieBase;
    }

    public boolean contains(String version) {
        return rulesByVersion.containsKey(requireVersion(version));
    }

    public String defaultVersion() {
        return defaultVersion;
    }

    public void setDefaultVersion(String version) {
        String key = requireVersion(version);
        if (!rulesByVersion.containsKey(key)) {
            throw new IllegalStateException("Cannot set default to unknown version '" + key + "'");
        }
        this.defaultVersion = key;
    }

    public Set<String> versions() {
        return Collections.unmodifiableSet(rulesByVersion.keySet());
    }

    public int size() {
        return rulesByVersion.size();
    }

    private static String requireVersion(String version) {
        if (version == null || version.isBlank()) {
            throw new IllegalArgumentException("rule version cannot be blank");
        }
        return version.trim();
    }
}
