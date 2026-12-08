package com.company.policy.service.impl;

import static org.assertj.core.api.Assertions.assertThat;

import com.company.policy.common.config.FeishuProperties;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.UUID;
import javax.sql.DataSource;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.core.io.ClassPathResource;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;

/** 用独立 H2 接收库验收正常业务入口。MySQL 专用的实例核对和会话锁另行验证。 */
@TestConfiguration(proxyBeanMethods = false)
public class FinanceMirrorFixture {
    static final String SOURCE_TABLE = "policy_subsidy_detail";
    static final String RECEIVER_SCHEMA = "ods";
    static final String RECEIVER_TABLE = "ods_erp_differential_policy_subsidy_detail";
    private final DataSource destination = receiverDatabase();
    private final JdbcTemplate target = new JdbcTemplate(destination);
    private final JdbcTemplate source;
    private final FinancePolicySync sync;

    public FinanceMirrorFixture(DataSource local, FeishuProperties company) throws IOException {
        installDetails(target, RECEIVER_TABLE);
        source = new JdbcTemplate(local);
        sync =
                new FinancePolicySync(
                        company.getTenantKey(),
                        new FinanceMirrorTransfer(local, destination, (from, to) -> {}));
    }

    @Bean
    FinancePolicySync testFinanceSync() {
        return sync;
    }

    public void check(String... codes) {
        sync.upload();
        String predicate = " WHERE 政策编号=?";
        for (var code : codes) {
            assertThat(target.queryForList("SELECT * FROM " + RECEIVER_TABLE + predicate, code))
                    .as("接收库完整明细 %s", code)
                    .containsExactlyInAnyOrderElementsOf(
                            source.queryForList("SELECT * FROM " + SOURCE_TABLE + predicate, code));
        }
    }

    static DriverManagerDataSource database() {
        return new DriverManagerDataSource(
                "jdbc:h2:mem:"
                        + UUID.randomUUID()
                        + ";MODE=MySQL;DB_CLOSE_DELAY=-1;DATABASE_TO_LOWER=TRUE",
                "sa",
                "");
    }

    static DriverManagerDataSource receiverDatabase() {
        var db = database();
        new JdbcTemplate(db).execute("CREATE SCHEMA " + RECEIVER_SCHEMA);
        db.setSchema(RECEIVER_SCHEMA);
        return db;
    }

    static void installDetails(JdbcTemplate db, String table) throws IOException {
        String schema =
                new ClassPathResource("catalog-import-schema.sql")
                        .getContentAsString(StandardCharsets.UTF_8)
                        .replace("\r\n", "\n");
        int start = schema.indexOf("CREATE TABLE " + SOURCE_TABLE + " (");
        db.execute(
                schema.substring(start, schema.indexOf("\n);", start) + 2)
                        .replace(SOURCE_TABLE, table));
    }
}
