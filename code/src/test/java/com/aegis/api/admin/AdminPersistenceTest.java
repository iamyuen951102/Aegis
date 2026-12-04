package com.aegis.api.admin;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.aegis.agent.gate.PrecheckLimits;
import com.aegis.infrastructure.admin.BlacklistChangeLogEntity;
import com.aegis.infrastructure.admin.BlacklistChangeLogRepository;
import com.aegis.infrastructure.admin.PrecheckLimitsEntity;
import com.aegis.infrastructure.admin.PrecheckLimitsRepository;
import com.aegis.infrastructure.admin.PrecheckLimitsService;
import java.time.ZoneId;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;

/**
 * 配置持久化：阈值改完能跨重启（同库重读），名单变更留下历史
 */
@SpringBootTest
class AdminPersistenceTest {

    @Autowired
    private PrecheckLimitsRepository limitsRepository;

    @Autowired
    private PrecheckLimitsService limitsService;

    @Autowired
    private BlacklistChangeLogRepository changeLogRepository;

    private static PrecheckLimits limits(int phoneDaily) {
        return new PrecheckLimits(3, 3, 2, phoneDaily, 3, 1, 120, 60, 1, 12,
                ZoneId.of("Asia/Shanghai"), true);
    }

    @Test
    void limitsSurviveRestartByReloadingFromDatabase() {
        limitsService.update(limits(7), "运营-李四");

        // 模拟重启：用同一个仓储重新构造 service，应读到库里的 7 而不是 yml 默认值
        PrecheckLimitsService restarted = new PrecheckLimitsService(limitsRepository, limits(2));

        assertEquals(7, restarted.current().phoneDaily(), "重启后必须沿用库里的配置");
        assertEquals(7, limitsService.current().phoneDaily(), "内存中的阈值也已生效");
        PrecheckLimitsEntity entity = limitsRepository.findById(PrecheckLimitsEntity.SINGLETON_ID)
                .orElseThrow();
        assertEquals("运营-李四", entity.getUpdatedBy());
        assertNotNull(entity.getUpdatedAt());
    }

    @Test
    void blacklistChangeLogIsAppendOnlyAndTenantScoped() {
        changeLogRepository.saveAll(List.of(
                new BlacklistChangeLogEntity("t-log", "phone:13800000000",
                        BlacklistChangeLogEntity.Action.ADD, "法务-张三"),
                new BlacklistChangeLogEntity("t-log", "phone:13800000000",
                        BlacklistChangeLogEntity.Action.REMOVE, "法务-张三")));

        var logs = changeLogRepository.findByTenantIdOrderByOccurredAtDesc("t-log");

        assertEquals(2, logs.size());
        assertTrue(logs.stream().anyMatch(log -> log.getAction() == BlacklistChangeLogEntity.Action.ADD));
        assertTrue(logs.stream().anyMatch(log -> log.getAction() == BlacklistChangeLogEntity.Action.REMOVE));
        assertTrue(logs.stream().allMatch(log -> "法务-张三".equals(log.getOperator())));
    }
}
