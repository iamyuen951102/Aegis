package com.aegis.domain.decision;

/**
 * 严重程度
 */
public enum Severity {
    /**
     * 低严重级别 - 仅记录审计
     */
    LOW,
    
    /**
     * 中等严重级别 - 告警提醒
     */
    MEDIUM,
    
    /**
     * 高严重级别 - 强制转人工
     */
    HIGH,
    
    /**
     * 阻止级别 - 直接拦截
     */
    BLOCK
}
