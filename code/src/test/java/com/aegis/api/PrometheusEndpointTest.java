package com.aegis.api;

import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.client.TestRestTemplate;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;

/**
 * Prometheus 暴露回归
 *
 * 用**真实 servlet 容器**（RANDOM_PORT）而不是 MockMvc：actuator 端点由
 * `WebMvcEndpointHandlerMapping` 处理，MockMvc 只覆盖业务控制器，会误报 404
 * （本轮实测：MockMvc 下 404，真实容器下 200）。
 *
 * 验证"端点可抓且包含自定义指标"——Task-8.1 的验收项；数值口径由
 * {@link com.aegis.infrastructure.metrics.AegisMetricsTest} 钉死。
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
class PrometheusEndpointTest {

    @Autowired
    private TestRestTemplate restTemplate;

    @Test
    void exposesCustomAegisMetrics() {
        ResponseEntity<String> response = restTemplate.getForEntity("/actuator/prometheus", String.class);

        assertTrue(response.getStatusCode().isSameCodeAs(HttpStatus.OK), "状态码: " + response.getStatusCode());
        String body = response.getBody();
        assertTrue(body != null && body.contains("aegis_precheck_duration_seconds"),
                "缺少事前闸门耗时指标，实际片段: " + head(body));
        assertTrue(body != null && body.contains("aegis_guard_frame_duration_seconds"), "缺少事中稽查耗时指标");
        assertTrue(body != null && body.contains("aegis_audit_batch_duration_seconds"), "缺少事后质检耗时指标");
        assertTrue(body != null && body.contains("jvm_memory_used_bytes"), "缺少 JVM 指标，抓取链路异常");
    }

    private static String head(String body) {
        if (body == null) {
            return "<null>";
        }
        return body.length() <= 200 ? body : body.substring(0, 200);
    }
}
