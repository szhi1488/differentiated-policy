package com.company.policy;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.company.policy.service.PolicyApplyQueryService;
import com.company.policy.service.PolicyApplyService;
import java.lang.reflect.Method;
import org.junit.jupiter.api.Test;
import org.springframework.aop.support.AopUtils;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.interceptor.TransactionAttributeSource;

@SpringBootTest(properties = {"spring.config.import=", "feishu.app-secret="})
@AutoConfigureMockMvc
class ApplicationContextTest {
    @Autowired MockMvc mvc;
    @Autowired PolicyApplyQueryService queries;
    @Autowired TransactionAttributeSource transactionAttributes;

    @Test
    void applicantRecordQueriesHaveTheirOwnReadOnlyService() {
        assertThat(PolicyApplyService.class.getDeclaredMethods())
                .extracting(Method::getName)
                .doesNotContain(
                        "detail", "mine", "shared", "sharedDetail", "auditLogs", "auditDetail");
        for (Method method : PolicyApplyQueryService.class.getDeclaredMethods()) {
            var tx =
                    transactionAttributes.getTransactionAttribute(
                            method, AopUtils.getTargetClass(queries));
            assertThat(tx).as(method.getName()).isNotNull();
            assertThat(tx.isReadOnly()).as(method.getName()).isTrue();
            assertThat(tx.getIsolationLevel())
                    .as(method.getName())
                    .isEqualTo(TransactionDefinition.ISOLATION_REPEATABLE_READ);
        }
    }

    @Test
    void applicationAndApiDocumentationStartWithoutDatabaseOrCredentials() throws Exception {
        mvc.perform(get("/api/feishu/config")).andExpect(status().isOk());
        mvc.perform(get("/v3/api-docs"))
                .andDo(
                        result -> {
                            if (result.getResolvedException() != null) {
                                throw new AssertionError(
                                        "OpenAPI generation failed", result.getResolvedException());
                            }
                        })
                .andExpect(status().isOk());
        mvc.perform(get("/doc.html")).andExpect(status().isOk());
    }
}
