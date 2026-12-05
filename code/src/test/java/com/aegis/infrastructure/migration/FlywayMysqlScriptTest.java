package com.aegis.infrastructure.migration;

import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;

/**
 * MySQL 迁移脚本可执行性（在 H2 MySQL 兼容模式下跑一遍）
 *
 * 没有本地 MySQL，但脚本语法/类型（enum/mediumtext/auto_increment/engine）必须能被解析；
 * 真正的 MySQL 8 联调仍需部署环境验证（P0-2）。
 */
@SpringBootTest(properties = {
        "spring.flyway.enabled=true",
        "spring.flyway.locations=classpath:db/migration/mysql",
        "spring.flyway.baseline-on-migrate=false",
        "spring.jpa.hibernate.ddl-auto=none",
        "spring.datasource.url=jdbc:h2:mem:aegis-flyway-mysql;MODE=MySQL;DB_CLOSE_DELAY=-1"
})
class FlywayMysqlScriptTest {

    @Autowired
    private JdbcTemplate jdbcTemplate;

    @Test
    void mysqlScriptExecutesInCompatibilityMode() {
        Integer applied = jdbcTemplate.queryForObject(
                "select count(*) from \"flyway_schema_history\" where \"success\" = true", Integer.class);
        assertTrue(applied != null && applied >= 1, "MySQL 脚本应能执行");
    }
}
