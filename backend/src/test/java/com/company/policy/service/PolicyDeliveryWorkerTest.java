package com.company.policy.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.*;

import com.company.policy.dto.PolicyDraftRequest.Withdrawal;
import com.company.policy.mapper.PolicyReviewWorkflowMapper;
import com.company.policy.service.PolicyFeishuSender.Delivery;
import com.company.policy.service.PolicyFeishuSender.Failure;
import com.company.policy.service.PolicyFeishuSender.Kind;
import com.company.policy.vo.CurrentUserResponse;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.time.LocalDateTime;
import java.util.*;
import java.util.concurrent.*;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.transaction.support.TransactionTemplate;

@SpringBootTest(
        properties = {
            "spring.config.import=",
            "spring.datasource.url=jdbc:h2:mem:delivery_worker;MODE=MySQL;DB_CLOSE_DELAY=-1;DATABASE_TO_LOWER=TRUE",
            "spring.sql.init.schema-locations=classpath:user-info-schema.sql,classpath:catalog-import-schema.sql",
            "feishu.tenant-key=company",
            "jackyun.import-scheduling-enabled=false",
            "jackyun.clean-scheduling-enabled=false",
            "policy.review-delivery-enabled=false"
        })
class PolicyDeliveryWorkerTest {
    @Autowired com.company.policy.service.AuthorizationService roles;
    @Autowired PolicyDeliveryWorker worker;
    @Autowired PolicyDeliveryAttemptGuard guard;
    @Autowired JdbcTemplate jdbc;
    @Autowired TransactionTemplate tx;
    @Autowired PolicyReviewWorkflowMapper workflow;
    @Autowired PolicyReviewNotifications events;
    @Autowired PolicyApplyService policies;
    @Autowired ObjectMapper json;
    @MockitoBean PolicyFeishuSender sender;

    private final List<Delivery> calls = new CopyOnWriteArrayList<>();

    @BeforeEach
    void prepare() {
        jdbc.update("MERGE INTO brand(id,name) KEY(id) VALUES(80000,'测试品牌')");
        jdbc.update("MERGE INTO series(id,brand_id,name) KEY(id) VALUES(80000,80000,'测试系列')");
        for (var table :
                List.of(
                        "policy_review_delivery",
                        "policy_review_member",
                        "policy_review_round",
                        "policy_execution_closure",
                        "policy_time_change",
                        "policy_round_platform",
                        "policy_audit_log",
                        "policy_apply",
                        "sys_user_role",
                        "user_info")) jdbc.update("DELETE FROM " + table);
        for (int i = 1; i <= 5; i++)
            com.company.policy.ReviewAccounts.create(
                    jdbc,
                    roles,
                    i,
                    "company",
                    "open-" + i,
                    "用户",
                    i == 1 ? "OPERATIONS" : i >= 4 ? "PURCHASE" : "PRODUCT_OPS");
        jdbc.update(
                """
                INSERT INTO policy_apply(brand_id,series_id,id,tenant_key,policy_no,applicant_id,applicant_name,channel_type,status,current_version,record_version)
                VALUES(80000,80000,11,'company','D001',1,'申请人','RETAIL','PENDING',1,2)
                """);
        jdbc.update(
                "INSERT INTO policy_audit_log(brand_id,series_id,perspective,tenant_key,policy_id,version,snapshot_data) VALUES(80000,80000,'RETAIL','company',11,1,'{}')");
        jdbc.update(
                "INSERT INTO policy_review_round(tenant_key,policy_id,version,settings_version,stage,route_json) VALUES('company',11,1,1,'PRODUCT_REVIEW','{}')");
        for (int i = 2; i <= 5; i++)
            jdbc.update(
                    "INSERT INTO policy_review_member(id,policy_id,version,tenant_key,group_code,user_id,display_name,member_status) VALUES(?,11,1,'company',?,?,'成员',?)",
                    i,
                    i >= 4 ? "PURCHASE" : "PRODUCT",
                    i,
                    i == 3 || i == 5 ? "REMOVED" : "ACTIVE");
        doAnswer(
                        call -> {
                            Delivery d = call.getArgument(0);
                            calls.add(d);
                            return d.priorReceipt() != null
                                    ? d.priorReceipt()
                                    : "receipt-" + d.id();
                        })
                .when(sender)
                .send(any());
    }

