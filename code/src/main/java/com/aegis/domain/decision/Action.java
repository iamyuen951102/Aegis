package com.aegis.domain.decision;

/**
 * 处置动作
 */
public enum Action {
    /**
     * 阻止（事前）
     */
    BLOCK,
    
    /**
     * 告警（事中）
     */
    ALERT,
    
    /**
     * 强制转人工（事中）
     */
    FORCE_HANDOFF,
    
    /**
     * 仅记录（事后）
     */
    AUDIT_ONLY,
    
    /**
     * 推送话术（辅助）
     */
    SUGGEST_SCRIPT
}
