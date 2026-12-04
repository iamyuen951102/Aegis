package com.aegis.agent.audit;

import java.util.List;

/**
 * 单通会话的质检结果
 *
 * {@code findings} 为空 = 该会话通过质检；解析失败（输入非法）不会出现在这里，
 * 而是计入 {@link AuditJob#failed()} —— "没质检成"和"质检通过"不能混为一谈。
 *
 * @param sessionId 会话
 * @param findings  质检发现（按规则号升序，保证报告稳定）
 */
public record AuditSessionResult(String sessionId, List<AuditFinding> findings) {

    public AuditSessionResult {
        if (sessionId == null || sessionId.isBlank()) {
            throw new IllegalArgumentException("sessionId cannot be blank");
        }
        findings = findings == null ? List.of() : List.copyOf(findings);
    }

    public boolean passed() {
        return findings.isEmpty();
    }
}
