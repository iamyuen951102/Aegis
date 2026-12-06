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
    /** 版本 -> 内容哈希（E-3）；旧代码/单测可不提供，缺失时复现校验明确报错 */
    private final ConcurrentMap<String, String> hashByVersion = new ConcurrentHashMap<>();
    private volatile String defaultVersion;

    public RuleBaseCatalog(String defaultVersion, KieBase defaultKieBase) {
        this(defaultVersion, defaultKieBase, null);
    }

    /**
     * @param contentHash 该版本全部 DRL 的内容哈希，可为 null（表示未计算，复现校验将明确失败）
     */
    public RuleBaseCatalog(String defaultVersion, KieBase defaultKieBase, String contentHash) {
        this.defaultVersion = requireVersion(defaultVersion);
        rulesByVersion.put(this.defaultVersion, Objects.requireNonNull(defaultKieBase, "defaultKieBase cannot be null"));
        if (contentHash != null && !contentHash.isBlank()) {
            hashByVersion.put(this.defaultVersion, contentHash.trim());
        }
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

    /**
     * 注册新版本并绑定内容哈希，同时**强制版本不可变**（E-3）：
     * 同一版本号重复注册且内容哈希不同 -> 拒绝，而不是静默替换。
     *
     * 热更新应当发布**新版本号**；用同号覆盖会让已落库的历史判定失去可复现性。
     *
     * @throws RuleContentChangedException 同版本号内容发生变化
     */
    public synchronized void register(String version, KieBase kieBase, String contentHash) {
        String key = requireVersion(version);
        Objects.requireNonNull(kieBase, "kieBase cannot be null");
        if (contentHash == null || contentHash.isBlank()) {
            throw new IllegalArgumentException("contentHash cannot be blank when registering version '" + key + "'");
        }
        String normalized = contentHash.trim();
        String existing = hashByVersion.get(key);
        if (existing != null && !existing.equals(normalized)) {
            throw new RuleContentChangedException(key, existing, normalized);
        }
        hashByVersion.put(key, normalized);
        rulesByVersion.put(key, kieBase);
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

    /**
     * 该版本的内容哈希；未计算/版本不存在时为空
     */
    public java.util.Optional<String> contentHash(String version) {
        if (version == null || version.isBlank()) {
            return java.util.Optional.empty();
        }
        return java.util.Optional.ofNullable(hashByVersion.get(version.trim()));
    }

    /**
     * 复现校验（E-3）：把留痕时记录的哈希与当前该版本哈希比对。
     *
     * 三态语义，任何一种都不“静默成功”：
     * - {@link ReproduceVerdict.Status#MATCH}：口径一致，可以复现
     * - {@link ReproduceVerdict.Status#MISMATCH}：同版本号内容已变，**不可复现**
     * - {@link ReproduceVerdict.Status#UNKNOWN}：当前进程没有该版本或未计算哈希
     */
    public ReproduceVerdict checkReproducible(String version, String recordedHash) {
        if (recordedHash == null || recordedHash.isBlank()) {
            return new ReproduceVerdict(ReproduceVerdict.Status.UNKNOWN, version, recordedHash, null,
                    "留痕没有记录规则内容哈希，无法校验口径（历史数据）");
        }
        String current = contentHash(version).orElse(null);
        if (current == null) {
            return new ReproduceVerdict(ReproduceVerdict.Status.UNKNOWN, version, recordedHash, null,
                    "当前进程未加载规则版本 '" + version + "' 或未计算其哈希");
        }
        if (current.equals(recordedHash.trim())) {
            return new ReproduceVerdict(ReproduceVerdict.Status.MATCH, version, recordedHash, current,
                    "规则内容一致，可按该版本复现判定");
        }
        return new ReproduceVerdict(ReproduceVerdict.Status.MISMATCH, version, recordedHash, current,
                "规则包已变更（同版本号内容不同），无法复现当时判定");
    }

    /**
     * 复现校验结果
     *
     * @param status       校验结论
     * @param version      规则版本
     * @param recordedHash 留痕记录的哈希（可能为 null）
     * @param currentHash  当前进程该版本的哈希（可能为 null）
     * @param message      面向人的说明
     */
    public record ReproduceVerdict(Status status, String version, String recordedHash, String currentHash,
                                   String message) {

        public enum Status {
            /** 口径一致，可复现 */
            MATCH,
            /** 同版本号内容已变，不可复现 */
            MISMATCH,
            /** 缺少信息，无法判定 */
            UNKNOWN
        }

        public boolean reproducible() {
            return status == Status.MATCH;
        }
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
