package com.aegis.rule;

/**
 * 调用方指定了无权选择的规则版本（历史缺陷 H-04）。
 *
 * 继承 {@link IllegalStateException}，复用 API 层"规则状态冲突 -> 422"的映射，
 * 避免把授权问题伪装成 500。
 */
public class RuleVersionNotSelectableException extends IllegalStateException {

    public RuleVersionNotSelectableException(String message) {
        super(message);
    }
}