    @Test
    void trialCardClaimsOnlyTheSelectedRegistrationAndKeepsItsOriginalReceipt() {
        registerSubmitted();
        add("SUBMITTED", "GROUP_MESSAGE", 0);
        String target =
                PolicyFeishuSender.idempotencyKey("company", 11, 1, "SUBMITTED", "SEND_CARD", 2);
        String group =
                PolicyFeishuSender.idempotencyKey(
                        "company", 11, 1, "SUBMITTED", "GROUP_MESSAGE", 0);
        doAnswer(
                        c -> {
                            Delivery item = c.getArgument(0);
                            assertThat(item.memberId()).isEqualTo(2);
                            assertThat(item.idempotencyKey()).isEqualTo(target);
                            guard.prepare(item, item.openId(), "trial-card");
                            return "om_trial";
                        })
                .when(sender)
                .send(any());
        assertThat(worker.processTrialCard(11, 2, target).status()).isEqualTo("NOT_FOUND");
        assertThat(worker.processTrialCard(11, 1, group).status()).isEqualTo("NOT_FOUND");
        var result = worker.processTrialCard(11, 1, target);
        assertThat(result)
                .isEqualTo(new PolicyDeliveryWorker.TrialResult("SENT", "om_trial", null));
        assertThat(worker.processTrialCard(11, 1, target)).isEqualTo(result);

        assertThat(value("attempts", "GROUP_MESSAGE", 0)).isEqualTo("0");
        assertThat(value("payload_json", "SEND_CARD", 2)).contains("trial-card");
        verify(sender).send(any());
        verifyNoMoreInteractions(sender);
    }

    @Test
    void trialStopsForRemovedAssignmentAndRespectsManualReconciliation() {
        registerSubmitted();
        jdbc.update("UPDATE policy_review_member SET member_status='REMOVED' WHERE id=2");
        jdbc.update("UPDATE policy_review_member SET member_status='ACTIVE' WHERE id=3");
        add("SUBMITTED", "SEND_CARD", 3);
        var removed =
                PolicyFeishuSender.idempotencyKey("company", 11, 1, "SUBMITTED", "SEND_CARD", 2);
        var uncertain =
                PolicyFeishuSender.idempotencyKey("company", 11, 1, "SUBMITTED", "SEND_CARD", 3);
        jdbc.update("UPDATE policy_review_member SET member_status='REMOVED' WHERE id=2");
        jdbc.update(
                "UPDATE policy_review_delivery SET delivery_status='UNKNOWN',next_attempt_at=NULL WHERE recipient_key=3");
        assertThat(worker.processTrialCard(11, 1, removed).status()).isEqualTo("CANCELLED");
        assertThat(worker.processTrialCard(11, 1, uncertain).status()).isEqualTo("UNKNOWN");
        verifyNoInteractions(sender);
    }

    @Test
    void rolledBackSubmissionCannotBeClaimedAndOnlyOneWorkerClaimsInFlightCard() throws Exception {
        tx.executeWithoutResult(
                s -> {
                    events.submitted("company", 11, 1, true, "确认段", LocalDateTime.now());
                    s.setRollbackOnly();
                });
        assertThat(worker.processOne()).isFalse();
        add("SUBMITTED", "SEND_CARD", 2);
        var started = new CountDownLatch(1);
        var finish = new CountDownLatch(1);
        doAnswer(
                        c -> {
                            started.countDown();
                            if (!finish.await(8, TimeUnit.SECONDS))
                                throw new AssertionError("模拟发送未释放");
                            return "card-2";
                        })
                .when(sender)
                .send(any());
        var pool = Executors.newSingleThreadExecutor();
        try {
            var one = pool.submit(worker::processOne);
            assertThat(started.await(8, TimeUnit.SECONDS)).isTrue();
            assertThat(worker.processOne()).isFalse();
            finish.countDown();
            assertThat(one.get(8, TimeUnit.SECONDS)).isTrue();
        } finally {
            finish.countDown();
            pool.shutdownNow();
        }
        assertThat(value("receipt_id", "SEND_CARD", 2)).isEqualTo("card-2");
        verify(sender, times(1)).send(any());
    }

