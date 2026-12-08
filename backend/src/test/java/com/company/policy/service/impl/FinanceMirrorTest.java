package com.company.policy.service.impl;

import static com.company.policy.service.impl.FinanceMirrorFixture.RECEIVER_SCHEMA;
import static com.company.policy.service.impl.FinanceMirrorFixture.RECEIVER_TABLE;
import static com.company.policy.service.impl.FinanceMirrorFixture.SOURCE_TABLE;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.contains;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.company.policy.support.policy.FinanceDetailsChanged;
import com.company.policy.support.policy.PolicyNumber;
import java.sql.Connection;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.ArrayDeque;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.AnnotationConfigApplicationContext;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.transaction.annotation.EnableTransactionManagement;
import org.springframework.transaction.support.TransactionTemplate;

class FinanceMirrorTest {
    private final DriverManagerDataSource source = FinanceMirrorFixture.database();
    private final DriverManagerDataSource target = FinanceMirrorFixture.receiverDatabase();
    private final JdbcTemplate local = new JdbcTemplate(source);
    private final JdbcTemplate company = new JdbcTemplate(target);
    private final FinanceMirrorTransfer transfer =
            new FinanceMirrorTransfer(source, target, (from, to) -> {});

    @BeforeEach
    void prepare() throws Exception {
        FinanceMirrorFixture.installDetails(local, SOURCE_TABLE);
        FinanceMirrorFixture.installDetails(company, RECEIVER_TABLE);
        local.execute(
                "CREATE TABLE policy_apply(id BIGINT PRIMARY KEY, tenant_key VARCHAR, status VARCHAR, is_deleted INT)");
        local.update(
                "INSERT INTO policy_apply VALUES (1,'erp','APPROVED',0),(2,'erp','APPROVED',0),(3,'other','APPROVED',0),(4,'erp','APPROVED',1)");
    }

    private String table(JdbcTemplate db) {
        return db == company ? RECEIVER_TABLE : SOURCE_TABLE;
    }

    private void fixed(JdbcTemplate db, String code, String platform) {
        db.update(
                "INSERT INTO "
                        + table(db)
                        + " (政策编号,政策名,商品名称,品牌,系列,型号,适用范围,开始时间,截止时间,渠道,平台,补贴方式,固定金额元)"
                        + " VALUES (?,'配置','','品牌','系列','型号','配置通用','2026-12-05 00:00:00','2026-12-12 12:34:56','百亿补贴',?,'固定金额',12.34)",
                code,
                platform);
    }

    private List<?> rows(JdbcTemplate db, String code) {
        return db.queryForList(
                "SELECT * FROM " + table(db) + " WHERE 政策编号=? ORDER BY 平台,适用范围", code);
    }

    @Test
    void onlyWritesTheNamedReceiverWhenSimilarTablesCoexist() throws Exception {
        String code = "ZC-000001";
        fixed(local, code, "本地最新");
        fixed(company, code, "公司原值");
        var original = rows(company, code);
        var otherTables = List.of(SOURCE_TABLE, RECEIVER_TABLE + "_example");
        for (String name : otherTables)
            company.execute("CREATE TABLE " + name + " AS SELECT * FROM " + RECEIVER_TABLE);

        assertThat(transfer.upload("erp", true, Set.of())).isOne();
        assertThat(rows(company, code)).isEqualTo(rows(local, code));
        for (String name : otherTables)
            assertThat(company.queryForList("SELECT * FROM " + name + " WHERE 政策编号=?", code))
                    .as(name)
                    .isEqualTo(original);
    }

    @Test
    void receiverStatementsArePinnedToOdsEvenWhenAnotherSchemaHasTheSameName() throws Exception {
        String code = "ZC-000001";
        fixed(local, code, "本地最新");
        fixed(company, code, "旧平台");
        var before = rows(company, code);
        String ods = RECEIVER_SCHEMA + "." + RECEIVER_TABLE;
        String other = "other_app." + RECEIVER_TABLE;
        company.execute("CREATE SCHEMA other_app");
        company.execute("CREATE TABLE " + other + " AS SELECT * FROM " + ods);
        // 专门检验读、删、写和回读使用的物理表名。生产环境另有库名准入检查。
        target.setSchema("other_app");
        assertThat(transfer.upload("erp", true, Set.of())).isOne();
        assertThat(company.queryForList("SELECT * FROM " + other)).isEqualTo(before);
        assertThat(company.queryForList("SELECT * FROM " + ods)).isEqualTo(rows(local, code));
    }

