package com.company.policy.common.config;

import org.springframework.boot.autoconfigure.context.LifecycleProperties;
import org.springframework.boot.web.context.WebServerGracefulShutdownLifecycle;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.support.DefaultLifecycleProcessor;
import org.springframework.scheduling.concurrent.ExecutorConfigurationSupport;

@Configuration(proxyBeanMethods = false)
class GracefulShutdownConfiguration {
    @Bean
    DefaultLifecycleProcessor lifecycleProcessor(LifecycleProperties defaults) {
        var lifecycle = new DefaultLifecycleProcessor();
        lifecycle.setTimeoutPerShutdownPhase(defaults.getTimeoutPerShutdownPhase().toMillis());
        // Spring 按毫秒等待阶段完成。HTTP、飞书回调和后台调度可能仍在等数据库行锁。
        lifecycle.setTimeoutForShutdownPhase(
                WebServerGracefulShutdownLifecycle.SMART_LIFECYCLE_PHASE, Long.MAX_VALUE);
        lifecycle.setTimeoutForShutdownPhase(
                ExecutorConfigurationSupport.DEFAULT_PHASE, Long.MAX_VALUE);
        return lifecycle;
    }
}
