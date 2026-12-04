package com.aegis.infrastructure.cache;

/**
 * 黑名单查询三态
 *
 * 为什么不是 boolean：黑名单是**红线**（命中即不得外呼）。缓存/存储不可用时
 * 既不能断言"在名单里"（无辜拦截），也不能断言"不在名单里"（放到黑名单号码），
 * 只能返回"不知道"，由调用方按合规策略处置（例如转人工/降级为 WARN）。
 */
public enum BlacklistState {

    /** 在黑名单中（禁止外呼） */
    BLOCKED,

    /** 明确不在黑名单 */
    CLEAR,

    /** 存储不可用/超时，无法判定 */
    UNKNOWN
}
