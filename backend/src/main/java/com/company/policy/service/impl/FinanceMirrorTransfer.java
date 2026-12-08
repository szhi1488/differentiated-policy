package com.company.policy.service.impl;

import com.company.policy.mapper.FinancePolicyMapper;
import com.company.policy.mapper.FinancePolicyMapper.Receiver;
import com.company.policy.support.policy.FinancePolicyRow;
import com.company.policy.support.policy.PolicyNumber;
import java.sql.Connection;
import java.sql.SQLException;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.function.Function;
import java.util.stream.Collectors;
import javax.sql.DataSource;
import org.apache.ibatis.logging.nologging.NoLoggingImpl;
import org.apache.ibatis.mapping.Environment;
import org.apache.ibatis.session.Configuration;
import org.apache.ibatis.session.LocalCacheScope;
import org.apache.ibatis.session.SqlSessionFactory;
import org.apache.ibatis.session.SqlSessionFactoryBuilder;
import org.apache.ibatis.session.TransactionIsolationLevel;
import org.apache.ibatis.transaction.jdbc.JdbcTransactionFactory;

/** 读取同一份本地快照，所有受影响单号在接收端一起提交。接收连接由本次上传独占。 */
final class FinanceMirrorTransfer {
    private static final int POLICY_BATCH = 50;
    private static final int INSERT_BATCH = 250;
    private final SqlSessionFactory source;
    private final SqlSessionFactory destination;
    private final SessionGuard guard;

    @FunctionalInterface
    interface SessionGuard {
        void lock(Connection source, Connection destination) throws SQLException;
    }

    FinanceMirrorTransfer(DataSource source, DataSource destination, SessionGuard guard) {
        this.source = sessions(source, FinancePolicyMapper.class);
        this.destination = sessions(destination, Receiver.class);
        this.guard = guard;
    }

    private static SqlSessionFactory sessions(DataSource dataSource, Class<?> mapper) {
        var config =
                new Configuration(
                        new Environment("finance-sync", new JdbcTransactionFactory(), dataSource));
        config.setLocalCacheScope(LocalCacheScope.STATEMENT);
        config.setLogImpl(NoLoggingImpl.class);
        config.addMapper(mapper);
        return new SqlSessionFactoryBuilder().build(config);
    }

    int upload(String tenant, boolean reconcileAll, Set<Long> requested) throws SQLException {
        try (var targetSession = destination.openSession(false);
                var sourceSession = source.openSession(TransactionIsolationLevel.REPEATABLE_READ)) {
            var targetConnection = targetSession.getConnection();
            guard.lock(sourceSession.getConnection(), targetConnection);
            var from = sourceSession.getMapper(FinancePolicyMapper.class);
            var to = targetSession.getMapper(Receiver.class);
            int written = 0;
            if (reconcileAll) {
                long after = 0;
                while (true) {
                    var ids = from.approvedIdsAfter(tenant, after, POLICY_BATCH);
                    if (ids.isEmpty()) break;
                    written += reconcile(from, to, ids);
                    after = ids.get(ids.size() - 1);
                }
            } else {
                var ids = requested.stream().sorted().toList();
                for (int i = 0; i < ids.size(); i += POLICY_BATCH) {
                    var page = ids.subList(i, Math.min(i + POLICY_BATCH, ids.size()));
                    written += reconcile(from, to, from.approvedIdsIn(tenant, page));
                }
            }
            targetSession.commit();
            return written;
        }
    }

    private static int reconcile(FinancePolicyMapper from, Receiver to, List<Long> ids)
            throws SQLException {
        if (ids.isEmpty()) return 0;
        var codes = ids.stream().map(PolicyNumber::format).toList();
        var sourceRows = from.details(codes);
        var expected = byPolicy(sourceRows);
        var actual = byPolicy(to.details(codes));
        var changed =
                codes.stream()
                        .filter(code -> !Objects.equals(expected.get(code), actual.get(code)))
                        .toList();
        if (changed.isEmpty()) return 0;
        to.deleteDetails(changed);
        var changedCodes = Set.copyOf(changed);
        var rows =
                sourceRows.stream().filter(row -> changedCodes.contains(row.policyCode())).toList();
        for (int i = 0; i < rows.size(); i += INSERT_BATCH) {
            var batch = rows.subList(i, Math.min(i + INSERT_BATCH, rows.size()));
            if (to.insertDetails(batch) != batch.size())
                throw new SQLException("接收库写入行数与本地明细不一致", "PS005");
        }
        var stored = byPolicy(to.details(changed));
        for (String code : changed)
            if (!Objects.equals(expected.get(code), stored.get(code)))
                throw new SQLException("接收库回读的政策明细有差异", "PS005");
        return changed.size();
    }

    private static Map<String, Map<FinancePolicyRow, Long>> byPolicy(List<FinancePolicyRow> rows) {
        return rows.stream()
                .collect(
                        Collectors.groupingBy(
                                FinancePolicyRow::policyCode,
                                Collectors.groupingBy(Function.identity(), Collectors.counting())));
    }

    static void lockMysqlTarget(Connection source, Connection target) throws SQLException {
        if (!Receiver.SCHEMA.equals(scalar(target, "SELECT DATABASE()")))
            throw new SQLException("政策明细接收连接必须选中 ods 库", "PS006");
        // 先取得接收端会话锁，再读本地快照，多个 ERP 进程或重启交接都不会以旧快照覆盖新版。
        // 接收端使用短连接，提交、回滚或异常退出后关闭物理连接即释放锁。
        String lock =
                "SELECT GET_LOCK(CONCAT('erp-finance-', LEFT(SHA2(LOWER(DATABASE()),256),48)),0)";
        if (!"1".equals(scalar(target, lock))) throw new SQLException("另一个上传任务正在处理该接收库", "PS001");
        String identity = "SELECT CONCAT(@@server_uuid, '/', LOWER(DATABASE()))";
        if (scalar(source, identity).equalsIgnoreCase(scalar(target, identity)))
            throw new SQLException("接收库与本地业务库相同", "PS002");
        if (!"InnoDB"
                .equalsIgnoreCase(
                        scalar(
                                target,
                                "SELECT ENGINE FROM information_schema.TABLES WHERE TABLE_SCHEMA=DATABASE() AND TABLE_NAME='"
                                        + Receiver.TABLE
                                        + "'"))) throw new SQLException("接收表必须存在并支持事务", "PS003");
    }

    private static String scalar(Connection connection, String sql) throws SQLException {
        try (var statement = connection.createStatement();
                var result = statement.executeQuery(sql)) {
            if (result.next()) {
                var value = result.getString(1);
                if (value != null && !value.isBlank()) return value;
            }
            throw new SQLException("无法核实数据库身份、接收表或上传锁", "PS004");
        }
    }
}
