package com.aegis.agent.gate;

import com.aegis.infrastructure.ledger.SnapshotMasker;

/**
 * 事前闸门输入快照（脱敏后落库，用于事后复现"当时给了什么输入"）
 *
 * agentId 为人员标识，落库前掩码；tenantId/caseId 是审计关联键，保留原值。
 */
public record PrecheckSnapshot(
        String tenantId,
        String caseId,
        String agentIdMasked,
        int localHour,
        int todayCallCount,
        boolean inBlacklist,
        String requestedRuleVersion
) {

    public static PrecheckSnapshot from(PrecheckCommand command) {
        return new PrecheckSnapshot(
                command.tenantId(),
                command.caseId(),
                SnapshotMasker.maskId(command.agentId()),
                command.localHour(),
                command.todayCallCount(),
                command.inBlacklist(),
                command.requestedRuleVersion());
    }
}
