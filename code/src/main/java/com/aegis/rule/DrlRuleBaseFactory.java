package com.aegis.rule;

import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.util.LinkedHashMap;
import java.util.Map;
import org.kie.api.KieBase;
import org.kie.api.KieServices;
import org.kie.api.builder.KieBuilder;
import org.kie.api.builder.KieFileSystem;
import org.kie.api.builder.Message;
import org.kie.api.builder.Results;
import org.kie.internal.io.ResourceFactory;
import org.springframework.core.io.Resource;
import org.springframework.core.io.support.PathMatchingResourcePatternResolver;

/**
 * DRL -> KieBase 构建工厂
 *
 * 设计要点：
 * 1. 与 Spring 解耦（静态方法），单元测试可直接构建 KieBase，不必启动容器
 * 2. 构建失败（DRL 语法错误、Fact 字段拼写错误）直接抛异常 —— 启动即失败，
 *    而不是在第一次呼叫时才炸
 * 3. 把每条 DRL 的编译错误映射回文件名，便于定位
 */
public final class DrlRuleBaseFactory {

    /** KieFileSystem 中资源必须位于 src/main/resources 下 */
    private static final String KFS_PREFIX = "src/main/resources/rules/";

    private DrlRuleBaseFactory() {
    }

    /**
     * 一次加载的产物：KieBase + 该批 DRL 的内容哈希（E-3 复现校验用）
     *
     * @param kieBase     编译产物
     * @param contentHash 全部 DRL 按路径排序折叠后的 SHA-256
     */
    public record LoadedRuleBase(KieBase kieBase, String contentHash) {
    }

    /**
     * 从 classpath 模式加载全部 DRL 并编译（如 classpath*:rules/**&#47;*.drl）
     */
    public static KieBase fromClasspath(String locationPattern) {
        return fromClasspathWithHash(locationPattern).kieBase();
    }

    /**
     * 从 classpath 加载全部 DRL，同时返回内容哈希
     */
    public static LoadedRuleBase fromClasspathWithHash(String locationPattern) {
        if (locationPattern == null || locationPattern.isBlank()) {
            throw new IllegalArgumentException("locationPattern cannot be blank");
        }
        Resource[] resources;
        try {
            resources = new PathMatchingResourcePatternResolver().getResources(locationPattern);
        } catch (IOException e) {
            throw new UncheckedIOException("Failed to resolve DRL resources: " + locationPattern, e);
        }
        if (resources.length == 0) {
            throw new IllegalStateException("No DRL rule files found at " + locationPattern);
        }
        // 用 TreeMap 保证路径有序：哈希稳定性优先于插入顺序
        Map<String, byte[]> drls = new java.util.TreeMap<>();
        Resource[] sorted = java.util.Arrays.copyOf(resources, resources.length);
        java.util.Arrays.sort(sorted, java.util.Comparator.comparing(Resource::getFilename,
                java.util.Comparator.nullsLast(java.util.Comparator.naturalOrder())));
        for (Resource resource : sorted) {
            String key = relativeKey(resource);
            if (drls.containsKey(key)) {
                throw new IllegalStateException("Duplicate DRL resource key '" + key
                        + "' resolved from " + resource + " — 不同子目录下的同名 DRL 不允许，请重命名");
            }
            try (InputStream in = resource.getInputStream()) {
                drls.put(key, in.readAllBytes());
            } catch (IOException e) {
                throw new UncheckedIOException("Failed to read DRL resource: " + resource, e);
            }
        }
        return new LoadedRuleBase(build(drls), RuleContentHash.of(drls));
    }

    /**
     * 以 rules/ 下的相对路径作为 KieFileSystem 内的 key，避免不同子目录的同名文件互相覆盖
     * （如 rules/precheck.drl 与 rules/v2/precheck.drl 应分别为 precheck.drl、v2/precheck.drl）
     */
    private static String relativeKey(Resource resource) {
        String url = "";
        try {
            url = resource.getURL().toString().replace('\\', '/');
        } catch (IOException e) {
            // 退化为 filename，下方仍会用 filename 作为 key
        }
        int index = url.indexOf("/rules/");
        if (index >= 0) {
            String relative = url.substring(index + "/rules/".length());
            if (!relative.isBlank()) {
                return relative;
            }
        }
        String filename = resource.getFilename();
        if (filename == null || filename.isBlank()) {
            throw new IllegalStateException("DRL resource has no filename: " + resource);
        }
        return filename;
    }

    /**
     * 从内存中的 DRL 文本构建（单元测试、动态规则包使用）
     *
     * @param drls 文件名（如 precheck.drl）-> UTF-8 DRL 内容
     */
    public static KieBase fromDrlTexts(Map<String, String> drls) {
        if (drls == null || drls.isEmpty()) {
            throw new IllegalArgumentException("drls cannot be empty");
        }
        Map<String, byte[]> encoded = new LinkedHashMap<>();
        drls.forEach((name, text) -> encoded.put(name, text.getBytes(java.nio.charset.StandardCharsets.UTF_8)));
        return build(encoded);
    }

    private static KieBase build(Map<String, byte[]> drls) {
        KieServices ks = KieServices.Factory.get();
        KieFileSystem kfs = ks.newKieFileSystem();
        drls.forEach((name, bytes) -> kfs.write(
                KFS_PREFIX + name,
                ResourceFactory.newByteArrayResource(bytes)));

        KieBuilder builder = ks.newKieBuilder(kfs).buildAll();
        Results results = builder.getResults();
        if (results.hasMessages(Message.Level.ERROR)) {
            throw new IllegalStateException("DRL compilation failed: " + results.getMessages(Message.Level.ERROR));
        }
        return ks.newKieContainer(builder.getKieModule().getReleaseId()).getKieBase();
    }
}
