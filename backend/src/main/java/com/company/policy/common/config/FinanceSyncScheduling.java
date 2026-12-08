package com.company.policy.common.config;

import com.company.policy.service.impl.FinancePolicySync;
import javax.sql.DataSource;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.scheduling.annotation.EnableScheduling;
import org.springframework.scheduling.concurrent.ThreadPoolTaskScheduler;

@Configuration(proxyBeanMethods = false)
@EnableScheduling
@ConditionalOnProperty(name = "policy.finance-sync.enabled", havingValue = "true")
class FinanceSyncScheduling {
    @Bean(defaultCandidate = false)
    ThreadPoolTaskScheduler financeSyncScheduler() {
        var scheduler = new ThreadPoolTaskScheduler();
        scheduler.setThreadNamePrefix("policy-finance-sync-");
        // 停机时取消未来的定时对账，当前上传仍可完成接收库事务。
        scheduler.setExecuteExistingDelayedTasksAfterShutdownPolicy(false);
        return scheduler;
    }

    @Bean
    FinancePolicySync financePolicySync(
            FeishuProperties company,
            DataSource local,
            @Value("${policy.finance-sync.db-url:}") String url,
            @Value("${policy.finance-sync.db-username:}") String username,
            @Value("${policy.finance-sync.db-password:}") String password) {
        return FinancePolicySync.configured(company.getTenantKey(), local, url, username, password);
    }
}
