package com.company.policy.controller;

import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

import com.company.policy.service.LoginSessionService;
import com.company.policy.vo.AuthSessionResponse;
import com.company.policy.vo.CurrentUserResponse;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.time.Instant;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.mock.web.*;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;

@SpringBootTest(
        properties = {
            "spring.config.import=",
            "feishu.tenant-key=company",
            "spring.datasource.url=jdbc:h2:mem:review_round;MODE=MySQL;DB_CLOSE_DELAY=-1;DATABASE_TO_LOWER=TRUE",
            "spring.sql.init.schema-locations=classpath:user-info-schema.sql,classpath:catalog-import-schema.sql"
        })
@AutoConfigureMockMvc
class PolicyReviewRoundTest {
    @Autowired com.company.policy.service.AuthorizationService roles;
    @TempDir static Path storage;

    @DynamicPropertySource
    static void storage(DynamicPropertyRegistry properties) {
        properties.add("policy.storage.root", storage::toString);
    }

    @Autowired MockMvc mvc;
    @Autowired JdbcTemplate jdbc;
    @Autowired ObjectMapper json;
    @Autowired LoginSessionService sessions;

    @BeforeEach
    void seed() {
        jdbc.update("MERGE INTO brand(id,name) KEY(id) VALUES(80000,'测试品牌')");
        jdbc.update("MERGE INTO series(id,brand_id,name) KEY(id) VALUES(80000,80000,'测试系列')");
        for (var table :
                java.util.List.of(
                        "policy_review_decision",
                        "policy_review_member",
                        "policy_review_round",
                        "policy_execution_closure",
                        "policy_time_change",
                        "policy_round_platform",
                        "policy_audit_log",
                        "policy_apply",
                        "sys_user_role",
                        "user_info")) jdbc.update("DELETE FROM " + table);
        for (int i = 1; i <= 7; i++) {
            com.company.policy.ReviewAccounts.create(
                    jdbc,
                    roles,
                    i,
                    i == 7 ? "outside" : "company",
                    "user-" + i,
                    "成员" + i,
                    fixtureRole(i));
        }
        jdbc.update(
                """
                INSERT INTO policy_apply(brand_id,series_id,id,tenant_key,policy_no,applicant_id,applicant_name,channel_type,status,current_version,record_version)
                VALUES(80000,80000,101,'company','first',1,'申请人','RETAIL','PENDING',1,2)
                """);
        round(1);
        assign(1, 2, "PRODUCT", "ACTIVE");
        assign(1, 3, "PRODUCT", "REMOVED");
        assign(1, 4, "PURCHASE", "ACTIVE");
    }

    private void round(int version) {
        jdbc.update(
                "INSERT INTO policy_audit_log(brand_id,series_id,perspective,tenant_key,policy_id,version,snapshot_data) VALUES(80000,80000,'RETAIL','company',101,?,?)",
                version,
                "{\"id\":\"101\",\"submissionVersion\":"
                        + version
                        + ",\"form\":{\"specialRemark\":\"第"
                        + version
                        + "轮\"}}");
        jdbc.update(
                """
                INSERT INTO policy_review_round(tenant_key,policy_id,version,settings_version,stage,route_json)
                VALUES('company',101,?,1,'PRODUCT_REVIEW','{"requiresProductReview":true,"summary":"京东替换"}')
                """,
                version);
    }

    private void assign(int version, int user, String group, String state) {
        jdbc.update(
                """
                INSERT INTO policy_review_member(tenant_key,policy_id,version,group_code,user_id,display_name,member_status)
                VALUES('company',101,?,?,?,'指派时姓名',?)
                """,
                version,
                group,
                user,
                state);
    }

    private MockHttpSession session(int user) {
        var request = new MockHttpServletRequest();
        var account =
                new CurrentUserResponse(
                        Integer.toString(user),
                        "user-" + user,
                        user == 7 ? "outside" : "company",
                        "成员" + user,
                        java.util.List.of(fixtureRole(user)),
                        java.util.List.of(),
                        null);
        sessions.establish(
                request, new AuthSessionResponse(account, Instant.now().plusSeconds(600)));
        return (MockHttpSession) request.getSession();
    }

