package com.company.policy.common.config;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verifyNoInteractions;

import com.company.policy.service.impl.FinancePolicySync;
import javax.sql.DataSource;
import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;

class FinanceSyncSchedulingTest {
    private final DataSource local = mock(DataSource.class);
    private final ApplicationContextRunner runner =
            new ApplicationContextRunner()
                    .withBean(DataSource.class, () -> local)
                    .withBean(FeishuProperties.class, FeishuProperties::new)
                    .withUserConfiguration(FinanceSyncScheduling.class);

    @Test
    void disabledUnlessTheOperatorExplicitlyEnablesIt() {
        runner.run(
                context -> {
                    assertThat(context).doesNotHaveBean(FinancePolicySync.class);
                    assertThat(context).doesNotHaveBean("financeSyncScheduler");
                    verifyNoInteractions(local);
                });
    }

    @Test
    void missingDestinationDoesNotBorrowTheErpDatasourceOrStopLocalStartup() {
        runner.withPropertyValues("policy.finance-sync.enabled=true")
                .run(
                        context -> {
                            assertThat(context).hasSingleBean(FinancePolicySync.class);
                            context.getBean(FinancePolicySync.class).upload();
                            verifyNoInteractions(local);
                        });
    }
}
