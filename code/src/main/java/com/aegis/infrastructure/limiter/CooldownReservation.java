package com.aegis.infrastructure.limiter;

/**
 * 冷却预约结果（F-3）
 *
 * 预约成功会返回一个**所有权 token**：只有持有该 token 的调用方才能释放这次预约。
 * 之前释放接口只凭 tenantId + phone 就能删除占位，任何知道号码的调用方都能
 * 把别人的冷却解除掉 —— 等于冷却可以被无关方绕过。
 *
 * @param allowed true = 本次外呼允许（且已占位）
 * @param token   预约所有权 token；allowed=false 时为 null
 */
public record CooldownReservation(boolean allowed, String token) {

    public CooldownReservation {
        if (allowed && (token == null || token.isBlank())) {
            throw new IllegalArgumentException("granted reservation must carry a token");
        }
        if (!allowed && token != null) {
            throw new IllegalArgumentException("denied reservation must not carry a token");
        }
    }

    public static CooldownReservation granted(String token) {
        return new CooldownReservation(true, token);
    }

    public static CooldownReservation denied() {
        return new CooldownReservation(false, null);
    }
}