    private static String fixtureRole(int user) {
        return switch (user) {
            case 1 -> "OPERATIONS";
            case 4 -> "PURCHASE";
            case 6 -> "ADMIN";
            default -> "PRODUCT_OPS";
        };
    }

    private ResultActions detail(int user, int version) throws Exception {
        return mvc.perform(
                get("/api/policy-reviews/101")
                        .param("submissionVersion", "" + version)
                        .session(session(user)));
    }

    private ResultActions file(int user, int version, String id) throws Exception {
        return mvc.perform(
                get("/api/policy-reviews/101/attachments/{file}/content", id)
                        .param("submissionVersion", "" + version)
                        .session(session(user)));
    }

    @Test
    void aDirectSubmissionShowsItsRecordedPurchaseStage() throws Exception {
        jdbc.update("DELETE FROM policy_review_member WHERE group_code='PRODUCT'");
        jdbc.update(
                """
                UPDATE policy_review_round SET stage='PURCHASE_REVIEW', route_json=? WHERE policy_id=101 AND version=1
                """,
                """
                {"requiresProductReview":false,"summary":"本单由采购直审。","changes":[{
                  "perspective":"RETAIL","kind":"UNCHANGED","scope":{"perspective":"RETAIL","platformCode":"JD","goodsId":"8001"},
                  "from":"2026-12-01T00:00:00","through":"2026-12-01T23:59:59",
                  "before":[{"policyId":"17"}],"after":[{"policyId":"17"}],"added":[],"removed":[],"retained":[{"policyId":"17"}]}]}
                """);
        detail(4, 1)
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.reviewStage").value("PURCHASE_REVIEW"))
                .andExpect(jsonPath("$.changeSummary.requiresProductReview").value(false))
                .andExpect(jsonPath("$.changes[0].before[0].policyId").value("17"))
                .andExpect(jsonPath("$.changes[0].after[0].policyId").value("17"))
                .andExpect(jsonPath("$.changes[0].candidates").isArray())
                .andExpect(jsonPath("$.changes[0].candidates").isEmpty());
    }

    @Test
    void detailReflectsCurrentAuthorityAndReadOnlyRoles() throws Exception {
        detail(2, 1).andExpect(status().isNotFound());
        detail(6, 1)
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.changeSummary.summary").value("京东替换"))
                .andExpect(jsonPath("$.allowedActions.length()").value(0))
                .andExpect(jsonPath("$.productReviewers.length()").value(2))
                .andExpect(jsonPath("$.purchaseReviewers[0].userId").value("4"));
        for (int reader : new int[] {1, 6}) {
            detail(reader, 1)
                    .andExpect(status().isOk())
                    .andExpect(jsonPath("$.allowedActions").isEmpty());
        }
        detail(4, 1).andExpect(status().isNotFound());
        detail(5, 1).andExpect(status().isNotFound());
        detail(7, 1).andExpect(status().isForbidden());
        detail(2, 2).andExpect(status().isNotFound());
        mvc.perform(get("/api/policy-reviews/101").session(session(2)))
                .andExpect(status().isBadRequest());
        mvc.perform(get("/api/policy-reviews/101").param("submissionVersion", "1"))
                .andExpect(status().isUnauthorized());
        jdbc.update("UPDATE user_info SET is_deleted=1 WHERE id=2");
        detail(2, 1).andExpect(status().isForbidden());
    }

