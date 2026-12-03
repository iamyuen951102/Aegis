package com.aegis.infrastructure.ledger;

/**
 * 快照脱敏：输入落库后长期留存，人员/号码类标识不应明文保存。
 *
 * 策略：保留前 2 位与后 2 位，中间掩码（可关联同一坐席/案件，但不可直接识别）。
 */
public final class SnapshotMasker {

    private SnapshotMasker() {
    }

    public static String maskId(String value) {
        if (value == null) {
            return null;
        }
        String trimmed = value.trim();
        if (trimmed.length() <= 4) {
            return "***";
        }
        return trimmed.substring(0, 2) + "***" + trimmed.substring(trimmed.length() - 2);
    }
}
