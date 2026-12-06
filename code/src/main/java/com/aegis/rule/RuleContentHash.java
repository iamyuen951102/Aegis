package com.aegis.rule;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import java.util.Map;
import java.util.Objects;
import java.util.SortedMap;
import java.util.TreeMap;

/**
 * 规则内容哈希（E-3）：把"某个规则版本的全部 DRL 内容"折叠成一个稳定的 SHA-256 指纹。
 *
 * 为什么需要它：
 * 1. 规则版本号是**人写的字符串**，同一个版本号被热改内容后，`call_session.rule_version`
 *    看起来毫无变化，但判定口径已经变了 —— 事后复现会得到"同样的版本、不同的结论"。
 * 2. 把内容哈希随判定一起留痕（`call_session.rule_content_hash` / `decision_event.rule_content_hash`），
 *    复现时重算当前哈希与之比对：一致则口径可复现，不一致则**明确报告无法复现**，
 *    而不是静默给出一个"看起来对"的结论。
 *
 * 稳定性要求（同一内容必然得到同一哈希）：
 * - 文件按相对路径字典序排序后再折叠，避免 classpath 解析顺序影响结果（不同机器/不同 JDK 可能不同）；
 * - 每个文件写入 "路径 + 0x00 + 长度 + 0x00 + 内容 + 0x00"，长度参与折叠，
 *   避免 "ab"+"c" 与 "a"+"bc" 之类的拼接歧义；
 * - 路径统一用 '/' 分隔，避免 Windows/Linux 分隔符差异。
 */
public final class RuleContentHash {

    /** 空规则集也有确定值，便于区分"没有规则"与"哈希未计算" */
    private static final String EMPTY = sha256Hex(new byte[0]);

    private RuleContentHash() {
    }

    /**
     * 计算规则内容哈希
     *
     * @param drls 相对路径（如 {@code guard.drl}、{@code v2/guard.drl}）-> 文件原始字节
     * @throws IllegalArgumentException drls 为 null
     */
    public static String of(Map<String, byte[]> drls) {
        Objects.requireNonNull(drls, "drls cannot be null");
        if (drls.isEmpty()) {
            return EMPTY;
        }
        SortedMap<String, byte[]> sorted = new TreeMap<>();
        drls.forEach((path, bytes) -> sorted.put(normalizePath(path), Objects.requireNonNull(bytes, "drl bytes")));
        MessageDigest digest = newDigest();
        for (Map.Entry<String, byte[]> entry : sorted.entrySet()) {
            byte[] path = entry.getKey().getBytes(StandardCharsets.UTF_8);
            byte[] content = entry.getValue();
            digest.update(path);
            digest.update((byte) 0);
            digest.update(Integer.toString(content.length).getBytes(StandardCharsets.US_ASCII));
            digest.update((byte) 0);
            digest.update(content);
            digest.update((byte) 0);
        }
        return HexFormat.of().formatHex(digest.digest());
    }

    /** 文本版（单测与动态规则包常用），按 UTF-8 编码 */
    public static String ofTexts(Map<String, String> drls) {
        Objects.requireNonNull(drls, "drls cannot be null");
        Map<String, byte[]> encoded = new TreeMap<>();
        drls.forEach((path, text) -> encoded.put(path, Objects.requireNonNull(text, "drl text")
                .getBytes(StandardCharsets.UTF_8)));
        return of(encoded);
    }

    /** 空规则集的哈希值 */
    public static String emptyHash() {
        return EMPTY;
    }

    private static String normalizePath(String path) {
        if (path == null || path.isBlank()) {
            throw new IllegalArgumentException("drl path cannot be blank");
        }
        return path.replace('\\', '/').trim();
    }

    private static String sha256Hex(byte[] value) {
        return HexFormat.of().formatHex(newDigest().digest(value));
    }

    private static MessageDigest newDigest() {
        try {
            return MessageDigest.getInstance("SHA-256");
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException("SHA-256 not available", e);
        }
    }
}
