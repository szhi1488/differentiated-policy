package com.company.policy.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.awaitility.Awaitility.await;
import static org.hamcrest.Matchers.contains;
import static org.hamcrest.Matchers.containsInAnyOrder;
import static org.mockito.AdditionalAnswers.delegatesTo;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.company.policy.common.config.FeishuProperties;
import com.company.policy.common.exception.ApiException;
import com.company.policy.dto.PolicyAmendmentRequest;
import com.company.policy.dto.PolicyDraftRequest;
import com.company.policy.dto.PolicyDraftRequest.Card;
import com.company.policy.dto.PolicyDraftRequest.Choice;
import com.company.policy.dto.PolicyDraftRequest.GoodsForm;
import com.company.policy.dto.PolicyDraftRequest.PlatformAssignment;
import com.company.policy.dto.PolicyDraftRequest.Submission;
import com.company.policy.dto.PolicyDraftRequest.SubsidyPlan;
import com.company.policy.dto.PolicyDraftRequest.Target;
import com.company.policy.dto.PolicyDraftRequest.Withdrawal;
import com.company.policy.dto.PolicyListQuery;
import com.company.policy.dto.PolicyReviewRequest;
import com.company.policy.dto.PolicyReviewSettingsUpdate;
import com.company.policy.dto.PolicyTimelineQuery;
import com.company.policy.entity.PolicyConsent.EndAdjustment;
import com.company.policy.mapper.PolicyDeliveryAudienceMapper;
import com.company.policy.service.impl.FinanceMirrorFixture;
import com.company.policy.support.feishu.GroupCardText;
import com.company.policy.support.policy.PolicyTimes;
import com.company.policy.vo.AuthSessionResponse;
import com.company.policy.vo.CurrentUserResponse;
import com.company.policy.vo.PolicyResponse;
import com.company.policy.vo.PolicyReviewResponse.Review;
import com.company.policy.vo.PolicySubsidyTimeline;
import com.company.policy.vo.PolicySubsidyTimeline.Segment;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.OffsetDateTime;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.mockito.ArgumentCaptor;
import org.mybatis.spring.SqlSessionTemplate;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.context.annotation.Primary;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpSession;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;

@SpringBootTest(
        properties = {
            "spring.config.import=",
            "spring.datasource.url=jdbc:h2:mem:review_submission;MODE=MySQL;DB_CLOSE_DELAY=-1;DATABASE_TO_LOWER=TRUE",
            "spring.sql.init.schema-locations=classpath:user-info-schema.sql,classpath:catalog-import-schema.sql",
            "feishu.tenant-key=company",
            "feishu.app-id=review-test-app",
            "feishu.policy-chat-id=",
            "feishu.allowed-origins=http://localhost:5173",
            "jackyun.import-scheduling-enabled=false",
            "jackyun.clean-scheduling-enabled=false"
        })
@AutoConfigureMockMvc
@Import(FinanceMirrorFixture.class)
class PolicyReviewSubmissionIntegrationTest {
    @Autowired FinanceMirrorFixture mirror;
    private static final String FINANCE = "policy_subsidy_detail";

    @TestConfiguration(proxyBeanMethods = false)
    static class ScenarioTime {
        private final Clock clock = mock(Clock.class, delegatesTo(Clock.systemUTC()));

        @Bean
        @Primary
        PolicyTimes scenarioPolicyTimes() {
            return new PolicyTimes(clock);
        }

        Scope control() {
            return new Scope(clock);
        }

        record Scope(Clock clock) implements AutoCloseable {
            void at(LocalDateTime first, LocalDateTime... later) {
                var zone = ZoneId.of("Asia/Shanghai");
                when(clock.instant())
                        .thenReturn(
                                first.atZone(zone).toInstant(),
                                Arrays.stream(later)
                                        .map(t -> t.atZone(zone).toInstant())
                                        .toArray(Instant[]::new));
            }

            @Override
            public void close() {
                reset(clock);
            }
        }
    }

    @Autowired ScenarioTime time;
    @TempDir static Path attachmentRoot;

    @DynamicPropertySource
    static void attachmentStorage(DynamicPropertyRegistry registry) {
        registry.add("policy.storage.root", attachmentRoot::toString);
    }

    @Autowired AttachmentService attachments;
    @Autowired com.company.policy.service.AuthorizationService roles;
    private static final CurrentUserResponse OWNER = user(1, "OPERATIONS");
    private static final CurrentUserResponse BUYER = user(4, "ADMIN", "PURCHASE");
    @Autowired PolicyApplyService policies;
    @Autowired PolicyApplyQueryService queries;
    @Autowired PolicyReviewService procurement;
    @Autowired PolicyAmendmentService amendments;
    @Autowired PolicyReviewNotifications notifications;
    @Autowired TransactionTemplate transactions;
    @Autowired JdbcTemplate jdbc;
    @Autowired SqlSessionTemplate sqlSession;
    @Autowired ObjectMapper json;
    @Autowired LoginSessionService sessions;
    @Autowired MockMvc mvc;
    @Autowired PolicyDeliveryWorker deliveries;
    @Autowired PolicyDeliveryAudienceMapper deliveryAudience;
    @Autowired PolicyCardCallback callbacks;
    @Autowired ExecutionNotices execution;
    @Autowired PolicyTimeAdjustments directAdjustments;
    @Autowired com.company.policy.mapper.ExecutionNoticeMapper notices;
    @Autowired FeishuProperties feishu;
    @MockitoBean FeishuWorkflowClient remote;

    @ParameterizedTest
    @CsvSource({
        "APPROVE, HTTP",
        "REJECT, HTTP",
        "APPROVE, LONG_CONNECTION",
        "REJECT, LONG_CONNECTION"
    })
    void decisionsPrivatelyNotifyNextAssigneesAndOnlyFinalApprovalPublishesTheFrozenForm(
            String decision, FeishuProperties.PolicyCallbackMode callbackMode) throws Exception {
        String productSigner =
                callbackMode == FeishuProperties.PolicyCallbackMode.HTTP ? "Becca" : "初审小林";
        jdbc.update("UPDATE user_info SET name=? WHERE id=2", productSigner);
        jdbc.update("UPDATE user_info SET name='运营小周' WHERE id=3");
        configure();
        var original = draft();
        long source = Long.parseLong(original.id());
        submit(source, direct(original)).andExpect(status().isOk());
        procurement.review(BUYER, source, new PolicyReviewRequest(2, 1, "APPROVE", null));
        when(remote.sendGroupCard(anyString(), any(), anyList(), anyString(), any()))
                .thenAnswer(
                        call -> {
                            call.getArgument(4, Runnable.class).run();
                            return "om_" + call.getArgument(3);
                        });
        when(remote.createTask(anyString(), anyString(), anyString(), any()))
                .thenAnswer(
                        call -> {
                            call.getArgument(3, Runnable.class).run();
                            return "task_" + call.getArgument(2);
                        });
        when(remote.sendCard(anyString(), any(), anyString(), any()))
                .thenAnswer(
                        call -> {
                            call.getArgument(3, Runnable.class).run();
                            return "om_" + call.getArgument(0);
                        });
        when(remote.updateCard(anyString(), any())).thenAnswer(call -> call.getArgument(0));
        var originalMode = feishu.getPolicyCallbackMode();
        feishu.setPolicyCallbackMode(callbackMode);
        feishu.setPolicyChatId("oc_local_test");
        try {
            drainDeliveries();
            var directAnnouncement = ArgumentCaptor.forClass(JsonNode.class);
            verify(remote)
                    .sendGroupCard(
                            eq("oc_local_test"),
                            directAnnouncement.capture(),
                            anyList(),
                            anyString(),
                            any());
            assertThat(GroupCardText.body(directAnnouncement.getValue()))
                    .contains("终审人：")
                    .doesNotContain("运营初审人", "【叠加政策】");
            clearInvocations(remote);
            var change = draft();
            long id = Long.parseLong(change.id());
            submit(id, stack(id, change.recordVersion())).andExpect(status().isOk());
            drainDeliveries();

            var sentCard = ArgumentCaptor.forClass(JsonNode.class);
            verify(remote).sendCard(eq("open-2"), sentCard.capture(), anyString(), any());
            var combinations =
                    sentCard.getValue().findValuesAsText("content").stream()
                            .filter(text -> text.startsWith("拟叠加执行 · "))
                            .map(text -> text.substring("拟叠加执行 · ".length()).split(" ＋ "))
                            .toList();
            assertThat(combinations).hasSize(1);
            assertThat(combinations.get(0))
                    .containsExactlyInAnyOrder(original.policyCode(), change.policyCode());
            assertThat(String.join("\n", sentCard.getValue().findValuesAsText("content")))
                    .containsOnlyOnce("整组配置")
                    .contains(
                            "12GB+256GB", original.policyCode(), change.policyCode(), "固定金额", "20")
                    .doesNotContain("核销类型");
            assertThat(sentCard.getValue().findValuesAsText("default_url")).isEmpty();
            verify(remote, never()).sendCard(eq("open-3"), any(), anyString(), any());
            verify(remote, never())
                    .sendGroupCard(anyString(), any(), anyList(), anyString(), any());
            verify(remote, never())
                    .sendGroup(anyString(), anyString(), anyList(), anyString(), any());

            var actionValue =
                    sentCard.getValue().findValues("value").stream()
                            .filter(value -> decision.equals(value.path("decision").asText()))
                            .findFirst()
                            .orElseThrow();
            var envelope = json.createObjectNode().put("schema", "2.0");
            envelope.putObject("header")
                    .put("tenant_key", "company")
                    .put("app_id", feishu.getAppId())
                    .put("event_type", "card.action.trigger");
            var event = envelope.putObject("event").put("host", "im_message");
            event.putObject("operator").put("open_id", "open-2").put("tenant_key", "company");
            event.putObject("context").put("open_message_id", "om_open-2");
            var action = event.putObject("action").put("tag", "button");
            action.set("value", actionValue);
            if ("REJECT".equals(decision)) action.putObject("form_value").put("reason", "请重核");
            assertThat(
                            json.valueToTree(callbacks.handleLongConnection(envelope))
                                    .at("/toast/type")
                                    .asText())
                    .isEqualTo("success");
            assertThat(
                            json.valueToTree(callbacks.handleLongConnection(envelope))
                                    .at("/toast/type")
                                    .asText())
                    .isEqualTo("info");
            drainDeliveries();
            boolean approved = "APPROVE".equals(decision);

            var receivers = approved ? List.of("open-4") : List.of("open-1");
            verify(remote, never())
                    .sendGroupCard(anyString(), any(), anyList(), anyString(), any());
            verify(remote, never())
                    .sendGroup(anyString(), anyString(), anyList(), anyString(), any());
            for (var receiver : receivers) {
                var notice = ArgumentCaptor.forClass(JsonNode.class);
                verify(remote).sendCard(eq(receiver), notice.capture(), anyString(), any());
                String title = approved ? "待你采购终审" : "产品运营初审退回";
                assertThat(notice.getValue().at("/header/title/content").asText())
                        .isEqualTo(title + " · " + change.policyCode() + " · 第 1 轮");
                String expectedBody =
                        approved
                                ? "请打开飞书工作台里的「差异化政策管理系统」，进入「政策管理」→「差异化政策」，找到 "
                                        + change.policyCode()
                                        + "，点击「审核」，及时完成终审。\n"
                                        + productSigner
                                        + " 已完成产品运营初审。"
                                : "办理人：" + productSigner + "\n退回原因：请重核";
                assertThat(notice.getValue().at("/body/elements/0/text/content").asText())
                        .isEqualTo(expectedBody);
                assertTextOnlyNotice(notice.getValue());
                verify(remote).createTask(eq(receiver), anyString(), anyString(), any());
            }
            verify(remote).updateCard(eq("om_open-2"), any());
            verify(remote, never())
                    .updateCard(
                            eq("om_open-3"),
                            argThat(
                                    card ->
                                            card.toString().contains("同组他人已处理")
                                                    && card.findValuesAsText("default_url")
                                                            .isEmpty()));
            assertThat(
                            jdbc.queryForObject(
                                    "SELECT COUNT(*) FROM policy_review_delivery WHERE policy_id=? AND (delivery_status<>'SENT' OR receipt_id IS NULL)",
                                    Integer.class,
                                    id))
                    .isZero();
            assertThat(
                            jdbc.queryForObject(
                                    "SELECT COUNT(task_guid) FROM policy_review_member WHERE policy_id=?",
                                    Integer.class,
                                    id))
                    .isEqualTo(receivers.size());
            if (approved) {
                jdbc.update(
                        "INSERT INTO user_platform_assignment(tenant_key,perspective,platform_code,user_id,member_kind) VALUES ('company','BILLION','PDD',6,'MEMBER')");
                postAs(
                                BUYER,
                                "/api/admin/policies/{id}/review",
                                id,
                                new PolicyReviewRequest(3, 1, "APPROVE", null))
                        .andExpect(status().isOk());
                assertThat(
                                jdbc.queryForObject(
                                        "SELECT status FROM policy_apply WHERE id=?",
                                        String.class,
                                        id))
                        .isEqualTo("APPROVED");
                assertThat(
                                jdbc.queryForObject(
                                        "SELECT stage FROM policy_review_round WHERE policy_id=? AND version=1",
                                        String.class,
                                        id))
                        .isEqualTo("FINISHED");
                var frozen =
                        json.readTree(
                                jdbc.queryForObject(
                                        "SELECT payload_json FROM policy_review_delivery WHERE policy_id=? AND action_type='GROUP_MESSAGE'",
                                        String.class,
                                        id));
                assertThat(frozen.at("/approvedPlatforms/0/platformCode").asText())
                        .isEqualTo("PDD");
                assertThat(frozen.path("informedUserIds").toString()).isEqualTo("[1,6]");
                jdbc.update("DELETE FROM user_platform_assignment WHERE user_id=6");
                drainDeliveries();
                var announcement = ArgumentCaptor.forClass(JsonNode.class);
                verify(remote)
                        .sendGroupCard(
                                eq("oc_local_test"),
                                announcement.capture(),
                                eq(List.of("open-1", "open-6")),
                                anyString(),
                                any());
                String visible = GroupCardText.body(announcement.getValue());
                assertThat(visible)
                        .contains(
                                "采购终审通过",
                                "运营初审人：" + productSigner,
                                "【基础信息】",
                                "百亿渠道",
                                "拼多多",
                                "【政策时间与详情】",
                                "2099-05-01 00:00:00",
                                "【商品及补贴信息】",
                                "12GB+256GB 整组配置",
                                "固定补贴 20.00 元")
                        .doesNotContain(
                                "核销类型", "是否为预估政策", "运营小周", "逐段采用名单", "确认时段", "【其他信息】", "附件及链接");
                String[] sections = visible.split("【叠加政策】", -1);
                assertThat(sections).hasSize(2);
                assertThat(sections[0]).contains("【商品及补贴信息】", "固定补贴 20.00 元");
                assertThat(sections[1])
                        .contains(
                                original.policyCode(),
                                change.policyCode(),
                                "拼多多百亿",
                                "2099-05-01 00:00:00",
                                "2099-05-10 23:59:59",
                                "12GB+256GB 整组配置")
                        .containsOnlyOnce("固定金额 20 元/台")
                        .doesNotContain("本次申请未在本段采用");
            }
        } finally {
            feishu.setPolicyCallbackMode(originalMode);
            feishu.setPolicyChatId("");
        }
    }

    @Test
    void directPurchaseAndFinalRejectionAreDeliveredPrivatelyWithNoBusinessGroupConfigured()
            throws Exception {
        configure();
        var form = draft();
        long id = Long.parseLong(form.id());
        when(remote.sendCard(anyString(), any(), anyString(), any()))
                .thenAnswer(call -> "om_" + call.getArgument(2));
        when(remote.createTask(anyString(), anyString(), anyString(), any()))
                .thenAnswer(call -> "task_" + call.getArgument(2));
        when(remote.closeTask(anyString(), anyString(), any()))
                .thenAnswer(call -> call.getArgument(0));
        submit(id, direct(form)).andExpect(status().isOk());
        drainDeliveries();
        verify(remote).sendCard(eq("open-4"), any(), anyString(), any());
        verify(remote, never()).sendCard(eq("open-5"), any(), anyString(), any());
        procurement.review(BUYER, id, new PolicyReviewRequest(2, 1, "REJECT", null));
        drainDeliveries();
        var card = ArgumentCaptor.forClass(JsonNode.class);
        verify(remote).sendCard(eq("open-1"), card.capture(), anyString(), any());
        assertThat(card.getValue().toString()).contains("采购终审退回", "审核人未填写驳回原因", "办理人：同名");
        assertTextOnlyNotice(card.getValue());
        verify(remote).closeTask(startsWith("task_"), anyString(), any());
        verify(remote, never()).sendGroupCard(anyString(), any(), anyList(), anyString(), any());
        verify(remote, never()).sendGroup(anyString(), anyString(), anyList(), anyString(), any());
    }

    private static void assertTextOnlyNotice(JsonNode card) {
        assertThat(card.findValuesAsText("tag")).doesNotContain("button", "input", "form");
        assertThat(card.findValuesAsText("type")).doesNotContain("open_url", "callback");
        assertThat(card.findValuesAsText("default_url")).isEmpty();
    }

    private void drainDeliveries() {
        for (int i = 0; i < 40; i++) if (!deliveries.processOne()) return;
        throw new AssertionError("本轮投递超出样例中的预期项数");
    }

    @Test
    void deliveryRecordsHaveNoAdministratorReadOrWriteEndpoints() throws Exception {
        String path = "/api/admin/policy-review-deliveries";
        mvc.perform(get(path).session(session(BUYER))).andExpect(status().isNotFound());
        mvc.perform(get(path + "/notices").session(session(BUYER)))
                .andExpect(status().isNotFound());
        postAs(BUYER, path + "/{id}/resolve", 1, Map.of()).andExpect(status().isNotFound());
    }

    @BeforeEach
    void fixtures() {
        for (String table :
                List.of(
                        "policy_subsidy_detail",
                        "policy_review_delivery",
                        "policy_review_decision",
                        "policy_review_member",
                        "policy_review_round",
                        "policy_goods_detail",
                        "policy_amendment",
                        "policy_execution_closure",
                        "policy_time_change",
                        "policy_round_platform",
                        "policy_audit_log",
                        "policy_apply",
                        "policy_review_series_owner",
                        "policy_review_brand_owner",
                        "policy_review_settings",
                        "platform_delegation",
                        "user_platform_assignment",
                        "sys_user_role",
                        "user_info",
                        "goods",
                        "color_dict",
                        "spu",
                        "series",
                        "brand")) jdbc.update("DELETE FROM " + table);
        for (int i = 1; i <= 6; i++) {
            String role =
                    i == 1 || i == 6
                            ? "OPERATIONS"
                            : i == 2 || i == 3 ? "PRODUCT_OPS" : i == 4 ? "ADMIN" : "PURCHASE";
            com.company.policy.ReviewAccounts.create(
                    jdbc, roles, i, "company", "open-" + i, "同名", role);
            jdbc.update("UPDATE user_info SET department=? WHERE id=?", "部门" + i, i);
        }
        com.company.policy.ReviewAccounts.grant(jdbc, 4, "company", "PURCHASE");
        com.company.policy.ReviewAccounts.grant(jdbc, 6, "company", "PRODUCT_OPS");
        jdbc.update(
                "INSERT INTO user_platform_assignment(tenant_key,perspective,platform_code,user_id,member_kind) VALUES ('company','BILLION','PDD',1,'SUBMITTER')");
        jdbc.update("INSERT INTO brand(id,name) VALUES (1,'OPPO')");
        jdbc.update("INSERT INTO series(id,brand_id,name) VALUES (1,1,'Reno')");
        jdbc.update("INSERT INTO spu(id,brand_id,series_id,name) VALUES (1,1,1,'Reno')");
        jdbc.update("INSERT INTO color_dict(id,color_name) VALUES (1,'白色')");
        jdbc.update(
                "INSERT INTO goods(id,brand_id,series_id,spu_id,goods_name,policy_name,ram,rom,color_id,status) VALUES (1,1,1,1,'Reno 白色','Reno 12+256','12GB','256GB',1,1)");
    }

    private void configure() {
        jdbc.update(
                "INSERT INTO policy_review_settings(tenant_key,version,updated_by) VALUES ('company',1,4)");
        jdbc.update(
                "INSERT INTO policy_review_brand_owner VALUES ('company',1,4,'BY_SERIES',NULL)");
        jdbc.update("INSERT INTO policy_review_series_owner VALUES ('company',1,1,2)");
    }

    private void configureLateRecipient() {
        com.company.policy.ReviewAccounts.create(
                jdbc, roles, 8, "company", "open-8", "统筹管理员", "ADMIN");
        jdbc.update(
                "UPDATE policy_review_settings SET late_recipient_user_id=8 WHERE tenant_key='company'");
    }

    @Test
    void financeWriteFailureRollsBackThePurchaseDecisionAndRestoresPriorFinanceRows()
            throws Exception {
        configure();
        var prior = draft();
        long priorId = Long.parseLong(prior.id());
        policies.submit(OWNER, priorId, direct(prior));
        procurement.review(BUYER, priorId, new PolicyReviewRequest(2, 1, "APPROVE", null));
        var previousRows = jdbc.queryForList("SELECT * FROM " + FINANCE);
        assertThat(previousRows)
                .singleElement()
                .satisfies(
                        row ->
                                assertThat(row)
                                        .containsEntry("政策编号", prior.policyCode())
                                        .containsEntry("固定金额元", new BigDecimal("20.00")));

        var next = draft();
        long id = Long.parseLong(next.id());
        policies.submit(OWNER, id, stack(id, 1));
        procurement.productReview(
                user(2, "PRODUCT_OPS"), id, new PolicyReviewRequest(2, 1, "APPROVE", null));
        assertThat(jdbc.queryForList("SELECT * FROM " + FINANCE)).isEqualTo(previousRows);
        var pending = queries.detail(OWNER, id);
        var decisionsBefore =
                jdbc.queryForList(
                        "SELECT group_code,decision FROM policy_review_decision WHERE policy_id=?",
                        id);
        var deliveriesBefore = actions(id, 1);
        var approval = new PolicyReviewRequest(3, 1, "APPROVE", null);
        var path = "/api/admin/policies/{id}/review";
        jdbc.execute(
                "ALTER TABLE "
                        + FINANCE
                        + " ADD CONSTRAINT ck_test_finance_write"
                        + " CHECK (政策编号 <> '"
                        + next.policyCode()
                        + "')");
        try {
            postAs(BUYER, path, id, approval)
                    .andExpect(status().isServiceUnavailable())
                    .andExpect(jsonPath("$.code").value("POLICY_STORAGE_UNAVAILABLE"));
            assertThat(queries.detail(OWNER, id)).isEqualTo(pending);
            assertThat(
                            jdbc.queryForList(
                                    "SELECT group_code,decision FROM policy_review_decision WHERE policy_id=?",
                                    id))
                    .isEqualTo(decisionsBefore);
            assertThat(actions(id, 1)).isEqualTo(deliveriesBefore);
            assertThat(jdbc.queryForList("SELECT * FROM " + FINANCE)).isEqualTo(previousRows);
        } finally {
            jdbc.execute("ALTER TABLE " + FINANCE + " DROP CONSTRAINT ck_test_finance_write");
        }
        postAs(BUYER, path, id, approval).andExpect(status().isOk());
        var committed = jdbc.queryForList("SELECT * FROM " + FINANCE + " ORDER BY 政策编号");
        assertThat(committed)
                .extracting(row -> row.get("政策编号"))
                .containsExactly(prior.policyCode(), next.policyCode());
        postAs(BUYER, path, id, approval).andExpect(status().isConflict());
        assertThat(jdbc.queryForList("SELECT * FROM " + FINANCE + " ORDER BY 政策编号"))
                .isEqualTo(committed);
    }

    @Test
    void amendingOnlyTheRatioCapUpdatesTheAdoptedDetailAndKeepsTheSignedCap() throws Exception {
        configure();
        var card =
                new Card(
                        "config",
                        "COMMON",
                        true,
                        List.of(new Target("1", "12GB", "256GB", "1")),
                        List.of(
                                new SubsidyPlan(
                                        "ratio", "RATIO", null, "73.89", "4.25", "POLICY_PRICE")),
                        List.of(new PlatformAssignment("PDD", "ratio", null)));
        var original =
                policies.create(
                        OWNER, billionForm("2099-05-01", "2099-05-10", List.of(card)), null);
        long id = Long.parseLong(original.id());
        submit(id, direct(original)).andExpect(status().isOk());
        jdbc.update("UPDATE brand SET name='品牌新名称' WHERE id=1");
        jdbc.update("UPDATE series SET name='系列新名称' WHERE id=1");
        jdbc.update("UPDATE spu SET name='型号新名称' WHERE id=1");
        postAs(
                        BUYER,
                        "/api/admin/policies/{id}/review",
                        id,
                        new PolicyReviewRequest(2, 1, "APPROVE", null))
                .andExpect(status().isOk());
        String rowQuery = "SELECT * FROM " + FINANCE + " WHERE 政策编号=?";
        var signedRow = jdbc.queryForMap(rowQuery, original.policyCode());
        mirror.check(original.policyCode());
        assertThat(signedRow)
                .containsEntry("品牌", "OPPO")
                .containsEntry("系列", "Reno")
                .containsEntry("型号", "Reno")
                .containsEntry("补贴上限元", new BigDecimal("73.89"))
                .containsEntry("补贴比例", new BigDecimal("4.25"))
                .containsEntry("计算基数", "政策价");
        String logId = procurement.detail(BUYER, id).audit().id();

        var amendment =
                new PolicyAmendmentRequest(
                        3,
                        1,
                        List.of(
                                new PolicyAmendmentRequest.Edit(
                                        "config", "ratio", "maxSubsidyAmount", "0.00")),
                        null,
                        null,
                        null,
                        null,
                        null);
        String key = UUID.randomUUID().toString();
        String path = "/api/admin/policies/{id}/amendments";
        for (int attempt = 0; attempt < 2; attempt++) {
            write(BUYER, post(path, id).header("Idempotency-Key", key), amendment)
                    .andExpect(status().isNoContent());
        }
        write(
                        BUYER,
                        post(path, id).header("Idempotency-Key", UUID.randomUUID().toString()),
                        amendment)
                .andExpect(status().isConflict());
        var expected = new java.util.LinkedHashMap<>(signedRow);
        expected.put("补贴上限元", new BigDecimal("0.00"));
        assertThat(jdbc.queryForList(rowQuery, original.policyCode())).containsExactly(expected);
        mirror.check(original.policyCode());
        assertThat(
                        jdbc.queryForObject(
                                "SELECT COUNT(*) FROM policy_amendment WHERE policy_id=?",
                                Integer.class,
                                id))
                .isOne();
        mvc.perform(
                        get("/api/admin/policies/{id}/audit-logs/{logId}", id, logId)
                                .session(session(BUYER)))
                .andExpect(status().isOk())
                .andExpect(
                        jsonPath(
                                        "$.snapshot.form.goodsForm.cards[0].subsidyPlans[0].maxSubsidyAmount")
                                .value("73.89"));
    }

    @Test
    void submissionCrossingStartRequiresReasonAndFreezesTheConfiguredRecipientForEachRound()
            throws Exception {
        configure();
        var draft = draft();
        long id = Long.parseLong(draft.id());
        var start = LocalDateTime.parse("2099-05-01T00:00:00");
        try (var clock = time.control()) {
            clock.at(start);
            assertThat(policies.preview(OWNER, id, 1).lateSubmission()).isNull();
            clock.at(start.plusSeconds(1));
            var late = policies.preview(OWNER, id, 1).lateSubmission();
            assertThat(late.required()).isTrue();
            assertThat(late.recipientConfigured()).isFalse();
            submit(id, direct(draft))
                    .andExpect(status().isBadRequest())
                    .andExpect(jsonPath("$.code").value("POLICY_LATE_REASON_REQUIRED"));
            submit(id, new Submission(1, null, List.of(), List.of(), "\u00a0\u202f\ufeff"))
                    .andExpect(status().isBadRequest())
                    .andExpect(jsonPath("$.code").value("POLICY_LATE_REASON_REQUIRED"));
            var submission = new Submission(1, null, List.of(), List.of(), "  刚收到品牌通知  ");
            submit(id, submission)
                    .andExpect(status().isConflict())
                    .andExpect(jsonPath("$.code").value("POLICY_LATE_RECIPIENT_UNAVAILABLE"));
            jdbc.update(
                    "UPDATE policy_review_settings SET late_recipient_user_id=6 WHERE tenant_key='company'");
            assertThat(policies.preview(OWNER, id, 1).lateSubmission().recipientConfigured())
                    .isFalse();
            submit(id, submission)
                    .andExpect(status().isConflict())
                    .andExpect(jsonPath("$.code").value("POLICY_LATE_RECIPIENT_UNAVAILABLE"));
            assertThat(queries.detail(OWNER, id).status()).isEqualTo("DRAFT");
            assertThat(actions(id, 1)).isEmpty();
            configureLateRecipient();
            assertThat(policies.preview(OWNER, id, 1).lateSubmission().recipientConfigured())
                    .isTrue();
            submit(id, new Submission(1, null, List.of(), List.of(), "迟".repeat(513)))
                    .andExpect(status().isBadRequest())
                    .andExpect(jsonPath("$.code").value("POLICY_LATE_REASON_INVALID"));
            submit(id, submission)
                    .andExpect(status().isOk())
                    .andExpect(jsonPath("$.reviewStage").value("PURCHASE_REVIEW"));
            var first = queries.detail(OWNER, id).lateSubmission();
            assertThat(first.reason()).isEqualTo("刚收到品牌通知");
            assertThat(first.submittedAt()).isEqualTo("2099-05-01T00:00:01+08:00");
            assertThat(first.startTime()).isEqualTo("2099-05-01T00:00:00+08:00");
            assertThat(first.recipientId()).isEqualTo("8");
            assertThat(lateNoticeCount(id, 1)).isZero();
            procurement.review(BUYER, id, new PolicyReviewRequest(2, 1, "REJECT", "补充说明"));
            assertThat(lateNoticeCount(id, 1)).isZero();
            assertThat(queries.detail(OWNER, id).lateSubmission()).isEqualTo(first);

            // 重提前同商品已有获批原单。本次选择叠加，实际流向会从采购变为产品运营。
            var base = draft();
            long baseId = Long.parseLong(base.id());
            submit(baseId, new Submission(1, null, List.of(), List.of(), "品牌补发资料"))
                    .andExpect(status().isOk());
            assertThat(lateNoticeCount(baseId, 1)).isZero();
            transactions.executeWithoutResult(
                    tx -> {
                        procurement.review(
                                BUYER, baseId, new PolicyReviewRequest(2, 1, "APPROVE", null));
                        assertThat(lateNoticeCount(baseId, 1)).isOne();
                        tx.setRollbackOnly();
                    });
            assertThat(lateNoticeCount(baseId, 1)).isZero();
            procurement.review(BUYER, baseId, new PolicyReviewRequest(2, 1, "APPROVE", null));
            assertThatThrownBy(
                            () ->
                                    procurement.review(
                                            BUYER,
                                            baseId,
                                            new PolicyReviewRequest(2, 1, "APPROVE", null)))
                    .isInstanceOf(ApiException.class);
            assertThat(lateNoticeCount(baseId, 1)).isOne();
            var directNotice = lateNoticePayload(baseId, 1);
            assertThat(directNotice.path("title").asText()).isEqualTo("政策补提提醒｜晚提交 1 秒");
            assertThat(directNotice.path("subtitle").asText())
                    .contains(base.policyCode(), "第 1 轮", "首次提交");
            assertThat(directNotice.path("recipientId").asLong()).isEqualTo(8);
            assertThat(directNotice.path("reason").asText()).isEqualTo("品牌补发资料");
            jdbc.update(
                    "UPDATE policy_review_settings SET late_recipient_user_id=4 WHERE tenant_key='company'");
            clock.at(start.plusDays(1).plusHours(2));
            var selection = stack(id, 3);
            submit(
                            id,
                            new Submission(
                                    3,
                                    selection.confirmationToken(),
                                    selection.decisions(),
                                    List.of(),
                                    "  "))
                    .andExpect(status().isBadRequest())
                    .andExpect(jsonPath("$.code").value("POLICY_LATE_REASON_REQUIRED"));
            submit(
                            id,
                            new Submission(
                                    3,
                                    selection.confirmationToken(),
                                    selection.decisions(),
                                    List.of(),
                                    "重提时补齐材料"))
                    .andExpect(status().isOk())
                    .andExpect(jsonPath("$.reviewStage").value("PRODUCT_REVIEW"));
            assertThat(queries.detail(OWNER, id).lateSubmission().recipientId()).isEqualTo("4");
            round(BUYER, id, 2)
                    .andExpect(jsonPath("$.snapshot.lateSubmission.reason").value("重提时补齐材料"))
                    .andExpect(
                            jsonPath("$.snapshot.lateSubmission.submittedAt")
                                    .value("2099-05-02T02:00:00+08:00"));
            round(BUYER, id, 1)
                    .andExpect(jsonPath("$.snapshot.lateSubmission.reason").value(first.reason()))
                    .andExpect(jsonPath("$.snapshot.lateSubmission.recipientId").value("8"));
            assertThat(lateNoticeCount(id, 2)).isZero();
            jdbc.update(
                    "UPDATE policy_review_settings SET late_recipient_user_id=8 WHERE tenant_key='company'");
            var passed =
                    procurement.productReview(
                            user(2, "PRODUCT_OPS"),
                            id,
                            new PolicyReviewRequest(4, 2, "APPROVE", null));
            assertThat(passed.reviewStage()).isEqualTo("PURCHASE_REVIEW");
            assertThat(lateNoticeCount(id, 2)).isZero();
            procurement.review(
                    BUYER, id, new PolicyReviewRequest(passed.recordVersion(), 2, "APPROVE", null));
            assertThat(lateNoticeCount(id, 1)).isZero();
            var secondNotice = lateNoticePayload(id, 2);
            assertThat(secondNotice.path("title").asText()).isEqualTo("政策补提提醒｜晚提交 1 天 2 小时");
            assertThat(secondNotice.path("subtitle").asText())
                    .contains(draft.policyCode(), "第 2 轮", "退回重提");
            assertThat(secondNotice.path("recipientId").asLong()).isEqualTo(4);
            assertThat(secondNotice.path("reason").asText())
                    .contains("重提时补齐材料")
                    .doesNotContain(first.reason());
        }
    }

