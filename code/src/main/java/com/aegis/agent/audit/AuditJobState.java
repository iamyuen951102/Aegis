package com.aegis.agent.audit;

/**
 * 质检任务状态
 *
 * {@code COMPLETED} 表示**每一通都跑完了**（哪怕个别会话因输入非法而失败，
 * 失败数见 {@link AuditJob#failed()}）；只有整批任务本身崩了才是 {@code FAILED}。
 */
public enum AuditJobState {

    /** 已提交，等待执行 */
    PENDING,

    /** 执行中 */
    RUNNING,

    /** 全部会话已处理（含个别失败） */
    COMPLETED,

    /** 整批任务失败（例如规则版本未知） */
    FAILED
}
