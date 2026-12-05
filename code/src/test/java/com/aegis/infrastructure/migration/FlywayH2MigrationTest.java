package com.aegis.infrastructure.migration;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;

/**
 * 迁移基线（H2）与实体一致性（P0-3）
 *
 * 空库 -> Flyway 执行 V1 -> Hibernate validate 通过，才算"迁移可用"。
 * 单测默认关闭 Flyway 并用 create-drop，本类单独打开以验证真实迁移路径。
 */
@SpringBootTest(properties = {
        "spring.flyway.enabled=true",
        "spring.flyway.locations=classpath:db/migration/{vendor}",
        "spring.flyway.baseline-on-migrate=false",
        "spring.jpa.hibernate.ddl-auto=validate",
        "spring.datasource.url=jdbc:h2:mem:aegis-flyway;MODE=MySQL;DB_CLOSE_DELAY=-1"
})
class FlywayH2MigrationTest {

    @Autowired
    private JdbcTemplate jdbcTemplate;

    @Test
    void baselineMigrationCreatesEveryTable() {
        Integer applied = jdbcTemplate.queryForObject(
                "select count(*) from \"flyway_schema_history\" where \"success\" = true", Integer.class);
        assertTrue(applied != null && applied >= 1, "至少应用了一个迁移");

        for (String table : new String[]{"decision_event", "decision_outbox", "violation",
                "precheck_limits_config", "blacklist_change_log", "audit_job", "call_session", "blacklist_command"}) {
            Integer count = jdbcTemplate.queryForObject(
                    "select count(*) from information_schema.tables where table_name = ?",
                    Integer.class, table.toUpperCase());
            assertEquals(1, count, "缺少表: " + table);
        }
    }
}
