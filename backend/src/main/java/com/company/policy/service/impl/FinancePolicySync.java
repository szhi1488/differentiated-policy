package com.company.policy.service.impl;

import com.company.policy.support.policy.FinanceDetailsChanged;
import java.sql.SQLException;
import java.util.LinkedHashSet;
import java.util.Properties;
import java.util.Set;
import javax.sql.DataSource;
import lombok.extern.slf4j.Slf4j;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.transaction.event.TransactionalEventListener;

/** 审批线程只在提交后通知后台。掉电或重启丢失通知时，按本企业持久化的获批单号重新对账。 */
@Slf4j
public class FinancePolicySync {
    private final String tenant;
    private final FinanceMirrorTransfer transfer;
    private final Set<Long> pending = new LinkedHashSet<>();
    private boolean reconcileAll = true;

    public static FinancePolicySync configured(
            String tenant, DataSource local, String url, String username, String password) {
        if (tenant == null
                || tenant.isBlank()
                || !url.startsWith("jdbc:mysql://")
                || username.isBlank()
                || password.isBlank()) {
            log.error("政策明细上传未开始，请填写企业标识及独立的接收库 MySQL 地址、账号和密码后重启。");
            return new FinancePolicySync(tenant, null);
        }
        var remote = new DriverManagerDataSource(url, username, password);
        var properties = new Properties();
        properties.setProperty("connectTimeout", "5000");
        properties.setProperty("socketTimeout", "30000");
        properties.setProperty("connectionTimeZone", "Asia/Shanghai");
        properties.setProperty("characterEncoding", "UTF-8");
        remote.setConnectionProperties(properties);
        return new FinancePolicySync(
                tenant,
                new FinanceMirrorTransfer(local, remote, FinanceMirrorTransfer::lockMysqlTarget));
    }

    FinancePolicySync(String tenant, FinanceMirrorTransfer transfer) {
        this.tenant = tenant;
        this.transfer = transfer;
    }

    @TransactionalEventListener
    public void changed(FinanceDetailsChanged event) {
        if (transfer == null || !tenant.equals(event.tenant())) return;
        synchronized (pending) {
            pending.addAll(event.policyIds());
        }
    }

    @Scheduled(
            cron = "${policy.finance-sync.reconcile-cron:0 15 3 * * *}",
            zone = "Asia/Shanghai",
            scheduler = "financeSyncScheduler")
    public synchronized void requestReconciliation() {
        reconcileAll = true;
    }

    @Scheduled(
            fixedDelayString = "${policy.finance-sync.poll-ms:3000}",
            scheduler = "financeSyncScheduler")
    public synchronized void upload() {
        if (transfer == null) return;
        Set<Long> batch;
        synchronized (pending) {
            if (!reconcileAll && pending.isEmpty()) return;
            batch = new LinkedHashSet<>(pending);
            pending.clear();
        }
        try {
            int written = transfer.upload(tenant, reconcileAll, batch);
            log.info("政策明细上传完成，全面对账={}，差异单数={}，本次变动申请ID={}", reconcileAll, written, batch);
            reconcileAll = false;
        } catch (RuntimeException | SQLException e) {
            synchronized (pending) {
                pending.addAll(batch);
            }
            // JDBC 异常正文可能含连接信息、SQL 和业务值，仅记录故障类别及 SQLState。
            log.warn(
                    "政策明细上传待重试，全面对账={}，本次申请ID={}，错误类别={}，SQLState={}",
                    reconcileAll,
                    batch,
                    e.getClass().getSimpleName(),
                    sqlState(e));
        }
    }

    private static String sqlState(Throwable failure) {
        for (Throwable cause = failure; cause != null; cause = cause.getCause())
            if (cause instanceof SQLException sql) return sql.getSQLState();
        return "-";
    }
}