    @Test
    void initialCopyPreservesAllColumnsAndRecoveryOnlyReplacesOwnedApprovedPolicies()
            throws Exception {
        fixed(local, "ZC-000001", "快手");
        local.update(
                "INSERT INTO "
                        + SOURCE_TABLE
                        + " VALUES ('ZC-000001','彩色配置','白色商品','厂牌','系列','机型','指定商品',"
                        + "'2026-12-07 00:00:01','2026-12-30 23:59:59','零售补贴','快手','激活','比例',NULL,7.25,'到手价',0,1,0,1,0,0,1)");
        local.update(
                "INSERT INTO "
                        + SOURCE_TABLE
                        + " VALUES ('ZC-000001','配置','排除商品','厂牌','系列','机型','通用排除',"
                        + "'2026-12-08 00:00:00','2026-12-10 23:59:59','零售补贴','快手','销售',NULL,NULL,NULL,NULL,NULL,NULL,NULL,NULL,NULL,NULL,0)");
        fixed(company, "ZC-000002", "旧时段");
        fixed(company, "ZC-000003", "其他企业");
        fixed(company, "ZC-000004", "范围外");
        fixed(company, "公司其他数据", "指定平台");
        assertThat(transfer.upload("erp", true, Set.of())).isEqualTo(2);
        assertThat(rows(company, "ZC-000001")).isEqualTo(rows(local, "ZC-000001"));
        assertThat(rows(company, "ZC-000002")).isEmpty();
        assertThat(rows(company, "ZC-000003")).hasSize(1);
        assertThat(rows(company, "ZC-000004")).hasSize(1);
        assertThat(rows(company, "公司其他数据")).hasSize(1);
        assertThat(transfer.upload("erp", true, Set.of())).isZero();
    }

    @Test
    void multiplePagesAndInsertBatchesAreCommittedTogether() throws Exception {
        var ids = new LinkedHashSet<Long>();
        for (long id = 10; id <= 60; id++) {
            ids.add(id);
            local.update("INSERT INTO policy_apply VALUES (?,'erp','APPROVED',0)", id);
            fixed(local, PolicyNumber.format(id), "快手");
        }
        for (int i = 0; i < 250; i++) fixed(local, "ZC-000010", "平台" + i);
        assertThat(transfer.upload("erp", true, Set.of())).isEqualTo(ids.size());
        assertThat(company.queryForObject("SELECT COUNT(*) FROM " + RECEIVER_TABLE, Integer.class))
                .isEqualTo(301);

        company.execute(
                "ALTER TABLE "
                        + RECEIVER_TABLE
                        + " ADD CONSTRAINT test_last_page CHECK (政策编号 <> 'ZC-000060' OR 固定金额元 < 20)");
        local.update("UPDATE " + SOURCE_TABLE + " SET 固定金额元=22.22");
        assertThatThrownBy(() -> transfer.upload("erp", false, ids))
                .isInstanceOf(org.apache.ibatis.exceptions.PersistenceException.class);
        assertThat(
                        company.queryForObject(
                                "SELECT COUNT(*) FROM " + RECEIVER_TABLE + " WHERE 固定金额元=12.34",
                                Integer.class))
                .isEqualTo(301);
        company.execute("ALTER TABLE " + RECEIVER_TABLE + " DROP CONSTRAINT test_last_page");
        assertThat(transfer.upload("erp", false, ids)).isEqualTo(ids.size());
        assertThat(
                        company.queryForObject(
                                "SELECT COUNT(*) FROM " + RECEIVER_TABLE + " WHERE 固定金额元=22.22",
                                Integer.class))
                .isEqualTo(301);
    }

    @Test
    void failedUploadRollsBackDeletionAndRetriesTheLatestCommittedDatesAndRestoredNeighbour()
            throws Exception {
        fixed(local, "ZC-000001", "快手");
        fixed(local, "ZC-000002", "快手");
        var worker = new FinancePolicySync("erp", transfer);
        worker.upload();
        var oldRows = rows(company, "ZC-000001");
        local.update("DELETE FROM " + SOURCE_TABLE + " WHERE 政策编号='ZC-000002'");
        local.update(
                "UPDATE "
                        + SOURCE_TABLE
                        + " SET 开始时间='2026-12-01 01:02:03',截止时间='2026-12-18 23:59:59' WHERE 政策编号='ZC-000001'");
        company.execute(
                "ALTER TABLE "
                        + RECEIVER_TABLE
                        + " ADD CONSTRAINT test_cutoff CHECK (截止时间 < '2026-12-15')");
        worker.changed(new FinanceDetailsChanged("erp", List.of(1L, 2L)));
        worker.upload();
        assertThat(rows(company, "ZC-000001")).isEqualTo(oldRows);
        assertThat(rows(company, "ZC-000002")).hasSize(1);
        company.execute("ALTER TABLE " + RECEIVER_TABLE + " DROP CONSTRAINT test_cutoff");
        local.update("UPDATE " + SOURCE_TABLE + " SET 截止时间='2026-12-20 01:02:03'");
        worker.upload();
        assertThat(rows(company, "ZC-000002")).isEmpty();
        assertThat(rows(company, "ZC-000001")).isEqualTo(rows(local, "ZC-000001"));
        local.update("DELETE FROM " + SOURCE_TABLE);
        new FinancePolicySync("erp", transfer).upload();
        assertThat(rows(company, "ZC-000001")).isEmpty();
    }