    @Test
    void lostCreateResponseReusesStableKeyAndUpdatesWaitForTheIndividualReceipt() {
        registerSubmitted();
        var remote = new HashMap<String, String>();
        doAnswer(
                        c -> {
                            Delivery d = c.getArgument(0);
                            calls.add(d);
                            guard.prepare(d, d.openId(), "same-card");
                            var previous =
                                    remote.putIfAbsent(d.idempotencyKey(), "card-" + d.memberId());
                            if (d.memberId() == 2 && previous == null)
                                throw new Failure(Kind.UNKNOWN, "响应丢失");
                            return remote.get(d.idempotencyKey());
                        })
                .when(sender)
                .send(any());
        assertThat(worker.processOne()).isTrue();
        assertThat(value("delivery_status", "SEND_CARD", 2)).isEqualTo("UNKNOWN");
        due();
        assertThat(worker.processOne()).isTrue();
        assertThat(worker.processOne()).isFalse();
        assertThat(remote).hasSize(1);
        assertThat(
                        calls.stream()
                                .filter(d -> d.memberId() == 2)
                                .map(Delivery::idempotencyKey)
                                .distinct())
                .hasSize(1);
        assertThat(value("receipt_id", "SEND_CARD", 2)).isEqualTo("card-2");

        // 决定落库，所有卡片各自更新。第一次更新失败，仅重试这张卡。
        jdbc.update("UPDATE policy_review_round SET stage='PURCHASE_REVIEW'");
        jdbc.update("UPDATE policy_review_member SET member_status='HANDLED' WHERE id=2");
        tx.executeWithoutResult(
                s ->
                        events.decided(
                                "company",
                                11,
                                1,
                                "PRODUCT",
                                2,
                                "APPROVE",
                                null,
                                LocalDateTime.now()));
        calls.clear();
        doAnswer(
                        c -> {
                            Delivery d = c.getArgument(0);
                            calls.add(d);
                            if (d.memberId() == 2 && calls.size() == 1)
                                throw new Failure(Kind.RETRYABLE, "限频");
                            return d.priorReceipt() == null ? "ext-" + d.id() : d.priorReceipt();
                        })
                .when(sender)
                .send(any());
        drain();
        assertThat(value("delivery_status", "UPDATE_CARD", 2)).isEqualTo("RETRY");
        assertThat(calls.stream().filter(d -> d.action().equals("GROUP_MESSAGE"))).isEmpty();
        assertThat(calls.stream().filter(d -> d.action().equals("SEND_CARD"))).hasSize(1);
        assertThat(calls.stream().filter(d -> d.action().equals("CREATE_TASK"))).hasSize(1);
        due();
        drain();
        assertThat(value("receipt_id", "UPDATE_CARD", 2)).isEqualTo("card-2");
        assertThat(calls).hasSize(4);
        assertThat(
                        jdbc.queryForList(
                                "SELECT task_guid FROM policy_review_member WHERE group_code='PURCHASE' AND member_status='ACTIVE'",
                                String.class))
                .containsExactlyInAnyOrder(value("receipt_id", "CREATE_TASK", 4));
    }

    @Test
    void crashedWorkerOutsideThePlatformWindowRequiresReconciliationWithoutBlindResend() {
        jdbc.update("UPDATE policy_review_round SET stage='PURCHASE_REVIEW'");
        add("SUBMITTED", "CREATE_TASK", 4);
        jdbc.update(
                "UPDATE policy_review_delivery SET delivery_status='SENDING',attempts=1,lease_owner='crashed',lease_until=DATE '2001-01-01',payload_json=?",
                "{\"firstAttemptAt\":\"2001-01-01T00:00:00\"}");
        assertThat(worker.processOne()).isTrue();
        assertThat(value("delivery_status", "CREATE_TASK", 4)).isEqualTo("UNKNOWN");
        assertThat(value("next_attempt_at", "CREATE_TASK", 4)).isNull();
        assertThat(worker.processOne()).isFalse();
        verifyNoInteractions(sender);
    }