    private JsonNode lateNoticePayload(long id, int version) throws Exception {
        return json.readTree(
                jdbc.queryForObject(
                        "SELECT payload_json FROM policy_review_delivery WHERE tenant_key='company' AND notice_key=?",
                        String.class,
                        "P/" + id + "/LATE_SUBMISSION/" + version));
    }

    private int lateNoticeCount(long id, int version) {
        return jdbc.queryForObject(
                "SELECT COUNT(*) FROM policy_review_delivery WHERE tenant_key='company' AND notice_key=?",
                Integer.class,
                "P/" + id + "/LATE_SUBMISSION/" + version);
    }

    @Test
    void sameSecondSubmissionNeedsNoReasonAndAnOnTimeRoundExpiresInReview() throws Exception {
        configure();
        var onTime = draft();
        long id = Long.parseLong(onTime.id());
        long pendingId = Long.parseLong(draft().id());
        var start = LocalDateTime.parse("2099-05-01T00:00:00");
        try (var clock = time.control()) {
            clock.at(start.plusNanos(999_000_000));
            submit(id, new Submission(1, null, List.of(), List.of(), "客户端尚存的说明"))
                    .andExpect(status().isOk());
            submit(pendingId, new Submission(1, null, List.of(), List.of(), null))
                    .andExpect(status().isOk());
            assertThat(queries.detail(OWNER, id).lateSubmission()).isNull();
            clock.at(start.plusDays(1));
            procurement.review(BUYER, id, new PolicyReviewRequest(2, 1, "APPROVE", null));
            assertThat(lateNoticeCount(id, 1)).isZero();
            clock.at(start.plusDays(10));
            postAs(
                            BUYER,
                            "/api/admin/policies/{id}/review",
                            pendingId,
                            new PolicyReviewRequest(2, 1, "APPROVE", null))
                    .andExpect(status().isConflict())
                    .andExpect(jsonPath("$.code").value("POLICY_NO_EFFECTIVE_PERIOD"));
            assertThat(queries.detail(OWNER, pendingId).status()).isEqualTo("PENDING");
        }
    }

    @ParameterizedTest
    @CsvSource({
        "2099-05-10T23:59:59,false",
        "2099-05-11T00:00:00,true",
        "2099-12-31T23:59:59,true"
    })
    void lateRoundKeepsItsOriginalDatesWhenApprovedInALaterYear(String filedAt, boolean ended)
            throws Exception {
        configure();
        configureLateRecipient();
        var draft = draft();
        long id = Long.parseLong(draft.id());
        var approval = new PolicyReviewRequest(2, 1, "APPROVE", null);
        String reason = "本月才收到平台确认的五月活动政策";
        var request = new Submission(1, null, List.of(), List.of(), reason);
        var priorChat = feishu.getPolicyChatId();
        var priorScheduling = ReflectionTestUtils.getField(execution, "enabled");
        try (var clock = time.control()) {
            // 仅启用本事务的提醒登记，测试环境不启动飞书投递线程。
            feishu.setPolicyChatId("trial-chat");
            ReflectionTestUtils.setField(execution, "enabled", true);
            clock.at(LocalDateTime.parse(filedAt));
            mvc.perform(
                            get("/api/policies/{id}/submission-preview", id)
                                    .param("recordVersion", "1")
                                    .session(session(OWNER)))
                    .andExpect(status().isOk())
                    .andExpect(jsonPath("$.applicability.status").value("DIRECT"))
                    .andExpect(jsonPath("$.lateSubmission.periodEnded").value(ended));
            submit(id, direct(draft))
                    .andExpect(status().isBadRequest())
                    .andExpect(jsonPath("$.code").value("POLICY_LATE_REASON_REQUIRED"));
            assertThat(queries.detail(OWNER, id).status()).isEqualTo("DRAFT");
            submit(id, request).andExpect(status().isOk());
            assertThat(effectiveBillionPolicyIds("2099-05-01T00:00:00+08:00")).isEmpty();
            assertThat(jdbc.queryForList("SELECT * FROM " + FINANCE)).isEmpty();
            assertThat(lateNoticeCount(id, 1)).isZero();

            clock.at(LocalDateTime.parse("2100-01-02T08:09:10"));
            assertThat(procurement.preview(BUYER, id, 2, 1).requiresResubmission()).isFalse();
            postAs(OWNER, "/api/admin/policies/{id}/review", id, approval)
                    .andExpect(status().isForbidden());
            postAs(
                            BUYER,
                            "/api/admin/policies/{id}/review",
                            id,
                            new PolicyReviewRequest(1, 1, "APPROVE", null))
                    .andExpect(status().isConflict());
            assertThat(queries.detail(OWNER, id).status()).isEqualTo("PENDING");
            assertThat(jdbc.queryForList("SELECT * FROM " + FINANCE)).isEmpty();
            postAs(BUYER, "/api/admin/policies/{id}/review", id, approval)
                    .andExpect(status().isOk());
            var detail = procurement.detail(BUYER, id);
            assertThat(detail.snapshot().lateSubmission().reason()).isEqualTo(reason);
            assertThat(detail.audit().submittedAt()).isEqualTo(filedAt + "+08:00");
            assertThat(detail.audit().auditTime()).isEqualTo("2100-01-02T08:09:10+08:00");
            assertThat(detail.policy().executionStatus()).isEqualTo("EXPIRED");
            assertThat(effectiveBillionPolicyIds("2099-05-01T00:00:00+08:00"))
                    .containsExactly(draft.id());
            assertThat(effectiveBillionPolicyIds("2099-05-10T23:59:59+08:00"))
                    .containsExactly(draft.id());
            assertThat(effectiveBillionPolicyIds("2099-05-11T00:00:00+08:00")).isEmpty();
            assertThat(
                            jdbc.queryForList(
                                    "SELECT 政策编号 FROM " + FINANCE + " WHERE 开始时间=? AND 截止时间=?",
                                    String.class,
                                    LocalDateTime.parse("2099-05-01T00:00:00"),
                                    LocalDateTime.parse("2099-05-10T23:59:59")))
                    .containsExactly(draft.policyCode());
            assertThat(lateNoticeCount(id, 1)).isOne();
            assertThat(actions(id, 1)).containsOnlyOnce("GROUP_MESSAGE");
            assertThat(notices.hasSchedule("company", "P/" + id + "/1/")).isZero();
            assertThat(notices.hasSchedule("company", "P/" + id + "/EXPIRY_REMINDER/")).isZero();
        } finally {
            ReflectionTestUtils.setField(execution, "enabled", priorScheduling);
            feishu.setPolicyChatId(priorChat);
        }
    }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void accompanyingExtensionOnAHistoricalPolicyMustStillBeSignedByItsOwnDeadline(boolean crossed)
            throws Exception {
        configure();
        configureLateRecipient();
        var source = draft();
        long sourceId = Long.parseLong(source.id());
        policies.submit(OWNER, sourceId, direct(source));
        procurement.review(BUYER, sourceId, new PolicyReviewRequest(2, 1, "APPROVE", null));
        long id = Long.parseLong(policies.create(OWNER, form("2099-04"), null).id());
        var cutoff = LocalDateTime.parse("2099-06-15T18:00:00");
        try (var clock = time.control()) {
            clock.at(cutoff.minusDays(1));
            var target = policies.preview(OWNER, id, 1).applicability().adjustmentOptions().get(0);
            var changes =
                    List.of(
                            new EndAdjustment(
                                    target.target(), PolicyTimes.formatTime(cutoff), "延长五月活动"));
            var preview =
                    policies.previewAdjusted(
                            OWNER, id, new PolicyDraftRequest.AdjustmentPreview(1, changes));
            policies.submit(
                    OWNER,
                    id,
                    new Submission(1, preview.confirmationToken(), List.of(), changes, "补交四月政策"));

            clock.at(cutoff, crossed ? cutoff.plusSeconds(1) : cutoff);
            var result =
                    postAs(
                            BUYER,
                            "/api/admin/policies/{id}/review",
                            id,
                            new PolicyReviewRequest(2, 1, "APPROVE", null));
            if (crossed) {
                result.andExpect(status().isConflict())
                        .andExpect(jsonPath("$.code").value("POLICY_ADJUSTMENT_CHANGED"));
                assertThat(queries.detail(OWNER, id).status()).isEqualTo("PENDING");
                assertThat(queries.detail(OWNER, sourceId).timeHistory().changes()).isEmpty();
                assertThat(lateNoticeCount(id, 1)).isZero();
            } else {
                result.andExpect(status().isOk());
                assertThat(queries.detail(OWNER, sourceId).timeHistory().changes()).hasSize(1);
            }
        }
    }

    @ParameterizedTest
    @CsvSource({"-1,5", "4,5", "75,100"})
    void lateApprovalReplaysTheFiledStartAndKeepsOnlyTheSelectedOriginal(
            int submitDay, int reviewDay) throws Exception {
        configure();
        configureLateRecipient();
        var original =
                policies.create(
                        OWNER,
                        specifiedGoods(
                                "2099-05-02", "2099-05-03", new Target("1", "12GB", "256GB", "1")),
                        null);
        long originalId = Long.parseLong(original.id());
        policies.submit(OWNER, originalId, direct(original));
        procurement.review(BUYER, originalId, new PolicyReviewRequest(2, 1, "APPROVE", null));
        var application = draft();
        long id = Long.parseLong(application.id());
        var start = LocalDateTime.parse("2099-05-01T00:00:00");
        String filedStart = "2099-05-01T00:00:00+08:00";
        String overlapFrom = "2099-05-02T00:00:00+08:00";
        String overlapThrough = "2099-05-03T23:59:59+08:00";
        String afterOverlap = "2099-05-04T00:00:00+08:00";
        try (var clock = time.control()) {
            clock.at(start.plusDays(submitDay));
            var preview = policies.preview(OWNER, id, 1);
            assertThat(preview.applicability().effectiveFrom()).isEqualTo(filedStart);
            assertThat(preview.applicability().scopes()).hasSize(1);
            var scope = preview.applicability().scopes().get(0);
            assertThat(scope.segments()).hasSize(1);
            var segment = scope.segments().get(0);
            assertThat(segment.from()).isEqualTo(overlapFrom);
            assertThat(segment.through()).isEqualTo(overlapThrough);
            assertThat(segment.eligiblePolicyIds())
                    .containsExactlyInAnyOrder(original.id(), application.id());
            String reason = submitDay > 0 ? "补录五月平台活动" : null;
            submit(id, new Submission(1, preview.confirmationToken(), List.of(), List.of(), reason))
                    .andExpect(status().isConflict())
                    .andExpect(jsonPath("$.code").value("POLICY_CONFIRMATION_REQUIRED"));
            var keepOriginal =
                    new Choice(
                            scope.scope(),
                            segment.through(),
                            "SELECT",
                            null,
                            List.of(original.id()));
            policies.submit(
                    OWNER,
                    id,
                    new Submission(
                            1,
                            preview.confirmationToken(),
                            List.of(keepOriginal),
                            List.of(),
                            reason));
            assertThat(effectiveBillionPolicyIds(filedStart)).isEmpty();

            clock.at(start.plusDays(reviewDay));
            var review = procurement.preview(BUYER, id, 2, 1);
            assertThat(review.requiresResubmission()).isFalse();
            assertThat(review.applicability().scopes()).hasSize(1);
            assertThat(review.applicability().scopes().get(0).segments())
                    .isEqualTo(scope.segments());
            procurement.review(BUYER, id, new PolicyReviewRequest(2, 1, "APPROVE", null));
            assertThat(effectiveBillionPolicyIds(filedStart)).containsExactly(application.id());
            assertThat(effectiveBillionPolicyIds(overlapThrough)).containsExactly(original.id());
            assertThat(effectiveBillionPolicyIds(afterOverlap)).containsExactly(application.id());
            if (reviewDay < 10)
                assertThat(timeAdjustments.options(OWNER))
                        .filteredOn(option -> option.target().policyId().equals(application.id()))
                        .extracting(option -> option.earliestEnd())
                        .containsExactly("2099-04-30T23:59:59+08:00");

            clock.at(start.plusDays(Math.max(reviewDay, 10)));
            String approved = procurement.detail(BUYER, id).audit().id();
            String prior = procurement.detail(BUYER, originalId).audit().id();
            var query =
                    new PolicyTimelineQuery(
                            1,
                            "12GB",
                            "256GB",
                            LocalDate.of(2099, 5, 1),
                            LocalDate.of(2099, 5, 10),
                            "BILLION",
                            "PDD");
            var tracks = procurement.subsidyTimeline(BUYER, query).tracks();
            assertThat(tracks).hasSize(1);
            assertThat(tracks.get(0).segments())
                    .containsExactly(
                            new Segment(filedStart, overlapFrom, List.of(approved), List.of()),
                            new Segment(
                                    overlapFrom, afterOverlap, List.of(prior), List.of(approved)),
                            new Segment(
                                    afterOverlap,
                                    "2099-05-11T00:00:00+08:00",
                                    List.of(approved),
                                    List.of()));
        }
    }

    @ParameterizedTest
    @CsvSource({"-2,-1,4,5", "2,4,4,5", "60,62,63,95"})
    void finalReviewRequiresConfirmationForANewHistoricalOverlap(
            int shortSubmitDay, int submitDay, int shortReviewDay, int reviewDay) throws Exception {
        configure();
        configureLateRecipient();
        var shortPolicy =
                policies.create(
                        OWNER,
                        specifiedGoods(
                                "2099-05-02", "2099-05-05", new Target("1", "12GB", "256GB", "1")),
                        null);
        var application = draft();
        long shortId = Long.parseLong(shortPolicy.id());
        long id = Long.parseLong(application.id());
        var start = LocalDateTime.parse("2099-05-01T00:00:00");
        try (var clock = time.control()) {
            clock.at(start.plusDays(shortSubmitDay));
            policies.submit(
                    OWNER,
                    shortId,
                    new Submission(
                            1, null, List.of(), List.of(), shortSubmitDay > 0 ? "补录短期活动" : null));
            clock.at(start.plusDays(submitDay));
            policies.submit(
                    OWNER,
                    id,
                    new Submission(1, null, List.of(), List.of(), submitDay > 0 ? "补录五月活动" : null));
            clock.at(start.plusDays(shortReviewDay).plusHours(12));
            procurement.review(BUYER, shortId, new PolicyReviewRequest(2, 1, "APPROVE", null));

            clock.at(start.plusDays(reviewDay));
            var review = procurement.preview(BUYER, id, 2, 1);
            assertThat(review.requiresResubmission()).isTrue();
            var overlap = review.applicability().scopes().get(0).segments().get(0);
            assertThat(overlap.from()).isEqualTo("2099-05-02T00:00:00+08:00");
            assertThat(overlap.through()).isEqualTo("2099-05-05T23:59:59+08:00");
            postAs(
                            BUYER,
                            "/api/admin/policies/{id}/review",
                            id,
                            new PolicyReviewRequest(2, 1, "APPROVE", null))
                    .andExpect(status().isConflict())
                    .andExpect(jsonPath("$.code").value("POLICY_RECONFIRM_REQUIRED"));
            assertThat(queries.detail(OWNER, id).status()).isEqualTo("PENDING");
            procurement.review(BUYER, id, new PolicyReviewRequest(2, 1, "REJECT", "请确认短期活动"));
            assertThat(effectiveBillionPolicyIds("2099-05-01T00:00:00+08:00")).isEmpty();
            assertThat(effectiveBillionPolicyIds("2099-05-03T12:00:00+08:00"))
                    .containsExactly(shortPolicy.id());
        }
    }

    private List<String> effectiveBillionPolicyIds(String at) {
        return procurement.effective(BUYER, "BILLION", "PDD", 1, at).policies().stream()
                .map(policy -> policy.winner().id())
                .toList();
    }

    @Test
    void terminationAtTheCutoffKeepsTheLastSecondAndImmediatelyClosesManagementActions()
            throws Exception {
        configure();
        var original = draft();
        long originalId = Long.parseLong(original.id());
        policies.submit(OWNER, originalId, direct(original));
        procurement.review(BUYER, originalId, new PolicyReviewRequest(2, 1, "APPROVE", null));
        mirror.check(original.policyCode());
        var successor = policies.create(OWNER, form("2099-07"), null);
        long next = Long.parseLong(successor.id());
        var option = policies.preview(OWNER, next, 1).applicability().adjustmentOptions().get(0);
        String cutoff = "2099-05-05T12:00:00+08:00";
        String stopped = "2099-05-05T12:00:01+08:00";
        var changes = List.of(new EndAdjustment(option.target(), cutoff, "平台本段到期"));
        var preview =
                policies.previewAdjusted(
                        OWNER, next, new PolicyDraftRequest.AdjustmentPreview(1, changes));
        policies.submit(
                OWNER, next, new Submission(1, preview.confirmationToken(), List.of(), changes));
        var at = LocalDateTime.of(2099, 5, 5, 12, 0);
        try (var clock = time.control()) {
            clock.at(at);
            var approval = approvalPreview(BUYER, next);
            postAs(
                            BUYER,
                            "/api/admin/policies/{id}/review",
                            next,
                            closeApproval(approval.path("closureConfirmationToken").asText()))
                    .andExpect(status().isOk());
            assertThat(
                            jdbc.queryForObject(
                                    "SELECT MAX(截止时间) FROM " + FINANCE + " WHERE 政策编号=?",
                                    LocalDateTime.class,
                                    original.policyCode()))
                    .isEqualTo(at);
            mirror.check(original.policyCode(), successor.policyCode());
            var current = procurement.detail(BUYER, originalId).policy();
            assertThat(current.executionStatus()).isEqualTo("IN_PERIOD");
            assertThat(current.executionAction()).isNull();
            round(BUYER, originalId, 1)
                    .andExpect(jsonPath("$.executionStatus").value("IN_PERIOD"))
                    .andExpect(jsonPath("$.allowedActions").isEmpty());
            assertThat(effectiveBillionPolicyIds(cutoff)).containsExactly(original.id());
            clock.at(at.plusSeconds(1));
            assertThat(queries.detail(OWNER, originalId).executionStatus()).isEqualTo("TERMINATED");
            assertThat(effectiveBillionPolicyIds(stopped)).isEmpty();
            var query =
                    new PolicyTimelineQuery(
                            1,
                            "12GB",
                            "256GB",
                            at.toLocalDate(),
                            at.toLocalDate(),
                            "BILLION",
                            "PDD");
            assertThat(procurement.subsidyTimeline(BUYER, query).tracks().get(0).segments())
                    .singleElement()
                    .satisfies(segment -> assertThat(segment.endAt()).isEqualTo(stopped));
        }
    }

    @ParameterizedTest
    @ValueSource(strings = {"PURCHASE", "ADMIN"})
    @Transactional
    void approvedPolicyCanBeCancelledByEitherRoleWithoutConfiguringASeparateGrant(String role)
            throws Exception {
        configure();
        var policy = draft();
        long id = Long.parseLong(policy.id());
        policies.submit(OWNER, id, direct(policy));
        procurement.review(BUYER, id, new PolicyReviewRequest(2, 1, "APPROVE", null));
        String financeCount = "SELECT COUNT(*) FROM " + FINANCE + " WHERE 政策编号=?";
        assertThat(jdbc.queryForObject(financeCount, Integer.class, policy.policyCode())).isOne();

        long purchaseRole =
                jdbc.queryForObject(
                        "SELECT id FROM sys_role WHERE tenant_key='company' AND role_code='PURCHASE'",
                        Long.class);
        jdbc.update("DELETE FROM sys_user_role WHERE user_id=4 AND role_id=?", purchaseRole);
        jdbc.update("DELETE FROM sys_role_permission WHERE role_id=?", purchaseRole);
        jdbc.update(
                "UPDATE policy_review_brand_owner SET purchase_user_id=5 WHERE tenant_key='company' AND brand_id=1");
        var manager = user("ADMIN".equals(role) ? 4 : 5, role);
        var login = session(manager);
        mvc.perform(get("/api/auth/session").session(login))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.user.roleCodes").value(contains(role)))
                .andExpect(
                        jsonPath(
                                "$.user.permissions",
                                org.hamcrest.Matchers.hasItem("policy.execution.manage")));
        mvc.perform(get("/api/admin/policies").param("status", "APPROVED").session(login))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.items[0].id").value(policy.id()))
                .andExpect(jsonPath("$.items[0].executionAction").value("CANCEL"));
        round(manager, id, 1).andExpect(jsonPath("$.allowedActions").value(contains("CANCEL")));
        write(
                        manager,
                        post("/api/admin/policies/{id}/close-execution", id)
                                .header("Idempotency-Key", UUID.randomUUID().toString()),
                        Map.of("recordVersion", 3, "submissionVersion", 1, "reason", "活动取消"))
                .andExpect(status().isNoContent());
        round(manager, id, 1)
                .andExpect(jsonPath("$.executionStatus").value("CANCELLED"))
                .andExpect(jsonPath("$.allowedActions").isEmpty());
        assertThat(jdbc.queryForObject(financeCount, Integer.class, policy.policyCode())).isZero();
    }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void backupSubmissionRechecksTheCutoffAfterWaitingForThePolicyLock(boolean expired)
            throws Exception {
        configure();
        var backup = user(6, "OPERATIONS");
        try (var clock = time.control()) {
            var cutoff = LocalDateTime.parse("2099-04-30T18:00:00");
            clock.at(cutoff.minusSeconds(3));
            jdbc.update(
                    "MERGE INTO platform_team(tenant_key,perspective,platform_code) KEY(tenant_key,perspective,platform_code) VALUES ('company','BILLION','PDD')");
            jdbc.update(
                    "INSERT INTO user_platform_assignment(tenant_key,perspective,platform_code,user_id,member_kind) VALUES ('company','BILLION','PDD',6,'BACKUP')");
            jdbc.update(
                    """
                    INSERT INTO platform_delegation(tenant_key,perspective,platform_code,primary_user_id,primary_user_name,
                        backup_user_id,backup_user_name,started_by,started_by_name,started_at,end_at)
                    VALUES ('company','BILLION','PDD',1,'主办',6,'替班',4,'管理员',?,?)
                    """,
                    cutoff.minusHours(1),
                    cutoff);
            var draft = policies.create(backup, form(), null);
            long id = Long.parseLong(draft.id());
            var previewAt = cutoff.minusSeconds(2);
            clock.at(previewAt, cutoff.minusSeconds(1));
            var preview = policies.preview(backup, id, draft.recordVersion());
            assertThat(preview.applicability().asOf()).isEqualTo(PolicyTimes.formatTime(previewAt));

            var executor = Executors.newSingleThreadExecutor();
            try {
                var pending =
                        transactions.execute(
                                tx -> {
                                    jdbc.queryForObject(
                                            "SELECT id FROM policy_apply WHERE id=? FOR UPDATE",
                                            Long.class,
                                            id);
                                    var holder =
                                            jdbc.queryForObject(
                                                    "SELECT SESSION_ID()", Integer.class);
                                    var attempt =
                                            executor.submit(
                                                    () ->
                                                            policies.submit(
                                                                    backup, id, direct(draft)));
                                    // H2 报告提交事务正在等待这把行锁后，再推进业务时钟并释放锁。
                                    await().pollInSameThread()
                                            .atMost(Duration.ofSeconds(5))
                                            .until(
                                                    () ->
                                                            jdbc.queryForObject(
                                                                            "SELECT COUNT(*) FROM INFORMATION_SCHEMA.SESSIONS WHERE BLOCKER_ID=?",
                                                                            Integer.class,
                                                                            holder)
                                                                    == 1);
                                    clock.at(expired ? cutoff.plusSeconds(1) : cutoff);
                                    return attempt;
                                });
                if (expired) {
                    assertThatThrownBy(() -> pending.get(10, TimeUnit.SECONDS))
                            .isInstanceOf(ExecutionException.class)
                            .cause()
                            .isInstanceOfSatisfying(
                                    ApiException.class,
                                    ex ->
                                            assertThat(ex.getCode())
                                                    .isEqualTo("POLICY_PLATFORM_FORBIDDEN"));
                } else {
                    assertThat(pending.get(10, TimeUnit.SECONDS).status()).isEqualTo("PENDING");
                }
            } finally {
                executor.shutdownNow();
            }
            var saved = queries.detail(backup, id);
            assertThat(saved.status()).isEqualTo(expired ? "DRAFT" : "PENDING");
            assertThat(saved.recordVersion()).isEqualTo(expired ? 1 : 2);
            for (var table :
                    List.of(
                            "policy_goods_detail",
                            "policy_round_platform",
                            "policy_audit_log",
                            "policy_review_round")) {
                assertThat(
                                jdbc.queryForObject(
                                        "SELECT COUNT(*) FROM " + table + " WHERE policy_id=?",
                                        Integer.class,
                                        id))
                        .as(table)
                        .isEqualTo(expired ? 0 : 1);
            }
            if (!expired) {
                assertThat(
                                jdbc.queryForObject(
                                        "SELECT created_at FROM policy_audit_log WHERE policy_id=?",
                                        LocalDateTime.class,
                                        id))
                        .isEqualTo(cutoff);
            }
        }
    }

    @Test
    void eachPolicyListUsesOneInstantForEveryRowAtTheInclusiveEnd() throws Exception {
        configure();
        jdbc.update(
                "INSERT INTO user_platform_assignment(tenant_key,perspective,platform_code,user_id,member_kind) VALUES ('company','BILLION','TAOBAO',1,'SUBMITTER')");
        for (var platform : List.of("PDD", "TAOBAO")) {
            var draft = policies.create(OWNER, cancellationPlatforms(List.of(platform)), null);
            long id = Long.parseLong(draft.id());
            policies.submit(OWNER, id, direct(draft));
            procurement.review(BUYER, id, new PolicyReviewRequest(2, 1, "APPROVE", null));
        }
        var cutoff = LocalDateTime.parse("2099-05-10T23:59:59");
        try (var clock = time.control()) {
            for (var path :
                    List.of("/api/policies/mine", "/api/policies/shared", "/api/admin/policies")) {
                clock.at(cutoff, cutoff.plusSeconds(1));
                var login = session(path.startsWith("/api/admin") ? BUYER : OWNER);
                mvc.perform(get(path).session(login))
                        .andExpect(status().isOk())
                        .andExpect(jsonPath("$.total").value(2))
                        .andExpect(
                                jsonPath("$.items[*].executionStatus")
                                        .value(contains("IN_PERIOD", "IN_PERIOD")));
                mvc.perform(get(path).session(login))
                        .andExpect(
                                jsonPath("$.items[*].executionStatus")
                                        .value(contains("EXPIRED", "EXPIRED")));
            }
        }
    }