    @Test
    void ignoresAnotherTenantAndTheIncrementalCopyRechecksOwnership() throws Exception {
        fixed(local, "ZC-000001", "快手");
        var worker = new FinancePolicySync("erp", transfer);
        worker.upload();
        var old = rows(company, "ZC-000001");
        local.update("UPDATE " + SOURCE_TABLE + " SET 截止时间='2026-12-11 10:11:12'");
        worker.changed(new FinanceDetailsChanged("other", List.of(1L)));
        worker.upload();
        assertThat(rows(company, "ZC-000001")).isEqualTo(old);
        fixed(company, "ZC-000003", "其他企业");
        assertThat(transfer.upload("erp", false, Set.of(3L))).isZero();
        assertThat(rows(company, "ZC-000003")).hasSize(1);
    }

    @Test
    void scheduledReconciliationRecoversAMissedChangeWithoutRestartingTheWorker() {
        fixed(local, "ZC-000001", "快手");
        var worker = new FinancePolicySync("erp", transfer);
        worker.upload();
        local.update("UPDATE " + SOURCE_TABLE + " SET 截止时间='2026-12-18 23:59:58'");
        fixed(company, "ZC-000002", "已经撤销");
        worker.requestReconciliation();
        worker.upload();
        assertThat(rows(company, "ZC-000001")).isEqualTo(rows(local, "ZC-000001"));
        assertThat(rows(company, "ZC-000002")).isEmpty();
    }

    @Test
    void refusingAnUnsafeTargetLeavesBothTablesIntact() {
        fixed(local, "ZC-000001", "快手");
        fixed(company, "ZC-000001", "原平台");
        var guarded =
                new FinanceMirrorTransfer(
                        source,
                        target,
                        (from, to) -> {
                            throw new java.sql.SQLException("接收库未通过核对");
                        });
        assertThatThrownBy(() -> guarded.upload("erp", true, Set.of()))
                .isInstanceOf(java.sql.SQLException.class);
        assertThat(rows(company, "ZC-000001")).isNotEqualTo(rows(local, "ZC-000001"));
        assertThat(rows(local, "ZC-000001")).hasSize(1);
    }

    @Test
    void rejectsSilentRoundingAtTheDestinationAndKeepsItsPreviousRows() {
        fixed(local, "ZC-000001", "快手");
        company.execute("ALTER TABLE " + RECEIVER_TABLE + " ALTER COLUMN 固定金额元 DECIMAL(10,1)");
        fixed(company, "ZC-000001", "公司原值");
        var before = rows(company, "ZC-000001");
        assertThatThrownBy(() -> transfer.upload("erp", true, Set.of()))
                .isInstanceOfSatisfying(
                        java.sql.SQLException.class,
                        e -> assertThat(e.getSQLState()).isEqualTo("PS005"));
        assertThat(rows(company, "ZC-000001")).isEqualTo(before);
    }

    @TestConfiguration(proxyBeanMethods = false)
    @EnableTransactionManagement
    static class TestTransactions {}

    @Test
    void listenersWakeOnlyAfterTheLocalTransactionCommits() {
        fixed(local, "ZC-000001", "快手");
        var worker = new FinancePolicySync("erp", transfer);
        worker.upload();
        var old = rows(company, "ZC-000001");
        local.update("UPDATE " + SOURCE_TABLE + " SET 截止时间='2026-12-10 10:11:12'");
        var event = new FinanceDetailsChanged("erp", List.of(1L));
        try (var context = new AnnotationConfigApplicationContext()) {
            context.register(TestTransactions.class);
            var manager = new DataSourceTransactionManager(source);
            context.registerBean(DataSourceTransactionManager.class, () -> manager);
            context.registerBean(FinancePolicySync.class, () -> worker);
            context.refresh();
            var tx = new TransactionTemplate(manager);
            tx.executeWithoutResult(
                    status -> {
                        context.publishEvent(event);
                        status.setRollbackOnly();
                    });
            worker.upload();
            assertThat(rows(company, "ZC-000001")).isEqualTo(old);
            tx.executeWithoutResult(
                    status -> {
                        context.publishEvent(event);
                        worker.upload();
                        assertThat(rows(company, "ZC-000001")).isEqualTo(old);
                    });
            worker.upload();
            assertThat(rows(company, "ZC-000001")).isEqualTo(rows(local, "ZC-000001"));
        }
    }