    @Test
    void crashBeforeGuardRetriesOnlyTheStillActiveAssignment() {
        registerSubmitted();
        add("SUBMITTED", "SEND_CARD", 3);
        // 模拟两条动作均已领取，但进程在写前指纹落库前退出。
        jdbc.update(
                """
                UPDATE policy_review_delivery SET delivery_status='SENDING',attempts=1,
                  lease_owner='crashed',lease_until=DATE '2001-01-01',payload_json=?
                """,
                "{\"requiresWriteGuard\":true,\"firstAttemptAt\":\"2001-01-01T00:00:00\"}");
        jdbc.update("UPDATE policy_review_member SET member_status='REMOVED' WHERE id=3");
        drain();
        assertThat(value("delivery_status", "SEND_CARD", 2)).isEqualTo("SENT");
        assertThat(value("delivery_status", "SEND_CARD", 3)).isEqualTo("CANCELLED");
        assertThat(calls).singleElement().satisfies(d -> assertThat(d.uncertain()).isFalse());
    }

    @Test
    void duplicateCreationChecksTheTimeWindowAgainImmediatelyBeforeHttpWrite() {
        add("SUBMITTED", "SEND_CARD", 2);
        doAnswer(
                        c -> {
                            Delivery d = c.getArgument(0);
                            if (d.uncertain()) {
                                // 模拟领取时尚在窗口内，构造请求期间时间已超过窗口。
                                var expired =
                                        ((com.fasterxml.jackson.databind.node.ObjectNode)
                                                        d.payload())
                                                .deepCopy();
                                expired.put("firstAttemptAt", "2001-01-01T00:00:00");
                                jdbc.update(
                                        "UPDATE policy_review_delivery SET payload_json=? WHERE id=?",
                                        expired.toString(),
                                        d.id());
                            }
                            guard.prepare(d, d.openId(), "same-card");
                            calls.add(d);
                            throw new Failure(Kind.UNKNOWN, "网络响应丢失");
                        })
                .when(sender)
                .send(any());
        drain();
        due();
        drain();
        assertThat(calls).hasSize(1);
        assertThat(value("delivery_status", "SEND_CARD", 2)).isEqualTo("UNKNOWN");
        assertThat(value("next_attempt_at", "SEND_CARD", 2)).isNull();
    }

    @Test
    void expiredLeaseIsReclaimedAndPrivateCardsRetryIndependentlyOfPersonalTasks() {
        jdbc.update("UPDATE policy_review_round SET stage='PURCHASE_REVIEW'");
        tx.executeWithoutResult(
                s -> events.submitted("company", 11, 1, false, "直接采购", LocalDateTime.now()));
        var first = LocalDateTime.now(java.time.ZoneId.of("Asia/Shanghai")).minusSeconds(95);
        jdbc.update(
                "UPDATE policy_review_delivery SET delivery_status='SENDING',attempts=1,lease_owner='crashed',lease_until=DATE '2001-01-01',payload_json=? WHERE recipient_key=4 AND action_type='CREATE_TASK'",
                "{\"stage\":\"PURCHASE_REVIEW\",\"requestFingerprint\":\"same-task\",\"requestRecipient\":\"open-4\",\"firstAttemptAt\":\""
                        + first
                        + "\"}");
        var seen = new HashSet<String>();
        doAnswer(
                        c -> {
                            Delivery d = c.getArgument(0);
                            calls.add(d);
                            if (d.action().equals("SEND_CARD") && seen.add(d.idempotencyKey()))
                                throw new Failure(Kind.RETRYABLE, "限频");
                            return "recovered-" + d.memberId();
                        })
                .when(sender)
                .send(any());
        drain();
        assertThat(value("delivery_status", "SEND_CARD", 4)).isEqualTo("RETRY");
        assertThat(value("receipt_id", "CREATE_TASK", 4)).isEqualTo("recovered-4");
        due();
        drain();
        assertThat(value("receipt_id", "SEND_CARD", 4)).isEqualTo("recovered-4");
        assertThat(calls.stream().filter(d -> d.memberId() == 4)).hasSize(3);
    }

