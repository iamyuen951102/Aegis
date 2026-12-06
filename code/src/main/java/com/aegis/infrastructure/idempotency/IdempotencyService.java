package com.aegis.infrastructure.idempotency;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.time.Duration;
import java.util.Base64;
import java.util.Objects;
import java.util.Optional;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * 幂等控制（H-5）
 *
 * 契约：调用方为写操作带 `X-Request-Id`；同一 `(调用方, 方法, 路径, requestId)`
 * 在保留窗口（默认 24h）内**只执行一次**：
 * <ul>
 *   <li>第一个请求占位并执行，完成后把响应存下来；</li>
 *   <li>并发的第二个请求看到占位 -> 409（让它重试，而不是重复执行副作用）；</li>
 *   <li>之后的请求直接回放首次响应（相同状态码与 body）。</li>
 * </ul>
 *
 * 没有 requestId 时不启用去重（明确放行），因为服务端无法区分"重试"与"新请求"；
 * 生成一个随机 ID 只会让去重永远不命中，反而给人"已经幂等"的错觉。
 *
 * 存储不可用时**fail-closed**（B-7）：宁可 503 让调用方重试，也不要在无法判重的情况下
 * 重复执行"拉黑 / 释放冷却 / 提交质检"这类有副作用的写操作。
 */
public class IdempotencyService {

    private static final Logger log = LoggerFactory.getLogger(IdempotencyService.class);

    /** 占位有效期：只需覆盖"一次请求的执行时长"，太长会让崩溃后的请求无法重试 */
    static final Duration CLAIM_TTL = Duration.ofSeconds(60);
    /** 结果保留窗口：与决策清单 H-5 的默认值一致 */
    static final Duration RESULT_TTL = Duration.ofHours(24);

    private static final String IN_PROGRESS = "IN_PROGRESS";

    private final IdempotencyStore store;
    private final ObjectMapper json;

    public IdempotencyService(IdempotencyStore store, ObjectMapper json) {
        this.store = Objects.requireNonNull(store, "store cannot be null");
        this.json = Objects.requireNonNull(json, "json cannot be null");
    }

    /**
     * 尝试占位
     *
     * @return 空 = 本次可以执行；有值 = 已完成（回放它）或执行中（409）
     * @throws IdempotencyUnavailableException 存储不可用
     */
    public Optional<Outcome> begin(String key) {
        try {
            if (store.claim(key, IN_PROGRESS, CLAIM_TTL)) {
                return Optional.empty();
            }
            Optional<String> existing = store.get(key);
            if (existing.isEmpty() || IN_PROGRESS.equals(existing.get())) {
                return Optional.of(Outcome.pending());
            }
            return Optional.of(parse(existing.get()));
        } catch (RuntimeException e) {
            log.warn("幂等存储不可用，按 fail-closed 拒绝：key={} cause={}", key, e.getClass().getSimpleName());
            throw new IdempotencyUnavailableException("idempotency store unavailable", e);
        }
    }

    /** 执行成功：保存首次响应供后续回放 */
    public void complete(String key, int status, String contentType, byte[] body) {
        try {
            store.complete(key, serialize(new Outcome(false, status, contentType, body)), RESULT_TTL);
        } catch (RuntimeException e) {
            // 响应已经要返回给调用方；这里存不下只影响"后续重试能否回放"，
            // 不能因此把成功的写操作变成 500（那会诱导调用方重试 -> 重复执行）
            log.error("幂等结果保存失败（写操作已执行）：key={} cause={}", key, e.getClass().getSimpleName());
        }
    }

    /** 执行失败：释放占位，允许调用方用同一个 requestId 重试 */
    public void abort(String key) {
        try {
            store.release(key);
        } catch (RuntimeException e) {
            log.warn("幂等占位释放失败（将随 TTL 过期）：key={} cause={}", key, e.getClass().getSimpleName());
        }
    }

    private String serialize(Outcome outcome) {
        try {
            return json.writeValueAsString(new Stored(outcome.status(), outcome.contentType(),
                    outcome.body() == null ? null : Base64.getEncoder().encodeToString(outcome.body())));
        } catch (JsonProcessingException e) {
            throw new IllegalStateException("Failed to serialize idempotent response", e);
        }
    }

    private Outcome parse(String raw) {
        try {
            Stored stored = json.readValue(raw, Stored.class);
            byte[] body = stored.body() == null ? new byte[0] : Base64.getDecoder().decode(stored.body());
            return new Outcome(false, stored.status(), stored.contentType(), body);
        } catch (JsonProcessingException | IllegalArgumentException e) {
            // 存的内容无法解析：当作"执行中"处理，让调用方重试而不是回放垃圾
            log.warn("幂等记录损坏，按执行中处理：raw={}", raw);
            return Outcome.pending();
        }
    }

    /**
     * 幂等结果
     *
     * @param inProgress true = 另一个请求正在执行同一 key（409）
     * @param status     HTTP 状态码（inProgress 时无意义）
     * @param contentType 首次响应的 Content-Type
     * @param body       首次响应体
     */
    public record Outcome(boolean inProgress, int status, String contentType, byte[] body) {

        /** 工厂方法不能叫 inProgress()：会和 record 的访问器同名冲突 */
        static Outcome pending() {
            return new Outcome(true, 409, null, new byte[0]);
        }
    }

    /** 存储形态（body 用 Base64，避免二进制响应被 JSON 破坏） */
    record Stored(int status, String contentType, String body) {
    }

    /** 存储不可用：由过滤器翻译成 503 */
    public static class IdempotencyUnavailableException extends RuntimeException {

        public IdempotencyUnavailableException(String message, Throwable cause) {
            super(message, cause);
        }
    }
}