    @Test
    void anotherDateChangeDuringUploadIsDeliveredOnTheNextPoll() throws Exception {
        fixed(local, "ZC-000001", "快手");
        var slow = new AtomicBoolean();
        var snapshotTaken = new CountDownLatch(1);
        var proceed = new CountDownLatch(1);
        var delayed =
                new FinanceMirrorTransfer(
                        source,
                        target,
                        (from, to) -> {
                            if (!slow.getAndSet(false)) return;
                            try (var st = from.createStatement();
                                    var rs = st.executeQuery("SELECT 截止时间 FROM " + SOURCE_TABLE)) {
                                assertThat(rs.next()).isTrue();
                            }
                            snapshotTaken.countDown();
                            try {
                                if (!proceed.await(10, TimeUnit.SECONDS))
                                    throw new SQLException("等待并发改期超时");
                            } catch (InterruptedException e) {
                                Thread.currentThread().interrupt();
                                throw new SQLException(e);
                            }
                        });
        var worker = new FinancePolicySync("erp", delayed);
        worker.upload();
        local.update("UPDATE " + SOURCE_TABLE + " SET 截止时间='2026-12-13 12:34:56'");
        var changed = new FinanceDetailsChanged("erp", List.of(1L));
        worker.changed(changed);
        slow.set(true);
        var pool = Executors.newSingleThreadExecutor();
        try {
            var uploading = pool.submit(worker::upload);
            assertThat(snapshotTaken.await(10, TimeUnit.SECONDS)).isTrue();
            local.update("UPDATE " + SOURCE_TABLE + " SET 截止时间='2026-12-14 12:34:56'");
            worker.changed(changed);
            proceed.countDown();
            uploading.get(10, TimeUnit.SECONDS);
            assertThat(rows(company, "ZC-000001")).isNotEqualTo(rows(local, "ZC-000001"));
            worker.upload();
            assertThat(rows(company, "ZC-000001")).isEqualTo(rows(local, "ZC-000001"));
        } finally {
            proceed.countDown();
            pool.shutdownNow();
        }
    }

    @Test
    void mysqlGuardRejectsConcurrentWritersTheSourceItselfAndNonTransactionalTables()
            throws Exception {
        assertThatThrownBy(
                        () ->
                                FinanceMirrorTransfer.lockMysqlTarget(
                                        scalarResults(), scalarResults("other_app")))
                .isInstanceOfSatisfying(
                        SQLException.class, e -> assertThat(e.getSQLState()).isEqualTo("PS006"));
        var held = scalarResults("ods", "0");
        assertThatThrownBy(() -> FinanceMirrorTransfer.lockMysqlTarget(scalarResults(), held))
                .isInstanceOfSatisfying(
                        SQLException.class, e -> assertThat(e.getSQLState()).isEqualTo("PS001"));
        assertThatThrownBy(
                        () ->
                                FinanceMirrorTransfer.lockMysqlTarget(
                                        scalarResults("id/ods"),
                                        scalarResults("ods", "1", "ID/ODS")))
                .isInstanceOfSatisfying(
                        SQLException.class, e -> assertThat(e.getSQLState()).isEqualTo("PS002"));
        assertThatThrownBy(
                        () ->
                                FinanceMirrorTransfer.lockMysqlTarget(
                                        scalarResults("id/local"),
                                        scalarResults("ods", "1", "id/ods", "MyISAM")))
                .isInstanceOfSatisfying(
                        SQLException.class, e -> assertThat(e.getSQLState()).isEqualTo("PS003"));
        var cloud = scalarResults("ods", "1", "id/ods", "InnoDB");
        var metadata = cloud.createStatement();
        FinanceMirrorTransfer.lockMysqlTarget(scalarResults("id/local"), cloud);
        verify(metadata).executeQuery(contains("TABLE_NAME='" + RECEIVER_TABLE + "'"));
    }

    private static Connection scalarResults(String... values) throws SQLException {
        var remaining = new ArrayDeque<>(List.of(values));
        var connection = mock(Connection.class);
        var statement = mock(Statement.class);
        when(connection.createStatement()).thenReturn(statement);
        when(statement.executeQuery(anyString()))
                .thenAnswer(
                        call -> {
                            String value = remaining.removeFirst();
                            var result = mock(ResultSet.class);
                            when(result.next()).thenReturn(true);
                            when(result.getString(1)).thenReturn(value);
                            return result;
                        });
        return connection;
    }
}