    @Test
    void creationAcknowledgedAfterDecisionIsClosedWithItsOwnReceipt() throws Exception {
        add("SUBMITTED", "SEND_CARD", 2);
        var started = new CountDownLatch(1);
        var finish = new CountDownLatch(1);
        doAnswer(
                        c -> {
                            Delivery d = c.getArgument(0);
                            calls.add(d);
                            if (d.action().equals("SEND_CARD")) {
                                guard.prepare(d, d.openId(), "same-card");
                                started.countDown();
                                if (!finish.await(8, TimeUnit.SECONDS))
                                    throw new AssertionError("模拟发送未释放");
                                return "late-card";
                            }
                            return d.priorReceipt();
                        })
                .when(sender)
                .send(any());
        var pool = Executors.newSingleThreadExecutor();
        try {
            var sending = pool.submit(worker::processOne);
            assertThat(started.await(8, TimeUnit.SECONDS)).isTrue();
            jdbc.update("UPDATE policy_review_member SET member_status='HANDLED' WHERE id=2");
            add("PRODUCT_DECIDED", "UPDATE_CARD", 2);
            assertThat(worker.processOne()).isFalse();
            jdbc.update(
                    "UPDATE policy_review_delivery SET lease_until=DATE '2001-01-01' WHERE action_type='SEND_CARD'");
            assertThat(worker.processOne()).isTrue();
            assertThat(value("delivery_status", "SEND_CARD", 2)).isEqualTo("UNKNOWN");
            finish.countDown();
            assertThat(sending.get(8, TimeUnit.SECONDS)).isTrue();
            drain();
            assertThat(calls)
                    .extracting(Delivery::action)
                    .containsExactly("SEND_CARD", "UPDATE_CARD");
            assertThat(value("receipt_id", "UPDATE_CARD", 2)).isEqualTo("late-card");
        } finally {
            finish.countDown();
            pool.shutdownNow();
        }
    }

    @Test
    void expiredLeaseOwnerDoesNotOverwriteSuccessorAndItsAckRecoversTheSuccessorsTimeout()
            throws Exception {
        add("SUBMITTED", "SEND_CARD", 2);
        var enteredA = new CountDownLatch(1);
        var enteredB = new CountDownLatch(1);
        var finishA = new CountDownLatch(1);
        var finishB = new CountDownLatch(1);
        doAnswer(
                        c -> {
                            Delivery d = c.getArgument(0);
                            guard.prepare(d, d.openId(), "same-request");
                            if (d.uncertain()) {
                                enteredB.countDown();
                                if (!finishB.await(8, TimeUnit.SECONDS))
                                    throw new AssertionError("模拟重试未释放");
                                throw new Failure(Kind.UNKNOWN, "重试响应丢失");
                            }
                            enteredA.countDown();
                            if (!finishA.await(8, TimeUnit.SECONDS))
                                throw new AssertionError("模拟首次发送未释放");
                            return "original-card";
                        })
                .when(sender)
                .send(any());
        var pool = Executors.newFixedThreadPool(2);
        try {
            var first = pool.submit(worker::processOne);
            assertThat(enteredA.await(8, TimeUnit.SECONDS)).isTrue();
            jdbc.update("UPDATE policy_review_delivery SET lease_until=DATE '2001-01-01'");
            var next = pool.submit(worker::processOne);
            assertThat(enteredB.await(8, TimeUnit.SECONDS)).isTrue();
            finishA.countDown();
            assertThat(first.get(8, TimeUnit.SECONDS)).isTrue();
            assertThat(value("delivery_status", "SEND_CARD", 2)).isEqualTo("SENDING");
            finishB.countDown();
            assertThat(next.get(8, TimeUnit.SECONDS)).isTrue();
            assertThat(value("receipt_id", "SEND_CARD", 2)).isEqualTo("original-card");
            assertThat(worker.processOne()).isFalse();
        } finally {
            finishA.countDown();
            finishB.countDown();
            pool.shutdownNow();
        }
    }

