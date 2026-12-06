package com.aegis.infrastructure.idempotency;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.fasterxml.jackson.databind.ObjectMapper;
import java.time.Duration;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.security.authentication.TestingAuthenticationToken;
import org.springframework.security.core.context.SecurityContextHolder;

/**
 * 幂等过滤器（H-5）：只拦写方法、缺 X-Request-Id 时放行、命中重复时回放而不是重跑
 */
class IdempotencyFilterTest {

    private static MockHttpServletRequest request(String method, String uri, String requestId) {
        MockHttpServletRequest request = new MockHttpServletRequest(method, uri);
        if (requestId != null) {
            request.addHeader(IdempotencyFilter.HEADER, requestId);
        }
        return request;
    }

    private static IdempotencyService service(IdempotencyStore store) {
        return new IdempotencyService(store, new ObjectMapper());
    }

    @Test
    void getRequestsAreNotFiltered() throws Exception {
        InMemoryStore store = new InMemoryStore();
        IdempotencyFilter filter = new IdempotencyFilter(service(store));
        AtomicInteger invoked = new AtomicInteger();

        filter.doFilter(request("GET", "/api/v1/sessions", "r-1"), new MockHttpServletResponse(),
                (req, res) -> invoked.incrementAndGet());

        assertEquals(1, invoked.get());
        assertTrue(store.values.isEmpty(), "GET 不应产生幂等记录");
    }

    @Test
    void requestsWithoutRequestIdPassThrough() throws Exception {
        IdempotencyFilter filter = new IdempotencyFilter(service(new InMemoryStore()));
        AtomicInteger invoked = new AtomicInteger();

        filter.doFilter(request("POST", "/api/v1/precheck", null), new MockHttpServletResponse(),
                (req, res) -> invoked.incrementAndGet());

        assertEquals(1, invoked.get());
    }

    @Test
    void duplicateRequestIsReplayedWithoutExecutingAgain() throws Exception {
        InMemoryStore store = new InMemoryStore();
        IdempotencyFilter filter = new IdempotencyFilter(service(store));
        AtomicInteger invoked = new AtomicInteger();

        MockHttpServletResponse first = new MockHttpServletResponse();
        filter.doFilter(request("POST", "/api/v1/precheck", "req-9"), first, (req, res) -> {
            invoked.incrementAndGet();
            jakarta.servlet.http.HttpServletResponse http = (jakarta.servlet.http.HttpServletResponse) res;
            http.setStatus(201);
            http.setContentType("application/json");
            http.getWriter().write("{\"decision\":\"PASS\"}");
        });

        MockHttpServletResponse second = new MockHttpServletResponse();
        filter.doFilter(request("POST", "/api/v1/precheck", "req-9"), second, (req, res) ->
                invoked.incrementAndGet());

        assertEquals(1, invoked.get(), "同一 requestId 的第二次请求不能再执行业务逻辑");
        assertEquals(201, second.getStatus());
        assertEquals("{\"decision\":\"PASS\"}", second.getContentAsString());
    }

    @Test
    void differentRequestIdsExecuteIndependently() throws Exception {
        IdempotencyFilter filter = new IdempotencyFilter(service(new InMemoryStore()));
        AtomicInteger invoked = new AtomicInteger();

        filter.doFilter(request("POST", "/api/v1/precheck", "a"), new MockHttpServletResponse(),
                (req, res) -> invoked.incrementAndGet());
        filter.doFilter(request("POST", "/api/v1/precheck", "b"), new MockHttpServletResponse(),
                (req, res) -> invoked.incrementAndGet());

        assertEquals(2, invoked.get());
    }

    @Test
    void serverErrorReleasesSlotSoCallerCanRetry() throws Exception {
        InMemoryStore store = new InMemoryStore();
        IdempotencyFilter filter = new IdempotencyFilter(service(store));

        filter.doFilter(request("POST", "/api/v1/precheck", "req-err"), new MockHttpServletResponse(),
                (req, res) -> ((jakarta.servlet.http.HttpServletResponse) res).setStatus(500));

        assertTrue(store.values.isEmpty(), "5xx 之后必须释放占位，否则调用方被永久 409 锁死");
    }

    @Test
    void keyIsScopedByAuthenticatedPrincipal() throws Exception {
        InMemoryStore store = new InMemoryStore();
        IdempotencyFilter filter = new IdempotencyFilter(service(store));
        try {
            SecurityContextHolder.getContext().setAuthentication(
                    new TestingAuthenticationToken("caller-a", null));
            filter.doFilter(request("POST", "/api/v1/precheck", "same-id"), new MockHttpServletResponse(),
                    (req, res) -> { });

            SecurityContextHolder.getContext().setAuthentication(
                    new TestingAuthenticationToken("caller-b", null));
            MockHttpServletResponse other = new MockHttpServletResponse();
            filter.doFilter(request("POST", "/api/v1/precheck", "same-id"), other, (req, res) ->
                    ((jakarta.servlet.http.HttpServletResponse) res).setStatus(201));

            assertEquals(201, other.getStatus(), "不同调用方用同一 requestId 不能互相回放");
        } finally {
            SecurityContextHolder.clearContext();
        }
    }

    private static final class InMemoryStore implements IdempotencyStore {

        private final Map<String, String> values = new ConcurrentHashMap<>();

        @Override
        public boolean claim(String key, String value, Duration ttl) {
            synchronized (values) {
                if (values.containsKey(key)) {
                    return false;
                }
                values.put(key, value);
                return true;
            }
        }

        @Override
        public Optional<String> get(String key) {
            return Optional.ofNullable(values.get(key));
        }

        @Override
        public void complete(String key, String value, Duration ttl) {
            values.put(key, value);
        }

        @Override
        public void release(String key) {
            values.remove(key);
        }
    }
}
