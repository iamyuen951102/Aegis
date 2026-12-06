package com.aegis.rule;

/**
 * 规则版本不可变约束被违反（E-3）：同一版本号被注册了不同的规则内容。
 *
 * 这是**拒绝**而不是警告：允许同号覆盖会让已落库的历史判定失去可复现性，
 * 而"可复现"是本项目的核心承诺。热更新请发布新版本号。
 */
public class RuleContentChangedException extends IllegalStateException {

    private final String version;
    private final String existingHash;
    private final String incomingHash;

    public RuleContentChangedException(String version, String existingHash, String incomingHash) {
        super("规则版本 '" + version + "' 的内容哈希已存在且与本次加载不同（存量=" + shorten(existingHash)
                + "，本次=" + shorten(incomingHash) + "）；规则版本不可变，请发布新版本号");
        this.version = version;
        this.existingHash = existingHash;
        this.incomingHash = incomingHash;
    }

    public String version() {
        return version;
    }

    public String existingHash() {
        return existingHash;
    }

    public String incomingHash() {
        return incomingHash;
    }

    private static String shorten(String hash) {
        return hash == null || hash.length() <= 12 ? String.valueOf(hash) : hash.substring(0, 12) + "…";
    }
}