    @org.junit.jupiter.params.ParameterizedTest
    @org.junit.jupiter.params.provider.ValueSource(booleans = {true, false})
    void uncertainRequestCannotBeResentToAChangedRecipientOrWithChangedContent(
            boolean changeRecipient) {
        add("SUBMITTED", "SEND_CARD", 2);
        doAnswer(
                        c -> {
                            Delivery d = c.getArgument(0);
                            String recipient =
                                    d.uncertain() && changeRecipient
                                            ? "other-recipient"
                                            : d.openId();
                            String fingerprint =
                                    d.uncertain() && !changeRecipient
                                            ? "different-card"
                                            : "original";
                            guard.prepare(d, recipient, fingerprint);
                            calls.add(d);
                            throw new Failure(Kind.UNKNOWN, "网络响应丢失");
                        })
                .when(sender)
                .send(any());
        drain();
        due();
        drain();
        for (int member : List.of(2)) {
            assertThat(value("delivery_status", "SEND_CARD", member)).isEqualTo("UNKNOWN");
            assertThat(value("next_attempt_at", "SEND_CARD", member)).isNull();
            assertThat(value("payload_json", "SEND_CARD", member))
                    .contains("open-" + member, "original")
                    .doesNotContain("different-card", "other-recipient");
        }
        assertThat(calls).hasSize(1);
    }

    @Test
    void onlyFinalApprovalCanGenerateABusinessGroupAnnouncement() {
        jdbc.update("UPDATE policy_review_round SET stage='PURCHASE_REVIEW'");
        workflow.register(
                "company",
                11,
                1,
                "SUBMITTED",
                "GROUP_MESSAGE",
                0,
                "{\"stage\":\"PURCHASE_REVIEW\"}",
                LocalDateTime.now());
        add("SUBMITTED", "CREATE_TASK", 4);
        add("SUBMITTED", "CREATE_TASK", 5);
        jdbc.update("UPDATE policy_review_member SET member_status='REMOVED' WHERE id=5");
        drain();
        assertThat(value("delivery_status", "GROUP_MESSAGE", 0)).isEqualTo("CANCELLED");
        assertThat(
                        jdbc.queryForObject(
                                "SELECT COUNT(*) FROM policy_review_delivery WHERE action_type='SEND_CARD'",
                                Integer.class))
                .isZero();
        assertThat(calls).extracting(Delivery::action).containsExactly("CREATE_TASK");
        assertThat(calls).allMatch(d -> "open-4".equals(d.openId()));
    }

    @Test
    void losingTheReviewRoleStopsDeliveryEvenWithAdministratorPermissions() {
        registerSubmitted();
        com.company.policy.RbacFixture.setRole(jdbc, 2, "ADMIN");
        drain();
        assertThat(value("delivery_status", "SEND_CARD", 2)).isEqualTo("FAILED");
        jdbc.update("UPDATE policy_review_round SET stage='PURCHASE_REVIEW'");
        add("SUBMITTED", "CREATE_TASK", 4);
        add("SUBMITTED", "SEND_CARD", 4);
        com.company.policy.RbacFixture.setRole(jdbc, 4, "ADMIN");
        drain();
        assertThat(value("delivery_status", "CREATE_TASK", 4)).isEqualTo("FAILED");
        assertThat(value("delivery_status", "SEND_CARD", 4)).isEqualTo("FAILED");
        verifyNoInteractions(sender);
    }

