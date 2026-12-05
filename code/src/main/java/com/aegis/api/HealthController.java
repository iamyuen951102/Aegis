package com.aegis.api;

import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.Map;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.actuate.health.HealthComponent;
import org.springframework.boot.actuate.health.HealthEndpoint;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * 健康检查控制器
 *
 * 状态来自 Actuator 的聚合健康结果（数据库等依赖不可用时返回 DOWN），
 * 不再无条件返回静态 UP（历史缺陷 M-07）。
 *
 * 这里只暴露总体状态与版本，不返回各依赖明细；需要明细时走受保护的 Actuator health 端点。
 * 负载均衡请使用 Actuator 的 readiness/liveness 探针
 * （{@code /actuator/health/readiness}、{@code /actuator/health/liveness}）。
 */
@RestController
@RequestMapping("/api/v1")
public class HealthController {

    private final HealthEndpoint healthEndpoint;
    private final String version;

    public HealthController(HealthEndpoint healthEndpoint,
                            @Value("${info.app.version:unknown}") String version) {
        this.healthEndpoint = healthEndpoint;
        this.version = version;
    }

    @GetMapping("/health")
    public Map<String, Object> health() {
        HealthComponent component = healthEndpoint.health();
        String status = component.getStatus() == null ? "UNKNOWN" : component.getStatus().getCode();

        // 不用 Map.of：顺序稳定便于运维肉眼比对，且允许 status 为未知值
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("status", status);
        body.put("timestamp", Instant.now());
        body.put("service", "Aegis Platform");
        body.put("version", version);
        return body;
    }
}
