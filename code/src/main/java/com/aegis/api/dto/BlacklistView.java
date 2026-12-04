package com.aegis.api.dto;

import java.util.List;

/**
 * 当前黑名单（供管理端核对"我配的到底生效没有"）
 *
 * @param tenantId 租户
 * @param subjects 名单主体（已按维度前缀标注）
 * @param count    条目数
 * @param loaded   名单是否已加载：false 时事前闸门会按 UNKNOWN 拦截（fail-closed）
 */
public record BlacklistView(String tenantId, List<String> subjects, int count, boolean loaded) {
}