    @ParameterizedTest
    @CsvSource({"CREATE_TASK,CLOSE_TASK,4", "SEND_CARD,UPDATE_CARD,2"})
    void withdrawnUnknownInvitationClosesOnlyWithItsOriginalReceipt(
            String action, String close, int member) throws Exception {
        prepareLostWithdrawalReceipt(action, member);
        due();
        assertThat(worker.processOne()).isTrue();
        assertThat(value("next_attempt_at", action, member)).isNotNull();
        assertThat(value("delivery_status", close, member)).isEqualTo("PENDING");
        assertThat(value("attempts", action, member)).isEqualTo("1");
        assertThat(worker.processOne()).isFalse();

        String receipt = "original-" + member;
        if ("CREATE_TASK".equals(action)) {
            jdbc.update("UPDATE policy_review_member SET task_guid=? WHERE id=?", receipt, member);
        } else {
            var evidence = (ObjectNode) json.readTree(value("payload_json", action, member));
            evidence.put("lateReceipt", receipt);
            jdbc.update(
                    "UPDATE policy_review_delivery SET payload_json=? WHERE action_type=? AND recipient_key=?",
                    evidence.toString(),
                    action,
                    member);
        }
        drain();
        assertThat(value("receipt_id", action, member)).isEqualTo(receipt);
        assertThat(value("receipt_id", close, member)).isEqualTo(receipt);
        assertThat(calls).extracting(Delivery::action).containsExactly(action, close);
    }

    @ParameterizedTest
    @CsvSource({"CREATE_TASK,CLOSE_TASK,4", "SEND_CARD,UPDATE_CARD,2"})
    void withdrawnUnconfirmedInvitationIsTraceableAfterTheOriginalWindow(
            String action, String close, int member) throws Exception {
        prepareLostWithdrawalReceipt(action, member);
        var evidence = (ObjectNode) json.readTree(value("payload_json", action, member));
        evidence.put("firstAttemptAt", "2001-01-01T00:00:00");
        jdbc.update(
                "UPDATE policy_review_delivery SET payload_json=?,next_attempt_at=NULL WHERE action_type=? AND recipient_key=?",
                evidence.toString(),
                action,
                member);
        assertThat(worker.processOne()).isTrue();
        assertThat(value("delivery_status", action, member)).isEqualTo("UNKNOWN");
        assertThat(value("next_attempt_at", action, member)).isNull();
        assertThat(value("last_error", action, member))
                .contains("人工核对", calls.get(0).idempotencyKey());
        assertThat(value("delivery_status", close, member)).isEqualTo("PENDING");
        assertThat(worker.processOne()).isFalse();
        assertThat(calls).extracting(Delivery::action).containsExactly(action);
    }

    private void prepareLostWithdrawalReceipt(String action, int member) {
        if ("CREATE_TASK".equals(action))
            jdbc.update("UPDATE policy_review_round SET stage='PURCHASE_REVIEW'");
        add("SUBMITTED", action, member);
        doAnswer(
                        call -> {
                            Delivery item = call.getArgument(0);
                            calls.add(item);
                            if (item.priorReceipt() != null) return item.priorReceipt();
                            guard.prepare(item, item.openId(), "original-request-fingerprint");
                            throw new Failure(Kind.UNKNOWN, "飞书已创建，原调用未收到回执。");
                        })
                .when(sender)
                .send(any());
        assertThat(worker.processOne()).isTrue();
        assertThat(value("delivery_status", action, member)).isEqualTo("UNKNOWN");
        var owner =
                new CurrentUserResponse("1", "open-1", "company", "用户", List.of(), List.of(), null);
        policies.withdraw(owner, 11, new Withdrawal(2, 1, null));
    }

    private void registerSubmitted() {
        tx.executeWithoutResult(
                s -> events.submitted("company", 11, 1, true, "确认段", LocalDateTime.now()));
    }

    private void add(String event, String action, int member) {
        workflow.register("company", 11, 1, event, action, member, "{}", LocalDateTime.now());
    }

    private String value(String column, String action, int member) {
        return jdbc.queryForObject(
                "SELECT "
                        + column
                        + " FROM policy_review_delivery WHERE action_type=? AND recipient_key=?",
                String.class,
                action,
                member);
    }

    private void due() {
        jdbc.update(
                "UPDATE policy_review_delivery SET next_attempt_at=DATE '2001-01-01' WHERE next_attempt_at IS NOT NULL");
    }

    private void drain() {
        for (int i = 0; i < 15; i++) if (!worker.processOne()) return;
        throw new AssertionError("投递队列一直未清空");
    }
}