    @Test
    void readOnlyPeersSeeTheSignerAndOnlyEligibleBuyersCanDecide() throws Exception {
        jdbc.update("UPDATE policy_review_member SET member_status='HANDLED' WHERE user_id=2");
        jdbc.update("UPDATE policy_review_member SET member_status='PEER_HANDLED' WHERE user_id=3");
        jdbc.update(
                """
                INSERT INTO policy_review_decision(policy_id,version,tenant_key,group_code,member_id,decision)
                SELECT policy_id,version,tenant_key,group_code,id,'APPROVE' FROM policy_review_member WHERE user_id=2
                """);
        jdbc.update("UPDATE policy_review_round SET stage='PURCHASE_REVIEW'");
        mvc.perform(get("/api/policy-reviews/my-product-decisions").session(session(2)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.total").value(1))
                .andExpect(jsonPath("$.items[0].policyCode").value("ZC-000101"))
                .andExpect(jsonPath("$.items[0].decisions[0].submissionVersion").value(1))
                .andExpect(jsonPath("$.items[0].decisions[0].decision").value("APPROVE"));
        mvc.perform(get("/api/policy-reviews/my-product-decisions").session(session(3)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.total").value(0));
        detail(3, 1).andExpect(status().isNotFound());
        for (int user : new int[] {2}) {
            detail(user, 1)
                    .andExpect(status().isOk())
                    .andExpect(jsonPath("$.allowedActions").isEmpty())
                    .andExpect(jsonPath("$.productReviewers[0].decision").value("APPROVE"))
                    .andExpect(jsonPath("$.productReviewers[1].decision").doesNotExist())
                    .andExpect(
                            jsonPath("$.productReviewers[1].memberStatus").value("PEER_HANDLED"));
        }
        detail(4, 1).andExpect(jsonPath("$.allowedActions.length()").value(2));
        jdbc.update("DELETE FROM sys_user_role WHERE user_id=4");
        detail(4, 1).andExpect(status().isNotFound());
    }

    private String uploadEvidence(byte[] bytes) throws Exception {
        var upload =
                mvc.perform(
                                multipart("/api/attachments")
                                        .file(
                                                new MockMultipartFile(
                                                        "file", "证明.pdf", "application/pdf", bytes))
                                        .header("Origin", "http://localhost:5173")
                                        .header("X-Policy-Request", "1")
                                        .session(session(1)))
                        .andExpect(status().isCreated())
                        .andReturn()
                        .getResponse();
        return json.readTree(upload.getContentAsString()).path("id").asText();
    }

    private void approveAndExtendWithEvidence(String fileId) throws Exception {
        String previous = "2099-12-30 00:00:00", end = "2099-12-31 00:00:00";
        jdbc.update(
                "UPDATE policy_apply SET status='APPROVED',end_time=?,record_version=3 WHERE id=101",
                end);
        jdbc.update("UPDATE policy_review_round SET stage='FINISHED' WHERE policy_id=101");
        jdbc.update(
                "UPDATE policy_review_member SET member_status='HANDLED' WHERE policy_id=101 AND user_id IN (2,4)");
        jdbc.update(
                "INSERT INTO policy_review_decision(policy_id,version,tenant_key,group_code,member_id,decision) SELECT policy_id,version,tenant_key,group_code,id,'APPROVE' FROM policy_review_member WHERE policy_id=101 AND user_id IN (2,4)");
        jdbc.update(
                """
                UPDATE policy_audit_log SET audit_status='APPROVED', auditor_id=4, auditor_name='采购',
                    audit_time=CURRENT_TIMESTAMP, snapshot_data=? WHERE policy_id=101
                """,
                """
                {"id":"101","submissionVersion":1,"form":{"endTime":"2099-12-30T00:00:00+08:00"}}
                """);
        jdbc.update(
                """
                INSERT INTO policy_time_change(id,policy_id,tenant_key,policy_version,audit_log_id,
                   after_record_version,direction,previous_end,requested_end,actual_end,effective_at,changed_at,
                   reason,actor_id,actor_name,attachment_json,consent_json,request_key,request_hash)
                SELECT 200,policy_id,tenant_key,version,id,3,'EXTEND',?,?,?, '2099-12-30 00:00:01',
                   CURRENT_TIMESTAMP,'平台延续',1,'成员1',?,'{}','request-1','hash' FROM policy_audit_log
                   WHERE policy_id=101 AND version=1
                """,
                previous,
                end,
                end,
                json.writeValueAsString(
                        java.util.List.of(
                                java.util.Map.of(
                                        "type", "FILE", "id", fileId, "originalName", "证明.pdf"))));
    }

    @Test
    void changeEvidenceBelongsToTheOriginalPolicyAndItsApprovedRound() throws Exception {
        var bytes = "%PDF-1.7 time change".getBytes(StandardCharsets.UTF_8);
        String fileId = uploadEvidence(bytes);
        String unrelated = uploadEvidence(bytes);
        approveAndExtendWithEvidence(fileId);
        for (int reader : new int[] {1, 4}) {
            detail(reader, 1)
                    .andExpect(status().isOk())
                    .andExpect(
                            jsonPath("$.timeHistory.currentEnd").value("2099-12-31T00:00:00+08:00"))
                    .andExpect(jsonPath("$.timeHistory.changes[0].actorName").value("成员1"))
                    .andExpect(jsonPath("$.allowedActions").isEmpty());
            changeFile(reader, 1, 200, fileId)
                    .andExpect(status().isOk())
                    .andExpect(content().bytes(bytes));
            changeFile(reader, 1, 201, fileId).andExpect(status().isNotFound());
            changeFile(reader, 1, 200, unrelated).andExpect(status().isNotFound());
            changeFile(reader, 2, 200, fileId).andExpect(status().isNotFound());
            file(reader, 1, fileId).andExpect(status().isNotFound());
        }
        changeFile(5, 1, 200, fileId).andExpect(status().isNotFound());
    }

    @Test
    void sameNumberedTimeChangeAndClosureHaveSeparateHistoriesAndEvidence() throws Exception {
        var adjusted = "%PDF-1.7 extension".getBytes(StandardCharsets.UTF_8);
        var cancelled = "%PDF-1.7 cancellation".getBytes(StandardCharsets.UTF_8);
        String adjustmentFile = uploadEvidence(adjusted);
        String closureFile = uploadEvidence(cancelled);
        approveAndExtendWithEvidence(adjustmentFile);
        jdbc.update(
                """
                UPDATE policy_apply SET start_time='2099-12-10 00:00:00',end_time='2099-12-09 23:59:59',
                    record_version=4 WHERE id=101
                """);
        jdbc.update(
                """
                INSERT INTO policy_execution_closure(id,policy_id,tenant_key,policy_version,audit_log_id,
                    after_record_version,direction,previous_end,requested_end,actual_end,effective_at,changed_at,
                    reason,actor_id,actor_name,attachment_json,consent_json,request_key,request_hash)
                SELECT 200,policy_id,tenant_key,version,id,4,'CANCEL','2099-12-31 00:00:00',
                    '2099-12-09 23:59:59','2099-12-09 23:59:59','2099-12-10 00:00:00','2100-01-02 09:19:00',
                    '活动取消',4,'采购',?,'{}','closure-1','hash' FROM policy_audit_log WHERE policy_id=101 AND version=1
                """,
                json.writeValueAsString(
                        java.util.List.of(
                                java.util.Map.of(
                                        "type",
                                        "FILE",
                                        "id",
                                        closureFile,
                                        "originalName",
                                        "证明.pdf"))));
        for (int reader : new int[] {1, 4, 6}) {
            closureFile(reader, 1, closureFile)
                    .andExpect(status().isOk())
                    .andExpect(content().bytes(cancelled));
            changeFile(reader, 1, 200, adjustmentFile)
                    .andExpect(status().isOk())
                    .andExpect(content().bytes(adjusted));
            closureFile(reader, 1, adjustmentFile).andExpect(status().isNotFound());
            changeFile(reader, 1, 200, closureFile).andExpect(status().isNotFound());
            detail(reader, 1)
                    .andExpect(status().isOk())
                    .andExpect(jsonPath("$.status").value("APPROVED"))
                    .andExpect(jsonPath("$.timeHistory.changes.length()").value(1))
                    .andExpect(jsonPath("$.timeHistory.changes[0].direction").value("EXTEND"))
                    .andExpect(
                            jsonPath("$.timeHistory.currentEnd").value("2099-12-09T23:59:59+08:00"))
                    .andExpect(jsonPath("$.executionClosure.id").value("200"))
                    .andExpect(jsonPath("$.executionClosure.action").value("CANCEL"))
                    .andExpect(
                            jsonPath("$.executionClosure.handledAt")
                                    .value("2100-01-02T09:19:00+08:00"))
                    .andExpect(
                            jsonPath("$.executionClosure.effectiveAt")
                                    .value("2099-12-10T00:00:00+08:00"))
                    .andExpect(
                            jsonPath("$.executionClosure.attachmentInfo[0].id").value(closureFile));
        }
        long auditId =
                jdbc.queryForObject(
                        "SELECT id FROM policy_audit_log WHERE policy_id=101 AND version=1",
                        Long.class);
        for (String path :
                new String[] {
                    "/api/policies/101/audit-logs/{log}", "/api/admin/policies/101/audit-logs/{log}"
                }) {
            mvc.perform(get(path, auditId).session(session(path.startsWith("/api/admin/") ? 6 : 1)))
                    .andExpect(status().isOk())
                    .andExpect(jsonPath("$.log.auditStatus").value("APPROVED"))
                    .andExpect(jsonPath("$.timeHistory.changes[0].direction").value("EXTEND"))
                    .andExpect(jsonPath("$.executionClosure.action").value("CANCEL"));
        }
        closureFile(1, 2, closureFile).andExpect(status().isNotFound());
        closureFile(5, 1, closureFile).andExpect(status().isNotFound());
        jdbc.update("UPDATE policy_apply SET is_deleted=1 WHERE id=101");
        closureFile(1, 1, closureFile).andExpect(status().isNotFound());
        mvc.perform(
                        delete("/api/attachments/{id}", closureFile)
                                .header("Origin", "http://localhost:5173")
                                .header("X-Policy-Request", "1")
                                .session(session(1)))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("ATTACHMENT_REFERENCED"));
    }

    private ResultActions closureFile(int reader, int version, String fileId) throws Exception {
        return mvc.perform(
                get(
                                "/api/policy-reviews/101/execution-closures/200/attachments/{fileId}/content",
                                fileId)
                        .param("submissionVersion", Integer.toString(version))
                        .session(session(reader)));
    }

    private ResultActions changeFile(int reader, int version, long changeId, String fileId)
            throws Exception {
        return mvc.perform(
                get(
                                "/api/policy-reviews/101/time-changes/{changeId}/attachments/{fileId}/content",
                                changeId,
                                fileId)
                        .param("submissionVersion", Integer.toString(version))
                        .session(session(reader)));
    }

    @Test
    void downloadChecksTheRequestedRoundItsSnapshotAndCurrentReader() throws Exception {
        var bytes = "%PDF-1.7 review evidence".getBytes(StandardCharsets.UTF_8);
        String id = uploadEvidence(bytes);
        jdbc.update(
                """
                UPDATE policy_audit_log SET snapshot_data=?, audit_status='REJECTED', auditor_id=2, auditor_name='初审',
                  audit_time=CURRENT_TIMESTAMP WHERE version=1
                """,
                "{\"id\":\"101\",\"submissionVersion\":1,\"consent\":{\"endAdjustments\":[{\"attachmentInfo\":[{\"type\":\"FILE\",\"id\":\""
                        + id
                        + "\"}]}]}}");
        jdbc.update("UPDATE policy_review_round SET stage='FINISHED' WHERE version=1");
        jdbc.update("UPDATE policy_review_member SET member_status='HANDLED' WHERE user_id=2");
        jdbc.update("UPDATE policy_apply SET current_version=2,record_version=5 WHERE id=101");
        jdbc.update(
                "INSERT INTO policy_review_decision(policy_id,version,tenant_key,group_code,member_id,decision,reason) SELECT policy_id,version,tenant_key,group_code,id,'REJECT','重新核对' FROM policy_review_member WHERE user_id=2 AND version=1");
        round(2);
        assign(2, 3, "PRODUCT", "ACTIVE");
        for (int user : new int[] {1, 2, 6})
            file(user, 1, id).andExpect(status().isOk()).andExpect(content().bytes(bytes));
        file(4, 1, id).andExpect(status().isNotFound());
        file(2, 2, id).andExpect(status().isNotFound());
        file(3, 2, id).andExpect(status().isNotFound());
        file(5, 1, id).andExpect(status().isNotFound());
        file(7, 1, id).andExpect(status().isForbidden());
        jdbc.update(
                "UPDATE policy_review_member SET member_status='REMOVED' WHERE user_id=3 AND version=1");
        detail(3, 1).andExpect(status().isNotFound());
        file(3, 1, id).andExpect(status().isNotFound());
        jdbc.update("UPDATE policy_apply SET is_deleted=1 WHERE id=101");
        file(2, 1, id).andExpect(status().isNotFound());
        detail(6, 1).andExpect(status().isNotFound());
    }
}
