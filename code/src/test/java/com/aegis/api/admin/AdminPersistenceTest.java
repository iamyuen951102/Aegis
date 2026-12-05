package com.aegis.api.admin;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.aegis.agent.gate.PrecheckLimits;
import com.aegis.agent.gate.PrecheckLimitsHolder;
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
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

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

    @Autowired
    private PrecheckLimitsHolder holder;

    @Autowired
    private PlatformTransactionManager transactionManager;

    private static PrecheckLimits limits(int phoneDaily) {
        return new PrecheckLimits(3, 3, 2, phoneDaily, 3, 1, 120, 60, 1, 12,
                ZoneId.of("Asia/Shanghai"), true);
    }

    @Test
    void limitsSurviveRestartByReloadingFromDatabase() {
        limitsService.update(limits(7), "运营-李四");

        // 模拟重启：用一个新的 Holder + 同一个仓储重新构造 service，应读到库里的 7 而不是 yml 默认值
        PrecheckLimitsService restarted = new PrecheckLimitsService(
                limitsRepository, new PrecheckLimitsHolder(limits(2)), limits(2));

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

    // ---------------------------------------------------------------- H-02 / M-04 回归

    @Test
    void springContextExposesExactlyOneSharedHolder() {
        // H-02：管理端写入的 Holder 与事前判定读取的 Holder 必须是同一个 Bean
        assertSame(holder, limitsService.holder(),
                "PrecheckLimitsService 必须注入配置声明的唯一 Holder");
    }

    @Test
    void holderTakesEffectOnlyAfterCommit() {
        PrecheckLimitsHolder local = new PrecheckLimitsHolder(limits(2));
        PrecheckLimitsService service = new PrecheckLimitsService(limitsRepository, local, limits(2));

        new TransactionTemplate(transactionManager).execute(status -> {
            service.update(limits(11), "事务测试");
            assertEquals(2, local.current().phoneDaily(), "事务未提交时不得提前改内存");
            return null;
        });

        assertEquals(11, local.current().phoneDaily(), "提交后必须生效");
    }
}