    @Test
    void brandHandoffExposesApprovedManagementButKeepsOldPendingAssignmentsPrivate()
            throws Exception {
        configure();
        var approved = draft();
        long approvedId = Long.parseLong(approved.id());
        policies.submit(OWNER, approvedId, direct(approved));
        procurement.review(BUYER, approvedId, new PolicyReviewRequest(2, 1, "APPROVE", null));
        var pending = policies.create(OWNER, form("2099-07"), null);
        long pendingId = Long.parseLong(pending.id());
        policies.submit(OWNER, pendingId, direct(pending));
        jdbc.update(
                "UPDATE policy_review_brand_owner SET purchase_user_id=5 WHERE tenant_key='company' AND brand_id=1");
        var successor = user(5, "PURCHASE");
        var visible = procurement.detail(successor, approvedId);
        assertThat(visible.policy().executionStatus()).isEqualTo("SCHEDULED");
        var approvedOnly = new PolicyListQuery(1, 10, "APPROVED", null, null);
        assertThat(queries.mine(OWNER, approvedOnly).items().get(0).executionStatus())
                .isEqualTo("SCHEDULED");
        assertThat(queries.shared(OWNER, approvedOnly).items().get(0).executionStatus())
                .isEqualTo("SCHEDULED");
        assertThat(visible.policy().executionAction()).isEqualTo("CANCEL");
        assertThat(visible.policy().recordVersion()).isEqualTo(3);
        var log = procurement.auditLogs(successor, approvedId, 1, 10).items().get(0);
        assertThat(
                        procurement
                                .auditDetail(successor, approvedId, Long.parseLong(log.id()))
                                .log()
                                .auditStatus())
                .isEqualTo("APPROVED");
        mvc.perform(
                        get("/api/policy-reviews/{id}", approvedId)
                                .param("submissionVersion", "1")
                                .session(session(successor)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.executionStatus").value("SCHEDULED"))
                .andExpect(jsonPath("$.allowedActions[0]").value("CANCEL"));
        mvc.perform(get("/api/admin/policies").session(session(successor)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.total").value(1))
                .andExpect(jsonPath("$.items[0].executionStatus").value("SCHEDULED"))
                .andExpect(jsonPath("$.items[0].id").value(approved.id()));
        var start = LocalDateTime.parse("2099-05-01T00:00:00");
        var end = LocalDateTime.parse("2099-05-10T23:59:59");
        try (var clock = time.control()) {
            for (var second : List.of(start, end)) {
                clock.at(second);
                for (var manager : List.of(BUYER, successor)) {
                    var policy = procurement.detail(manager, approvedId).policy();
                    assertThat(policy.executionStatus()).isEqualTo("IN_PERIOD");
                    assertThat(policy.executionAction()).isEqualTo("CANCEL");
                }
                var applicantRound =
                        get("/api/policy-reviews/{id}", approvedId)
                                .param("submissionVersion", "1")
                                .session(session(OWNER));
                mvc.perform(applicantRound)
                        .andExpect(status().isOk())
                        .andExpect(jsonPath("$.executionStatus").value("IN_PERIOD"))
                        .andExpect(jsonPath("$.allowedActions").isEmpty());
            }
            clock.at(end.plusSeconds(1));
            var expired = procurement.detail(successor, approvedId).policy();
            assertThat(expired.executionStatus()).isEqualTo("EXPIRED");
            assertThat(expired.executionAction()).isEqualTo("CANCEL");
            assertThat(queries.detail(OWNER, approvedId).executionStatus()).isEqualTo("EXPIRED");
            assertThat(queries.sharedDetail(OWNER, approvedId).executionStatus())
                    .isEqualTo("EXPIRED");
        }
        assertThatThrownBy(() -> procurement.detail(successor, pendingId))
                .isInstanceOfSatisfying(
                        ApiException.class,
                        ex -> assertThat(ex.getCode()).isEqualTo("POLICY_NOT_FOUND"));
    }

    @Test
    void immediateStandaloneShorteningRequiresApprovedManagementWithoutChangingTheOriginal() {
        configure();
        var source = draft();
        long id = Long.parseLong(source.id());
        policies.submit(OWNER, id, direct(source));
        procurement.review(BUYER, id, new PolicyReviewRequest(2, 1, "APPROVE", null));
        var option = directAdjustments.options(OWNER).get(0);
        var cancel = List.of(new EndAdjustment(option.target(), option.earliestEnd(), "档期取消"));
        assertThatThrownBy(() -> directAdjustments.preview(OWNER, cancel))
                .isInstanceOfSatisfying(
                        ApiException.class,
                        ex ->
                                assertThat(ex.getCode())
                                        .isEqualTo("POLICY_EXECUTION_CONFIRMATION_REQUIRED"));
        assertThat(
                        jdbc.queryForObject(
                                "SELECT COUNT(*) FROM policy_time_change WHERE policy_id=?",
                                Integer.class,
                                id))
                .isZero();
        assertThat(queries.detail(OWNER, id).recordVersion()).isEqualTo(3);
    }

    @Test
    void accompanyingCancellationChecksCurrentBrandOwnershipAndRollsBackBothPolicies()
            throws Exception {
        configure();
        var buyer = user(5, "PURCHASE");
        jdbc.update(
                "UPDATE policy_review_brand_owner SET purchase_user_id=5 WHERE tenant_key='company' AND brand_id=1");
        jdbc.update(
                "INSERT INTO user_platform_assignment(tenant_key,perspective,platform_code,user_id,member_kind) VALUES ('company','BILLION','TAOBAO',1,'SUBMITTER')");
        var source = policies.create(OWNER, cancellationPlatforms(List.of("PDD", "TAOBAO")), null);
        long original = Long.parseLong(source.id());
        policies.submit(OWNER, original, direct(source));
        var approve = new PolicyReviewRequest(2, 1, "APPROVE", null);
        procurement.review(buyer, original, approve);
        var parent = policies.create(OWNER, form(), null);
        long id = Long.parseLong(parent.id());
        var option = policies.preview(OWNER, id, 1).applicability().adjustmentOptions().get(0);
        byte[] proof = "%PDF-1.7\nclosure-proof".getBytes(StandardCharsets.US_ASCII);
        var file =
                attachments.upload(
                        new MockMultipartFile("file", "撤销证明.pdf", "application/pdf", proof), OWNER);
        var changes =
                List.of(
                        new EndAdjustment(
                                option.target(),
                                option.earliestEnd(),
                                "活动取消",
                                List.of(
                                        new PolicyDraftRequest.Link(
                                                "FILE", null, file.id(), null))));
        var preview =
                policies.previewAdjusted(
                        OWNER, id, new PolicyDraftRequest.AdjustmentPreview(1, changes));
        submit(id, new Submission(1, preview.confirmationToken(), List.of(), changes))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.reviewStage").value("PURCHASE_REVIEW"));
        var first = approvalPreview(buyer, id);
        var closure = first.path("executionClosures").path(0);
        assertThat(closure.path("policyCode").asText()).isEqualTo(source.policyCode());
        assertThat(closure.path("action").asText()).isEqualTo("CANCEL");
        assertThat(closure.path("reason").asText()).isEqualTo("活动取消");
        assertThat(closure.path("effectiveAt").asText()).isEqualTo("2099-05-01T00:00:00+08:00");
        var impacts = closure.path("impacts");
        assertThat(impacts.size()).isEqualTo(2);
        assertThat(impacts.path(0).path("platformCode").asText()).isEqualTo("PDD");
        assertThat(impacts.path(0).path("beforePolicyCodes").path(0).asText())
                .isEqualTo(source.policyCode());
        assertThat(impacts.path(0).path("afterPolicyCodes").path(0).asText())
                .isEqualTo(parent.policyCode());
        assertThat(impacts.path(1).path("platformCode").asText()).isEqualTo("TAOBAO");
        assertThat(impacts.path(1).path("afterPolicyCodes").size()).isZero();
        var token = first.path("closureConfirmationToken").asText();
        assertThat(token).isNotBlank();
        var path = "/api/admin/policies/{id}/review";
        postAs(buyer, path, id, approve).andExpect(status().isConflict());
        var otherToken = approvalPreview(BUYER, id).path("closureConfirmationToken").asText();
        postAs(buyer, path, id, closeApproval(otherToken)).andExpect(status().isConflict());
        jdbc.update(
                "UPDATE policy_review_brand_owner SET purchase_user_id=4 WHERE tenant_key='company' AND brand_id=1");
        mvc.perform(
                        get("/api/admin/policies/{id}/override-preview", id)
                                .session(session(buyer))
                                .param("recordVersion", "2")
                                .param("submissionVersion", "1"))
                .andExpect(status().isForbidden());
        assertThatThrownBy(() -> procurement.review(buyer, id, approve))
                .isInstanceOfSatisfying(
                        ApiException.class,
                        ex -> assertThat(ex.getCode()).isEqualTo("POLICY_EXECUTION_FORBIDDEN"));
        assertThat(queries.detail(OWNER, id).status()).isEqualTo("PENDING");
        assertThat(queries.detail(OWNER, original).recordVersion()).isEqualTo(3);
        assertThat(
                        jdbc.queryForObject(
                                "SELECT COUNT(*) FROM policy_review_decision WHERE policy_id=?",
                                Integer.class,
                                id))
                .isZero();

        jdbc.update(
                "UPDATE policy_review_brand_owner SET purchase_user_id=5 WHERE tenant_key='company' AND brand_id=1");
        // 另一张只在淘宝采用的新单不会改变发起单的拼多多交集，却改变被撤原单的整单影响。
        var extra = policies.create(OWNER, cancellationPlatforms(List.of("TAOBAO")), null);
        long extraId = Long.parseLong(extra.id());
        var extraPreview = policies.preview(OWNER, extraId, 1);
        var overlap = extraPreview.applicability().scopes().get(0);
        var select =
                new Choice(
                        overlap.scope(),
                        overlap.segments().get(0).through(),
                        "SELECT",
                        null,
                        List.of(extra.id()));
        policies.submit(
                OWNER,
                extraId,
                new Submission(1, extraPreview.confirmationToken(), List.of(select), List.of()));
        procurement.review(buyer, extraId, approve);
        postAs(buyer, path, id, closeApproval(token)).andExpect(status().isConflict());
        assertThat(queries.detail(OWNER, id).status()).isEqualTo("PENDING");
        assertThat(queries.detail(OWNER, original).recordVersion()).isEqualTo(3);
        var updated = approvalPreview(buyer, id);
        assertThat(
                        updated.path("executionClosures")
                                .path(0)
                                .path("impacts")
                                .path(1)
                                .path("afterPolicyCodes")
                                .path(0)
                                .asText())
                .isEqualTo(extra.policyCode());
        postAs(buyer, path, id, closeApproval(updated.path("closureConfirmationToken").asText()))
                .andExpect(status().isOk());
        assertThat(effectiveBillionPolicyIds("2099-05-03T00:00:00+08:00"))
                .containsExactly(parent.id());
        assertThat(
                        procurement
                                .effective(
                                        BUYER, "BILLION", "TAOBAO", 1, "2099-05-03T00:00:00+08:00")
                                .policies())
                .extracting(item -> item.winner().id())
                .containsExactly(extra.id());
        assertThat(queries.detail(OWNER, original).executionStatus()).isEqualTo("CANCELLED");
        assertThat(queries.detail(OWNER, original).timeHistory().changes()).isEmpty();
        mvc.perform(get("/api/policies/{id}", original).session(session(OWNER)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.executionClosure.action").value("CANCEL"))
                .andExpect(
                        jsonPath("$.executionClosure.sourcePolicyCode").value(parent.policyCode()))
                .andExpect(jsonPath("$.executionClosure.reason").value("活动取消"));

        jdbc.update(
                "INSERT INTO user_platform_assignment(tenant_key,perspective,platform_code,user_id,member_kind) VALUES ('company','BILLION','PDD',6,'MEMBER')");
        var peer = session(user(6, "OPERATIONS"));
        var shared = "/api/policies/shared/{id}";
        var result =
                mvc.perform(get(shared, original).session(peer))
                        .andExpect(status().isOk())
                        .andExpect(jsonPath("$.executionStatus").value("CANCELLED"))
                        .andExpect(jsonPath("$.timeHistory.changes").isEmpty())
                        .andExpect(jsonPath("$.executionClosure.action").value("CANCEL"))
                        .andExpect(
                                jsonPath("$.executionClosure.attachmentInfo[0].id")
                                        .value(file.id()))
                        .andReturn();
        var closureId =
                json.readTree(result.getResponse().getContentAsByteArray())
                        .at("/executionClosure/id")
                        .asText();
        var evidence =
                "/api/policy-reviews/{id}/execution-closures/{record}/attachments/{file}/content";
        mvc.perform(
                        get(evidence, original, closureId, file.id())
                                .session(peer)
                                .param("submissionVersion", "1"))
                .andExpect(status().isOk())
                .andExpect(content().bytes(proof));
        jdbc.update(
                "DELETE FROM user_platform_assignment WHERE tenant_key='company' AND perspective='BILLION' AND platform_code='PDD' AND user_id=6");
        mvc.perform(get(shared, original).session(peer)).andExpect(status().isNotFound());
        mvc.perform(
                        get(evidence, original, closureId, file.id())
                                .session(peer)
                                .param("submissionVersion", "1"))
                .andExpect(status().isNotFound());
    }

    private JsonNode approvalPreview(CurrentUserResponse buyer, long id) throws Exception {
        var response =
                mvc.perform(
                                get("/api/admin/policies/{id}/override-preview", id)
                                        .session(session(buyer))
                                        .param("recordVersion", "2")
                                        .param("submissionVersion", "1"))
                        .andExpect(status().isOk())
                        .andReturn()
                        .getResponse();
        return json.readTree(response.getContentAsByteArray());
    }

    @Test
    void accompanyingClosureIncludesTheOtherPlatformsNewExtensionAndKeepsRejectionAvailable()
            throws Exception {
        configure();
        jdbc.update(
                "INSERT INTO user_platform_assignment(tenant_key,perspective,platform_code,user_id,member_kind) VALUES ('company','BILLION','TAOBAO',1,'SUBMITTER')");
        var prior =
                policies.create(OWNER, cancellationPlatforms(List.of("TAOBAO"), "2099-04"), null);
        var main = policies.create(OWNER, cancellationPlatforms(List.of("PDD", "TAOBAO")), null);
        var approve = new PolicyReviewRequest(2, 1, "APPROVE", null);
        for (var candidate : List.of(prior, main)) {
            long id = Long.parseLong(candidate.id());
            policies.submit(OWNER, id, direct(candidate));
            procurement.review(BUYER, id, approve);
        }
        for (boolean reject : List.of(true, false)) {
            var parent = draft();
            long id = Long.parseLong(parent.id());
            var options = policies.preview(OWNER, id, 1).applicability().adjustmentOptions();
            var ending =
                    options.stream()
                            .filter(o -> main.id().equals(o.target().policyId()))
                            .findFirst()
                            .orElseThrow();
            var extending =
                    options.stream()
                            .filter(o -> prior.id().equals(o.target().policyId()))
                            .findFirst()
                            .orElseThrow();
            var changes =
                    List.of(
                            new EndAdjustment(ending.target(), ending.earliestEnd(), "原活动撤销"),
                            new EndAdjustment(
                                    extending.target(), "2099-05-10T23:59:59+08:00", "淘宝接续"));
            var preview =
                    policies.previewAdjusted(
                            OWNER, id, new PolicyDraftRequest.AdjustmentPreview(1, changes));
            policies.submit(
                    OWNER, id, new Submission(1, preview.confirmationToken(), List.of(), changes));
            var checked = approvalPreview(BUYER, id);
            var impacts = checked.path("executionClosures").path(0).path("impacts");
            assertThat(impacts.path(0).path("afterPolicyCodes").path(0).asText())
                    .isEqualTo(parent.policyCode());
            assertThat(impacts.path(1).path("afterPolicyCodes").path(0).asText())
                    .isEqualTo(prior.policyCode());
            if (reject) {
                procurement.review(BUYER, id, new PolicyReviewRequest(2, 1, "REJECT", "暂缓"));
                assertThat(queries.detail(OWNER, Long.parseLong(main.id())).recordVersion())
                        .isEqualTo(3);
                assertThat(queries.detail(OWNER, Long.parseLong(prior.id())).recordVersion())
                        .isEqualTo(3);
                assertThat(
                                jdbc.queryForList(
                                        "SELECT direction FROM policy_execution_closure WHERE source_policy_id=?",
                                        String.class,
                                        id))
                        .isEmpty();
            } else {
                postAs(
                                BUYER,
                                "/api/admin/policies/{id}/review",
                                id,
                                closeApproval(checked.path("closureConfirmationToken").asText()))
                        .andExpect(status().isOk());
                assertThat(
                                procurement
                                        .effective(
                                                BUYER,
                                                "BILLION",
                                                "TAOBAO",
                                                1,
                                                "2099-05-09T00:00:00+08:00")
                                        .policies())
                        .extracting(p -> p.winner().id())
                        .containsExactly(prior.id());
                assertThat(
                                jdbc.queryForList(
                                        "SELECT direction FROM policy_time_change WHERE source_policy_id=?",
                                        String.class,
                                        id))
                        .containsExactly("EXTEND");
                assertThat(
                                jdbc.queryForList(
                                        "SELECT direction FROM policy_execution_closure WHERE source_policy_id=?",
                                        String.class,
                                        id))
                        .containsExactly("CANCEL");
            }
        }
    }

    @Test
    void accompanyingTerminationRejectsTheFormerCancellationTokenButKeepsAStablePlanAcrossSeconds()
            throws Exception {
        configure();
        long original = Long.parseLong(draft().id());
        policies.submit(OWNER, original, new Submission(1, null, List.of(), List.of()));
        procurement.review(BUYER, original, new PolicyReviewRequest(2, 1, "APPROVE", null));
        long id = Long.parseLong(policies.create(OWNER, form("2099-07"), null).id());
        var target = policies.preview(OWNER, id, 1).applicability().adjustmentOptions().get(0);
        var changes = List.of(new EndAdjustment(target.target(), target.earliestEnd(), "活动关闭"));
        var submission =
                policies.previewAdjusted(
                        OWNER, id, new PolicyDraftRequest.AdjustmentPreview(1, changes));
        policies.submit(
                OWNER, id, new Submission(1, submission.confirmationToken(), List.of(), changes));
        var beforeStart = approvalPreview(BUYER, id);
        var start = LocalDateTime.of(2099, 5, 1, 0, 0, 0);
        var finish = start.plusSeconds(9);
        String originalNotices =
                "SELECT delivery_status FROM policy_review_delivery WHERE tenant_key='company' AND notice_key LIKE ?";
        String originalNoticeKeys = "P/" + original + "/%";
        feishu.setPolicyChatId("trial-chat");
        try (var clock = time.control()) {
            execution.initialize(start.minusSeconds(1));
            assertThat(jdbc.queryForList(originalNotices, String.class, originalNoticeKeys))
                    .hasSize(4)
                    .containsOnly("PENDING");
            var path = "/api/admin/policies/{id}/review";
            clock.at(start.minusSeconds(1), start);
            postAs(
                            BUYER,
                            path,
                            id,
                            closeApproval(beforeStart.path("closureConfirmationToken").asText()))
                    .andExpect(status().isConflict());
            var active = approvalPreview(BUYER, id);
            assertThat(active.path("executionClosures").path(0).path("action").asText())
                    .isEqualTo("TERMINATE");
            var afterEnd = start.plusDays(10);
            clock.at(start, afterEnd);
            postAs(BUYER, path, id, closeApproval(active.path("closureConfirmationToken").asText()))
                    .andExpect(status().isConflict());
            assertThat(queries.detail(OWNER, original).recordVersion()).isEqualTo(3);
            clock.at(start, finish);
            postAs(BUYER, path, id, closeApproval(active.path("closureConfirmationToken").asText()))
                    .andExpect(status().isOk());
            assertThat(
                            jdbc.queryForObject(
                                    "SELECT actual_end FROM policy_execution_closure WHERE policy_id=? AND source_policy_id=? AND source_version=1 AND direction='TERMINATE'",
                                    LocalDateTime.class,
                                    original,
                                    id))
                    .isEqualTo(start.minusSeconds(1));
            assertThat(queries.detail(OWNER, original).timeHistory().changes()).isEmpty();
            assertThat(jdbc.queryForList(originalNotices, String.class, originalNoticeKeys))
                    .hasSize(4)
                    .containsOnly("CANCELLED");
            assertThat(
                            jdbc.queryForObject(
                                    "SELECT COUNT(*) FROM policy_review_delivery WHERE policy_id=? AND action_type='GROUP_MESSAGE'",
                                    Integer.class,
                                    id))
                    .isOne();
            assertThat(
                            jdbc.queryForObject(
                                    "SELECT audit_time FROM policy_audit_log WHERE policy_id=?",
                                    LocalDateTime.class,
                                    id))
                    .isEqualTo(finish);
        } finally {
            feishu.setPolicyChatId("");
        }
    }

    @Test
    void approvalCrossingTheRequestedCutRequiresConfirmationOfTheFixedAffectedPeriods()
            throws Exception {
        configure();
        var approve = new PolicyReviewRequest(2, 1, "APPROVE", null);
        var original = draft();
        long targetId = Long.parseLong(original.id());
        policies.submit(OWNER, targetId, direct(original));
        procurement.review(BUYER, targetId, approve);
        var shortForm =
                specifiedGoods("2099-05-05", "2099-05-08", new Target("1", "12GB", "256GB", "1"));
        var other = policies.create(OWNER, shortForm, null);
        long otherId = Long.parseLong(other.id());
        var overlap = policies.preview(OWNER, otherId, 1);
        var scope = overlap.applicability().scopes().get(0);
        var choice =
                new Choice(
                        scope.scope(),
                        scope.segments().get(0).through(),
                        "SELECT",
                        null,
                        List.of(other.id()));
        policies.submit(
                OWNER,
                otherId,
                new Submission(1, overlap.confirmationToken(), List.of(choice), List.of()));
        procurement.review(BUYER, otherId, approve);
        long id = Long.parseLong(policies.create(OWNER, form("2099-07"), null).id());
        var target =
                policies.preview(OWNER, id, 1).applicability().adjustmentOptions().stream()
                        .filter(o -> o.target().policyId().equals(original.id()))
                        .findFirst()
                        .orElseThrow();
        var changes =
                List.of(new EndAdjustment(target.target(), "2099-05-02T00:00:00+08:00", "活动调整"));
        var preview =
                policies.previewAdjusted(
                        OWNER, id, new PolicyDraftRequest.AdjustmentPreview(1, changes));
        policies.submit(
                OWNER, id, new Submission(1, preview.confirmationToken(), List.of(), changes));
        var requested = LocalDateTime.of(2099, 5, 2, 0, 0);
        var nextSegment = requested.plusDays(3);
        var earlier = requested.minusSeconds(1);
        var path = "/api/admin/policies/{id}/review";
        try (var clock = time.control()) {
            clock.at(earlier);
            assertThat(approvalPreview(BUYER, id).has("closureConfirmationToken")).isFalse();
            clock.at(earlier, requested);
            postAs(BUYER, path, id, approve).andExpect(status().isConflict());
            var current = approvalPreview(BUYER, id);
            assertThat(current.path("executionClosures").path(0).path("impacts").size())
                    .isGreaterThan(1);
            clock.at(requested, nextSegment);
            postAs(
                            BUYER,
                            path,
                            id,
                            closeApproval(current.path("closureConfirmationToken").asText()))
                    .andExpect(status().isOk());
            assertThat(effectiveBillionPolicyIds("2099-05-02T00:00:00+08:00"))
                    .containsExactly(original.id());
            assertThat(effectiveBillionPolicyIds("2099-05-02T00:00:01+08:00")).isEmpty();
            assertThat(effectiveBillionPolicyIds("2099-05-05T00:00:00+08:00"))
                    .containsExactly(other.id());
        }
    }

    @Test
    void decemberSixthApprovalEndsTheOriginalOnDecemberFifthInQueriesAndTheTimeline()
            throws Exception {
        configure();
        var original = policies.create(OWNER, form("2099-12"), null);
        long originalId = Long.parseLong(original.id());
        policies.submit(OWNER, originalId, direct(original));
        procurement.review(BUYER, originalId, new PolicyReviewRequest(2, 1, "APPROVE", null));
        var next = policies.create(OWNER, form("2100-01"), null);
        long id = Long.parseLong(next.id());
        var target = policies.preview(OWNER, id, 1).applicability().adjustmentOptions().get(0);
        String cutoff = "2099-12-05T23:59:59+08:00";
        String stop = "2099-12-06T00:00:00+08:00";
        var changes = List.of(new EndAdjustment(target.target(), cutoff, "平台活动五日结束"));
        var adjusted =
                policies.previewAdjusted(
                        OWNER, id, new PolicyDraftRequest.AdjustmentPreview(1, changes));
        policies.submit(
                OWNER, id, new Submission(1, adjusted.confirmationToken(), List.of(), changes));
        var handled = LocalDateTime.of(2099, 12, 6, 15, 0);
        try (var clock = time.control()) {
            clock.at(handled);
            assertThat(effectiveBillionPolicyIds(stop)).containsExactly(original.id());
            var checked = approvalPreview(BUYER, id);
            var closure = checked.path("executionClosures").get(0);
            assertThat(closure.path("effectiveAt").asText()).isEqualTo(stop);
            assertThat(closure.path("impacts").get(0).path("from").asText()).isEqualTo(stop);
            postAs(
                            BUYER,
                            "/api/admin/policies/{id}/review",
                            id,
                            closeApproval(checked.path("closureConfirmationToken").asText()))
                    .andExpect(status().isOk());
            assertThat(
                            jdbc.queryForList(
                                    """
                                    SELECT policy_id FROM policy_review_delivery
                                    WHERE tenant_key='company' AND action_type='GROUP_MESSAGE'
                                      AND created_at=? AND (next_attempt_at IS NULL OR next_attempt_at<=?)
                                    """,
                                    Long.class,
                                    handled,
                                    handled))
                    .containsExactly(id);
            var detail = queries.detail(OWNER, originalId);
            assertThat(detail.timeHistory().currentEnd()).isEqualTo(cutoff);
            assertThat(detail.executionClosure().effectiveAt()).isEqualTo(stop);
            assertThat(detail.executionClosure().handledAt())
                    .isEqualTo("2099-12-06T15:00:00+08:00");
            assertThat(effectiveBillionPolicyIds(cutoff)).containsExactly(original.id());
            assertThat(effectiveBillionPolicyIds(stop)).isEmpty();
            assertThat(effectiveBillionPolicyIds("2099-12-06T14:59:59+08:00")).isEmpty();
            var query =
                    new PolicyTimelineQuery(
                            1,
                            "12GB",
                            "256GB",
                            LocalDate.of(2099, 12, 5),
                            LocalDate.of(2099, 12, 6),
                            "BILLION",
                            "PDD");
            var track = procurement.subsidyTimeline(BUYER, query).tracks().get(0);
            assertThat(track.policies())
                    .singleElement()
                    .satisfies(p -> assertThat(p.effectiveThrough()).isEqualTo(cutoff));
            assertThat(track.segments())
                    .singleElement()
                    .satisfies(s -> assertThat(s.endAt()).isEqualTo(stop));
        }
    }

    @Test
    void approvedExtensionContinuesFromTheSecondAfterTheOldDeadlineEvenWhenHandledLater() {
        configure();
        var original = draft();
        long id = Long.parseLong(original.id());
        policies.submit(OWNER, id, direct(original));
        procurement.review(BUYER, id, new PolicyReviewRequest(2, 1, "APPROVE", null));
        var other =
                policies.create(
                        OWNER,
                        specifiedGoods(
                                "2099-05-11", "2099-05-12", new Target("1", "12GB", "256GB", "1")),
                        null);
        long otherId = Long.parseLong(other.id());
        policies.submit(OWNER, otherId, direct(other));
        procurement.review(BUYER, otherId, new PolicyReviewRequest(2, 1, "APPROVE", null));
        var handled = LocalDateTime.of(2099, 5, 13, 12, 30);
        try (var clock = time.control()) {
            clock.at(handled);
            var target =
                    timeAdjustments.options(OWNER).stream()
                            .filter(o -> original.id().equals(o.target().policyId()))
                            .findFirst()
                            .orElseThrow()
                            .target();
            String newEnd = "2099-05-15T23:59:59+08:00";
            String resumed = "2099-05-11T00:00:00+08:00";
            var changes = List.of(new EndAdjustment(target, newEnd, "平台活动接续"));
            assertThat(effectiveBillionPolicyIds(resumed)).containsExactly(other.id());
            var preview = timeAdjustments.preview(OWNER, changes);
            assertThat(preview.applicability().effectiveFrom()).isEqualTo(resumed);
            var scope = preview.applicability().scopes().get(0);
            var overlap = scope.segments().get(0);
            assertThat(overlap.from()).isEqualTo(resumed);
            assertThat(overlap.through()).isEqualTo("2099-05-12T23:59:59+08:00");
            var keepOther =
                    new Choice(
                            scope.scope(), overlap.through(), "SELECT", null, List.of(other.id()));
            timeAdjustments.apply(
                    OWNER,
                    changes,
                    preview.confirmationToken(),
                    List.of(keepOther),
                    java.util.UUID.randomUUID().toString());
            var record = queries.detail(OWNER, id).timeHistory().changes().get(0);
            assertThat(record.effectiveAt()).isEqualTo(resumed);
            assertThat(record.changedAt()).isEqualTo("2099-05-13T12:30:00+08:00");
            assertThat(effectiveBillionPolicyIds(resumed)).containsExactly(other.id());
            assertThat(effectiveBillionPolicyIds("2099-05-13T00:00:00+08:00"))
                    .containsExactly(original.id());
            assertThat(effectiveBillionPolicyIds(newEnd)).containsExactly(original.id());
        }
    }

    private static Map<String, Object> closeApproval(String token) {
        return Map.of(
                "recordVersion",
                2,
                "submissionVersion",
                1,
                "decision",
                "APPROVE",
                "closureConfirmationToken",
                token);
    }

    @Test
    void signingALateSubmissionKeepsTheConfirmedCutoffAndSelectionAcrossProcessingSeconds()
            throws Exception {
        configure();
        configureLateRecipient();
        var original = draft();
        long targetId = Long.parseLong(original.id());
        policies.submit(OWNER, targetId, direct(original));
        procurement.review(BUYER, targetId, new PolicyReviewRequest(2, 1, "APPROVE", null));
        var parent = draft();
        long id = Long.parseLong(parent.id());
        var cutoff = LocalDateTime.of(2099, 5, 3, 0, 0);
        var started = cutoff.plusSeconds(1);
        var finished = started.plusSeconds(5);
        try (var clock = time.control()) {
            clock.at(cutoff.minusDays(1));
            var target = policies.preview(OWNER, id, 1).applicability().adjustmentOptions().get(0);
            var changes =
                    List.of(
                            new EndAdjustment(
                                    target.target(), "2099-05-03T00:00:00+08:00", "停止活动"));
            var submitted =
                    policies.previewAdjusted(
                            OWNER, id, new PolicyDraftRequest.AdjustmentPreview(1, changes));
            var scope = submitted.applicability().scopes().get(0);
            var choice =
                    new Choice(
                            scope.scope(),
                            scope.segments().get(0).through(),
                            "SELECT",
                            null,
                            List.of(original.id()));
            policies.submit(
                    OWNER,
                    id,
                    new Submission(
                            1, submitted.confirmationToken(), List.of(choice), changes, "补报"));
            clock.at(started);
            var checked = approvalPreview(BUYER, id);
            assertThat(checked.path("requiresResubmission").asBoolean()).isFalse();
            var token = checked.path("closureConfirmationToken").asText();
            assertThat(token).isNotBlank();
            clock.at(started, finished);
            postAs(BUYER, "/api/admin/policies/{id}/review", id, closeApproval(token))
                    .andExpect(status().isOk());
            assertThat(queries.detail(OWNER, id).status()).isEqualTo("APPROVED");
            var closed = queries.detail(OWNER, targetId);
            assertThat(closed.timeHistory().currentEnd()).isEqualTo("2099-05-03T00:00:00+08:00");
            assertThat(closed.executionClosure().effectiveAt())
                    .isEqualTo("2099-05-03T00:00:01+08:00");
            assertThat(closed.executionClosure().handledAt())
                    .isEqualTo("2099-05-03T00:00:06+08:00");
            assertThat(effectiveBillionPolicyIds("2099-05-03T00:00:00+08:00"))
                    .containsExactly(original.id());
            assertThat(effectiveBillionPolicyIds("2099-05-03T00:00:01+08:00"))
                    .containsExactly(parent.id());
            assertThat(effectiveBillionPolicyIds("2099-05-03T00:00:05+08:00"))
                    .containsExactly(parent.id());
        }
    }

    private PolicyDraftRequest cancellationPlatforms(List<String> platforms) {
        return cancellationPlatforms(platforms, "2099-05");
    }

    private PolicyDraftRequest cancellationPlatforms(List<String> platforms, String month) {
        var template = form(month);
        var card = template.goodsForm().cards().get(0);
        var assigned =
                new Card(
                        card.key(),
                        card.cardType(),
                        true,
                        card.targets(),
                        card.subsidyPlans(),
                        platforms.stream()
                                .map(code -> new PlatformAssignment(code, "p", null))
                                .toList());
        return new PolicyDraftRequest(
                null,
                "BILLION",
                platforms,
                null,
                null,
                null,
                null,
                template.startTime(),
                template.endTime(),
                null,
                List.of(),
                new GoodsForm(List.of(assigned)));
    }

    private void prepareTwoPurchaseBrands() throws Exception {
        com.company.policy.ReviewAccounts.create(
                jdbc, roles, 7, "company", "open-7", "OPPO采购", "PURCHASE");
        jdbc.update("UPDATE brand SET name='OPPO手机' WHERE id=1");
        jdbc.update("INSERT INTO brand(id,name) VALUES (2,'一加手机')");
        jdbc.update("INSERT INTO series(id,brand_id,name) VALUES (2,2,'Reno')");
        jdbc.update("INSERT INTO spu(id,brand_id,series_id,name) VALUES (2,2,2,'一加测试机')");
        jdbc.update(
                "INSERT INTO goods(id,brand_id,series_id,spu_id,goods_name,policy_name,ram,rom,color_id,status) VALUES (2,2,2,2,'一加测试机 白色','一加测试机 12+256','12GB','256GB',1,1)");
        configureBuyersForBothBrands(0, "7", "5");
    }

    @Test
    void sameSeriesNameRoutesToEachBrandsBuyerAndKeepsTheSubmittedAssignment() throws Exception {
        prepareTwoPurchaseBrands();
        var oppo = draft();
        long oppoId = Long.parseLong(oppo.id());
        submit(oppoId, direct(oppo))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.reviewStage").value("PURCHASE_REVIEW"));
        assertThat(members(oppoId, 1)).containsExactly(7L);

        var onePlusForm = form("2099-05", new Target("2", "12GB", "256GB", "2"));
        var onePlus = policies.create(OWNER, onePlusForm, null);
        long onePlusId = Long.parseLong(onePlus.id());
        submit(onePlusId, direct(onePlus))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.reviewStage").value("PURCHASE_REVIEW"));
        assertThat(members(onePlusId, 1)).containsExactly(5L);
        var originalBuyer = user(5, "PURCHASE");
        procurement.review(
                originalBuyer, onePlusId, new PolicyReviewRequest(2, 1, "APPROVE", null));

        var stacked = policies.create(OWNER, onePlusForm, null);
        long stackedId = Long.parseLong(stacked.id());
        submit(stackedId, stack(stackedId, stacked.recordVersion()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.reviewStage").value("PRODUCT_REVIEW"));
        assertThat(members(stackedId, 1)).containsExactly(3L, 5L);
        configureBuyersForBothBrands(1, "5", "7");

        var transferred =
                procurement.productReview(
                        user(3, "PRODUCT_OPS"),
                        stackedId,
                        new PolicyReviewRequest(2, 1, "APPROVE", null));
        assertThat(transferred.reviewStage()).isEqualTo("PURCHASE_REVIEW");
        assertThat(
                        jdbc.queryForList(
                                """
                        SELECT m.user_id FROM policy_review_delivery d
                        JOIN policy_review_member m ON m.id=d.recipient_key
                        WHERE d.policy_id=? AND d.version=1 AND d.action_type='CREATE_TASK'
                        """,
                                Long.class,
                                stackedId))
                .containsExactly(5L);
        var rejected =
                procurement.review(
                        originalBuyer,
                        stackedId,
                        new PolicyReviewRequest(transferred.recordVersion(), 1, "REJECT", "调整后重提"));
        submit(stackedId, stack(stackedId, rejected.recordVersion()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.submissionVersion").value(2));
        assertThat(members(stackedId, 1)).containsExactly(3L, 5L);
        assertThat(members(stackedId, 2)).containsExactly(3L, 7L);
    }

    @Test
    void subsidyHistoryAndEffectivePoliciesFollowCurrentPurchaseBrand() throws Exception {
        prepareTwoPurchaseBrands();
        var oppoBuyer = user(7, "PURCHASE");
        var onePlusBuyer = user(5, "PURCHASE");
        record BrandCase(
                String modelId, CurrentUserResponse buyer, CurrentUserResponse otherBuyer) {}
        for (var brand :
                List.of(
                        new BrandCase("1", oppoBuyer, onePlusBuyer),
                        new BrandCase("2", onePlusBuyer, oppoBuyer))) {
            var modelId = brand.modelId();
            var draft =
                    policies.create(
                            OWNER,
                            form("2099-05", new Target(modelId, "12GB", "256GB", modelId)),
                            null);
            long id = Long.parseLong(draft.id());
            policies.submit(OWNER, id, direct(draft));
            var buyer = brand.buyer();
            procurement.review(buyer, id, new PolicyReviewRequest(2, 1, "APPROVE", null));
            for (var reader : List.of(BUYER, buyer)) {
                mvc.perform(subsidyTimelineRequest(modelId).session(session(reader)))
                        .andExpect(status().isOk())
                        .andExpect(
                                jsonPath("$.tracks[0].policies[*].policyId", contains(draft.id())));
                mvc.perform(effectiveSubsidyRequest(modelId, "BILLION").session(session(reader)))
                        .andExpect(status().isOk())
                        .andExpect(jsonPath("$.policies[0].winner.id").value(draft.id()));
            }
            var otherBuyer = session(brand.otherBuyer());
            for (var request :
                    List.of(
                            subsidyTimelineRequest(modelId),
                            effectiveSubsidyRequest(modelId, "RETAIL"),
                            effectiveSubsidyRequest(modelId, "BILLION"))) {
                mvc.perform(request.session(otherBuyer))
                        .andExpect(status().isForbidden())
                        .andExpect(jsonPath("$.code").value("POLICY_SUBSIDY_BRAND_FORBIDDEN"));
            }
        }

        com.company.policy.ReviewAccounts.grant(jdbc, 7, "company", "OPERATIONS");
        jdbc.update(
                "INSERT INTO user_platform_assignment(tenant_key,perspective,platform_code,user_id,member_kind) VALUES ('company','BILLION','PDD',7,'MEMBER')");
        var buyerSession = session(oppoBuyer);
        mvc.perform(
                        subsidyTimelineRequest("/api/policies/subsidy-timeline", "2")
                                .session(buyerSession))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value("POLICY_SUBSIDY_BRAND_FORBIDDEN"));

        configureBuyersForBothBrands(1, "5", "7");
        mvc.perform(subsidyTimelineRequest("1").session(buyerSession))
                .andExpect(status().isForbidden());
        mvc.perform(subsidyTimelineRequest("2").session(buyerSession))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.tracks.length()").value(1));
        write(
                        BUYER,
                        put("/api/admin/policy-review-settings"),
                        new PolicyReviewSettingsUpdate(2, List.of()))
                .andExpect(status().isOk());
        mvc.perform(subsidyTimelineRequest("2").session(buyerSession))
                .andExpect(status().isForbidden());
    }

    @Test
    void approvedGroupEditReachesBothModelSubsidyPagesForOnlyItsAssignedPlatform()
            throws Exception {
        var approved =
                approveTwoColorRetailPolicy(
                        "2099-05-03T00:00:00+08:00", "2099-05-05T00:00:00+08:00");
        long id = Long.parseLong(approved.id());
        String management = "/api/admin/policies/subsidy-timeline";
        assertGroupSubsidy(management, BUYER, approved, "200");
        var amount = new PolicyAmendmentRequest.Edit("card", "jd", "fixedAmount", "220.50");
        var edit =
                new PolicyAmendmentRequest(
                        approved.recordVersion(),
                        approved.submissionVersion(),
                        List.of(amount),
                        null,
                        null,
                        null,
                        null,
                        null);
        write(
                        BUYER,
                        post("/api/admin/policies/{id}/amendments", id)
                                .header("Idempotency-Key", UUID.randomUUID().toString()),
                        edit)
                .andExpect(status().isNoContent());
        assertGroupSubsidy(management, BUYER, approved, "220.50");
        assertGroupSubsidy("/api/policies/subsidy-timeline", OWNER, approved, "220.50");
    }

    private Review approveTwoColorRetailPolicy(String start, String end) {
        configure();
        insertBlackGoods();
        jdbc.update(
                """
INSERT INTO user_platform_assignment(tenant_key,perspective,platform_code,user_id,member_kind)
VALUES ('company','RETAIL','JD',1,'SUBMITTER'),('company','RETAIL','PDD',1,'SUBMITTER')
""");
        var card =
                new Card(
                        "card",
                        "COMMON",
                        true,
                        List.of(
                                new Target("1", "12GB", "256GB", "1"),
                                new Target("1", "12GB", "256GB", "2")),
                        List.of(
                                new SubsidyPlan("jd", "FIXED", "200", null, null, null),
                                new SubsidyPlan("pdd", "FIXED", "80", null, null, null)),
                        List.of(
                                new PlatformAssignment("JD", "jd", null),
                                new PlatformAssignment("PDD", "pdd", null)));
        var form =
                new PolicyDraftRequest(
                        null,
                        "RETAIL",
                        List.of("JD", "PDD"),
                        "SALES",
                        List.of("NATIONAL_SUB"),
                        false,
                        false,
                        start,
                        end,
                        null,
                        List.of(),
                        new GoodsForm(List.of(card)));
        var draft = policies.create(OWNER, form, null);
        long id = Long.parseLong(draft.id());
        var filed = policies.submit(OWNER, id, direct(draft));
        return procurement.review(
                BUYER, id, new PolicyReviewRequest(filed.recordVersion(), 1, "APPROVE", null));
    }

    private void assertGroupSubsidy(
            String path, CurrentUserResponse reader, Review approved, String jdAmount)
            throws Exception {
        var result =
                mvc.perform(subsidyTimelineRequest(path, "1").session(session(reader)))
                        .andExpect(status().isOk())
                        .andReturn()
                        .getResponse();
        var timeline = json.readValue(result.getContentAsByteArray(), PolicySubsidyTimeline.class);
        assertThat(timeline.configurationGoodsCount()).isEqualTo(2);
        assertThat(timeline.tracks())
                .extracting(PolicySubsidyTimeline.Track::platformCode)
                .containsExactlyInAnyOrder("JD", "PDD");
        for (var track : timeline.tracks()) {
            assertThat(track.goodsIds()).containsExactlyInAnyOrder("1", "2");
            assertThat(track.policies()).hasSize(1);
            var row = track.policies().get(0);
            assertThat(row.policyId()).isEqualTo(approved.id());
            assertThat(track.plannedSegments())
                    .singleElement()
                    .satisfies(
                            segment ->
                                    assertThat(segment.adoptedAuditLogIds())
                                            .containsExactly(row.auditLogId()));
            assertThat(row.selections())
                    .singleElement()
                    .satisfies(
                            selection -> {
                                assertThat(selection.wholeConfigurationGoodsCount()).isEqualTo(2);
                                assertThat(selection.products())
                                        .extracting(product -> product.colorName())
                                        .containsExactlyInAnyOrder("白色", "黑色");
                                assertThat(new BigDecimal(selection.subsidy().fixedAmount()))
                                        .isEqualByComparingTo(
                                                "JD".equals(track.platformCode())
                                                        ? jdAmount
                                                        : "80");
                            });
        }
    }

    private MockHttpServletRequestBuilder subsidyTimelineRequest(String model) {
        return subsidyTimelineRequest("/api/admin/policies/subsidy-timeline", model);
    }

    private MockHttpServletRequestBuilder subsidyTimelineRequest(String path, String model) {
        return get(path)
                .param("spuId", model)
                .param("ram", "12GB")
                .param("rom", "256GB")
                .param("dateFrom", "2099-05-01")
                .param("dateTo", "2099-05-10");
    }

    private MockHttpServletRequestBuilder effectiveSubsidyRequest(String goodsId, String channel) {
        return get("/api/admin/policies/effective")
                .param("goodsId", goodsId)
                .param("perspective", channel)
                .param("platformCode", "PDD")
                .param("at", "2099-05-05T12:00:00+08:00");
    }

    private void configureBuyersForBothBrands(int version, String oppoBuyer, String onePlusBuyer)
            throws Exception {
        var oppo =
                new PolicyReviewSettingsUpdate.Brand(
                        "1",
                        "BY_SERIES",
                        oppoBuyer,
                        null,
                        List.of(new PolicyReviewSettingsUpdate.Series("1", "2")));
        var onePlus =
                new PolicyReviewSettingsUpdate.Brand(
                        "2",
                        "BY_SERIES",
                        onePlusBuyer,
                        null,
                        List.of(new PolicyReviewSettingsUpdate.Series("2", "3")));
        write(
                        BUYER,
                        put("/api/admin/policy-review-settings"),
                        new PolicyReviewSettingsUpdate(version, List.of(oppo, onePlus)))
                .andExpect(status().isOk());
    }

    @Test
    void initialAndReplacementRoundsFreezeCurrentSettingsAndRegisterOnlyCurrentTasks()
            throws Exception {
        configure();
        var original = draft();
        long first = Long.parseLong(original.id());
        assertThat(actions(first, 1)).isEmpty();
        submit(first, direct(original))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.reviewStage").value("PURCHASE_REVIEW"));
        assertThat(actions(first, 1)).containsExactly("CREATE_TASK", "SEND_CARD");
        assertThat(members(first, 1)).containsExactly(4L);
        assertThat(
                        jdbc.queryForList(
                                """
                SELECT m.user_id FROM policy_review_delivery d JOIN policy_review_member m ON d.recipient_key=m.id
                WHERE d.policy_id=? AND d.action_type='SEND_CARD' ORDER BY m.user_id
                """,
                                Long.class,
                                first))
                .containsExactly(4L);
        procurement.review(BUYER, first, new PolicyReviewRequest(2, 1, "APPROVE", null));
        transactions.executeWithoutResult(
                tx ->
                        notifications.submitted(
                                "company", first, 1, false, "办结后重放", LocalDateTime.now()));
        assertThat(actions(first, 1))
                .containsExactly("CLOSE_TASK", "CREATE_TASK", "GROUP_MESSAGE", "SEND_CARD");
        var extra = draft();
        long id = Long.parseLong(extra.id());
        submit(id, stack(id, extra.recordVersion()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.reviewStage").value("PRODUCT_REVIEW"));
        assertThat(
                        jdbc.queryForObject(
                                "SELECT stage FROM policy_review_round WHERE policy_id=?",
                                String.class,
                                id))
                .isEqualTo("PRODUCT_REVIEW");
        assertThat(members(id, 1)).containsExactly(2L, 4L);
        assertThat(actions(id, 1)).containsExactly("SEND_CARD");
        assertThat(
                        jdbc.queryForList(
                                "SELECT m.user_id FROM policy_review_delivery d JOIN policy_review_member m ON d.recipient_key=m.id WHERE d.policy_id=? ORDER BY m.user_id",
                                Long.class,
                                id))
                .containsExactly(2L);
        var payload =
                json.readTree(
                        jdbc.queryForObject(
                                "SELECT payload_json FROM policy_review_delivery WHERE policy_id=? AND action_type='SEND_CARD' ORDER BY id LIMIT 1",
                                String.class,
                                id));
        assertThat(payload.get("userId").asLong()).isEqualTo(2);
        assertThat(payload.get("summary").asText()).contains("叠加");
        transactions.executeWithoutResult(
                tx -> notifications.submitted("company", id, 1, true, "重放", LocalDateTime.now()));
        assertThat(actions(id, 1)).hasSize(1);
        assertThat(
                        jdbc.queryForObject(
                                "SELECT payload_json FROM policy_review_delivery WHERE policy_id=? AND action_type='SEND_CARD' ORDER BY id LIMIT 1",
                                String.class,
                                id))
                .doesNotContain("重放");
        jdbc.update("UPDATE policy_review_settings SET version=2 WHERE tenant_key='company'");
        jdbc.update("UPDATE policy_review_series_owner SET product_user_id=6 WHERE series_id=1");
        assertThat(members(id, 1)).containsExactly(2L, 4L);
        assertThat(
                        jdbc.queryForObject(
                                "SELECT settings_version FROM policy_review_round WHERE policy_id=?",
                                Integer.class,
                                id))
                .isOne();
        assertThatThrownBy(
                        () ->
                                procurement.review(
                                        BUYER, id, new PolicyReviewRequest(2, 1, "REJECT", "越级")))
                .isInstanceOf(ApiException.class);
    }

    @Test
    void rejectedStackIsResubmittedWithLatestMembersAndApprovedByTwoDistinctSigners()
            throws Exception {
        configureViaApi(0, List.of("2", "3"));
        var base = draftViaApi();
        long baseId = Long.parseLong(base.id());
        submit(baseId, direct(base)).andExpect(status().isOk());
        String purchase = "/api/admin/policies/{id}/review";
        postAs(BUYER, purchase, baseId, new PolicyReviewRequest(2, 1, "APPROVE", null))
                .andExpect(status().isOk());
        var extra = draftViaApi();
        long id = Long.parseLong(extra.id());
        assertThat(queries.detail(OWNER, id).reviewProgress()).isNull();
        submit(id, stack(id, 1)).andExpect(status().isOk());
        var originalReviewer = user(2, "PRODUCT_OPS");
        mvc.perform(
                        get("/api/policy-reviews/{id}", id)
                                .param("submissionVersion", "1")
                                .session(session(originalReviewer)))
                .andExpect(status().isNotFound());
        var firstRound =
                round(BUYER, id, 1)
                        .andExpect(jsonPath("$.submittedAt").isString())
                        .andExpect(jsonPath("$.applicantName").isString())
                        .andExpect(jsonPath("$.requiresProductReview").value(true))
                        .andExpect(jsonPath("$.changeSummary.triggerSegments").value(1))
                        .andExpect(jsonPath("$.changes[0].kind").value("STACK"))
                        .andExpect(jsonPath("$.changes[0].before[0].policyId").value(base.id()))
                        .andExpect(jsonPath("$.changes[0].added[0].policyId").value(extra.id()))
                        .andExpect(jsonPath("$.allowedActions").isEmpty())
                        .andReturn()
                        .getResponse()
                        .getContentAsByteArray();
        round(BUYER, id, 1).andExpect(jsonPath("$.allowedActions").isEmpty());
        mvc.perform(
                        get("/api/admin/policies")
                                .param("reviewStage", "PRODUCT_REVIEW")
                                .session(session(BUYER)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.total").value(1))
                .andExpect(jsonPath("$.counts.PENDING").value(1))
                .andExpect(jsonPath("$.items[0].reviewStage").value("PRODUCT_REVIEW"))
                .andExpect(jsonPath("$.items[0].reviewable").value(false));
        mvc.perform(get("/api/policies/mine").param("status", "PENDING").session(session(OWNER)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.items[0].reviewStage").value("PRODUCT_REVIEW"));
        assertThat(
                        procurement
                                .productReview(
                                        originalReviewer,
                                        id,
                                        new PolicyReviewRequest(2, 1, "REJECT", "请复核叠加范围"))
                                .status())
                .isEqualTo("REJECTED");
        assertThat(revisionStatus(id)).isEqualTo("ACTIVE");
        mvc.perform(get("/api/policies/{id}/audit-logs", id).session(session(OWNER)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.items[0].submissionVersion").value(1))
                .andExpect(jsonPath("$.items[0].rejectedAtStage").value("PRODUCT_REVIEW"))
                .andExpect(jsonPath("$.items[0].auditComment").value("请复核叠加范围"));
        configureViaApi(1, List.of("3", "6"));
        var resubmission = policies.preview(OWNER, id, 3);
        assertThat(resubmission.restoredDecisions())
                .extracting(Choice::choice)
                .containsExactly("SELECT");
        submit(
                        id,
                        new Submission(
                                3,
                                resubmission.confirmationToken(),
                                resubmission.restoredDecisions(),
                                List.of()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.policyCode").value(extra.policyCode()))
                .andExpect(jsonPath("$.submissionVersion").value(2))
                .andExpect(jsonPath("$.reviewStage").value("PRODUCT_REVIEW"));
        assertThat(revisionStatus(id)).isEqualTo("HANDLED");
        assertThat(members(id, 2)).containsExactly(3L, 4L);
        var logs = queries.auditLogs(OWNER, id, 1, 20).items();
        var firstLog =
                logs.stream().filter(log -> log.submissionVersion() == 1).findFirst().orElseThrow();
        var oldProgress =
                queries.auditDetail(OWNER, id, Long.parseLong(firstLog.id())).reviewProgress();
        assertThat(oldProgress.submissionVersion()).isOne();
        assertThat(oldProgress.submittedAt()).isEqualTo(firstLog.submittedAt());
        assertThat(oldProgress.rejectedAtStage()).isEqualTo("PRODUCT_REVIEW");
        assertThat(oldProgress.productReviewers())
                .singleElement()
                .satisfies(
                        member -> {
                            assertThat(member.userId()).isEqualTo("2");
                            assertThat(member.reason()).isEqualTo("请复核叠加范围");
                            assertThat(member.decidedAt()).isNotBlank();
                        });
        var historical =
                round(originalReviewer, id, 1)
                        .andExpect(jsonPath("$.currentSubmissionVersion").value(1))
                        .andExpect(jsonPath("$.recordVersion").doesNotExist())
                        .andExpect(jsonPath("$.rejectedAtStage").value("PRODUCT_REVIEW"))
                        .andExpect(jsonPath("$.allowedActions").isEmpty())
                        .andReturn()
                        .getResponse()
                        .getContentAsByteArray();
        assertThat(json.readTree(historical).get("changes"))
                .isEqualTo(json.readTree(firstRound).get("changes"));
        assertThatThrownBy(
                        () ->
                                procurement.productReview(
                                        originalReviewer,
                                        id,
                                        new PolicyReviewRequest(2, 1, "APPROVE", null)))
                .isInstanceOfSatisfying(
                        ApiException.class, e -> assertThat(e.getStatus().value()).isEqualTo(409));
        var transferred =
                procurement.productReview(
                        user(3, "PRODUCT_OPS"), id, new PolicyReviewRequest(4, 2, "APPROVE", null));
        assertThat(transferred.status()).isEqualTo("PENDING");
        assertThat(transferred.reviewStage()).isEqualTo("PURCHASE_REVIEW");
        assertThat(transferred.recordVersion()).isEqualTo(5);
        round(BUYER, id, 2)
                .andExpect(jsonPath("$.allowedActions").value(contains("APPROVE", "REJECT")));
        mvc.perform(
                        get("/api/admin/policies")
                                .param("reviewStage", "PURCHASE_REVIEW")
                                .session(session(BUYER)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.total").value(1))
                .andExpect(jsonPath("$.items[0].submissionVersion").value(2))
                .andExpect(jsonPath("$.items[0].productReviewerName").value("同名"))
                .andExpect(jsonPath("$.items[0].productReviewedAt").isString())
                .andExpect(jsonPath("$.items[0].reviewable").value(true));
        mvc.perform(get("/api/policies/{id}", id).session(session(OWNER)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.reviewProgress.submissionVersion").value(2))
                .andExpect(jsonPath("$.reviewProgress.reviewStage").value("PURCHASE_REVIEW"))
                .andExpect(jsonPath("$.reviewProgress.requiresProductReview").value(true))
                .andExpect(jsonPath("$.reviewProgress.productReviewers[0].userId").value("3"))
                .andExpect(
                        jsonPath("$.reviewProgress.productReviewers[0].decision").value("APPROVE"))
                .andExpect(
                        jsonPath("$.reviewProgress.purchaseReviewers[0].memberStatus")
                                .value("ACTIVE"))
                .andExpect(jsonPath("$.reviewStage").value("PURCHASE_REVIEW"));
        postAs(BUYER, purchase, id, new PolicyReviewRequest(5, 2, "APPROVE", null))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("APPROVED"));
        round(BUYER, id, 2).andExpect(jsonPath("$.allowedActions").value(contains("CANCEL")));
        var finalProgress = queries.detail(OWNER, id).reviewProgress();
        assertThat(finalProgress.status()).isEqualTo("APPROVED");
        assertThat(finalProgress.purchaseReviewers())
                .singleElement()
                .satisfies(
                        member -> {
                            assertThat(member.userId()).isEqualTo("4");
                            assertThat(member.decision()).isEqualTo("APPROVE");
                            assertThat(member.decidedAt()).isNotBlank();
                        });
        assertThat(
                        jdbc.queryForList(
                                """
                SELECT m.user_id FROM policy_review_decision d JOIN policy_review_member m ON d.member_id=m.id
                WHERE d.policy_id=? ORDER BY d.version, d.group_code
                """,
                                Long.class,
                                id))
                .containsExactly(2L, 3L, 4L);
        assertThat(
                        jdbc.queryForList(
                                """
                SELECT audit_status FROM policy_audit_log WHERE policy_id=? ORDER BY version
                """,
                                String.class,
                                id))
                .containsExactly("REJECTED", "APPROVED");
    }

    @ParameterizedTest
    @ValueSource(booleans = {true, false})
    void selectingOneOfTwoPoliciesGoesDirectlyToProcurement(boolean keepOriginal) throws Exception {
        configure();
        var original = draft();
        long originalId = Long.parseLong(original.id());
        submit(originalId, direct(original))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.reviewStage").value("PURCHASE_REVIEW"));
        procurement.review(BUYER, originalId, new PolicyReviewRequest(2, 1, "APPROVE", null));
        var extra = draft();
        long id = Long.parseLong(extra.id());
        var preview = policies.preview(OWNER, id, extra.recordVersion());
        var scope = preview.applicability().scopes().get(0);
        var segment = scope.segments().get(0);
        String selected = keepOriginal ? original.id() : extra.id();
        var choice = new Choice(scope.scope(), segment.through(), "CHOOSE_ONE", selected, null);
        submit(
                        id,
                        new Submission(
                                extra.recordVersion(),
                                preview.confirmationToken(),
                                List.of(choice),
                                List.of()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.reviewStage").value("PURCHASE_REVIEW"));
        assertThat(members(id, 1)).containsExactly(4L);
        assertThat(actions(id, 1)).containsExactly("CREATE_TASK", "SEND_CARD");
        round(BUYER, id, 1)
                .andExpect(jsonPath("$.changeSummary.requiresProductReview").value(false))
                .andExpect(jsonPath("$.changeSummary.triggerSegments").value(0))
                .andExpect(
                        jsonPath("$.changes[0].kind")
                                .value(keepOriginal ? "UNCHANGED" : "REPLACEMENT"))
                .andExpect(
                        jsonPath("$.changes[0].before[*].policyId").value(contains(original.id())))
                .andExpect(jsonPath("$.changes[0].after[*].policyId").value(contains(selected)))
                .andExpect(
                        jsonPath("$.changes[0].candidates[*].policyId")
                                .value(containsInAnyOrder(original.id(), extra.id())))
                .andExpect(jsonPath("$.allowedActions").value(contains("APPROVE", "REJECT")));
        var rejected =
                procurement.review(BUYER, id, new PolicyReviewRequest(2, 1, "REJECT", "检查商品"));
        mvc.perform(
                        get("/api/policies/{id}/submission-preview", id)
                                .param("recordVersion", Integer.toString(rejected.recordVersion()))
                                .session(session(OWNER)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.restoredDecisions.length()").value(1))
                .andExpect(jsonPath("$.restoredDecisions[0].choice").value("SELECT"))
                .andExpect(
                        jsonPath("$.restoredDecisions[0].selectedPolicyIds")
                                .value(contains(selected)));
    }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void billionAllocatesWhiteWithoutChangingBlackAndRestoresTheGroupAfterExpiry(boolean stackBoth)
            throws Exception {
        configure();
        insertBlackGoods();
        var white = new Target("1", "12GB", "256GB", "1");
        var black = new Target("1", "12GB", "256GB", "2");
        var group =
                new Card(
                        "group",
                        "COMMON",
                        true,
                        List.of(white, black),
                        List.of(new SubsidyPlan("p", "FIXED", "120.00", null, null, null)),
                        List.of(new PlatformAssignment("PDD", "p", null)));
        var single =
                new Card(
                        "single",
                        "SPECIFIED",
                        true,
                        List.of(white),
                        List.of(new SubsidyPlan("p", "FIXED", "150.00", null, null, null)),
                        List.of(new PlatformAssignment("PDD", "p", 1)));
        var a =
                policies.create(
                        OWNER, billionForm("2099-05-01", "2099-05-10", List.of(group)), null);
        long aId = Long.parseLong(a.id());
        submit(aId, direct(a)).andExpect(status().isOk());
        procurement.review(BUYER, aId, new PolicyReviewRequest(2, 1, "APPROVE", null));
        var b =
                policies.create(
                        OWNER, billionForm("2099-05-03", "2099-05-08", List.of(single)), null);
        long bId = Long.parseLong(b.id());
        var preview = policies.preview(OWNER, bId, b.recordVersion());
        assertThat(preview.applicability().scopes()).hasSize(1);
        var match = preview.applicability().scopes().get(0);
        assertThat(match.scope())
                .isEqualTo(
                        com.company.policy.vo.PolicyApplicability.Scope.forGoods(
                                "BILLION", "PDD", 1L));
        var selected = stackBoth ? List.of(a.id(), b.id()) : List.of(b.id());
        var choice =
                new Choice(
                        match.scope(), match.segments().get(0).through(), "SELECT", null, selected);
        var forged =
                new Choice(
                        com.company.policy.vo.PolicyApplicability.Scope.forGoods(
                                "BILLION", "PDD", 2L),
                        choice.through(),
                        "SELECT",
                        null,
                        selected);
        submit(bId, new Submission(1, preview.confirmationToken(), List.of(forged), List.of()))
                .andExpect(status().isConflict());
        submit(bId, new Submission(1, preview.confirmationToken(), List.of(choice), List.of()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.reviewStage").value("PURCHASE_REVIEW"));
        procurement.review(BUYER, bId, new PolicyReviewRequest(2, 1, "APPROVE", null));
        var excluded =
                jdbc.queryForList(
                        "SELECT 商品名称,品牌,系列,型号,补贴方式,补贴上限元 FROM "
                                + FINANCE
                                + " WHERE 政策编号=? AND 适用范围='通用排除'",
                        a.policyCode());
        if (stackBoth) {
            assertThat(excluded).isEmpty();
        } else {
            assertThat(excluded)
                    .singleElement()
                    .satisfies(
                            row ->
                                    assertThat(row)
                                            .containsEntry("商品名称", "Reno 白色")
                                            .containsEntry("品牌", "OPPO")
                                            .containsEntry("系列", "Reno")
                                            .containsEntry("型号", "Reno")
                                            .containsEntry("补贴方式", null)
                                            .containsEntry("补贴上限元", null));
        }
        mvc.perform(effectiveSubsidyRequest("2", "BILLION").session(session(BUYER)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.policies[*].winner.id").value(contains(a.id())))
                .andExpect(
                        jsonPath("$.policies[*].selections[*].subsidy.fixedAmount")
                                .value(contains("120.00")));
        mvc.perform(effectiveSubsidyRequest("1", "BILLION").session(session(BUYER)))
                .andExpect(status().isOk())
                .andExpect(
                        jsonPath("$.policies[*].winner.id")
                                .value(containsInAnyOrder(selected.toArray(String[]::new))))
                .andExpect(
                        jsonPath("$.policies[*].selections[*].subsidy.fixedAmount")
                                .value(
                                        stackBoth
                                                ? containsInAnyOrder("120.00", "150.00")
                                                : containsInAnyOrder("150.00")));
        assertThat(effectiveBillionPolicyIds("2099-05-09T00:00:00+08:00")).containsExactly(a.id());
        jdbc.update(
                """
                INSERT INTO goods(id,brand_id,series_id,spu_id,goods_name,ram,rom,color_id,status)
                VALUES (3,1,1,1,'Reno 白色另一 SKU','12GB','256GB',1,1)
                """);
        mvc.perform(effectiveSubsidyRequest("3", "BILLION").session(session(BUYER)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.policies").isEmpty());
        mvc.perform(
                        subsidyTimelineRequest("1")
                                .param("platformCode", "PDD")
                                .session(session(BUYER)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.tracks[*].goodsIds[*]").value(containsInAnyOrder("1", "2")));
    }

    private void insertBlackGoods() {
        jdbc.update("INSERT INTO color_dict(id,color_name) VALUES (2,'黑色')");
        jdbc.update(
                """
                INSERT INTO goods(id,brand_id,series_id,spu_id,goods_name,policy_name,ram,rom,color_id,status)
                VALUES (2,1,1,1,'Reno 黑色','Reno 12+256','12GB','256GB',2,1)
                """);
    }

    @Test
    void approvingIdenticallyNamedGoodsKeepsOneDetailForEachModel() throws Exception {
        configure();
        jdbc.update("INSERT INTO spu(id,brand_id,series_id,name) VALUES (2,1,1,'Reno Pro')");
        jdbc.update(
                """
                INSERT INTO goods(id,brand_id,series_id,spu_id,goods_name,policy_name,ram,rom,color_id,status)
                SELECT 2,brand_id,series_id,2,goods_name,policy_name,ram,rom,color_id,status FROM goods WHERE id=1
                """);
        var form =
                specifiedGoods(
                        "2099-05-01",
                        "2099-05-10",
                        new Target("1", "12GB", "256GB", "1"),
                        new Target("2", "12GB", "256GB", "2"));
        var draft = policies.create(OWNER, form, null);
        long id = Long.parseLong(draft.id());
        submit(id, direct(draft)).andExpect(status().isOk());
        postAs(
                        BUYER,
                        "/api/admin/policies/{id}/review",
                        id,
                        new PolicyReviewRequest(2, 1, "APPROVE", null))
                .andExpect(status().isOk());
        var rows =
                jdbc.queryForList(
                        "SELECT 品牌,系列,型号,政策名,商品名称,适用范围 FROM "
                                + FINANCE
                                + " WHERE 政策编号=? ORDER BY 型号",
                        draft.policyCode());
        assertThat(rows)
                .allSatisfy(
                        row ->
                                assertThat(row)
                                        .containsEntry("品牌", "OPPO")
                                        .containsEntry("系列", "Reno")
                                        .containsEntry("政策名", "Reno 12+256")
                                        .containsEntry("商品名称", "Reno 白色")
                                        .containsEntry("适用范围", "指定商品"))
                .extracting(row -> row.get("型号"))
                .containsExactly("Reno", "Reno Pro");
    }

    @Test
    void billionSubsetSurvivesResubmissionAndControlsReviewAndEffectivePolicies() throws Exception {
        configure();
        var original = draft();
        long originalId = Long.parseLong(original.id());
        submit(originalId, direct(original)).andExpect(status().isOk());
        procurement.review(BUYER, originalId, new PolicyReviewRequest(2, 1, "APPROVE", null));
        var second = approveOverlappingPolicy(original, false);
        var otherGoods = addSecondSkuWithSameSpecificationsAndColor();
        var extra =
                policies.create(
                        OWNER,
                        specifiedGoods(
                                "2099-05-03", "2099-05-08", new Target("1", "12GB", "256GB", "1")),
                        null);
        long id = Long.parseLong(extra.id());
        var preview = policies.preview(OWNER, id, extra.recordVersion());
        var scope = preview.applicability().scopes().get(0);
        var segment = scope.segments().get(0);
        assertThat(segment.eligiblePolicyIds())
                .containsExactlyInAnyOrder(original.id(), second.id(), extra.id());

        for (var invalid :
                List.of(
                        List.<String>of(),
                        List.of(original.id(), original.id()),
                        List.of("999999"))) {
            var choice = new Choice(scope.scope(), segment.through(), "SELECT", null, invalid);
            submit(id, new Submission(1, preview.confirmationToken(), List.of(choice), List.of()))
                    .andExpect(status().isConflict())
                    .andExpect(jsonPath("$.code").value("POLICY_CONFIRMATION_REQUIRED"));
        }

        var selected = List.of(original.id(), second.id());
        var choice = new Choice(scope.scope(), segment.through(), "SELECT", null, selected);
        submit(id, new Submission(1, preview.confirmationToken(), List.of(choice), List.of()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.reviewStage").value("PRODUCT_REVIEW"));
        var reviewer = user(2, "PRODUCT_OPS");
        var rejected =
                procurement.productReview(
                        reviewer, id, new PolicyReviewRequest(2, 1, "REJECT", "核对叠加名单"));
        var again = policies.preview(OWNER, id, rejected.recordVersion());
        assertThat(again.restoredDecisions())
                .singleElement()
                .satisfies(
                        restored -> {
                            assertThat(restored.choice()).isEqualTo("SELECT");
                            assertThat(restored.selectedPolicyIds())
                                    .containsExactlyInAnyOrderElementsOf(selected);
                        });
        submit(
                        id,
                        new Submission(
                                rejected.recordVersion(),
                                again.confirmationToken(),
                                again.restoredDecisions(),
                                List.of()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.reviewStage").value("PRODUCT_REVIEW"));
        round(BUYER, id, 2)
                .andExpect(
                        jsonPath("$.changes[0].after[*].policyId")
                                .value(containsInAnyOrder(original.id(), second.id())))
                .andExpect(
                        jsonPath("$.changes[0].candidates[*].policyId")
                                .value(containsInAnyOrder(original.id(), second.id(), extra.id())));
        var reviewed =
                procurement.productReview(
                        reviewer, id, new PolicyReviewRequest(4, 2, "APPROVE", null));
        procurement.review(
                BUYER, id, new PolicyReviewRequest(reviewed.recordVersion(), 2, "APPROVE", null));

        mvc.perform(
                        get("/api/policy-reviews/my-product-decisions")
                                .param("pageSize", "1")
                                .session(session(reviewer)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.total").value(2))
                .andExpect(jsonPath("$.items.length()").value(1))
                .andExpect(jsonPath("$.items[0].policyId").value(extra.id()))
                .andExpect(
                        jsonPath("$.items[0].decisions[*].submissionVersion").value(contains(2, 1)))
                .andExpect(
                        jsonPath("$.items[0].decisions[*].decision")
                                .value(contains("APPROVE", "REJECT")))
                .andExpect(jsonPath("$.items[0].decisions[1].reason").value("核对叠加名单"));
        mvc.perform(
                        get("/api/policy-reviews/my-product-decisions")
                                .param("page", "2")
                                .param("pageSize", "1")
                                .session(session(reviewer)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.items.length()").value(1))
                .andExpect(jsonPath("$.items[0].policyId").value(second.id()));
        round(reviewer, id, 1)
                .andExpect(jsonPath("$.productRecord.decision").value("REJECT"))
                .andExpect(jsonPath("$.productRecord.reason").value("核对叠加名单"))
                .andExpect(jsonPath("$.productRecord.decidedAt").isString())
                .andExpect(jsonPath("$.productRecord.evidence.groups[0].decision").value("继续叠加执行"))
                .andExpect(
                        jsonPath("$.productRecord.evidence.groups[0].includesApplication")
                                .value(false));
        round(reviewer, id, 2)
                .andExpect(jsonPath("$.productRecord.decision").value("APPROVE"))
                .andExpect(jsonPath("$.productRecord.reason").doesNotExist())
                .andExpect(
                        jsonPath("$.productRecord.evidence.groups[0].policyNames")
                                .value(
                                        containsInAnyOrder(
                                                original.policyCode(), second.policyCode())));
        round(BUYER, id, 2).andExpect(jsonPath("$.productRecord").doesNotExist());

        assertThat(
                        procurement
                                .effective(BUYER, "BILLION", "PDD", 1, "2099-05-05T00:00:00+08:00")
                                .policies())
                .extracting(policy -> policy.winner().id())
                .containsExactlyInAnyOrderElementsOf(selected);
        var later =
                policies.create(
                        OWNER, specifiedGoods("2099-05-01", "2099-05-10", otherGoods), null);
        var laterPreview =
                policies.preview(OWNER, Long.parseLong(later.id()), later.recordVersion());
        assertThat(laterPreview.applicability().scopes()).isEmpty();
        assertThat(laterPreview.applicability().canDirectSubmit()).isTrue();
    }

    @Test
    void approvedDirectResubmissionOmitsThePreviousRoundsProductSigner() throws Exception {
        configure();
        var original = draft();
        long baseId = Long.parseLong(original.id());
        submit(baseId, direct(original)).andExpect(status().isOk());
        procurement.review(BUYER, baseId, new PolicyReviewRequest(2, 1, "APPROVE", null));

        var extra = draft();
        long id = Long.parseLong(extra.id());
        submit(id, stack(id, 1)).andExpect(status().isOk());
        procurement.productReview(
                user(2, "PRODUCT_OPS"), id, new PolicyReviewRequest(2, 1, "APPROVE", null));
        var rejected =
                procurement.review(BUYER, id, new PolicyReviewRequest(3, 1, "REJECT", "调整采用名单"));

        var preview = policies.preview(OWNER, id, rejected.recordVersion());
        var scope = preview.applicability().scopes().get(0);
        var choice =
                new Choice(
                        scope.scope(),
                        scope.segments().get(0).through(),
                        "CHOOSE_ONE",
                        extra.id(),
                        null);
        var direct =
                policies.submit(
                        OWNER,
                        id,
                        new Submission(
                                rejected.recordVersion(),
                                preview.confirmationToken(),
                                List.of(choice),
                                List.of()));
        assertThat(direct.reviewStage()).isEqualTo("PURCHASE_REVIEW");
        procurement.review(
                BUYER, id, new PolicyReviewRequest(direct.recordVersion(), 2, "APPROVE", null));

        var approved = deliveryAudience.approvedRound("company", id, 2);
        assertThat(approved).isNotNull();
        assertThat(approved.productReviewer()).isNull();
    }

    @Test
    void stackingJustTheSharedConfigurationRequiresConfirmationAndOpensOnlyPurchase()
            throws Exception {
        configure();
        jdbc.update("DELETE FROM policy_review_series_owner");
        var common = new Target("1", "12GB", "256GB", "1");
        var onlyOriginal = new Target("1", "12GB", "512GB", "2");
        var onlyNew = new Target("1", "16GB", "512GB", "3");
        for (var target : List.of(onlyOriginal, onlyNew)) {
            jdbc.update(
                    """
                    INSERT INTO goods(id,brand_id,series_id,spu_id,goods_name,policy_name,ram,rom,color_id,status)
                    VALUES (?,1,1,1,'Reno 白色',?,?,?,1,1)
                    """,
                    target.goodsId(),
                    "Reno " + target.ram() + "+" + target.rom(),
                    target.ram(),
                    target.rom());
        }
        var original = policies.create(OWNER, form("2099-05", common, onlyOriginal), null);
        long originalId = Long.parseLong(original.id());
        submit(originalId, direct(original)).andExpect(status().isOk());
        procurement.review(BUYER, originalId, new PolicyReviewRequest(2, 1, "APPROVE", null));
        var partial = policies.create(OWNER, form("2099-05", onlyNew, common), null);
        long id = Long.parseLong(partial.id());
        submit(id, direct(partial))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("POLICY_CONFIRMATION_REQUIRED"));
        var confirmed = stack(id, 1);
        assertThat(confirmed.decisions()).hasSize(1);
        submit(id, confirmed)
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.reviewStage").value("PURCHASE_REVIEW"));
        assertThat(members(id, 1)).containsExactly(4L);
        assertThat(actions(id, 1)).containsExactly("CREATE_TASK", "SEND_CARD");
        round(BUYER, id, 1)
                .andExpect(jsonPath("$.changeSummary.requiresProductReview").value(false))
                .andExpect(jsonPath("$.changeSummary.triggerSegments").value(0))
                .andExpect(
                        jsonPath("$.snapshot.consent.decisions[0].selectedPolicyIds")
                                .value(containsInAnyOrder(original.id(), partial.id())));
    }

    @ParameterizedTest
    @ValueSource(booleans = {true, false})
    void fourSuccessiveStackedPoliciesCompareEverySelectedGoodsId(boolean identicalFourth)
            throws Exception {
        configure();
        var originalGood = new Target("1", "12GB", "256GB", "1");
        var extraSku = addSecondSkuWithSameSpecificationsAndColor();
        var adoptedIds = new ArrayList<String>();
        for (int count = 1; count <= 4; count++) {
            var request =
                    count == 4 && !identicalFourth
                            ? specifiedGoods("2099-05-01", "2099-05-10", originalGood, extraSku)
                            : specifiedGoods("2099-05-01", "2099-05-10", originalGood);
            var proposal = policies.create(OWNER, request, null);
            long id = Long.parseLong(proposal.id());
            adoptedIds.add(proposal.id());
            boolean needsReview = count > 1 && (count != 4 || identicalFourth);
            submit(id, count == 1 ? direct(proposal) : stack(id, 1))
                    .andExpect(status().isOk())
                    .andExpect(
                            jsonPath("$.reviewStage")
                                    .value(needsReview ? "PRODUCT_REVIEW" : "PURCHASE_REVIEW"));
            if (count > 1) {
                round(BUYER, id, 1)
                        .andExpect(
                                jsonPath("$.changes[0].after[*].policyId")
                                        .value(
                                                containsInAnyOrder(
                                                        adoptedIds.toArray(String[]::new))))
                        .andExpect(
                                jsonPath("$.changeSummary.requiresProductReview")
                                        .value(needsReview));
            }
            if (needsReview) {
                assertThat(actions(id, 1)).containsExactly("SEND_CARD");
                assertThat(members(id, 1)).containsExactly(2L, 4L);
            } else {
                assertThat(actions(id, 1)).containsExactly("CREATE_TASK", "SEND_CARD");
                assertThat(members(id, 1)).containsExactly(4L);
            }
            if (count < 4) {
                if (needsReview)
                    procurement.productReview(
                            user(2, "PRODUCT_OPS"),
                            id,
                            new PolicyReviewRequest(2, 1, "APPROVE", null));
                procurement.review(
                        BUYER,
                        id,
                        new PolicyReviewRequest(needsReview ? 3 : 2, 1, "APPROVE", null));
            }
        }
    }

    @Test
    void anIdenticalStackInOnePeriodStillNeedsReviewWhenOtherGoodsAreFiledLater() throws Exception {
        configure();
        var x = new Target("1", "12GB", "256GB", "1");
        var y = addSecondSkuWithSameSpecificationsAndColor();
        var early = policies.create(OWNER, specifiedGoods("2099-05-01", "2099-05-05", x), null);
        var later = policies.create(OWNER, specifiedGoods("2099-05-06", "2099-05-10", y), null);
        for (var source : List.of(early, later)) {
            long id = Long.parseLong(source.id());
            submit(id, direct(source)).andExpect(status().isOk());
            procurement.review(BUYER, id, new PolicyReviewRequest(2, 1, "APPROVE", null));
        }
        var next = policies.create(OWNER, specifiedGoods("2099-05-01", "2099-05-10", x), null);
        long id = Long.parseLong(next.id());
        var selected = stack(id, 1);
        assertThat(selected.decisions()).hasSize(1);
        submit(id, selected)
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.reviewStage").value("PRODUCT_REVIEW"));
        round(BUYER, id, 1)
                .andExpect(jsonPath("$.changeSummary.triggerSegments").value(1))
                .andExpect(
                        jsonPath("$.changes[0].after[*].policyId")
                                .value(containsInAnyOrder(early.id(), next.id())))
                .andExpect(jsonPath("$.changes[1].after[*].policyId").value(contains(next.id())));
        assertThat(members(id, 1)).containsExactly(2L, 4L);
        assertThat(actions(id, 1)).containsExactly("SEND_CARD");
    }

    private Target addSecondSkuWithSameSpecificationsAndColor() {
        jdbc.update(
                """
                INSERT INTO goods(id,brand_id,series_id,spu_id,goods_name,policy_name,ram,rom,color_id,status,sku_id)
                VALUES (2,1,1,1,'Reno 白色另一 SKU','Reno 12+256','12GB','256GB',1,1,'10002')
                """);
        return new Target("1", "12GB", "256GB", "2");
    }

    private Submission stack(long id, int recordVersion) throws Exception {
        var response =
                mvc.perform(
                                get("/api/policies/{id}/submission-preview", id)
                                        .session(session(OWNER))
                                        .param("recordVersion", Integer.toString(recordVersion)))
                        .andExpect(status().isOk())
                        .andReturn()
                        .getResponse();
        var preview =
                json.readValue(
                        response.getContentAsByteArray(), PolicyResponse.SubmissionPreview.class);
        var choices =
                preview.applicability().scopes().stream()
                        .flatMap(
                                scope ->
                                        scope.segments().stream()
                                                .map(
                                                        segment ->
                                                                new Choice(
                                                                        scope.scope(),
                                                                        segment.through(),
                                                                        "STACK",
                                                                        null,
                                                                        null)))
                        .toList();
        return new Submission(recordVersion, preview.confirmationToken(), choices, List.of());
    }

    @Test
    void resubmissionReadsNewBuyersAndPreservesFirstRound() {
        configure();
        var draft = draft();
        long id = Long.parseLong(draft.id());
        var pending = policies.submit(OWNER, id, direct(draft));
        procurement.review(
                BUYER, id, new PolicyReviewRequest(pending.recordVersion(), 1, "REJECT", "调整"));
        jdbc.update("UPDATE policy_review_settings SET version=2 WHERE tenant_key='company'");
        jdbc.update("UPDATE policy_review_brand_owner SET purchase_user_id=5 WHERE brand_id=1");
        jdbc.update("UPDATE user_info SET is_deleted=1 WHERE id=5");
        assertThatThrownBy(
                        () ->
                                policies.submit(
                                        OWNER, id, new Submission(3, null, List.of(), List.of())))
                .isInstanceOfSatisfying(
                        ApiException.class,
                        ex ->
                                assertThat(ex.getCode())
                                        .isEqualTo("POLICY_REVIEW_ASSIGNEES_MISSING"));
        assertThat(revisionStatus(id)).isEqualTo("ACTIVE");
        assertThat(actions(id, 2)).isEmpty();
        jdbc.update("UPDATE user_info SET is_deleted=0 WHERE id=5");
        var again = policies.submit(OWNER, id, new Submission(3, null, List.of(), List.of()));
        assertThat(again.submissionVersion()).isEqualTo(2);
        assertThat(again.policyCode()).isEqualTo(draft.policyCode());
        assertThat(again.reviewStage()).isEqualTo("PURCHASE_REVIEW");
        assertThat(members(id, 1)).containsExactly(4L);
        assertThat(revisionStatus(id)).isEqualTo("HANDLED");
        assertThat(
                        jdbc.queryForList(
                                """
                        SELECT d.action_type FROM policy_review_delivery d
                        JOIN policy_review_member m ON m.id=d.recipient_key
                        WHERE d.policy_id=? AND d.version=1 AND m.group_code='REVISION' AND m.user_id=1
                        ORDER BY d.id
                        """,
                                String.class,
                                id))
                .containsExactly("SEND_CARD", "CREATE_TASK", "CLOSE_TASK");
        assertThat(members(id, 2)).containsExactly(5L);
        assertThat(actions(id, 2)).containsExactly("CREATE_TASK", "SEND_CARD");
    }

    private String revisionStatus(long id) {
        return jdbc.queryForObject(
                """
                SELECT member_status FROM policy_review_member
                WHERE policy_id=? AND version=1 AND group_code='REVISION' AND user_id=1
                """,
                String.class,
                id);
    }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void concurrentIdenticalSubmissionsCommitOneRoundAndOneSetOfTasks(boolean afterRejection)
            throws Exception {
        configure();
        var draft = draft();
        long id = Long.parseLong(draft.id());
        String purchasePath = "/api/admin/policies/{id}/review";
        if (afterRejection) {
            submit(id, direct(draft)).andExpect(status().isOk());
            postAs(BUYER, purchasePath, id, new PolicyReviewRequest(2, 1, "REJECT", "请复核补贴"))
                    .andExpect(status().isOk());
        }
        int expectedRound = afterRejection ? 2 : 1;
        int version = queries.detail(OWNER, id).recordVersion();
        var submission = new Submission(version, null, List.of(), List.of());
        var ready = new CountDownLatch(2);
        var start = new CountDownLatch(1);
        Callable<Integer> submitOnce =
                () -> {
                    ready.countDown();
                    if (!start.await(5, TimeUnit.SECONDS))
                        throw new IllegalStateException("并发提交未开始");
                    return submit(id, submission).andReturn().getResponse().getStatus();
                };
        var pool = Executors.newFixedThreadPool(2);
        try {
            var first = pool.submit(submitOnce);
            var second = pool.submit(submitOnce);
            assertThat(ready.await(5, TimeUnit.SECONDS)).isTrue();
            start.countDown();
            assertThat(List.of(first.get(15, TimeUnit.SECONDS), second.get(15, TimeUnit.SECONDS)))
                    .containsExactlyInAnyOrder(200, 409);
        } finally {
            pool.shutdownNow();
        }
        assertThat(
                        jdbc.queryForObject(
                                "SELECT COUNT(*) FROM policy_review_round WHERE policy_id=?",
                                Integer.class,
                                id))
                .isEqualTo(expectedRound);
        assertThat(
                        jdbc.queryForObject(
                                "SELECT COUNT(*) FROM policy_audit_log WHERE policy_id=?",
                                Integer.class,
                                id))
                .isEqualTo(expectedRound);
        assertThat(actions(id, expectedRound)).containsExactly("CREATE_TASK", "SEND_CARD");
        assertThat(actions(id, expectedRound + 1)).isEmpty();

        String financeCount = "SELECT COUNT(*) FROM " + FINANCE + " WHERE 政策编号=?";
        assertThat(jdbc.queryForObject(financeCount, Integer.class, draft.policyCode())).isZero();
        var approval = new PolicyReviewRequest(version + 1, expectedRound, "APPROVE", null);
        postAs(BUYER, purchasePath, id, approval).andExpect(status().isOk());
        assertThat(jdbc.queryForObject(financeCount, Integer.class, draft.policyCode())).isOne();
    }

    @Test
    void competingBuyersApplyEachAccompanyingChangeExactlyOnce() throws Exception {
        configure();
        var purchasePath = "/api/admin/policies/{id}/review";
        var approve = new PolicyReviewRequest(2, 1, "APPROVE", null);
        for (String month : List.of("2099-05", "2099-06")) {
            var source = policies.create(OWNER, form(month), null);
            long sourceId = Long.parseLong(source.id());
            submit(sourceId, direct(source)).andExpect(status().isOk());
            postAs(BUYER, purchasePath, sourceId, approve).andExpect(status().isOk());
        }
        var parent = policies.create(OWNER, form("2099-07"), null);
        long id = Long.parseLong(parent.id());
        var options = policies.preview(OWNER, id, 1).applicability().adjustmentOptions();
        assertThat(options).hasSize(2).allMatch(option -> option.canExtend());
        var changes =
                options.stream()
                        .map(
                                option ->
                                        new EndAdjustment(
                                                option.target(),
                                                option.target().previousEnd().substring(0, 7)
                                                        + "-12T15:32:18+08:00",
                                                "随本单延长活动"))
                        .toList();
        var preview =
                policies.previewAdjusted(
                        OWNER, id, new PolicyDraftRequest.AdjustmentPreview(1, changes));
        assertThat(preview.applicability().scopes()).isEmpty();
        submit(id, new Submission(1, preview.confirmationToken(), List.of(), changes))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.reviewStage").value("PURCHASE_REVIEW"));
        round(BUYER, id, 1)
                .andExpect(jsonPath("$.changeSummary.triggerSegments").value(0))
                .andExpect(jsonPath("$.changeSummary.requiresProductReview").value(false))
                .andExpect(jsonPath("$.adjustments[*].accompanying").value(contains(true, true)));
        round(BUYER, id, 1)
                .andExpect(jsonPath("$.allowedActions").value(contains("APPROVE", "REJECT")));
        var start = new CountDownLatch(1);
        var pool = Executors.newFixedThreadPool(2);
        try {
            var attempts =
                    List.of(BUYER, BUYER).stream()
                            .map(
                                    buyer ->
                                            pool.submit(
                                                    () -> {
                                                        if (!start.await(5, TimeUnit.SECONDS))
                                                            throw new IllegalStateException(
                                                                    "并发终审未开始");
                                                        return postAs(
                                                                        buyer,
                                                                        purchasePath,
                                                                        id,
                                                                        approve)
                                                                .andReturn()
                                                                .getResponse()
                                                                .getStatus();
                                                    }))
                            .toList();
            start.countDown();
            assertThat(
                            List.of(
                                    attempts.get(0).get(15, TimeUnit.SECONDS),
                                    attempts.get(1).get(15, TimeUnit.SECONDS)))
                    .containsExactlyInAnyOrder(200, 409);
        } finally {
            pool.shutdownNow();
        }
        assertThat(
                        jdbc.queryForList(
                                """
                SELECT action_type FROM policy_review_delivery WHERE policy_id=? AND version=1
                AND event_key='PURCHASE_DECIDED' ORDER BY action_type
                """,
                                String.class,
                                id))
                .containsExactly("CLOSE_TASK", "GROUP_MESSAGE");
        assertThat(
                        jdbc.queryForList(
                                """
                SELECT decision FROM policy_review_decision WHERE policy_id=? AND version=1 AND group_code='PURCHASE'
                """,
                                String.class,
                                id))
                .containsExactly("APPROVE");
        assertThat(
                        jdbc.queryForObject(
                                "SELECT COUNT(*) FROM policy_time_change WHERE source_policy_id=?",
                                Integer.class,
                                id))
                .isEqualTo(2);
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM policy_apply", Integer.class))
                .isEqualTo(3);
        for (var change : changes) {
            long originalId = Long.parseLong(change.target().policyId());
            var timeHistory = queries.detail(OWNER, originalId).timeHistory();
            assertThat(timeHistory.currentEnd()).isEqualTo(change.endTime());
            assertThat(timeHistory.changes())
                    .singleElement()
                    .satisfies(
                            row -> {
                                assertThat(row.sourcePolicyCode()).isEqualTo(parent.policyCode());
                                assertThat(row.reason()).isEqualTo(change.reason());
                            });
        }
    }

    @Test
    void removingTheOnlyAccompanyingAdjustmentAllowsDirectProcurement() throws Exception {
        configure();
        var source = policies.create(OWNER, form("2099-05"), null);
        var originalId = Long.parseLong(source.id());
        submit(originalId, direct(source)).andExpect(status().isOk());
        procurement.review(BUYER, originalId, new PolicyReviewRequest(2, 1, "APPROVE", null));
        var parent = policies.create(OWNER, form("2099-07"), null);
        long id = Long.parseLong(parent.id());
        var option = policies.preview(OWNER, id, 1).applicability().adjustmentOptions().get(0);
        var change = new EndAdjustment(option.target(), "2099-05-09T00:00:00+08:00", "缩短旧单");
        policies.previewAdjusted(
                OWNER, id, new PolicyDraftRequest.AdjustmentPreview(1, List.of(change)));
        var cleared =
                policies.previewAdjusted(
                        OWNER, id, new PolicyDraftRequest.AdjustmentPreview(1, List.of()));
        submit(id, new Submission(1, cleared.confirmationToken(), List.of(), List.of()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.reviewStage").value("PURCHASE_REVIEW"));
        round(BUYER, id, 1)
                .andExpect(jsonPath("$.adjustments").isEmpty())
                .andExpect(jsonPath("$.changeSummary.requiresProductReview").value(false));
    }

    private ResultActions submit(long id, Submission submission) throws Exception {
        return postAs(OWNER, "/api/policies/{id}/submit", id, submission);
    }

    private ResultActions postAs(CurrentUserResponse actor, String path, long id, Object body)
            throws Exception {
        return write(actor, post(path, id), body);
    }

    private ResultActions round(CurrentUserResponse actor, long id, int version) throws Exception {
        return mvc.perform(
                        get("/api/policy-reviews/{id}", id)
                                .session(session(actor))
                                .param("submissionVersion", Integer.toString(version)))
                .andExpect(status().isOk());
    }

    private void configureViaApi(int version, List<String> product) throws Exception {
        write(
                        BUYER,
                        put("/api/admin/policy-review-settings"),
                        new PolicyReviewSettingsUpdate(
                                version,
                                List.of(
                                        new PolicyReviewSettingsUpdate.Brand(
                                                "1",
                                                "BY_SERIES",
                                                "4",
                                                null,
                                                List.of(
                                                        new PolicyReviewSettingsUpdate.Series(
                                                                "1", product.get(0)))))))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.policyChatConfigured").value(false));
    }

    private PolicyResponse draftViaApi() throws Exception {
        var response =
                write(OWNER, post("/api/policies/drafts"), form())
                        .andExpect(status().isCreated())
                        .andReturn()
                        .getResponse();
        return json.readValue(response.getContentAsByteArray(), PolicyResponse.class);
    }

    private MockHttpSession session(CurrentUserResponse actor) {
        var request = new MockHttpServletRequest();
        sessions.establish(request, new AuthSessionResponse(actor, Instant.now().plusSeconds(600)));
        return (MockHttpSession) request.getSession();
    }

    private ResultActions write(
            CurrentUserResponse actor, MockHttpServletRequestBuilder request, Object body)
            throws Exception {
        return mvc.perform(
                request.session(session(actor))
                        .header("Origin", "http://localhost:5173")
                        .header("X-Policy-Request", "1")
                        .contentType("application/json")
                        .content(json.writeValueAsBytes(body)));
    }

    @Test
    void transactionRollbackRemovesTheWholeRoundIncludingEveryNotification() {
        configure();
        var draft = draft();
        var id = Long.parseLong(draft.id());
        transactions.executeWithoutResult(
                tx -> {
                    policies.submit(OWNER, id, direct(draft));
                    assertThat(actions(id, 1)).containsExactly("CREATE_TASK", "SEND_CARD");
                    tx.setRollbackOnly();
                });
        assertDraftWithoutSubmittedRound(draft);
    }

    @Test
    void enabledWorkflowRequiresConfiguredAndEligibleProcurementBeforeSubmissionCommits() {
        var draft = draft();
        var id = Long.parseLong(draft.id());
        assertThatThrownBy(() -> policies.submit(OWNER, id, direct(draft)))
                .isInstanceOfSatisfying(
                        ApiException.class,
                        e -> assertThat(e.getCode()).isEqualTo("POLICY_REVIEW_SETTINGS_REQUIRED"));
        configure();
        com.company.policy.RbacFixture.setRole(jdbc, 4, "ADMIN");
        assertThatThrownBy(() -> policies.submit(OWNER, id, direct(draft)))
                .isInstanceOfSatisfying(
                        ApiException.class,
                        e -> assertThat(e.getCode()).isEqualTo("POLICY_REVIEW_ASSIGNEES_MISSING"));
        com.company.policy.ReviewAccounts.grant(jdbc, 4, "company", "PURCHASE");
        jdbc.update("UPDATE user_info SET is_deleted=1 WHERE id IN (4,5)");
        assertThatThrownBy(() -> policies.submit(OWNER, id, direct(draft)))
                .isInstanceOf(ApiException.class);
        assertDraftWithoutSubmittedRound(draft);
    }

    private void assertDraftWithoutSubmittedRound(PolicyResponse draft) {
        long id = Long.parseLong(draft.id());
        var detail = queries.detail(OWNER, id);
        assertThat(detail.status()).isEqualTo("DRAFT");
        assertThat(detail.recordVersion()).isEqualTo(draft.recordVersion());
        assertThat(detail.submissionVersion()).isZero();
        for (String table :
                List.of(
                        "policy_audit_log",
                        "policy_round_platform",
                        "policy_goods_detail",
                        "policy_review_round")) {
            assertThat(
                            jdbc.queryForList(
                                    "SELECT version FROM " + table + " WHERE policy_id=?",
                                    Integer.class,
                                    id))
                    .as(table)
                    .isEmpty();
        }
        assertThat(members(id, 1)).isEmpty();
        assertThat(actions(id, 1)).isEmpty();
    }

    @ParameterizedTest
    @CsvSource({"2099-05-09T12:34:56+08:00, 政策截止已提前", "2099-05-20T12:34:56+08:00, 政策已延期"})
    void directAdjustmentAnnouncesReasonAndKeepsRoundAccess(String end, String title)
            throws Exception {
        configure();
        var source = draft();
        long sourceId = Long.parseLong(source.id());
        submit(sourceId, direct(source)).andExpect(status().isOk());
        procurement.review(BUYER, sourceId, new PolicyReviewRequest(2, 1, "APPROVE", null));
        jdbc.update("DELETE FROM policy_review_delivery");
        var change =
                new EndAdjustment(directAdjustments.options(OWNER).get(0).target(), end, "平台活动改期");
        var changes = List.of(change);
        var preview = directAdjustments.preview(OWNER, changes);
        String key = java.util.UUID.randomUUID().toString();
        var adjustment =
                directAdjustments
                        .apply(OWNER, changes, preview.confirmationToken(), List.of(), key)
                        .get(0);
        directAdjustments.apply(OWNER, changes, preview.confirmationToken(), List.of(), key);

        feishu.setPolicyChatId("oc_testing");
        when(remote.sendGroupCard(anyString(), any(), anyList(), anyString(), any()))
                .thenAnswer(
                        call -> {
                            call.getArgument(4, Runnable.class).run();
                            return "om_time_adjustment";
                        });
        try {
            drainDeliveries();
            var card = ArgumentCaptor.forClass(JsonNode.class);
            verify(remote)
                    .sendGroupCard(
                            eq("oc_testing"),
                            card.capture(),
                            eq(List.of("open-1")),
                            anyString(),
                            any());
            verifyNoMoreInteractions(remote);
            assertThat(GroupCardText.body(card.getValue()))
                    .contains(
                            title + " · " + source.policyCode(),
                            adjustment.policyCode(),
                            "操作人：",
                            "平台活动改期",
                            "12:34:56",
                            "【基础信息】",
                            "【政策时间与详情】",
                            "【商品及补贴信息】",
                            "拼多多",
                            "固定补贴")
                    .doesNotContain("采购终审通过", "终审人：", "查看本轮政策", "#/reviews/");
            mvc.perform(
                            get("/api/policy-reviews/{id}", adjustment.id())
                                    .param("submissionVersion", "1")
                                    .session(session(OWNER)))
                    .andExpect(status().isOk())
                    .andExpect(jsonPath("$.status").value("APPROVED"))
                    .andExpect(jsonPath("$.allowedActions").isEmpty())
                    .andExpect(jsonPath("$.timeHistory.changes[0].reason").value("平台活动改期"));
            mvc.perform(
                            get("/api/policy-reviews/{id}", adjustment.id())
                                    .param("submissionVersion", "1")
                                    .session(session(user(6, "OPERATIONS", "PRODUCT_OPS"))))
                    .andExpect(status().isNotFound());
        } finally {
            feishu.setPolicyChatId("");
        }
    }

    @Test
    void successiveChangesKeepEachFrozenNoticeAndRescheduleRemindersOnOriginalPolicy()
            throws Exception {
        configure();
        var source = draft();
        long original = Long.parseLong(source.id());
        submit(original, direct(source)).andExpect(status().isOk());
        procurement.review(BUYER, original, new PolicyReviewRequest(2, 1, "APPROVE", null));
        feishu.setPolicyChatId("trial-chat");
        try {
            execution.initialize(LocalDateTime.parse("2099-05-01T00:00:00"));
            var first = changeDeadline(source, "2099-05-09T11:00:00+08:00", "首次缩短");
            var second = changeDeadline(first, "2099-05-07T11:00:00+08:00", "继续缩短");
            var last = changeDeadline(second, "2099-05-12T10:00:00+08:00", "恢复活动");
            var at = LocalDateTime.parse("2099-05-07T11:00:01");
            var changed = new ArrayList<String>();
            for (var payload : noticeBodies()) {
                var body = json.readTree(payload);
                if (body.has("changeId")) {
                    assertThat(body.path("policy").asLong()).isEqualTo(original);
                    var message = execution.message("company", body, at);
                    assertThat(message.users()).containsExactly(1L);
                    changed.add(message.text());
                }
            }
            assertThat(List.of(first.id(), second.id(), last.id()))
                    .containsExactly(source.id(), source.id(), source.id());
            assertThat(changed).hasSize(3);
            assertThat(changed)
                    .anySatisfy(
                            text ->
                                    assertThat(text)
                                            .contains(
                                                    "政策截止已提前 · " + source.policyCode(),
                                                    "原因：首次缩短",
                                                    "2099-05-09 11:00:00"));
            assertThat(changed)
                    .anySatisfy(
                            text ->
                                    assertThat(text)
                                            .contains(
                                                    "政策截止已提前 · " + source.policyCode(),
                                                    "原因：继续缩短",
                                                    "调整前政策时段（北京时间）：2099-05-01 00:00:00 至 2099-05-09 11:00:00",
                                                    "2099-05-07 11:00:00"));
            assertThat(changed)
                    .anySatisfy(
                            text ->
                                    assertThat(text)
                                            .contains(
                                                    "政策已延期 · " + source.policyCode(),
                                                    "原因：恢复活动",
                                                    "2099-05-12 10:00:00")
                                            .doesNotContain("调整前政策时段"));
            var reminderAt = LocalDateTime.parse("2099-05-11T17:00:00");
            var reminder = execution.message("company", reminder(original, reminderAt), reminderAt);
            assertThat(reminder.text()).contains(source.policyCode(), "2099-05-12 10:00:00");
            assertThat(reminder.users()).containsExactly(1L);
        } finally {
            feishu.setPolicyChatId("");
        }
    }

    @Test
    void extendingBackToTheOriginalDeadlineReactivatesCancelledReminderDates() throws Exception {
        configure();
        var source = draft();
        long id = Long.parseLong(source.id());
        submit(id, direct(source)).andExpect(status().isOk());
        procurement.review(BUYER, id, new PolicyReviewRequest(2, 1, "APPROVE", null));
        feishu.setPolicyChatId("trial-chat");
        try {
            execution.initialize(LocalDateTime.parse("2099-05-01T00:00:00"));
            var initialEnd = directAdjustments.options(OWNER).get(0).target().previousEnd();
            var eve =
                    com.company.policy.support.policy.PolicyFormValidation.time(initialEnd)
                            .toLocalDate()
                            .minusDays(1)
                            .atTime(17, 0);
            changeDeadline(source, "2099-05-06T11:00:00+08:00", "场次提前");
            assertThat(reminderStatus(id, eve)).isEqualTo("CANCELLED");
            changeDeadline(source, initialEnd, "按原日期办理");
            assertThat(reminderStatus(id, eve)).isEqualTo("PENDING");
            assertThat(execution.message("company", reminder(id, eve), eve).users())
                    .containsExactly(1L);
        } finally {
            feishu.setPolicyChatId("");
        }
    }

    private PolicyResponse changeDeadline(PolicyResponse source, String end, String reason) {
        var option =
                directAdjustments.options(OWNER).stream()
                        .filter(p -> p.target().policyId().equals(source.id()))
                        .findFirst()
                        .orElseThrow();
        var changes = List.of(new EndAdjustment(option.target(), end, reason));
        var preview = directAdjustments.preview(OWNER, changes);
        String key = java.util.UUID.randomUUID().toString();
        var result =
                directAdjustments.apply(
                        OWNER, changes, preview.confirmationToken(), List.of(), key);
        assertThat(
                        directAdjustments.apply(
                                OWNER, changes, preview.confirmationToken(), List.of(), key))
                .isEqualTo(result);
        return result.get(0);
    }

    @Test
    @Transactional
    void delayedStartUsesRetroactiveDecisionsKnownAtDeliveryForTheOriginalStart() {
        configure();
        var policy = draft();
        long id = Long.parseLong(policy.id());
        policies.submit(OWNER, id, direct(policy));
        procurement.review(BUYER, id, new PolicyReviewRequest(2, 1, "APPROVE", null));
        var start = LocalDateTime.parse("2099-05-01T00:00:00");
        var notice =
                json.createObjectNode()
                        .put("kind", "START")
                        .put("policy", id)
                        .put("version", 1)
                        .put("start", start.toString());
        assertThat(execution.message("company", notice, start).text()).contains("拼多多");

        var other =
                policies.create(
                        OWNER,
                        specifiedGoods(
                                "2099-05-01", "2099-05-02", new Target("1", "12GB", "256GB", "1")),
                        null);
        long otherId = Long.parseLong(other.id());
        var preview = policies.preview(OWNER, otherId, 1);
        var scope = preview.applicability().scopes().get(0);
        var onlyOther =
                new Choice(
                        scope.scope(),
                        scope.segments().get(0).through(),
                        "SELECT",
                        null,
                        List.of(other.id()));
        var filed =
                policies.submit(
                        OWNER,
                        otherId,
                        new Submission(
                                1, preview.confirmationToken(), List.of(onlyOther), List.of()));
        try (var clock = time.control()) {
            clock.at(start.plusHours(1));
            procurement.review(
                    BUYER,
                    otherId,
                    new PolicyReviewRequest(filed.recordVersion(), 1, "APPROVE", null));
            var delivery = start.plusDays(3);
            clock.at(delivery);
            assertThat(effectiveBillionPolicyIds("2099-05-01T00:00:00+08:00"))
                    .containsExactly(other.id());
            assertThat(effectiveBillionPolicyIds("2099-05-04T00:00:00+08:00"))
                    .containsExactly(policy.id());
            assertThatThrownBy(() -> execution.message("company", notice, delivery))
                    .isInstanceOfSatisfying(
                            PolicyFeishuSender.Failure.class,
                            failure ->
                                    assertThat(failure.kind())
                                            .isEqualTo(PolicyFeishuSender.Kind.OBSOLETE));
        }
    }

    @Test
    @Transactional
    void endNoticeUsesTheLatestTimeOperationAcrossSubsidyAndDateEdits() throws Exception {
        configure();
        var source = draft();
        long id = Long.parseLong(source.id());
        submit(id, direct(source)).andExpect(status().isOk());
        procurement.review(BUYER, id, new PolicyReviewRequest(2, 1, "APPROVE", null));
        String cut = "2099-05-07T18:00:00+08:00";
        var reduced = changeDeadline(source, cut, "平台档期提前结束");
        var money =
                new PolicyAmendmentRequest(
                        reduced.recordVersion(),
                        1,
                        List.of(new PolicyAmendmentRequest.Edit("c", "p", "fixedAmount", "25")),
                        null,
                        null,
                        null,
                        null,
                        null);
        amendments.save(BUYER, id, money, UUID.randomUUID().toString(), "同一核对会话");
        assertThat(endNotice(id, cut)).contains("按获批调整提前结束");

        int version = reduced.recordVersion() + 1;
        String nominal = "2099-05-09T17:00:00+08:00";
        var dates =
                new PolicyAmendmentRequest(version, 1, List.of(), null, nominal, null, null, null);
        var preview = amendments.preview(BUYER, id, dates, "同一核对会话");
        var choices =
                preview.segments().stream()
                        .filter(s -> s.selectable())
                        .map(
                                s ->
                                        new PolicyAmendmentRequest.Selection(
                                                s.key(), List.of(source.id())))
                        .toList();
        var selected =
                new PolicyAmendmentRequest(
                        version, 1, List.of(), null, nominal, preview.scopeToken(), choices, null);
        var confirmed = amendments.confirm(BUYER, id, selected, "同一核对会话");
        amendments.save(
                BUYER,
                id,
                new PolicyAmendmentRequest(
                        version,
                        1,
                        List.of(),
                        null,
                        nominal,
                        preview.scopeToken(),
                        choices,
                        confirmed.confirmationToken()),
                UUID.randomUUID().toString(),
                "同一核对会话");
        assertThat(endNotice(id, nominal)).contains("政策自然结束");

        changeDeadline(source, cut, "再次提前结束");
        assertThat(endNotice(id, cut)).contains("按获批调整提前结束");
    }

    private String endNotice(long id, String cutoff) {
        var end = OffsetDateTime.parse(cutoff).toLocalDateTime();
        var notice =
                json.createObjectNode()
                        .put("kind", "END")
                        .put("policy", id)
                        .put("version", 1)
                        .put("end", end.toString());
        return execution.message("company", notice, end.plusSeconds(1)).text();
    }

    @Test
    @Transactional
    void currentDetailsReadTheAmendedRoundAndRetainTheSignedAudit() throws Exception {
        configure();
        var source = draft();
        long id = Long.parseLong(source.id());
        submit(id, direct(source)).andExpect(status().isOk());
        procurement.review(BUYER, id, new PolicyReviewRequest(2, 1, "APPROVE", null));
        var signed = procurement.detail(BUYER, id);
        var term =
                (ObjectNode)
                        json.readTree(
                                new com.company.policy.support.policy.PolicySnapshotCodec()
                                        .write(signed.snapshot()));
        ((ObjectNode) term.at("/form/goodsForm/cards/0/subsidyPlans/0"))
                .put("fixedAmount", "35.25");
        String end = "2099-05-21T09:08:07+08:00";
        ((ObjectNode) term.path("form")).put("endTime", end);
        var actualEnd = OffsetDateTime.parse(end).toLocalDateTime();
        var from = OffsetDateTime.parse(signed.snapshot().form().startTime()).toLocalDateTime();
        jdbc.update(
                """
                INSERT INTO policy_amendment(policy_id,tenant_key,policy_version,after_record_version,actor_id,actor_name,changed_at,request_key,request_hash,preceding_extension_id,snapshot_data,changes_json,segments_json,consent_json,period_start,period_end)
                VALUES(?,'company',1,4,4,'办理人',CURRENT_TIMESTAMP,?,?,0,?,'[{}]','[]','{}',?,?)
                """,
                id,
                UUID.randomUUID().toString(),
                "a".repeat(64),
                term.toString(),
                from,
                actualEnd);
        jdbc.update(
                "UPDATE policy_apply SET end_time=?,record_version=4 WHERE id=?", actualEnd, id);
        // 这里直接写入 H2 样本，在同一回滚事务里模拟新的独立详情请求。
        sqlSession.clearCache();

        var management = json.<JsonNode>valueToTree(procurement.detail(BUYER, id));
        assertThat(
                        management
                                .at("/snapshot/form/goodsForm/cards/0/subsidyPlans/0/fixedAmount")
                                .textValue())
                .isEqualTo("35.25");
        assertThat(management.path("canAmend").asBoolean()).isTrue();
        assertThat(management.at("/amendmentPeriod/endTime").textValue()).isEqualTo(end);
        assertThat(management.at("/timeHistory/initialEnd").textValue())
                .isEqualTo("2099-05-10T23:59:59+08:00");
        assertThat(management.at("/timeHistory/currentEnd").textValue()).isEqualTo(end);
        assertThat(
                        json.readTree(
                                        deliveryAudience
                                                .executionRound("company", id, 1)
                                                .snapshotData())
                                .at("/form/goodsForm/cards/0/subsidyPlans/0/fixedAmount")
                                .textValue())
                .isEqualTo("35.25");
        assertThat(
                        json.readTree(
                                        deliveryAudience
                                                .approvedRound("company", id, 1)
                                                .snapshotData())
                                .at("/form/goodsForm/cards/0/subsidyPlans/0/fixedAmount")
                                .textValue())
                .isEqualTo("20.00");
        for (var detail : List.of(queries.detail(OWNER, id), queries.sharedDetail(OWNER, id))) {
            assertThat(detail.form().goodsForm().cards().get(0).subsidyPlans().get(0).fixedAmount())
                    .isEqualTo("35.25");
            assertThat(detail.form().endTime()).isEqualTo(end);
            assertThat(detail.timeHistory().initialEnd()).isEqualTo("2099-05-10T23:59:59+08:00");
        }
        long logId = Long.parseLong(signed.audit().id());
        assertThat(procurement.auditDetail(BUYER, id, logId).snapshot())
                .isEqualTo(signed.snapshot());
        assertThat(queries.auditDetail(OWNER, id, logId).snapshot()).isEqualTo(signed.snapshot());
        jdbc.update(
                "UPDATE policy_review_brand_owner SET purchase_user_id=5 WHERE tenant_key='company'");
        sqlSession.clearCache();
        assertThat(
                        json.<JsonNode>valueToTree(procurement.detail(user(5, "PURCHASE"), id))
                                .path("canAmend")
                                .asBoolean())
                .isFalse();
    }

    @Test
    @Transactional
    void anAmendedStartReplacesOnlyUndeliveredSchedules() throws Exception {
        configure();
        var source = draft();
        long id = Long.parseLong(source.id());
        submit(id, direct(source)).andExpect(status().isOk());
        procurement.review(BUYER, id, new PolicyReviewRequest(2, 1, "APPROVE", null));
        var originalStart = LocalDateTime.parse("2099-05-01T00:00:00");
        var now = originalStart.minusDays(1);
        feishu.setPolicyChatId("trial-chat");
        try {
            execution.initialize(now);
            var prior = noticeBody("START");
            var later = originalStart.plusDays(2);
            var key = "P/" + id + "/1/%/START";
            jdbc.update("UPDATE policy_apply SET start_time=? WHERE id=?", later, id);
            sqlSession.clearCache();
            execution.policyAmended("company", id, now);
            assertThat(
                            jdbc.queryForObject(
                                    "SELECT next_attempt_at FROM policy_review_delivery WHERE notice_key LIKE ?",
                                    LocalDateTime.class,
                                    key))
                    .isEqualTo(later);
            assertThatThrownBy(() -> execution.message("company", prior, later))
                    .isInstanceOf(PolicyFeishuSender.Failure.class);
            jdbc.update("UPDATE policy_apply SET start_time=? WHERE id=?", now.minusSeconds(1), id);
            sqlSession.clearCache();
            execution.policyAmended("company", id, now);
            assertThat(startStatus(source)).isEqualTo("CANCELLED");
            jdbc.update("UPDATE policy_apply SET start_time=? WHERE id=?", originalStart, id);
            sqlSession.clearCache();
            execution.policyAmended("company", id, now);
            assertThat(startStatus(source)).isEqualTo("PENDING");
            jdbc.update(
                    "UPDATE policy_review_delivery SET delivery_status='SENT',delivered_at=?,receipt_id='received',next_attempt_at=NULL WHERE notice_key LIKE ?",
                    now,
                    key);
            jdbc.update("UPDATE policy_apply SET start_time=? WHERE id=?", later, id);
            sqlSession.clearCache();
            execution.policyAmended("company", id, now);
            assertThat(startStatus(source)).isEqualTo("SENT");
            assertThat(
                            jdbc.queryForObject(
                                    "SELECT COUNT(*) FROM policy_review_delivery WHERE notice_key LIKE ?",
                                    Integer.class,
                                    key))
                    .isEqualTo(1);
        } finally {
            feishu.setPolicyChatId("");
        }
    }

    @Test
    @Transactional
    void amendingAnExpiredWindowCancelsOldNoticesWithoutSendingPastAnnouncements()
            throws Exception {
        configure();
        var source = draft();
        long id = Long.parseLong(source.id());
        submit(id, direct(source)).andExpect(status().isOk());
        procurement.review(BUYER, id, new PolicyReviewRequest(2, 1, "APPROVE", null));
        var at = LocalDateTime.parse("2099-04-29T12:00:00");
        feishu.setPolicyChatId("trial-chat");
        try {
            execution.initialize(at);
            var prefix = "P/" + id + "/%";
            int registered =
                    jdbc.queryForObject(
                            "SELECT COUNT(*) FROM policy_review_delivery WHERE notice_key LIKE ?",
                            Integer.class,
                            prefix);
            assertThat(registered).isEqualTo(4);
            jdbc.update(
                    "UPDATE policy_apply SET start_time=?,end_time=? WHERE id=?",
                    at.minusDays(2),
                    at.minusSeconds(1),
                    id);
            sqlSession.clearCache();
            execution.policyAmended("company", id, at);
            assertThat(
                            jdbc.queryForList(
                                    "SELECT delivery_status FROM policy_review_delivery WHERE notice_key LIKE ?",
                                    String.class,
                                    prefix))
                    .hasSize(registered)
                    .containsOnly("CANCELLED");
            jdbc.update(
                    "UPDATE policy_apply SET start_time=?,end_time=? WHERE id=?",
                    LocalDateTime.parse("2099-05-01T00:00:00"),
                    LocalDateTime.parse("2099-05-10T23:59:59"),
                    id);
            sqlSession.clearCache();
            execution.policyAmended("company", id, at);
            assertThat(
                            jdbc.queryForList(
                                    "SELECT delivery_status FROM policy_review_delivery WHERE notice_key LIKE ?",
                                    String.class,
                                    prefix))
                    .hasSize(registered)
                    .containsOnly("PENDING");
        } finally {
            feishu.setPolicyChatId("");
        }
    }

    @Test
    void scheduleKeepsGroupStartAndEndWithoutReplayingExpiredHistory() throws Exception {
        configure();
        var source = draft();
        long id = Long.parseLong(source.id());
        feishu.setPolicyChatId("trial-chat");
        var start = LocalDateTime.parse("2099-05-01T00:00:00");
        var end = LocalDateTime.parse("2099-05-10T23:59:59");
        try {
            submit(id, direct(source)).andExpect(status().isOk());
            execution.initialize(start.minusDays(2));
            assertThat(noticeBodies()).isEmpty();
            procurement.review(BUYER, id, new PolicyReviewRequest(2, 1, "APPROVE", null));
            assertThat(execution.atApproval("company", id).text()).isEmpty();
            execution.initialize(end.plusSeconds(1));
            assertThat(noticeBodies()).isEmpty();
            execution.initialize(end.minusDays(1));
            var finish = noticeBody("END");
            execution.initialize(start.minusDays(1));
            execution.initialize(start.minusDays(1));
            assertThat(noticeBodies()).hasSize(4);
            var begin = noticeBody("START");
            assertThatThrownBy(() -> execution.message("company", begin, start.minusSeconds(1)))
                    .isInstanceOf(PolicyFeishuSender.Failure.class);
            assertThat(execution.message("company", begin, start).text()).contains("实际采用", "拼多多");
            assertThatThrownBy(() -> execution.message("company", finish, end))
                    .isInstanceOf(PolicyFeishuSender.Failure.class);
            assertThat(execution.message("company", finish, end.plusSeconds(1)).text())
                    .contains("自然结束");
        } finally {
            feishu.setPolicyChatId("");
        }
    }

    @ParameterizedTest
    @ValueSource(booleans = {true, false})
    void startAnnouncementsSendApprovedTermsOnlyForAdoptedPolicies(boolean originalOnly)
            throws Exception {
        configure();
        jdbc.update("UPDATE user_info SET name='初审小林' WHERE id=2");
        var original = draft();
        long originalId = Long.parseLong(original.id());
        submit(originalId, direct(original)).andExpect(status().isOk());
        procurement.review(BUYER, originalId, new PolicyReviewRequest(2, 1, "APPROVE", null));
        var next = approveOverlappingPolicy(original, originalOnly);
        var financeCodes =
                jdbc.queryForList("SELECT 政策编号 FROM " + FINANCE + " ORDER BY 政策编号", String.class);
        assertThat(financeCodes)
                .containsExactlyElementsOf(
                        originalOnly
                                ? List.of(original.policyCode())
                                : List.of(original.policyCode(), next.policyCode()));
        jdbc.update("DELETE FROM policy_review_delivery");
        jdbc.update("UPDATE user_info SET name='新姓名' WHERE id IN (2,4)");
        jdbc.update("UPDATE user_platform_assignment SET user_id=6 WHERE user_id=1");
        com.company.policy.ReviewAccounts.create(
                jdbc, roles, 7, "company", "open-7", "协作运营", "OPERATIONS");
        jdbc.update(
                "INSERT INTO user_platform_assignment(tenant_key,perspective,platform_code,user_id,member_kind) VALUES ('company','BILLION','PDD',7,'MEMBER')");
        var summaries = new ArrayList<String>();
        when(remote.sendGroupCard(
                        eq("trial-chat"),
                        any(),
                        eq(List.of("open-6", "open-7")),
                        anyString(),
                        any()))
                .thenAnswer(
                        call -> {
                            call.getArgument(4, Runnable.class).run();
                            summaries.add(GroupCardText.body(call.getArgument(1)));
                            return "om_" + call.getArgument(3);
                        });
        var start = LocalDateTime.parse("2099-05-01T00:00:00");
        feishu.setPolicyChatId("trial-chat");
        try (var clock = time.control()) {
            var shanghai = ZoneId.of("Asia/Shanghai");
            clock.at(start.minusSeconds(1));
            execution.initialize(start.minusSeconds(1));
            assertThat(deliveries.processOne()).isFalse();
            clock.at(start);
            drainDeliveries();
            execution.initialize(start);
            assertThat(deliveries.processOne()).isFalse();
            assertThat(startStatus(original)).isEqualTo("SENT");
            assertThat(startStatus(next)).isEqualTo(originalOnly ? "CANCELLED" : "SENT");
        } finally {
            feishu.setPolicyChatId("");
        }
        verify(remote, times(originalOnly ? 1 : 2))
                .sendGroupCard(anyString(), any(), anyList(), anyString(), any());
        verifyNoMoreInteractions(remote);
        assertThat(summaries)
                .hasSize(originalOnly ? 1 : 2)
                .allSatisfy(
                        summary ->
                                assertThat(summary)
                                        .contains(
                                                "申请人：",
                                                "终审人：同名",
                                                "【基础信息】",
                                                "百亿渠道",
                                                "申报平台：拼多多",
                                                "2099-05-01 00:00:00 实际采用本单的平台：拼多多",
                                                "【政策时间与详情】",
                                                "2099-05-10 23:59:59",
                                                "【商品及补贴信息】",
                                                "Reno",
                                                "12GB+256GB 整组配置",
                                                "固定补贴 20.00 元")
                                        .doesNotContain("采购终审通过", "新姓名"));
        assertThat(summaries)
                .filteredOn(s -> s.startsWith("政策开始执行 · " + original.policyCode() + " · 第 1 轮\n"))
                .singleElement()
                .asString()
                .doesNotContain("运营初审人", "【叠加政策】");
        if (!originalOnly) {
            assertThat(summaries)
                    .filteredOn(s -> s.startsWith("政策开始执行 · " + next.policyCode() + " · 第 1 轮\n"))
                    .singleElement()
                    .asString()
                    .contains(
                            "运营初审人：初审小林", "【叠加政策】", original.policyCode() + "（原政策）", "固定金额 20 元/台");
        }
    }

    private String startStatus(PolicyResponse policy) {
        return jdbc.queryForObject(
                "SELECT delivery_status FROM policy_review_delivery WHERE notice_key LIKE ?",
                String.class,
                "P/" + policy.id() + "/1/%/START");
    }

    @Test
    void shorteningSupersedesQueuedDeadlineOnlyAfterApprovalAndRechecksAtDispatch()
            throws Exception {
        configure();
        var source = draft();
        long id = Long.parseLong(source.id());
        submit(id, direct(source)).andExpect(status().isOk());
        procurement.review(BUYER, id, new PolicyReviewRequest(2, 1, "APPROVE", null));
        mirror.check(source.policyCode());
        feishu.setPolicyChatId("trial-chat");
        try {
            var start = LocalDateTime.parse("2099-05-01T00:00:00");
            execution.initialize(start);
            var newDeadlineEve = LocalDateTime.parse("2099-05-08T17:00:00");
            var droppedDay = newDeadlineEve.plusDays(1);
            var priorReminder = reminder(id, droppedDay);
            var parent = policies.create(OWNER, form("2099-07"), null);
            long parentId = Long.parseLong(parent.id());
            var option =
                    policies.preview(OWNER, parentId, 1).applicability().adjustmentOptions().get(0);
            var change = new EndAdjustment(option.target(), "2099-05-09T15:45:17+08:00", "提前结束");
            var preview =
                    policies.previewAdjusted(
                            OWNER,
                            parentId,
                            new PolicyDraftRequest.AdjustmentPreview(1, List.of(change)));
            submit(
                            parentId,
                            new Submission(
                                    1, preview.confirmationToken(), List.of(), List.of(change)))
                    .andExpect(status().isOk());
            assertThat(execution.message("company", priorReminder, droppedDay).users())
                    .containsExactly(1L);
            mirror.check(source.policyCode(), parent.policyCode());
            procurement.review(BUYER, parentId, new PolicyReviewRequest(2, 1, "APPROVE", null));
            mirror.check(source.policyCode(), parent.policyCode());
            assertThat(reminderStatus(id, droppedDay)).isEqualTo("CANCELLED");
            assertThatThrownBy(() -> execution.message("company", priorReminder, droppedDay))
                    .isInstanceOf(PolicyFeishuSender.Failure.class);
            var retainedReminder = reminder(id, newDeadlineEve);
            assertThat(execution.message("company", retainedReminder, newDeadlineEve).text())
                    .contains("2099-05-09 15:45:17");
            assertThat(
                            execution
                                    .message(
                                            "company",
                                            reminder(id, newDeadlineEve.minusDays(1)),
                                            newDeadlineEve.minusDays(1))
                                    .users())
                    .containsExactly(1L);
            assertThat(
                            execution
                                    .message("company", noticeBody("SHORTENED"), start.plusDays(6))
                                    .text())
                    .contains("15:45:17", parent.policyCode());
            var end = LocalDateTime.parse("2099-05-09T15:45:17");
            var ending =
                    json.readTree(
                            jdbc.queryForObject(
                                    "SELECT payload_json FROM policy_review_delivery WHERE notice_key LIKE ? AND delivery_status='PENDING'",
                                    String.class,
                                    "P/" + id + "/%/END/%"));
            assertThatThrownBy(() -> execution.message("company", ending, end))
                    .isInstanceOf(PolicyFeishuSender.Failure.class);
            assertThat(execution.message("company", ending, end.plusSeconds(1)).text())
                    .contains("提前结束");
        } finally {
            feishu.setPolicyChatId("");
        }
    }

    @Test
    void ordinaryPolicyRegistersOneDeadlineAndChecksItsExactSecondBeforeSending() throws Exception {
        configure();
        var start = LocalDateTime.parse("2099-05-10T08:40:05");
        var end = LocalDateTime.parse("2099-05-10T12:15:37");
        var form = json.valueToTree(form());
        ((com.fasterxml.jackson.databind.node.ObjectNode) form)
                .put("startTime", start + "+08:00")
                .put("endTime", end + "+08:00");
        var source = policies.create(OWNER, json.treeToValue(form, PolicyDraftRequest.class), null);
        long policy = Long.parseLong(source.id());
        submit(policy, direct(source)).andExpect(status().isOk());
        procurement.review(BUYER, policy, new PolicyReviewRequest(2, 1, "APPROVE", null));
        feishu.setPolicyChatId("trial-chat");
        try {
            execution.initialize(start.minusSeconds(1));
            var begin = noticeBody("START");
            assertThatThrownBy(() -> execution.message("company", begin, start.minusSeconds(1)))
                    .isInstanceOf(PolicyFeishuSender.Failure.class);
            assertThat(execution.message("company", begin, start).text()).contains("08:40:05");
            assertThatThrownBy(() -> execution.message("company", begin, end.plusSeconds(1)))
                    .isInstanceOf(PolicyFeishuSender.Failure.class);
            var endRow =
                    jdbc.queryForObject(
                            "SELECT id FROM policy_review_delivery WHERE notice_key LIKE 'P/%/END/%'",
                            Long.class);
            var dueSql = "SELECT next_attempt_at FROM policy_review_delivery WHERE id=?";
            assertThat(jdbc.queryForObject(dueSql, LocalDateTime.class, endRow))
                    .isEqualTo(end.plusSeconds(1));

            execution.initialize(start);
            assertThat(
                            jdbc.queryForList(
                                    "SELECT id FROM policy_review_delivery WHERE notice_key LIKE 'P/%/END/%'",
                                    Long.class))
                    .containsExactly(endRow);
            var finish = noticeBody("END");
            assertThatThrownBy(() -> execution.message("company", finish, end))
                    .isInstanceOf(PolicyFeishuSender.Failure.class);
            assertThat(execution.message("company", finish, end.plusSeconds(1)).text())
                    .contains("12:15:37");
            var wrongEnd = finish.deepCopy();
            ((com.fasterxml.jackson.databind.node.ObjectNode) wrongEnd)
                    .put("end", end.plusSeconds(1).toString());
            assertThatThrownBy(() -> execution.message("company", wrongEnd, end.plusSeconds(2)))
                    .isInstanceOf(PolicyFeishuSender.Failure.class)
                    .hasMessageContaining("实际截止已变更");
        } finally {
            feishu.setPolicyChatId("");
        }
    }

    @Test
    void dueRemindersReachOnlyTheOriginalApplicantAtFiveOnTheTwoPrecedingDays() throws Exception {
        configure();
        var source = draft();
        long id = Long.parseLong(source.id());
        submit(id, direct(source)).andExpect(status().isOk());
        procurement.review(BUYER, id, new PolicyReviewRequest(2, 1, "APPROVE", null));
        drainDeliveries();
        clearInvocations(remote);
        jdbc.update("UPDATE user_platform_assignment SET user_id=6");
        var twoDays = LocalDateTime.parse("2099-05-08T17:00:00");
        var eve = twoDays.plusDays(1);
        execution.initialize(twoDays.minusDays(1));
        execution.initialize(twoDays.minusSeconds(1));
        assertThat(noticeBodies()).hasSize(2);
        assertThat(
                        jdbc.queryForList(
                                "SELECT next_attempt_at FROM policy_review_delivery WHERE notice_key IS NOT NULL ORDER BY next_attempt_at",
                                LocalDateTime.class))
                .containsExactly(twoDays, eve);
        var early = reminder(id, twoDays);
        assertThatThrownBy(() -> execution.message("company", early, twoDays.minusSeconds(1)))
                .isInstanceOf(PolicyFeishuSender.Failure.class);
        assertThat(
                        execution
                                .message("company", early, twoDays.toLocalDate().atTime(23, 59, 59))
                                .users())
                .containsExactly(1L);
        assertThatThrownBy(
                        () -> execution.message("company", early, eve.toLocalDate().atStartOfDay()))
                .isInstanceOf(PolicyFeishuSender.Failure.class);
        when(remote.sendCard(eq("open-1"), any(), anyString(), any()))
                .thenAnswer(
                        call -> {
                            call.getArgument(3, Runnable.class).run();
                            return "om_" + call.getArgument(2);
                        });
        var before = twoDays.minusSeconds(1);
        try (var clock = time.control()) {
            var shanghai = ZoneId.of("Asia/Shanghai");
            clock.at(before);
            assertThat(deliveries.processOne()).isFalse();
            for (var due : List.of(twoDays, eve)) {
                clock.at(due);
                execution.initialize(due);
                execution.initialize(due);
                assertThat(deliveries.processOne()).isTrue();
                assertThat(deliveries.processOne()).isFalse();
                assertThat(reminderStatus(id, due)).isEqualTo("SENT");
                assertThat(reminder(id, due).path("requestRecipient").asText()).isEqualTo("open-1");
            }
            var deadlineDay = eve.plusDays(1);
            clock.at(deadlineDay);
            execution.initialize(deadlineDay);
            assertThat(deliveries.processOne()).isFalse();
            assertThat(noticeBodies()).hasSize(2);
        }
        var cards = ArgumentCaptor.forClass(JsonNode.class);
        var keys = ArgumentCaptor.forClass(String.class);
        verify(remote, times(2)).sendCard(eq("open-1"), cards.capture(), keys.capture(), any());
        assertThat(keys.getAllValues()).doesNotHaveDuplicates();
        assertThat(cards.getAllValues())
                .allSatisfy(
                        card -> {
                            assertThat(card.toString())
                                    .contains("政策临期提醒", source.policyCode(), "2099-05-10");
                            assertTextOnlyNotice(card);
                        });
        verifyNoMoreInteractions(remote);
    }

    @ParameterizedTest
    @CsvSource({"DISABLED,FAILED", "WITHDRAWN,CANCELLED", "MISSED_DAY,CANCELLED"})
    void expiredOrUndeliverableRemindersNeverReachTheSuccessor(String scenario, String status)
            throws Exception {
        configure();
        var source = draft();
        long id = Long.parseLong(source.id());
        submit(id, direct(source)).andExpect(status().isOk());
        procurement.review(BUYER, id, new PolicyReviewRequest(2, 1, "APPROVE", null));
        drainDeliveries();
        clearInvocations(remote);
        var due = LocalDateTime.parse("2099-05-08T17:00:00");
        execution.initialize(due);
        jdbc.update("UPDATE user_platform_assignment SET user_id=6");
        if ("DISABLED".equals(scenario))
            jdbc.update("UPDATE user_info SET is_deleted=1 WHERE id=1");
        if ("WITHDRAWN".equals(scenario))
            jdbc.update("UPDATE policy_apply SET is_deleted=1 WHERE id=?", id);
        var sendAt =
                "MISSED_DAY".equals(scenario) ? due.toLocalDate().plusDays(1).atStartOfDay() : due;
        try (var clock = time.control()) {
            clock.at(sendAt);
            assertThat(deliveries.processOne()).isTrue();
            assertThat(deliveries.processOne()).isFalse();
            assertThat(reminderStatus(id, due)).isEqualTo(status);
            verifyNoInteractions(remote);
        }
    }

    @Test
    void firstScanAfterFiveRegistersOneReminderAndKeepsItsUnconfirmedDelivery() throws Exception {
        configure();
        var source = draft();
        long id = Long.parseLong(source.id());
        submit(id, direct(source)).andExpect(status().isOk());
        procurement.review(BUYER, id, new PolicyReviewRequest(2, 1, "APPROVE", null));
        drainDeliveries();
        clearInvocations(remote);
        var late = LocalDateTime.parse("2099-05-09T18:20:43");
        execution.initialize(late);
        execution.initialize(late);
        assertThat(noticeBodies()).hasSize(1);
        var key = reminderKey(id, late);
        when(remote.sendCard(eq("open-1"), any(), anyString(), any()))
                .thenAnswer(
                        call -> {
                            call.getArgument(3, Runnable.class).run();
                            throw new PolicyFeishuSender.Failure(
                                    PolicyFeishuSender.Kind.UNKNOWN, "请求后失去响应");
                        });
        try (var clock = time.control()) {
            var shanghai = ZoneId.of("Asia/Shanghai");
            clock.at(late);
            assertThat(deliveries.processOne()).isTrue();
            var endOfWindow = late.plusHours(1);
            clock.at(endOfWindow);
            drainDeliveries();
        }
        assertThat(reminderStatus(id, late)).isEqualTo("UNKNOWN");
        assertThat(reminder(id, late).path("requestRecipient").asText()).isEqualTo("open-1");
        assertThat(reminder(id, late).path("requestFingerprint").asText()).isNotBlank();
        assertThat(
                        jdbc.queryForObject(
                                "SELECT COUNT(*) FROM policy_review_delivery WHERE notice_key=? AND receipt_id IS NULL AND next_attempt_at IS NULL",
                                Integer.class,
                                key))
                .isEqualTo(1);
        verify(remote).sendCard(eq("open-1"), any(), anyString(), any());
        verifyNoMoreInteractions(remote);
    }

    @Test
    void unrecognizedBusinessNoticeIsNeverDelivered() throws Exception {
        configure();
        var draft = draft();
        long policy = Long.parseLong(draft.id());
        submit(policy, direct(draft)).andExpect(status().isOk());
        procurement.review(BUYER, policy, new PolicyReviewRequest(2, 1, "APPROVE", null));
        jdbc.update("DELETE FROM policy_review_delivery");
        feishu.setPolicyChatId("trial-chat");
        try {
            var payload =
                    json.createObjectNode()
                            .put("kind", "UNKNOWN_KIND")
                            .put("policy", policy)
                            .put("version", 1);
            jdbc.update(
                    """
                    INSERT INTO policy_review_delivery (tenant_key,event_key,action_type,recipient_key,payload_json)
                    VALUES ('company','unrecognized-notice','GROUP_MESSAGE',0,?)
                    """,
                    payload.toString());
            drainDeliveries();
            assertThat(
                            jdbc.queryForObject(
                                    "SELECT delivery_status FROM policy_review_delivery",
                                    String.class))
                    .isEqualTo("FAILED");
            verifyNoInteractions(remote);
        } finally {
            feishu.setPolicyChatId("");
        }
    }

    @Test
    void approvedLateNoticeRetriesOnlyTheFrozenPrivateCard() {
        String reason = "等待渠道确认\n" + "详".repeat(505);
        String policyCode = approveLateRetailPolicy(reason);
        jdbc.update(
                "UPDATE policy_review_settings SET late_recipient_user_id=4 WHERE tenant_key='company'");
        when(remote.sendCard(eq("open-8"), any(), anyString(), any()))
                .thenAnswer(
                        call -> {
                            call.getArgument(3, Runnable.class).run();
                            throw new PolicyFeishuSender.Failure(
                                    PolicyFeishuSender.Kind.UNKNOWN, "等待回执");
                        })
                .thenAnswer(
                        call -> {
                            call.getArgument(3, Runnable.class).run();
                            return "om_late_notice";
                        });
        assertThat(deliveries.processOne()).isTrue();
        jdbc.update(
                "UPDATE policy_review_settings SET late_recipient_user_id=NULL WHERE tenant_key='company'");
        jdbc.update(
                "UPDATE policy_review_delivery SET next_attempt_at=created_at WHERE delivery_status='UNKNOWN'");
        assertThat(deliveries.processOne()).isTrue();
        assertThat(deliveries.processOne()).isFalse();
        var card = ArgumentCaptor.forClass(JsonNode.class);
        var key = ArgumentCaptor.forClass(String.class);
        verify(remote, times(2)).sendCard(eq("open-8"), card.capture(), key.capture(), any());
        verifyNoMoreInteractions(remote);
        assertThat(key.getAllValues()).containsOnly(key.getValue());
        assertThat(card.getAllValues()).containsOnly(card.getValue());
        assertTextOnlyNotice(card.getValue());
        assertThat(card.getValue().at("/header/title/content").asText())
                .isEqualTo("政策补提提醒｜晚提交 1 小时 13 分钟");
        assertThat(card.getValue().at("/header/subtitle/content").asText())
                .contains(policyCode, "第 2 轮", "退回重提");
        String cardText =
                String.join("\n", card.getValue().path("body").findValuesAsText("content"));
        assertThat(cardText)
                .contains(
                        reason,
                        "签名小林",
                        "零售",
                        "2020-03-01 12:01:02",
                        "2020-03-05 23:59:59",
                        "2020-03-01 13:14:15",
                        "Reno17 Pro",
                        "12GB+256GB",
                        "整组配置",
                        "共 1 件商品",
                        "京东：固定补贴 20.00 元",
                        "拼多多：补贴比例 10%（计算基数：政策价）",
                        "审核结果　采购终审已通过");
        assertThat(cardText.indexOf(reason)).isLessThan(cardText.indexOf("Reno17 Pro"));
        assertThat(cardText.indexOf("审核结果")).isGreaterThan(cardText.indexOf("拼多多：补贴比例"));
        assertThat(
                        jdbc.queryForObject(
                                "SELECT receipt_id FROM policy_review_delivery WHERE delivery_status='SENT'",
                                String.class))
                .isEqualTo("om_late_notice");
    }

    @ParameterizedTest
    @ValueSource(booleans = {true, false})
    void queuedLateNoticeWaitsForBothReviewsAndSkipsRejectedRounds(boolean approve)
            throws Exception {
        configure();
        configureLateRecipient();
        var base = draft();
        long baseId = Long.parseLong(base.id());
        policies.submit(OWNER, baseId, direct(base));
        procurement.review(BUYER, baseId, new PolicyReviewRequest(2, 1, "APPROVE", null));
        var draft = draft();
        long id = Long.parseLong(draft.id());
        var submittedAt = LocalDateTime.parse("2099-05-01T01:00:00");
        try (var clock = time.control()) {
            clock.at(submittedAt);
            var selection = stack(id, 1);
            policies.submit(
                    OWNER,
                    id,
                    new Submission(
                            1,
                            selection.confirmationToken(),
                            selection.decisions(),
                            List.of(),
                            "补录活动"));
            assertThat(lateNoticeCount(id, 1)).isZero();
            jdbc.update("DELETE FROM policy_review_delivery");
            // 模拟已在开发库排队的补提卡；升级后仍须等到整轮通过才能调用飞书。
            String key = "P/" + id + "/LATE_SUBMISSION/1";
            var queued =
                    json.createObjectNode()
                            .put("kind", "LATE_SUBMISSION")
                            .put("policy", id)
                            .put("version", 1)
                            .put("recipientId", 8)
                            .put("text", "提交人　同名")
                            .put("title", "政策补提提醒｜晚提交 1 小时")
                            .put("subtitle", draft.policyCode() + " · 第 1 轮 · 首次提交")
                            .put("reason", "补录活动")
                            .put("goods", "Reno")
                            .put("flow", "已提交产品运营初审");
            notices.register("company", key, queued.toString(), submittedAt, submittedAt);
            assertThat(deliveries.processOne()).isFalse();
            var outcome =
                    procurement.productReview(
                            user(2, "PRODUCT_OPS"),
                            id,
                            new PolicyReviewRequest(
                                    2, 1, approve ? "APPROVE" : "REJECT", approve ? null : "资料不足"));
            jdbc.update(
                    "DELETE FROM policy_review_delivery WHERE notice_key IS NULL OR notice_key<>?",
                    key);
            if (approve) {
                assertThat(deliveries.processOne()).isFalse();
                procurement.review(
                        BUYER,
                        id,
                        new PolicyReviewRequest(outcome.recordVersion(), 1, "APPROVE", null));
                jdbc.update(
                        "DELETE FROM policy_review_delivery WHERE notice_key IS NULL OR notice_key<>?",
                        key);
                when(remote.sendCard(eq("open-8"), any(), anyString(), any()))
                        .thenAnswer(
                                call -> {
                                    call.getArgument(3, Runnable.class).run();
                                    return "om_approved";
                                });
                drainDeliveries();
                var card = ArgumentCaptor.forClass(JsonNode.class);
                verify(remote).sendCard(eq("open-8"), card.capture(), anyString(), any());
                assertThat(card.getValue().path("body").findValuesAsText("content"))
                        .contains("审核结果　采购终审已通过");
                assertThat(lateNoticeCount(id, 1)).isOne();
            } else {
                drainDeliveries();
                verifyNoInteractions(remote);
            }
        }
    }

    @ParameterizedTest
    @ValueSource(booleans = {true, false})
    void disabledOrReassignedLateRecipientCannotReceiveOrRedirectTheNotice(boolean disabled) {
        approveLateRetailPolicy("请知悉");
        jdbc.update(
                "UPDATE policy_review_settings SET late_recipient_user_id=4 WHERE tenant_key='company'");
        if (disabled) jdbc.update("UPDATE user_info SET is_deleted=1 WHERE id=8");
        else com.company.policy.RbacFixture.setRole(jdbc, 8, "OPERATIONS");
        drainDeliveries();
        assertThat(
                        jdbc.queryForObject(
                                "SELECT delivery_status FROM policy_review_delivery", String.class))
                .isEqualTo("FAILED");
        verifyNoInteractions(remote);
    }

    private String approveLateRetailPolicy(String reason) {
        configure();
        configureLateRecipient();
        jdbc.update("UPDATE user_info SET name='签名小林' WHERE id=1");
        jdbc.update("UPDATE spu SET name='Reno17 Pro' WHERE id=1");
        jdbc.update(
                """
                INSERT INTO user_platform_assignment(tenant_key,perspective,platform_code,user_id,member_kind)
                VALUES ('company','RETAIL','JD',1,'SUBMITTER'),('company','RETAIL','PDD',1,'SUBMITTER')
                """);
        var card =
                new Card(
                        "c",
                        "COMMON",
                        true,
                        List.of(new Target("1", "12GB", "256GB", "1")),
                        List.of(
                                new SubsidyPlan("fixed", "FIXED", "20.00", null, null, null),
                                new SubsidyPlan(
                                        "ratio", "RATIO", null, "50.00", "10", "POLICY_PRICE")),
                        List.of(
                                new PlatformAssignment("JD", "fixed", null),
                                new PlatformAssignment("PDD", "ratio", null)));
        var form =
                new PolicyDraftRequest(
                        null,
                        "RETAIL",
                        List.of("JD", "PDD"),
                        "SALES",
                        List.of("NATIONAL_SUB"),
                        false,
                        false,
                        "2020-03-01T12:01:02+08:00",
                        "2020-03-05T23:59:59+08:00",
                        null,
                        List.of(),
                        new GoodsForm(List.of(card)));
        var submittedAt = LocalDateTime.parse("2020-03-01T13:14:15");
        try (var clock = time.control()) {
            clock.at(submittedAt);
            var draft = policies.create(OWNER, form, null);
            long id = Long.parseLong(draft.id());
            var first =
                    policies.submit(
                            OWNER, id, new Submission(1, null, List.of(), List.of(), "等待材料"));
            var rejected =
                    procurement.review(
                            BUYER,
                            id,
                            new PolicyReviewRequest(first.recordVersion(), 1, "REJECT", "补齐材料"));
            var second =
                    policies.submit(
                            OWNER,
                            id,
                            new Submission(
                                    rejected.recordVersion(), null, List.of(), List.of(), reason));
            var approvedAt = submittedAt.plusHours(2);
            clock.at(approvedAt);
            procurement.review(
                    BUYER, id, new PolicyReviewRequest(second.recordVersion(), 2, "APPROVE", null));
            String key = "P/" + id + "/LATE_SUBMISSION/2";
            assertThat(
                            jdbc.queryForObject(
                                    "SELECT created_at FROM policy_review_delivery WHERE notice_key=?",
                                    LocalDateTime.class,
                                    key))
                    .isEqualTo(approvedAt);
            jdbc.update(
                    "DELETE FROM policy_review_delivery WHERE notice_key IS NULL OR notice_key<>?",
                    key);
            return draft.policyCode();
        }
    }

    private static String reminderKey(long policyId, LocalDateTime at) {
        return "P/" + policyId + "/EXPIRY_REMINDER/" + at.toLocalDate();
    }

    private JsonNode reminder(long policyId, LocalDateTime at) throws Exception {
        return json.readTree(
                jdbc.queryForObject(
                        "SELECT payload_json FROM policy_review_delivery WHERE notice_key=?",
                        String.class,
                        reminderKey(policyId, at)));
    }

    private String reminderStatus(long policyId, LocalDateTime at) {
        return jdbc.queryForObject(
                "SELECT delivery_status FROM policy_review_delivery WHERE notice_key=?",
                String.class,
                reminderKey(policyId, at));
    }

    private List<String> noticeBodies() {
        return jdbc.queryForList(
                "SELECT payload_json FROM policy_review_delivery WHERE notice_key IS NOT NULL",
                String.class);
    }

    private JsonNode noticeBody(String kind) throws Exception {
        for (var raw : noticeBodies()) {
            var body = json.readTree(raw);
            if (kind.equals(body.path("kind").asText())) return body;
        }
        throw new AssertionError("缺少业务提醒 " + kind);
    }

    @Test
    void queuedCleaningSummaryIsCancelledWithoutCallingFeishu() {
        var due = LocalDateTime.now(ZoneId.of("Asia/Shanghai")).minusSeconds(1);
        notices.register(
                "company",
                "CLEAN/31",
                """
                {"kind":"CLEAN","job":31,"brand":"OPPO手机","requester":4,"reviews":5,"errors":2}
                """,
                due,
                due);
        feishu.setPolicyChatId("trial-chat");
        try {
            drainDeliveries();
            assertThat(
                            jdbc.queryForObject(
                                    "SELECT delivery_status FROM policy_review_delivery WHERE notice_key='CLEAN/31' AND receipt_id IS NULL AND next_attempt_at IS NULL",
                                    String.class))
                    .isEqualTo("CANCELLED");
            verifyNoInteractions(remote);
        } finally {
            feishu.setPolicyChatId("");
        }
    }

    @ParameterizedTest
    @ValueSource(booleans = {true, false})
    void importPauseNotifiesItsRequesterOnlyWhileEligible(boolean enabled) {
        var batch = new com.company.policy.entity.GoodsSyncJob();
        batch.setId(31L);
        batch.setRequesterId(5L);
        batch.setBrandName("OPPO手机");
        jdbc.update(
                """
                INSERT INTO goods_sync_job (id, source_key, requester_id, brand_name, idempotency_key,
                                            include_blockup, status, record_version)
                VALUES (31, 'test-import', 5, 'OPPO手机', 'paused-job', 1, 'PAUSED', 1)
                """);
        feishu.setPolicyChatId("trial-chat");
        try {
            execution.paused(batch, "RATE_LIMIT");
            execution.paused(batch, "RATE_LIMIT");
            if (enabled) {
                when(remote.sendGroup(
                                eq("trial-chat"),
                                org.mockito.ArgumentMatchers.contains("导入批次 31 异常暂停"),
                                eq(List.of("open-5")),
                                anyString(),
                                any()))
                        .thenAnswer(
                                call -> {
                                    call.getArgument(4, Runnable.class).run();
                                    return "om_import";
                                });
            } else {
                jdbc.update("UPDATE user_info SET is_deleted=1 WHERE id=5");
            }
            drainDeliveries();
            assertThat(
                            jdbc.queryForObject(
                                    "SELECT delivery_status FROM policy_review_delivery WHERE notice_key='IMPORT/31/1'",
                                    String.class))
                    .isEqualTo(enabled ? "SENT" : "FAILED");
            if (enabled) {
                verify(remote).sendGroup(anyString(), anyString(), anyList(), anyString(), any());
            } else {
                verifyNoInteractions(remote);
            }
        } finally {
            feishu.setPolicyChatId("");
            jdbc.update("DELETE FROM goods_sync_job WHERE id=31");
        }
    }

    @Test
    void handoverSendsOnceToEnabledSuccessorAndRecordsDisabledFormerOwner() throws Exception {
        var scope = new com.company.policy.dto.ChannelPlatform("BILLION", "PDD");
        execution.platformChanged("company", scope, 1L, 6L);
        jdbc.update("UPDATE user_info SET is_deleted=1 WHERE id=1");
        feishu.setPolicyChatId("trial-chat");
        try {
            when(remote.sendGroup(
                            eq("trial-chat"),
                            org.mockito.ArgumentMatchers.contains("平台分工变更"),
                            eq(List.of("open-6")),
                            anyString(),
                            any()))
                    .thenAnswer(
                            call -> {
                                ((Runnable) call.getArgument(4)).run();
                                return "om_handover";
                            });
            drainDeliveries();
            assertThat(
                            jdbc.queryForObject(
                                    "SELECT COUNT(*) FROM policy_review_delivery WHERE delivery_status='SENT' AND receipt_id='om_handover'",
                                    Integer.class))
                    .isEqualTo(1);
            var sent =
                    json.readTree(
                            jdbc.queryForObject(
                                    "SELECT payload_json FROM policy_review_delivery WHERE delivery_status='SENT'",
                                    String.class));
            assertThat(sent.at("/unreachableUserIds/0").asLong()).isEqualTo(1);
            assertThat(sent.path("new").asLong()).isEqualTo(6);
            verify(remote, times(1))
                    .sendGroup(anyString(), anyString(), anyList(), anyString(), any());
        } finally {
            feishu.setPolicyChatId("");
        }
    }

    @ParameterizedTest
    @ValueSource(booleans = {true, false})
    void formalSubmissionRoutesSingleRemainingCandidateAndCancellationOfStack(boolean single)
            throws Exception {
        configure();
        var a = draft();
        var aid = Long.parseLong(a.id());
        submit(aid, direct(a)).andExpect(status().isOk());
        procurement.review(BUYER, aid, new PolicyReviewRequest(2, 1, "APPROVE", null));
        var b = approveOverlappingPolicy(a, single);
        var bid = Long.parseLong(b.id());
        var startNotice =
                json.createObjectNode()
                        .put("kind", "START")
                        .put("policy", bid)
                        .put("version", 1)
                        .put("start", "2099-05-01T00:00");
        var start = LocalDateTime.parse("2099-05-01T00:00:00");
        if (single) {
            assertThatThrownBy(() -> execution.message("company", startNotice, start))
                    .hasMessageContaining("未采用本单");
        } else {
            assertThat(execution.message("company", startNotice, start).text())
                    .contains("实际采用本单的平台：拼多多");
        }
        var c = draft();
        var cid = Long.parseLong(c.id());
        var preview = policies.preview(OWNER, cid, 1);
        List<EndAdjustment> changes = List.of();
        if (single) {
            var option =
                    preview.applicability().adjustmentOptions().stream()
                            .filter(o -> o.target().policyId().equals(a.id()))
                            .findFirst()
                            .orElseThrow();
            changes =
                    List.of(new EndAdjustment(option.target(), option.earliestEnd(), "提前结束已采用原单"));
            preview =
                    policies.previewAdjusted(
                            OWNER, cid, new PolicyDraftRequest.AdjustmentPreview(1, changes));
        }
        var scope = preview.applicability().scopes().get(0);
        var segment = scope.segments().get(0);
        if (single) assertThat(segment.eligiblePolicyIds()).containsExactly(c.id());
        var selected = single ? c.id() : a.id();
        assertThat(actions(cid, 1)).isEmpty();
        submit(
                        cid,
                        new Submission(
                                1,
                                preview.confirmationToken(),
                                List.of(
                                        new Choice(
                                                scope.scope(),
                                                segment.through(),
                                                "CHOOSE_ONE",
                                                selected,
                                                null)),
                                changes))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.reviewStage").value("PURCHASE_REVIEW"));
        var snapshot =
                json.readTree(
                        jdbc.queryForObject(
                                "SELECT snapshot_data FROM policy_audit_log WHERE policy_id=? AND version=1",
                                String.class,
                                cid));
        assertThat(snapshot.at("/consent/decisions/0/selectedPolicyIds/0").asText())
                .isEqualTo(selected);
        assertThat(members(cid, 1)).containsExactly(4L);
        assertThat(actions(cid, 1)).containsExactly("CREATE_TASK", "SEND_CARD");
        if (!single)
            round(BUYER, cid, 1)
                    .andExpect(
                            jsonPath("$.changes[0].before[*].policyId")
                                    .value(containsInAnyOrder(a.id(), b.id())));
    }

    private PolicyResponse approveOverlappingPolicy(PolicyResponse original, boolean originalOnly)
            throws Exception {
        var next = draft();
        long id = Long.parseLong(next.id());
        Submission submission;
        if (originalOnly) {
            var preview = policies.preview(OWNER, id, 1);
            var scope = preview.applicability().scopes().get(0);
            var choice =
                    new Choice(
                            scope.scope(),
                            scope.segments().get(0).through(),
                            "CHOOSE_ONE",
                            original.id(),
                            null);
            submission = new Submission(1, preview.confirmationToken(), List.of(choice), List.of());
        } else {
            submission = stack(id, 1);
        }
        submit(id, submission).andExpect(status().isOk());
        if (!originalOnly)
            procurement.productReview(
                    user(2, "PRODUCT_OPS"), id, new PolicyReviewRequest(2, 1, "APPROVE", null));
        procurement.review(
                BUYER, id, new PolicyReviewRequest(originalOnly ? 2 : 3, 1, "APPROVE", null));
        return next;
    }

    @Autowired PolicyTimeAdjustments timeAdjustments;

    @Test
    void
            batchExtensionConfirmsAndReplaysSeparateRetailAndBillionChoicesForTheSameGoodsAndDeadline() {
        configure();
        jdbc.update(
                """
                INSERT INTO user_platform_assignment(tenant_key,perspective,platform_code,user_id,member_kind)
                VALUES ('company','RETAIL','PDD',1,'SUBMITTER')
                """);
        var originals = new java.util.HashMap<String, String>();
        var peers = new java.util.HashMap<String, String>();
        for (var channel : List.of("BILLION", "RETAIL")) {
            for (boolean original : List.of(true, false)) {
                var base =
                        billionForm(
                                original ? "2099-05-01" : "2099-05-11",
                                original ? "2099-05-10" : "2099-05-20",
                                form().goodsForm().cards());
                var request =
                        "BILLION".equals(channel)
                                ? base
                                : new PolicyDraftRequest(
                                        null,
                                        channel,
                                        base.selectedPlatforms(),
                                        "SALES",
                                        List.of("NATIONAL_SUB"),
                                        false,
                                        false,
                                        base.startTime(),
                                        base.endTime(),
                                        null,
                                        List.of(),
                                        base.goodsForm());
                var proposal = policies.create(OWNER, request, null);
                long id = Long.parseLong(proposal.id());
                policies.submit(OWNER, id, direct(proposal));
                procurement.review(BUYER, id, new PolicyReviewRequest(2, 1, "APPROVE", null));
                (original ? originals : peers).put(channel, proposal.id());
            }
        }
        var through = "2099-05-20T23:59:59+08:00";
        var changes =
                timeAdjustments.options(OWNER).stream()
                        .filter(option -> originals.containsValue(option.target().policyId()))
                        .map(option -> new EndAdjustment(option.target(), through, "两渠道分别延期"))
                        .toList();
        assertThat(changes).hasSize(2);
        var preview = timeAdjustments.preview(OWNER, changes);
        var scopes = preview.applicability().scopes();
        assertThat(scopes)
                .extracting(row -> row.scope().perspective())
                .containsExactlyInAnyOrder("BILLION", "RETAIL");
        var choices = new ArrayList<Choice>();
        for (var row : scopes) {
            assertThat(row.scope().platformCode()).isEqualTo("PDD");
            assertThat(row.scope().goodsId()).isEqualTo(1L);
            assertThat(row.segments()).hasSize(1);
            var segment = row.segments().get(0);
            assertThat(segment.through()).isEqualTo(through);
            var selected =
                    "BILLION".equals(row.scope().perspective())
                            ? segment.eligiblePolicyIds()
                            : List.of(peers.get("RETAIL"));
            choices.add(new Choice(row.scope(), through, "SELECT", null, selected));
        }
        assertThatThrownBy(
                        () ->
                                timeAdjustments.apply(
                                        OWNER,
                                        changes,
                                        preview.confirmationToken(),
                                        List.of(choices.get(0), choices.get(0)),
                                        UUID.randomUUID().toString()))
                .isInstanceOf(ApiException.class);
        var key = UUID.randomUUID().toString();
        var completed =
                timeAdjustments.apply(OWNER, changes, preview.confirmationToken(), choices, key);
        assertThat(completed).hasSize(2);
        assertThat(timeAdjustments.apply(OWNER, changes, preview.confirmationToken(), choices, key))
                .isEqualTo(completed);
        for (var channel : List.of("BILLION", "RETAIL")) {
            var expected =
                    channel.equals("BILLION")
                            ? List.of(originals.get(channel), peers.get(channel))
                            : List.of(peers.get(channel));
            assertThat(procurement.effective(BUYER, channel, "PDD", 1, through).policies())
                    .extracting(policy -> policy.winner().id())
                    .containsExactlyInAnyOrderElementsOf(expected);
        }
    }

    @Test
    void directlyExtendedPoliciesUseOneSelectionAndOneResultAcrossConcurrentRetries()
            throws Exception {
        configure();
        var first = draft();
        var second = draft();
        long a = Long.parseLong(first.id());
        long b = Long.parseLong(second.id());
        policies.submit(OWNER, a, direct(first));
        procurement.review(BUYER, a, new PolicyReviewRequest(2, 1, "APPROVE", null));
        policies.submit(OWNER, b, stack(b, 1));
        procurement.productReview(
                user(2, "PRODUCT_OPS"), b, new PolicyReviewRequest(2, 1, "APPROVE", null));
        procurement.review(BUYER, b, new PolicyReviewRequest(3, 1, "APPROVE", null));
        var changes =
                timeAdjustments.options(OWNER).stream()
                        .map(
                                o ->
                                        new EndAdjustment(
                                                o.target(), "2099-05-20T20:01:02+08:00", "活动延期至周末"))
                        .toList();
        assertThat(changes).hasSize(2);
        var shortenFirst =
                List.of(
                        new EndAdjustment(
                                changes.get(0).target(), "2099-05-09T10:00:00+08:00", "拟提前结单"));
        var oldPreview = timeAdjustments.preview(OWNER, shortenFirst);
        var preview = timeAdjustments.preview(OWNER, changes);
        var scope = preview.applicability().scopes().get(0);
        var selected =
                scope.policies().stream()
                        .filter(p -> p.policyCode().equals(first.policyCode() + "（延期）"))
                        .findFirst()
                        .orElseThrow();
        var decisions =
                List.of(
                        new Choice(
                                scope.scope(),
                                scope.segments().get(0).through(),
                                "CHOOSE_ONE",
                                selected.policyId(),
                                null));
        var key = java.util.UUID.randomUUID().toString();
        assertThatThrownBy(
                        () ->
                                timeAdjustments.apply(
                                        OWNER,
                                        changes,
                                        preview.confirmationToken(),
                                        List.of(),
                                        key))
                .isInstanceOf(ApiException.class);
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM policy_apply", Integer.class))
                .isEqualTo(2);
        var start = new CountDownLatch(1);
        Callable<List<PolicyResponse>> call =
                () -> {
                    start.await(5, TimeUnit.SECONDS);
                    return timeAdjustments.apply(
                            OWNER, changes, preview.confirmationToken(), decisions, key);
                };
        var pool = Executors.newFixedThreadPool(2);
        try {
            var x = pool.submit(call);
            var y = pool.submit(call);
            start.countDown();
            var result = x.get(10, TimeUnit.SECONDS);
            assertThat(y.get(10, TimeUnit.SECONDS)).isEqualTo(result);
            assertThat(result).hasSize(2).allMatch(r -> "APPROVED".equals(r.status()));
        } finally {
            pool.shutdownNow();
        }
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM policy_apply", Integer.class))
                .isEqualTo(2);
        // 旧页仍持有首次截止和版本，不会覆盖本批的调整。
        assertThatThrownBy(
                        () ->
                                timeAdjustments.apply(
                                        OWNER,
                                        shortenFirst,
                                        oldPreview.confirmationToken(),
                                        List.of(),
                                        java.util.UUID.randomUUID().toString()))
                .isInstanceOfSatisfying(
                        ApiException.class,
                        error -> assertThat(error.getStatus().value()).isEqualTo(409));
        assertThat(timeAdjustments.options(OWNER))
                .extracting(o -> o.target().policyId())
                .containsExactlyInAnyOrder(first.id(), second.id());
        var live = procurement.effective(BUYER, "BILLION", "PDD", 1, "2099-05-11T00:00:00+08:00");
        assertThat(live.policies()).extracting(p -> p.winner().id()).containsExactly(first.id());
    }

    @Test
    void consecutiveShorteningsAndExtensionKeepTheApprovedOriginalAndEveryChange() {
        configure();
        var original = draft();
        long originalId = Long.parseLong(original.id());
        policies.submit(OWNER, originalId, direct(original));
        procurement.review(BUYER, originalId, new PolicyReviewRequest(2, 1, "APPROVE", null));
        var originalDetail = queries.detail(OWNER, originalId);
        mirror.check(original.policyCode());
        String firstEnd = "2099-05-09T22:12:15+08:00";
        String secondEnd = "2099-05-07T21:00:00+08:00";
        String extendedEnd = "2099-05-08T22:00:00+08:00";

        jdbc.update("UPDATE goods SET policy_name='目录后来使用的新政策名' WHERE id=1");
        var first = adjustLatest(original, originalDetail.form().endTime(), firstEnd);
        mirror.check(original.policyCode());
        var second = adjustLatest(first, firstEnd, secondEnd);
        mirror.check(original.policyCode());
        assertLatestTimelineDeadline(originalDetail.form(), secondEnd);
        assertThat(queries.detail(OWNER, originalId).timeHistory().currentEnd())
                .isEqualTo(secondEnd);
        assertThat(queries.detail(OWNER, originalId).form()).isEqualTo(originalDetail.form());
        assertThat(queries.detail(OWNER, originalId).timeHistory().changes())
                .extracting(row -> row.actualEnd())
                .containsExactly(secondEnd, firstEnd);
        var nextSecond = "2099-05-07T21:00:01+08:00";
        assertThat(procurement.effective(BUYER, "BILLION", "PDD", 1, nextSecond).policies())
                .isEmpty();

        var extended = adjustLatest(second, secondEnd, extendedEnd);
        mirror.check(original.policyCode());
        assertLatestTimelineDeadline(originalDetail.form(), extendedEnd);
        var extendedDetail = queries.detail(OWNER, Long.parseLong(extended.id()));
        assertThat(extendedDetail.form().startTime()).isEqualTo(originalDetail.form().startTime());
        assertThat(extendedDetail.timeHistory().currentEnd()).isEqualTo(extendedEnd);
        assertThat(extendedDetail.form().goodsForm().cards())
                .isEqualTo(originalDetail.form().goodsForm().cards());
        assertThat(extendedDetail.goods()).isEqualTo(originalDetail.goods());
        assertThat(procurement.effective(BUYER, "BILLION", "PDD", 1, secondEnd).policies())
                .extracting(p -> p.winner().id())
                .containsExactly(original.id());
        assertThat(procurement.effective(BUYER, "BILLION", "PDD", 1, nextSecond).policies())
                .extracting(p -> p.winner().id())
                .containsExactly(extended.id());
        assertThat(
                        procurement
                                .effective(BUYER, "BILLION", "PDD", 1, "2099-05-08T22:00:01+08:00")
                                .policies())
                .isEmpty();

        var last = adjustLatest(extended, extendedEnd, "2099-05-08T08:00:00+08:00");
        mirror.check(original.policyCode());
        assertLatestTimelineDeadline(originalDetail.form(), "2099-05-08T08:00:00+08:00");
        assertThat(timeAdjustments.options(OWNER))
                .extracting(o -> o.target().policyId())
                .containsExactly(last.id());
        assertThat(queries.detail(OWNER, originalId).timeHistory().currentEnd())
                .isEqualTo("2099-05-08T08:00:00+08:00");
        assertThat(
                        jdbc.queryForObject(
                                "SELECT 截止时间 FROM "
                                        + FINANCE
                                        + " WHERE 政策编号=? AND 政策名='Reno 12+256'",
                                LocalDateTime.class,
                                original.policyCode()))
                .isEqualTo(LocalDateTime.parse("2099-05-08T08:00:00"));
        assertThat(
                        procurement
                                .effective(BUYER, "BILLION", "PDD", 1, "2099-05-08T08:00:01+08:00")
                                .policies())
                .isEmpty();
    }

    private void assertLatestTimelineDeadline(PolicyDraftRequest filed, String actualEnd) {
        var query =
                new PolicyTimelineQuery(
                        1,
                        "12GB",
                        "256GB",
                        LocalDate.of(2099, 5, 1),
                        LocalDate.of(2099, 5, 31),
                        "BILLION",
                        "PDD");
        for (var result :
                List.of(
                        procurement.subsidyTimeline(BUYER, query),
                        policies.subsidyTimeline(OWNER, query))) {
            assertThat(result.tracks()).hasSize(1);
            var track = result.tracks().get(0);
            assertThat(track.policies()).hasSize(1);
            var policy = track.policies().get(0);
            assertThat(policy.policyFrom()).isEqualTo(filed.startTime());
            assertThat(policy.policyThrough()).isEqualTo(filed.endTime());
            assertThat(policy.effectiveThrough()).isEqualTo(actualEnd);
            assertThat(track.plannedSegments()).hasSize(1);
            var segmentEnd = OffsetDateTime.parse(track.plannedSegments().get(0).endAt());
            assertThat(segmentEnd).isEqualTo(OffsetDateTime.parse(actualEnd).plusSeconds(1));
        }
    }

    @Test
    void staleAdjustmentIsRejectedEvenWhenTheDeadlineHasReturnedToItsOriginalValue() {
        configure();
        var original = draft();
        long id = Long.parseLong(original.id());
        policies.submit(OWNER, id, direct(original));
        procurement.review(BUYER, id, new PolicyReviewRequest(2, 1, "APPROVE", null));
        var stale = timeAdjustments.options(OWNER).get(0).target();
        var change = List.of(new EndAdjustment(stale, "2099-05-07T08:00:00+08:00", "旧页面"));
        var preview = timeAdjustments.preview(OWNER, change);
        var later = "2099-05-15T09:30:00+08:00";
        adjustLatest(original, stale.previousEnd(), later);
        adjustLatest(original, later, stale.previousEnd());
        assertThatThrownBy(
                        () ->
                                timeAdjustments.apply(
                                        OWNER,
                                        change,
                                        preview.confirmationToken(),
                                        List.of(),
                                        java.util.UUID.randomUUID().toString()))
                .isInstanceOfSatisfying(
                        ApiException.class, e -> assertThat(e.getStatus().value()).isEqualTo(409));
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM policy_time_change", Integer.class))
                .isEqualTo(2);
    }

    private PolicyResponse adjustLatest(PolicyResponse source, String previousEnd, String newEnd) {
        var options = timeAdjustments.options(OWNER);
        assertThat(options).extracting(o -> o.target().policyId()).containsExactly(source.id());
        var option = options.get(0);
        assertThat(option.target().previousEnd()).isEqualTo(previousEnd);
        assertThat(option.canExtend()).isTrue();
        assertThat(option.canShorten()).isTrue();
        var changes = List.of(new EndAdjustment(option.target(), newEnd, "核对平台档期"));
        var preview = timeAdjustments.preview(OWNER, changes);
        var key = java.util.UUID.randomUUID().toString();
        var created =
                timeAdjustments.apply(OWNER, changes, preview.confirmationToken(), List.of(), key);
        // 同一请求重放仍返回原单当次的版本。沿用旧核对依据的新请求须重新确认。
        assertThat(
                        timeAdjustments.apply(
                                OWNER, changes, preview.confirmationToken(), List.of(), key))
                .isEqualTo(created);
        assertThatThrownBy(() -> timeAdjustments.preview(OWNER, changes))
                .isInstanceOfSatisfying(
                        ApiException.class,
                        error -> assertThat(error.getStatus().value()).isEqualTo(409));
        assertThatThrownBy(
                        () ->
                                timeAdjustments.apply(
                                        OWNER,
                                        changes,
                                        preview.confirmationToken(),
                                        List.of(),
                                        java.util.UUID.randomUUID().toString()))
                .isInstanceOfSatisfying(
                        ApiException.class,
                        error -> assertThat(error.getStatus().value()).isEqualTo(409));
        assertThat(created)
                .singleElement()
                .satisfies(
                        result -> {
                            assertThat(result.status()).isEqualTo("APPROVED");
                            assertThat(result.id()).isEqualTo(source.id());
                            var adjustment =
                                    queries.detail(OWNER, Long.parseLong(result.id()))
                                            .timeHistory()
                                            .changes()
                                            .get(0);
                            assertThat(adjustment.previousEnd()).isEqualTo(previousEnd);
                            assertThat(adjustment.requestedEnd()).isEqualTo(newEnd);
                        });
        return created.get(0);
    }

    @Test
    void incomingPlatformOwnerCanOnlyShortenAndReceivesNoPredecessorsPrivateDetails() {
        configure();
        var original = draft();
        long id = Long.parseLong(original.id());
        policies.submit(OWNER, id, direct(original));
        procurement.review(BUYER, id, new PolicyReviewRequest(2, 1, "APPROVE", null));
        var stale = timeAdjustments.options(OWNER).get(0);
        var earlyEnd = "2099-05-07T20:00:00+08:00";
        var changes = List.of(new EndAdjustment(stale.target(), earlyEnd, "档期提前结束"));
        var preview = timeAdjustments.preview(OWNER, changes);
        jdbc.update("UPDATE user_platform_assignment SET user_id=6 WHERE user_id=1");
        assertThatThrownBy(
                        () ->
                                timeAdjustments.apply(
                                        OWNER,
                                        changes,
                                        preview.confirmationToken(),
                                        List.of(),
                                        java.util.UUID.randomUUID().toString()))
                .isInstanceOf(ApiException.class);
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM policy_apply", Integer.class)).isOne();
        var next = user(6, "OPERATIONS", "PRODUCT_OPS");
        var granted = timeAdjustments.options(next).get(0);
        assertThat(granted.canShorten()).isTrue();
        assertThat(granted.canExtend()).isFalse();
        var theirs = timeAdjustments.preview(next, changes);
        var applied =
                timeAdjustments
                        .apply(
                                next,
                                changes,
                                theirs.confirmationToken(),
                                List.of(),
                                java.util.UUID.randomUUID().toString())
                        .get(0);
        assertThat(applied.id()).isEqualTo(original.id());
        assertThatThrownBy(() -> queries.detail(next, id)).isInstanceOf(ApiException.class);
        assertThat(queries.detail(OWNER, id).timeHistory().currentEnd()).isEqualTo(earlyEnd);
        var latest = timeAdjustments.options(next);
        assertThat(latest)
                .singleElement()
                .satisfies(
                        o -> {
                            assertThat(o.target().policyId()).isEqualTo(applied.id());
                            assertThat(o.target().previousEnd()).isEqualTo(earlyEnd);
                            assertThat(o.canShorten()).isTrue();
                            assertThat(o.canExtend()).isFalse();
                        });
        var attemptedExtension =
                List.of(
                        new EndAdjustment(
                                latest.get(0).target(), stale.target().previousEnd(), "接手人尝试延长"));
        assertThatThrownBy(() -> timeAdjustments.preview(next, attemptedExtension))
                .isInstanceOf(ApiException.class);
        var anotherCut =
                List.of(
                        new EndAdjustment(
                                latest.get(0).target(), "2099-05-05T12:00:00+08:00", "交接后再次提前结束"));
        var checked = timeAdjustments.preview(next, anotherCut);
        var receipt =
                timeAdjustments
                        .apply(
                                next,
                                anotherCut,
                                checked.confirmationToken(),
                                List.of(),
                                java.util.UUID.randomUUID().toString())
                        .get(0);
        assertThat(receipt.id()).isEqualTo(original.id());
        assertThatThrownBy(() -> queries.detail(next, id)).isInstanceOf(ApiException.class);
        assertThat(timeAdjustments.options(OWNER)).isEmpty();
        jdbc.update("UPDATE user_platform_assignment SET user_id=1 WHERE user_id=6");
        assertThat(timeAdjustments.options(OWNER))
                .singleElement()
                .satisfies(
                        o -> {
                            assertThat(o.target().policyId()).isEqualTo(receipt.id());
                            assertThat(o.canExtend()).isTrue();
                        });
    }

    @Test
    void withdrawalClosesUnsignedPurchaseAndKeepsTheFormalSnapshotDuringRevision()
            throws Exception {
        configure();
        byte[] proof = "%PDF-1.7\npolicy-proof".getBytes(StandardCharsets.US_ASCII);
        var file =
                attachments.upload(
                        new MockMultipartFile("file", "档期.pdf", "application/pdf", proof), OWNER);
        var filed = json.<ObjectNode>valueToTree(form());
        filed.putArray("attachmentInfo").addObject().put("type", "FILE").put("id", file.id());
        var draft = policies.create(OWNER, json.treeToValue(filed, PolicyDraftRequest.class), null);
        long id = Long.parseLong(draft.id());
        policies.submit(OWNER, id, direct(draft));
        var detail = "/api/policies/{id}";
        mvc.perform(get(detail, id).session(session(OWNER)))
                .andExpect(jsonPath("$.canWithdraw").value(true));
        mvc.perform(get("/api/policies/mine").session(session(OWNER)))
                .andExpect(jsonPath("$.items[0].canWithdraw").value(true));
        var withdraw = "/api/policies/{id}/withdraw";
        var request = Map.of("recordVersion", 2, "submissionVersion", 1, "reason", "  平台档期有变  ");
        postAs(user(6, "OPERATIONS"), withdraw, id, request).andExpect(status().isNotFound());
        postAs(BUYER, withdraw, id, request).andExpect(status().isForbidden());
        postAs(OWNER, withdraw, id, Map.of("recordVersion", 1, "submissionVersion", 1))
                .andExpect(status().isConflict());
        postAs(OWNER, withdraw, id, Map.of("recordVersion", 2, "submissionVersion", 2))
                .andExpect(status().isConflict());

        jdbc.update("UPDATE user_info SET name='运营小周' WHERE id=1");
        postAs(OWNER, withdraw, id, request)
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("WITHDRAWN"))
                .andExpect(jsonPath("$.recordVersion").value(3))
                .andExpect(jsonPath("$.submissionVersion").value(1));
        postAs(OWNER, withdraw, id, request).andExpect(status().isConflict());
        var history = "/api/policies/{id}/audit-logs";
        mvc.perform(get(history, id).session(session(OWNER)))
                .andExpect(jsonPath("$.items[0].auditStatus").value("WITHDRAWN"))
                .andExpect(jsonPath("$.items[0].auditorName").doesNotExist())
                .andExpect(jsonPath("$.items[0].auditTime").doesNotExist())
                .andExpect(jsonPath("$.items[0].withdrawnByName").value("运营小周"))
                .andExpect(jsonPath("$.items[0].withdrawnAt").isString())
                .andExpect(jsonPath("$.items[0].withdrawReason").value("平台档期有变"));
        mvc.perform(get(detail, id).session(session(OWNER)))
                .andExpect(jsonPath("$.canWithdraw").value(false))
                .andExpect(jsonPath("$.reviewProgress.status").value("WITHDRAWN"))
                .andExpect(jsonPath("$.reviewProgress.withdrawReason").value("平台档期有变"))
                .andExpect(
                        jsonPath("$.reviewProgress.purchaseReviewers[0].memberStatus")
                                .value("REMOVED"));
        assertThat(
                        jdbc.queryForObject(
                                "SELECT COUNT(*) FROM policy_review_decision WHERE policy_id=?",
                                Integer.class,
                                id))
                .isZero();
        drainDeliveries();
        verifyNoInteractions(remote);
        assertThat(
                        jdbc.queryForList(
                                "SELECT delivery_status FROM policy_review_delivery WHERE policy_id=?",
                                String.class,
                                id))
                .containsOnly("CANCELLED");

        var edit = json.<ObjectNode>valueToTree(form("2099-07"));
        edit.put("recordVersion", 3);
        var saved =
                write(OWNER, put("/api/policies/{id}/draft", id), edit)
                        .andExpect(status().isOk())
                        .andExpect(jsonPath("$.status").value("WITHDRAWN"))
                        .andReturn()
                        .getResponse();
        jdbc.update(
                "INSERT INTO user_platform_assignment(tenant_key,perspective,platform_code,user_id,member_kind) VALUES ('company','BILLION','PDD',6,'MEMBER')");
        var teammate = user(6, "OPERATIONS");
        mvc.perform(get("/api/policies/shared/{id}", id).session(session(teammate)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.canWithdraw").value(false))
                .andExpect(jsonPath("$.form.startTime").value("2099-05-01T00:00:00+08:00"));
        mvc.perform(
                        get("/api/policies/shared")
                                .param("status", "WITHDRAWN")
                                .session(session(teammate)))
                .andExpect(jsonPath("$.items[0].id").value(draft.id()))
                .andExpect(jsonPath("$.items[0].endTime").value("2099-05-10T23:59:59+08:00"));
        assertThat(
                        attachments
                                .downloadShared(id, 1, file.id(), teammate)
                                .resource()
                                .getContentAsByteArray())
                .isEqualTo(proof);
        assertThatThrownBy(() -> attachments.downloadCurrent(id, file.id(), OWNER))
                .isInstanceOf(ApiException.class);
        jdbc.update(
                "UPDATE policy_review_brand_owner SET purchase_user_id=5 WHERE tenant_key='company'");
        var edited = json.readValue(saved.getContentAsByteArray(), PolicyResponse.class);
        submit(id, direct(edited))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.id").value(draft.id()))
                .andExpect(jsonPath("$.submissionVersion").value(2));
        assertThat(members(id, 2)).containsExactly(5L);
        var log = queries.auditLogs(OWNER, id, 1, 10).items().get(1);
        assertThat(
                        attachments
                                .downloadApplicantHistory(
                                        id, Long.parseLong(log.id()), file.id(), OWNER)
                                .resource()
                                .getContentAsByteArray())
                .isEqualTo(proof);
        mvc.perform(get(history + "/{logId}", id, log.id()).session(session(OWNER)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.snapshot.form.startTime").value("2099-05-01T00:00:00+08:00"))
                .andExpect(jsonPath("$.log.withdrawReason").value("平台档期有变"));
    }

    @Test
    void withdrawalRechecksCurrentTenantRoleAndOwnerAfterHandover() throws Exception {
        configure();
        var draft = draft();
        long id = Long.parseLong(draft.id());
        policies.submit(OWNER, id, direct(draft));
        var path = "/api/policies/{id}/withdraw";
        var request = new Withdrawal(2, 1, null);
        var outsider =
                new CurrentUserResponse(
                        OWNER.id(),
                        OWNER.openId(),
                        "other",
                        "同名",
                        List.of("OPERATIONS"),
                        List.of("policy.apply"),
                        null);
        postAs(outsider, path, id, request).andExpect(status().isForbidden());
        jdbc.update("UPDATE user_info SET is_deleted=1 WHERE id=1");
        postAs(OWNER, path, id, request).andExpect(status().isForbidden());
        jdbc.update("UPDATE user_info SET is_deleted=0 WHERE id=1");
        jdbc.update("DELETE FROM sys_user_role WHERE user_id=1");
        com.company.policy.ReviewAccounts.grant(jdbc, 1, "company", "ADMIN");
        mvc.perform(get("/api/policies/{id}", id).session(session(OWNER)))
                .andExpect(jsonPath("$.canWithdraw").value(false));
        postAs(OWNER, path, id, request).andExpect(status().isForbidden());
        com.company.policy.ReviewAccounts.grant(jdbc, 1, "company", "OPERATIONS");
        jdbc.update("UPDATE user_platform_assignment SET user_id=6 WHERE user_id=1");
        postAs(user(6, "OPERATIONS"), path, id, request).andExpect(status().isNotFound());
        postAs(OWNER, path, id, new Withdrawal(2, 1, "原".repeat(513)))
                .andExpect(status().isBadRequest());
        postAs(OWNER, path, id, request).andExpect(status().isOk());
        assertThat(queries.detail(OWNER, id).reviewProgress().withdrawReason()).isNull();
        assertThatThrownBy(() -> policies.preview(OWNER, id, 3)).isInstanceOf(ApiException.class);
    }

    @Test
    void withdrawalRollsBackRoundAssigneesAndDeliveryChangesTogether() {
        configure();
        var draft = draft();
        long id = Long.parseLong(draft.id());
        policies.submit(OWNER, id, direct(draft));
        transactions.executeWithoutResult(
                tx -> {
                    policies.withdraw(OWNER, id, new Withdrawal(2, 1, "重新核对"));
                    assertThat(queries.detail(OWNER, id).reviewProgress().status())
                            .isEqualTo("WITHDRAWN");
                    tx.setRollbackOnly();
                });
        var original = queries.detail(OWNER, id);
        assertThat(original.recordVersion()).isEqualTo(2);
        assertThat(original.canWithdraw()).isTrue();
        assertThat(original.reviewProgress().reviewStage()).isEqualTo("PURCHASE_REVIEW");
        assertThat(original.reviewProgress().purchaseReviewers().get(0).memberStatus())
                .isEqualTo("ACTIVE");
        assertThat(original.reviewProgress().withdrawnAt()).isNull();
        assertThat(
                        jdbc.queryForList(
                                "SELECT delivery_status FROM policy_review_delivery WHERE policy_id=?",
                                String.class,
                                id))
                .containsExactly("PENDING", "PENDING");
    }

    private PolicyResponse pendingProductRound() throws Exception {
        var original = draft();
        long originalId = Long.parseLong(original.id());
        policies.submit(OWNER, originalId, direct(original));
        procurement.review(BUYER, originalId, new PolicyReviewRequest(2, 1, "APPROVE", null));
        var application = draft();
        long id = Long.parseLong(application.id());
        var submitted = policies.submit(OWNER, id, stack(id, 1));
        assertThat(submitted.reviewStage()).isEqualTo("PRODUCT_REVIEW");
        return submitted;
    }

    @Test
    void withdrawalRefusesTheCurrentPendingVersionAfterProductHasSigned() throws Exception {
        configure();
        long id = Long.parseLong(pendingProductRound().id());
        procurement.productReview(
                user(2, "PRODUCT_OPS"), id, new PolicyReviewRequest(2, 1, "APPROVE", null));
        var afterReview = queries.detail(OWNER, id);
        assertThat(afterReview.status()).isEqualTo("PENDING");
        assertThat(afterReview.canWithdraw()).isFalse();
        postAs(OWNER, "/api/policies/{id}/withdraw", id, new Withdrawal(3, 1, null))
                .andExpect(status().isConflict());
        assertThat(queries.detail(OWNER, id).reviewProgress().reviewStage())
                .isEqualTo("PURCHASE_REVIEW");
        assertThat(
                        jdbc.queryForList(
                                "SELECT group_code FROM policy_review_decision WHERE policy_id=?",
                                String.class,
                                id))
                .containsExactly("PRODUCT");
    }

    @ParameterizedTest
    @ValueSource(booleans = {true, false})
    void withdrawalAndTheFirstSignatureHaveOnlyOneWinner(boolean product) throws Exception {
        configure();
        var draft = product ? pendingProductRound() : draft();
        long id = Long.parseLong(draft.id());
        if (!product) policies.submit(OWNER, id, direct(draft));
        var release = new CountDownLatch(1);
        var pool = Executors.newFixedThreadPool(2);
        try {
            var withdrew =
                    pool.submit(
                            () -> {
                                release.await();
                                try {
                                    policies.withdraw(OWNER, id, new Withdrawal(2, 1, null));
                                    return true;
                                } catch (ApiException conflict) {
                                    assertThat(conflict.getStatus().value()).isEqualTo(409);
                                    return false;
                                }
                            });
            var signed =
                    pool.submit(
                            () -> {
                                release.await();
                                var first = new PolicyReviewRequest(2, 1, "APPROVE", null);
                                try {
                                    if (product)
                                        procurement.productReview(
                                                user(2, "PRODUCT_OPS"), id, first);
                                    else procurement.review(BUYER, id, first);
                                    return true;
                                } catch (ApiException conflict) {
                                    assertThat(conflict.getStatus().value()).isIn(404, 409);
                                    return false;
                                }
                            });
            release.countDown();
            boolean withdrawalWon = withdrew.get(15, TimeUnit.SECONDS);
            assertThat(signed.get(15, TimeUnit.SECONDS)).isNotEqualTo(withdrawalWon);
            var state = queries.detail(OWNER, id);
            assertThat(state.recordVersion()).isEqualTo(3);
            assertThat(state.canWithdraw()).isFalse();
            assertThat(state.status())
                    .isEqualTo(withdrawalWon ? "WITHDRAWN" : product ? "PENDING" : "APPROVED");
            assertThat(
                            jdbc.queryForObject(
                                    "SELECT COUNT(*) FROM policy_review_decision WHERE policy_id=?",
                                    Integer.class,
                                    id))
                    .isEqualTo(withdrawalWon ? 0 : 1);
        } finally {
            pool.shutdownNow();
        }
    }

    @ParameterizedTest
    @ValueSource(booleans = {true, false})
    void withdrawalClosesDeliveredInvitationsAndStopsOldProductCallbacks(boolean product)
            throws Exception {
        configure();
        var application = product ? pendingProductRound() : draft();
        long id = Long.parseLong(application.id());
        if (!product) policies.submit(OWNER, id, direct(application));
        String recipient = product ? "open-2" : "open-4";
        String message = "om_signed_invitation";
        when(remote.sendCard(eq(recipient), any(), anyString(), any()))
                .thenAnswer(
                        call -> {
                            call.getArgument(3, Runnable.class).run();
                            return message;
                        });
        when(remote.createTask(eq(recipient), anyString(), anyString(), any()))
                .thenAnswer(
                        call -> {
                            call.getArgument(3, Runnable.class).run();
                            return "task_unsigned_purchase";
                        });
        when(remote.updateCard(eq(message), any())).thenReturn(message);
        when(remote.closeTask(eq("task_unsigned_purchase"), anyString(), any()))
                .thenReturn("task_unsigned_purchase");
        drainDeliveries();
        var sent = ArgumentCaptor.forClass(JsonNode.class);
        verify(remote).sendCard(eq(recipient), sent.capture(), anyString(), any());
        postAs(OWNER, "/api/policies/{id}/withdraw", id, new Withdrawal(2, 1, null))
                .andExpect(status().isOk());
        if (product) {
            var value =
                    sent.getValue().findValues("value").stream()
                            .filter(button -> "APPROVE".equals(button.path("decision").asText()))
                            .findFirst()
                            .orElseThrow();
            var envelope = json.createObjectNode().put("schema", "2.0");
            envelope.putObject("header")
                    .put("tenant_key", "company")
                    .put("app_id", feishu.getAppId())
                    .put("event_type", "card.action.trigger");
            var event = envelope.putObject("event").put("host", "im_message");
            event.putObject("operator").put("open_id", recipient).put("tenant_key", "company");
            event.putObject("context").put("open_message_id", message);
            event.putObject("action").put("tag", "button").set("value", value);
            assertThat(
                            json.valueToTree(callbacks.handleLongConnection(envelope))
                                    .at("/toast/type")
                                    .asText())
                    .isEqualTo("error");
        }
        drainDeliveries();
        var closed = ArgumentCaptor.forClass(JsonNode.class);
        verify(remote).updateCard(eq(message), closed.capture());
        assertTextOnlyNotice(closed.getValue());
        assertThat(closed.getValue().at("/header/title/content").asText()).contains("已撤回");
        if (!product)
            verify(remote).closeTask(eq("task_unsigned_purchase"), eq("申请人已撤回本轮政策"), any());
        assertThat(
                        jdbc.queryForObject(
                                "SELECT COUNT(*) FROM policy_review_decision WHERE policy_id=?",
                                Integer.class,
                                id))
                .isZero();
    }

    @Test
    void withdrawalClosesThePurchaseTaskWhoseReceiptArrivesAfterWithdrawal() {
        configure();
        var draft = draft();
        long id = Long.parseLong(draft.id());
        policies.submit(OWNER, id, direct(draft));
        when(remote.sendCard(eq("open-4"), any(), anyString(), any()))
                .thenAnswer(
                        call -> {
                            call.getArgument(3, Runnable.class).run();
                            return "om_in_flight";
                        });
        when(remote.createTask(eq("open-4"), anyString(), anyString(), any()))
                .thenAnswer(
                        call -> {
                            call.getArgument(3, Runnable.class).run();
                            policies.withdraw(OWNER, id, new Withdrawal(2, 1, null));
                            return "task_in_flight";
                        });
        when(remote.updateCard(eq("om_in_flight"), any())).thenReturn("om_in_flight");
        when(remote.closeTask(eq("task_in_flight"), anyString(), any()))
                .thenReturn("task_in_flight");
        drainDeliveries();
        verify(remote).closeTask(eq("task_in_flight"), eq("申请人已撤回本轮政策"), any());
        assertThat(
                        jdbc.queryForList(
                                "SELECT delivery_status FROM policy_review_delivery WHERE policy_id=? AND event_key='WITHDRAWN'",
                                String.class,
                                id))
                .containsExactly("SENT", "SENT");
    }

    @Test
    void withdrawalRestoresLateReasonAndAccompanyingAdjustmentsAgainstANewPreview()
            throws Exception {
        configure();
        configureLateRecipient();
        var original = draft();
        long originalId = Long.parseLong(original.id());
        policies.submit(OWNER, originalId, direct(original));
        procurement.review(BUYER, originalId, new PolicyReviewRequest(2, 1, "APPROVE", null));
        var draft = draft();
        long id = Long.parseLong(draft.id());
        var asOf = LocalDateTime.parse("2099-05-01T12:00:00");
        try (var clock = time.control()) {
            clock.at(asOf);
            var target =
                    policies.preview(OWNER, id, 1)
                            .applicability()
                            .adjustmentOptions()
                            .get(0)
                            .target();
            var change = new EndAdjustment(target, "2099-05-08T12:00:00+08:00", "缩短原档期");
            var requested = List.of(change);
            var preview =
                    policies.previewAdjusted(
                            OWNER, id, new PolicyDraftRequest.AdjustmentPreview(1, requested));
            var choices =
                    preview.applicability().scopes().stream()
                            .flatMap(
                                    scope ->
                                            scope.segments().stream()
                                                    .map(
                                                            segment ->
                                                                    new Choice(
                                                                            scope.scope(),
                                                                            segment.through(),
                                                                            "SELECT",
                                                                            null,
                                                                            List.of(draft.id()))))
                            .toList();
            assertThat(choices).isNotEmpty();
            policies.submit(
                    OWNER,
                    id,
                    new Submission(1, preview.confirmationToken(), choices, requested, "品牌补发"));
            policies.withdraw(OWNER, id, new Withdrawal(2, 1, null));
            var detail = queries.detail(OWNER, id);
            assertThat(detail.endAdjustments())
                    .singleElement()
                    .satisfies(saved -> assertThat(saved.reason()).isEqualTo(change.reason()));
            assertThat(detail.lateSubmission().reason()).isEqualTo("品牌补发");
            assertThat(queries.detail(OWNER, originalId).timeHistory().changes()).isEmpty();
            var next =
                    policies.previewAdjusted(
                            OWNER, id, new PolicyDraftRequest.AdjustmentPreview(3, requested));
            assertThat(next.restoredDecisions()).containsExactlyElementsOf(choices);
            jdbc.update(
                    "UPDATE policy_review_settings SET late_recipient_user_id=4 WHERE tenant_key='company'");
            var resubmitted =
                    policies.submit(
                            OWNER,
                            id,
                            new Submission(
                                    3,
                                    next.confirmationToken(),
                                    next.restoredDecisions(),
                                    requested,
                                    "补齐后重提"));
            assertThat(resubmitted.submissionVersion()).isEqualTo(2);
            procurement.review(BUYER, id, new PolicyReviewRequest(4, 2, "APPROVE", null));
            assertThat(lateNoticeCount(id, 1)).isZero();
            var secondNotice = lateNoticePayload(id, 2);
            assertThat(secondNotice.path("recipientId").asLong()).isEqualTo(4);
            assertThat(secondNotice.path("subtitle").asText()).contains("撤回重提");
        }
    }

    private List<String> actions(long id, int version) {
        return jdbc.queryForList(
                "SELECT action_type FROM policy_review_delivery WHERE policy_id=? AND version=? ORDER BY action_type",
                String.class,
                id,
                version);
    }

    private List<Long> members(long id, int version) {
        return jdbc.queryForList(
                "SELECT user_id FROM policy_review_member WHERE policy_id=? AND version=? AND group_code IN ('PRODUCT','PURCHASE') ORDER BY user_id",
                Long.class,
                id,
                version);
    }

    private static Submission direct(PolicyResponse draft) {
        return new Submission(draft.recordVersion(), null, List.of(), List.of());
    }

    private PolicyResponse draft() {
        return policies.create(OWNER, form(), null);
    }

    private PolicyDraftRequest form() {
        return form("2099-05");
    }

    private PolicyDraftRequest form(String month) {
        return form(month, new Target("1", "12GB", "256GB", "1"));
    }

    private PolicyDraftRequest form(String month, Target... targets) {
        var card =
                new Card(
                        "c",
                        "COMMON",
                        true,
                        List.of(targets),
                        List.of(new SubsidyPlan("p", "FIXED", "20.00", null, null, null)),
                        List.of(new PlatformAssignment("PDD", "p", null)));
        return billionForm(month + "-01", month + "-10", List.of(card));
    }

    private PolicyDraftRequest specifiedGoods(String from, String through, Target... targets) {
        var cards =
                List.of(targets).stream()
                        .map(
                                target ->
                                        new Card(
                                                "c" + target.goodsId(),
                                                "SPECIFIED",
                                                true,
                                                List.of(target),
                                                List.of(
                                                        new SubsidyPlan(
                                                                "p", "FIXED", "20.00", null, null,
                                                                null)),
                                                List.of(new PlatformAssignment("PDD", "p", 2))))
                        .toList();
        return billionForm(from, through, cards);
    }

    private PolicyDraftRequest billionForm(String from, String through, List<Card> cards) {
        return new PolicyDraftRequest(
                null,
                "BILLION",
                List.of("PDD"),
                null,
                null,
                null,
                null,
                from + "T00:00:00+08:00",
                through + "T23:59:59+08:00",
                null,
                List.of(),
                new GoodsForm(cards));
    }

    private static CurrentUserResponse user(int id, String... roleCodes) {
        return new CurrentUserResponse(
                Integer.toString(id),
                "open-" + id,
                "company",
                "同名",
                java.util.List.of(roleCodes),
                java.util.List.of(),
                null);
    }
}
