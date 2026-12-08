package com.company.policy.common.config;

import com.company.policy.service.ExecutionNotices;
import com.company.policy.service.PolicyDeliveryWorker;
import com.company.policy.support.policy.PolicyTimes;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.ConfigurableApplicationContext;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.scheduling.annotation.EnableScheduling;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.scheduling.concurrent.ThreadPoolTaskScheduler;

@Configuration
@EnableScheduling
@ConditionalOnProperty(name = "policy.review-delivery-enabled", havingValue = "true")
class PolicyDeliveryScheduling {
    private static final int MAX_DELIVERIES_PER_POLL = 10;

    private final PolicyDeliveryWorker worker;
    private final ExecutionNotices notices;
    private final PolicyTimes policyTimes;
    private final ConfigurableApplicationContext context;
    private boolean initialized;

    PolicyDeliveryScheduling(
            PolicyDeliveryWorker worker,
            ExecutionNotices notices,
            PolicyTimes policyTimes,
            ConfigurableApplicationContext context) {
        this.context = context;
        this.policyTimes = policyTimes;
        this.notices = notices;
        this.worker = worker;
    }

    // 商品导入和清洗继续使用 Spring Boot 的默认调度器。
    @Bean(defaultCandidate = false)
    ThreadPoolTaskScheduler policyDeliveryScheduler() {
        var scheduler = new ThreadPoolTaskScheduler();
        scheduler.setThreadNamePrefix("feishu-delivery-");
        return scheduler;
    }

    // 首次启用和每次重启均从当前窗口恢复。后续获批单由终审事务直接登记。
    @Scheduled(fixedDelay = 60000, scheduler = "policyDeliveryScheduler")
    void initializeSchedules() {
        if (initialized) return;
        notices.initialize(policyTimes.now());
        initialized = true;
    }

    @Scheduled(
            fixedDelayString = "${policy.review-delivery-poll-ms:3000}",
            scheduler = "policyDeliveryScheduler")
    void poll() {
        for (int handled = 0; handled < MAX_DELIVERIES_PER_POLL && !context.isClosed(); handled++) {
            if (!worker.processOne()) return;
        }
    }
}
