package com.company.policy.common.config;

import static java.util.concurrent.TimeUnit.SECONDS;
import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.company.policy.ReviewAccounts;
import com.company.policy.mapper.PolicyReviewWorkflowMapper;
import com.company.policy.service.AuthorizationService;
import com.company.policy.service.CatalogCleaningWorker;
import com.company.policy.service.ExecutionNotices;
import com.company.policy.service.GoodsSyncService;
import com.company.policy.service.PolicyDeliveryWorker;
import com.company.policy.service.PolicyFeishuSender;
import com.company.policy.support.policy.PolicyTimes;
import java.time.Duration;
import java.util.ArrayDeque;
import java.util.Collections;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import lombok.extern.slf4j.Slf4j;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestInstance;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.ConfigurableApplicationContext;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.test.context.bean.override.mockito.MockitoBean;

@SpringBootTest(
        properties = {
            "spring.config.import=",
            "spring.datasource.url=jdbc:h2:mem:delivery_scheduling;MODE=MySQL;DB_CLOSE_DELAY=-1;DATABASE_TO_LOWER=TRUE",
            "spring.sql.init.schema-locations=classpath:user-info-schema.sql,classpath:catalog-import-schema.sql",
            "feishu.tenant-key=company",
            "jackyun.import-scheduling-enabled=true",
            "jackyun.clean-scheduling-enabled=true",
            "policy.review-delivery-enabled=true"
        })
@DirtiesContext
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
@Slf4j
class PolicyDeliverySchedulingTest {
    @Autowired JdbcTemplate jdbc;
    @Autowired AuthorizationService roles;
    @Autowired PolicyReviewWorkflowMapper reviews;
    @Autowired PolicyTimes policyTimes;
    @Autowired ConfigurableApplicationContext context;
    @MockitoBean GoodsSyncService imports;
    @MockitoBean CatalogCleaningWorker cleaning;
    @MockitoBean PolicyFeishuSender sender;

    @BeforeAll
    void prepareAccountsAndCatalog() {
        ReviewAccounts.create(jdbc, roles, 1, "company", "applicant-1", "申请人", "OPERATIONS");
        ReviewAccounts.create(jdbc, roles, 2, "company", "product-2", "初审人", "PRODUCT_OPS");
        jdbc.update("INSERT INTO brand(id,name) VALUES(1,'测试品牌')");
        jdbc.update("INSERT INTO series(id,brand_id,name) VALUES(1,1,'测试系列')");
    }

    @Test
    void eachPollDrainsUpToTenDueItemsAndStopsAtTheFirstEmptyRead() {
        var due = new ArrayDeque<>(Collections.nCopies(12, true));
        var worker = mock(PolicyDeliveryWorker.class);
        when(worker.processOne()).thenAnswer(call -> due.poll() != null);
        var scheduling =
                new PolicyDeliveryScheduling(
                        worker, mock(ExecutionNotices.class), policyTimes, context);

        scheduling.poll();
        assertThat(due).hasSize(2);
        scheduling.poll();
        assertThat(due).isEmpty();
        verify(worker, times(13)).processOne();
    }

    @ParameterizedTest
    @CsvSource({"商品导入,11", "商品清洗,12"})
    void firstCardAttemptRunsWhileCatalogWorkIsStillBlocked(String job, long policyId)
            throws Exception {
        preparePendingReview(policyId);
        var jobStarted = new CountDownLatch(1);
        var releaseJob = new CountDownLatch(1);
        var firstAttempt = new CompletableFuture<Long>();
        when(sender.send(any()))
                .thenAnswer(
                        call -> {
                            PolicyFeishuSender.Delivery delivery = call.getArgument(0);
                            if ("SEND_CARD".equals(delivery.action())
                                    && "product-2".equals(delivery.openId()))
                                firstAttempt.complete(System.nanoTime());
                            return "om_scheduling_test";
                        });

        var block =
                doAnswer(
                        call -> {
                            jobStarted.countDown();
                            releaseJob.await();
                            return null;
                        });
        if (job.equals("商品导入")) block.when(imports).processNextPage();
        else block.when(cleaning).processNextBatch();
        try {
            assertThat(jobStarted.await(8, SECONDS)).as("%s已占用调度线程", job).isTrue();
            long enqueued = System.nanoTime();
            reviews.register(
                    "company",
                    policyId,
                    1,
                    "SUBMITTED",
                    "SEND_CARD",
                    policyId,
                    "{}",
                    policyTimes.now());
            assertThat(firstAttempt)
                    .as("%s仍在运行时应首次投递审核卡", job)
                    .succeedsWithin(Duration.ofSeconds(8));
            long elapsed = firstAttempt.join() - enqueued;
            log.info("模拟{}占用调度线程，审核卡从入队到首次投递耗时 {} 毫秒", job, Duration.ofNanos(elapsed).toMillis());
            await().atMost(Duration.ofSeconds(3))
                    .untilAsserted(
                            () ->
                                    assertThat(
                                                    jdbc.queryForObject(
                                                            """
                                    SELECT COUNT(*) FROM policy_review_delivery
                                    WHERE policy_id=? AND action_type='SEND_CARD' AND delivery_status='SENT'
                                      AND attempts=1 AND receipt_id='om_scheduling_test'
                                    """,
                                                            Integer.class,
                                                            policyId))
                                            .isEqualTo(1));
        } finally {
            releaseJob.countDown();
        }
    }

    private void preparePendingReview(long id) {
        jdbc.update(
                """
                INSERT INTO policy_apply(brand_id,series_id,id,tenant_key,policy_no,applicant_id,
                    applicant_name,channel_type,status,current_version,record_version)
                VALUES(1,1,?,'company',?,1,'申请人','RETAIL','PENDING',1,2)
                """,
                id,
                "D" + id);
        jdbc.update(
                """
                INSERT INTO policy_audit_log(brand_id,series_id,perspective,tenant_key,policy_id,version,snapshot_data)
                VALUES(1,1,'RETAIL','company',?,1,'{}')
                """,
                id);
        jdbc.update(
                """
                INSERT INTO policy_review_round(tenant_key,policy_id,version,settings_version,stage,route_json)
                VALUES('company',?,1,1,'PRODUCT_REVIEW','{}')
                """,
                id);
        jdbc.update(
                """
                INSERT INTO policy_review_member(id,policy_id,version,tenant_key,group_code,user_id,display_name,member_status)
                VALUES(?,?,1,'company','PRODUCT',2,'初审人','ACTIVE')
                """,
                id,
                id);
    }
}
