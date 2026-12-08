package com.company.policy.controller;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.company.policy.ReviewAccounts;
import com.company.policy.common.exception.ApiException;
import com.company.policy.dto.ChannelPlatform;
import com.company.policy.dto.PolicyTimelineQuery;
import com.company.policy.entity.PolicyConsent;
import com.company.policy.mapper.PolicyReviewMapper;
import com.company.policy.service.AuthorizationService;
import com.company.policy.service.ExecutionNotices;
import com.company.policy.service.LoginSessionService;
import com.company.policy.service.PolicyCoverageService;
import com.company.policy.service.PolicyFeishuSender;
import com.company.policy.service.PolicyTimeAdjustments;
import com.company.policy.service.impl.FinanceMirrorFixture;
import com.company.policy.vo.AuthSessionResponse;
import com.company.policy.vo.CurrentUserResponse;
import com.company.policy.vo.PolicyApplicability;
import com.company.policy.vo.PolicySubsidyTimeline;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.time.Clock;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicLong;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpSession;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;
import org.springframework.test.util.AopTestUtils;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;

@SpringBootTest(
        properties = {
            "spring.config.import=",
            "spring.datasource.url=jdbc:h2:mem:execution_closure;MODE=MySQL;DB_CLOSE_DELAY=-1;DATABASE_TO_LOWER=TRUE",
            "spring.sql.init.schema-locations=classpath:user-info-schema.sql,classpath:catalog-import-schema.sql",
            "feishu.tenant-key=closure-tenant"
        })
@AutoConfigureMockMvc
@Import(FinanceMirrorFixture.class)
class PolicyExecutionClosureTest {
    @Autowired FinanceMirrorFixture mirror;
    private static final String TENANT = "closure-tenant";
    private static final LocalDateTime AT = LocalDateTime.of(2020, 5, 9, 10, 0);
    private static final AtomicLong IDS = new AtomicLong(700);
    @Autowired MockMvc mvc;
    @Autowired JdbcTemplate jdbc;
    @Autowired AuthorizationService roles;
    @Autowired LoginSessionService sessions;
    @Autowired ObjectMapper json;
    @Autowired PolicyCoverageService coverage;
    @Autowired PolicyReviewMapper reviews;
    @Autowired PolicyTimeAdjustments adjustments;
    @MockitoBean Clock clock;
    @MockitoSpyBean ExecutionNotices notices;
    private long goods;
    private Actor owner;
    private Actor admin;
    private Actor buyer;

    private record Actor(long id, MockHttpSession session, CurrentUserResponse account) {}

    @BeforeEach
    void fixtures() {
        at(AT);
        owner = actor("OPERATIONS");
        admin = actor("ADMIN");
        buyer = actor("PURCHASE");
        goods = IDS.incrementAndGet();
        jdbc.update("INSERT INTO brand(id,name) VALUES (?,?)", goods, "品牌" + goods);
        jdbc.update("INSERT INTO series(id,brand_id,name) VALUES (?,?,'系列')", goods, goods);
        jdbc.update(
                "INSERT INTO spu(id,brand_id,series_id,name) VALUES (?,?,?,'测试机型')",
                goods,
                goods,
                goods);
        jdbc.update("INSERT INTO color_dict(id,color_name) VALUES (?,?)", goods, "银色" + goods);
        jdbc.update(
                "INSERT INTO goods(id,brand_id,series_id,spu_id,goods_name,policy_name,ram,rom,color_id,status) VALUES(?,?,?,?,'银色测试机','测试机型 12+256','12GB','256GB',?,1)",
                goods,
                goods,
                goods,
                goods,
                goods);
        jdbc.update(
                "MERGE INTO policy_review_settings(tenant_key,version) KEY(tenant_key) VALUES (?,1)",
                TENANT);
        jdbc.update(
                "INSERT INTO policy_review_brand_owner VALUES (?,?,?,'BY_SERIES',NULL)",
                TENANT,
                goods,
                buyer.id());
        for (String platform : List.of("PDD", "TAOBAO"))
            jdbc.update(
                    "MERGE INTO platform_team(tenant_key,perspective,platform_code) KEY(tenant_key,perspective,platform_code) VALUES (?,'BILLION',?)",
                    TENANT,
                    platform);
    }

    @Test
    void cancellationPreviewsTheRestoredWinnerAndEachPlatformGapAndLeavesTheApproval()
            throws Exception {
        var start = AT.plusDays(1);
        var middle = start.plusHours(1);
        var end = start.plusHours(3);
        long prior = IDS.incrementAndGet();
        long target = IDS.incrementAndGet();
        approved(prior, start, middle, List.of("PDD"), List.of(), false);
        var decision = decision(start, middle, List.of(prior, target), List.of(target));
        approved(target, start, end, List.of("PDD", "TAOBAO"), List.of(decision), false);
        var preview = preview(buyer, target);
        mirror.check(code(prior), code(target));
        assertThat(preview.path("action").asText()).isEqualTo("CANCEL");
        assertThat(preview.has("confirmationToken")).isFalse();
        assertThat(preview.path("effectiveAt").asText()).isEqualTo(time(start));
        var impacts = preview.path("impacts");
        assertThat(impacts.size()).isEqualTo(3);
        assertImpact(
                impacts.get(0), "PDD", start, middle, List.of(code(target)), List.of(code(prior)));
        assertImpact(
                impacts.get(1),
                "PDD",
                middle.plusSeconds(1),
                end,
                List.of(code(target)),
                List.of());
        assertImpact(impacts.get(2), "TAOBAO", start, end, List.of(code(target)), List.of());
        String key = UUID.randomUUID().toString();
        close(buyer, target, 3, "销售计划取消", key).andExpect(status().isNoContent());
        close(buyer, target, 3, "销售计划取消", key).andExpect(status().isNoContent());
        close(buyer, target, 3, "不同原因", key).andExpect(status().isConflict());
        assertThat(
                        jdbc.queryForObject(
                                "SELECT end_time FROM policy_apply WHERE id=?",
                                LocalDateTime.class,
                                target))
                .isEqualTo(start.minusSeconds(1));
        assertThat(
                        jdbc.queryForObject(
                                "SELECT audit_status FROM policy_audit_log WHERE policy_id=?",
                                String.class,
                                target))
                .isEqualTo("APPROVED");
        assertThat(changeCount(target)).isZero();
        assertThat(
                        jdbc.queryForObject(
                                "SELECT COUNT(*) FROM policy_execution_closure WHERE policy_id=? AND direction='CANCEL' AND actor_id=? AND previous_end=? AND actual_end=? AND effective_at=? AND changed_at=? AND reason='销售计划取消'",
                                Integer.class,
                                target,
                                buyer.id(),
                                end,
                                start.minusSeconds(1),
                                start,
                                AT))
                .isOne();
        assertThat(winners("PDD", start)).containsExactly(code(prior));
        mirror.check(code(prior), code(target));
        assertThat(winners("TAOBAO", start)).isEmpty();
        assertThat(
                        jdbc.queryForList(
                                """
                SELECT 政策编号 FROM policy_subsidy_detail
                WHERE 政策编号 IN (?, ?) AND 平台='拼多多' AND 品牌=? AND 系列='系列' AND 型号='测试机型'
                  AND ? BETWEEN 开始时间 AND 截止时间
                """,
                                String.class,
                                code(prior),
                                code(target),
                                "品牌" + goods,
                                start))
                .containsExactly(code(prior));
        close(admin, target, 4, "再办撤销", UUID.randomUUID().toString())
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("POLICY_EXECUTION_CLOSED"));
    }

    @Test
    void retailKeepsTheSurvivingRoundsFrozenChoiceEvenWhenItsOnlyWinnerWasCancelled()
            throws Exception {
        var start = AT.minusHours(3);
        var middle = start.plusHours(1);
        var end = middle.plusHours(1);
        long target = IDS.incrementAndGet();
        long remaining = IDS.incrementAndGet();
        approved(target, start, end, List.of("PDD"), List.of(), false, "RETAIL");
        var scope = PolicyApplicability.Scope.forGoods("RETAIL", "PDD", goods);
        var ids = List.of(Long.toString(target), Long.toString(remaining));
        var groups = List.of(new PolicyApplicability.Group(List.of("LOCAL_SUB"), "SALES", ids));
        var first =
                new PolicyConsent.Decision(
                        scope,
                        time(start),
                        time(middle),
                        PolicyApplicability.Action.SELECT_RETAIL_POLICIES,
                        groups,
                        ids,
                        List.of(ids.get(0)));
        var second =
                new PolicyConsent.Decision(
                        scope,
                        time(middle.plusSeconds(1)),
                        time(end),
                        PolicyApplicability.Action.SELECT_RETAIL_POLICIES,
                        groups,
                        ids,
                        List.of(ids.get(1)));
        approved(remaining, start, end, List.of("PDD"), List.of(first, second), false, "RETAIL");
        var preview = preview(admin, target);
        assertThat(preview.path("impacts").size()).isEqualTo(2);
        assertImpact(
                preview.path("impacts").get(0),
                "PDD",
                start,
                middle,
                List.of(code(target)),
                List.of());
        assertImpact(
                preview.path("impacts").get(1),
                "PDD",
                middle.plusSeconds(1),
                end,
                List.of(code(remaining)),
                List.of(code(remaining)));
        close(admin, target, 3, "取消", UUID.randomUUID().toString())
                .andExpect(status().isNoContent());
        assertThat(coverage.effective(TENANT, "RETAIL", "PDD", goods, middle, null).policies())
                .isEmpty();
        assertThat(coverage.effective(TENANT, "RETAIL", "PDD", goods, end, null).policies())
                .extracting(p -> p.winner().policyCode())
                .containsExactly(code(remaining));
    }

    @Test
    void cancellingALateRoundRemovesItsContinuousRenewalAndRestoresTheOtherPolicy()
            throws Exception {
        long id = IDS.incrementAndGet();
        long other = IDS.incrementAndGet();
        var start = AT.minusDays(3);
        var originalEnd = AT.minusDays(2);
        var handled = AT.minusHours(2);
        var end = AT.plusYears(100);
        approved(id, start, originalEnd, List.of("PDD"), List.of(), true);
        var otherStart = originalEnd.plusHours(1);
        var otherEnd = handled.minusHours(1);
        approved(other, otherStart, otherEnd, List.of("PDD"), List.of(), false);
        var choice = decision(otherStart, otherEnd, List.of(id, other), List.of(id));
        extend(id, originalEnd, end, handled, choice);
        assertThat(winners("PDD", start)).containsExactly(code(id));
        assertThat(winners("PDD", originalEnd)).containsExactly(code(id));
        assertThat(winners("PDD", originalEnd.plusSeconds(1))).containsExactly(code(id));
        assertThat(winners("PDD", otherEnd)).containsExactly(code(id));
        assertThat(winners("PDD", handled.minusSeconds(1))).containsExactly(code(id));
        assertThat(winners("PDD", null)).containsExactly(code(id));
        var preview = preview(admin, id, 4);
        assertThat(preview.path("action").asText()).isEqualTo("CANCEL");
        assertThat(preview.path("effectiveAt").asText()).isEqualTo(time(start));
        var impacts = preview.path("impacts");
        assertThat(impacts.size()).isEqualTo(3);
        assertImpact(
                impacts.get(0),
                "PDD",
                start,
                otherStart.minusSeconds(1),
                List.of(code(id)),
                List.of());
        assertImpact(
                impacts.get(1),
                "PDD",
                otherStart,
                otherEnd,
                List.of(code(id)),
                List.of(code(other)));
        assertImpact(
                impacts.get(2), "PDD", otherEnd.plusSeconds(1), end, List.of(code(id)), List.of());
        var confirmed = AT.plusSeconds(21);
        at(confirmed);
        close(admin, id, 4, "撤销整轮", UUID.randomUUID().toString()).andExpect(status().isNoContent());
        assertThat(
                        jdbc.queryForObject(
                                "SELECT actual_end FROM policy_execution_closure WHERE policy_id=? AND direction='CANCEL' AND changed_at=? AND effective_at=? AND requested_end=actual_end",
                                LocalDateTime.class,
                                id,
                                confirmed,
                                start))
                .isEqualTo(start.minusSeconds(1));
        assertThat(winners("PDD", start)).isEmpty();
        assertThat(winners("PDD", originalEnd)).isEmpty();
        assertThat(winners("PDD", originalEnd.plusSeconds(1))).isEmpty();
        assertThat(winners("PDD", otherEnd)).containsExactly(code(other));
        assertThat(winners("PDD", handled)).isEmpty();
        assertThat(winners("PDD", confirmed.minusSeconds(1))).isEmpty();
        assertThat(winners("PDD", confirmed)).isEmpty();
        assertThat(winners("PDD", end)).isEmpty();
        assertThat(winners("PDD", null)).isEmpty();
        assertThat(timeline(start, end).tracks())
                .singleElement()
                .satisfies(
                        track ->
                                assertThat(track.policies())
                                        .extracting(p -> p.policyCode())
                                        .containsExactly(code(other)));
    }

    @Test
    void readOnlyImpactsCoverTheSameRoundAcrossItsStartLastAndFirstExpiredSeconds()
            throws Exception {
        long id = IDS.incrementAndGet();
        var start = AT.plusSeconds(1);
        var end = AT.plusSeconds(2);
        approved(id, start, end, List.of("PDD"), List.of(), false);
        var future = preview(admin, id);
        at(start);
        assertThat(preview(admin, id)).isEqualTo(future);
        at(end);
        assertThat(preview(admin, id)).isEqualTo(future);
        at(end.plusSeconds(1));
        assertThat(preview(admin, id)).isEqualTo(future);
        close(admin, id, 3, "关闭", UUID.randomUUID().toString()).andExpect(status().isNoContent());
        assertThat(closureCount(id)).isOne();
        assertThat(winners("PDD", start)).isEmpty();
        assertThat(winners("PDD", end)).isEmpty();
    }

    @Test
    void cancellationOfAnOrdinaryLateApprovalCoversItsEntireFiledWindow() throws Exception {
        long id = IDS.incrementAndGet();
        var start = AT.minusDays(6);
        var approvedAt = AT.minusDays(5);
        var end = AT.minusDays(1);
        approved(id, start, end, List.of("PDD"), List.of(), false);
        jdbc.update(
                "UPDATE policy_audit_log SET created_at=? WHERE policy_id=?",
                start.minusHours(1),
                id);
        assertThat(reviews.find(id, TENANT).getExecutionFrom()).isEqualTo(start);
        var preview = preview(buyer, id);
        assertThat(preview.path("effectiveAt").asText()).isEqualTo(time(start));
        assertThat(preview.path("impacts").size()).isOne();
        assertImpact(
                preview.path("impacts").get(0), "PDD", start, end, List.of(code(id)), List.of());
        assertThat(winners("PDD", start.minusSeconds(1))).isEmpty();
        assertThat(winners("PDD", start)).containsExactly(code(id));
        assertThat(winners("PDD", approvedAt)).containsExactly(code(id));
        var track = timeline(start, end).tracks().get(0);
        assertThat(track.policies().get(0).approvedAt()).isEqualTo(time(approvedAt));
        assertThat(track.segments())
                .singleElement()
                .satisfies(
                        segment -> {
                            assertThat(segment.startAt()).isEqualTo(time(start));
                            assertThat(segment.endAt()).isEqualTo(time(end.plusSeconds(1)));
                        });
        close(buyer, id, 3, "撤销整轮", UUID.randomUUID().toString()).andExpect(status().isNoContent());
        assertThat(winners("PDD", start)).isEmpty();
        assertThat(winners("PDD", approvedAt)).isEmpty();
        assertThat(timeline(start, end).tracks()).isEmpty();
    }

    @Test
    void aFrozenSelectionOfACancelledRenewalExpiresAtItsLastFiledSecond() throws Exception {
        long target = IDS.incrementAndGet();
        long remaining = IDS.incrementAndGet();
        var start = AT.minusDays(4);
        var originalEnd = AT.minusDays(3);
        var remainingStart = AT.minusDays(2);
        var extendedEnd = AT.minusHours(12);
        var end = AT.plusHours(4);
        approved(target, start, originalEnd, List.of("PDD"), List.of(), false);
        extend(target, originalEnd, extendedEnd, originalEnd.plusSeconds(1));
        var decision = decision(remainingStart, end, List.of(target, remaining), List.of(target));
        approved(remaining, remainingStart, end, List.of("PDD"), List.of(decision), false);
        jdbc.update(
                "UPDATE policy_audit_log SET created_at=?,audit_time=? WHERE policy_id=?",
                remainingStart.minusHours(2),
                remainingStart.minusHours(1),
                remaining);
        assertThat(winners("PDD", extendedEnd)).containsExactly(code(target));
        assertThat(winners("PDD", extendedEnd.plusSeconds(1))).containsExactly(code(remaining));

        close(admin, target, 4, "撤销已续期原单", UUID.randomUUID().toString())
                .andExpect(status().isNoContent());
        assertThat(winners("PDD", extendedEnd)).isEmpty();
        assertThat(winners("PDD", extendedEnd.plusSeconds(1))).containsExactly(code(remaining));
        assertThat(winners("PDD", AT)).containsExactly(code(remaining));
        var anotherPreview = preview(admin, remaining);
        assertThat(anotherPreview.path("impacts").size()).isEqualTo(2);
        assertImpact(
                anotherPreview.path("impacts").get(0),
                "PDD",
                remainingStart,
                extendedEnd,
                List.of(),
                List.of());
        assertImpact(
                anotherPreview.path("impacts").get(1),
                "PDD",
                extendedEnd.plusSeconds(1),
                end,
                List.of(code(remaining)),
                List.of());
        assertThat(timeline(extendedEnd, end).tracks())
                .singleElement()
                .satisfies(
                        track -> {
                            assertThat(track.policies())
                                    .singleElement()
                                    .satisfies(
                                            policy ->
                                                    assertThat(policy.policyCode())
                                                            .isEqualTo(code(remaining)));
                            assertThat(track.segments())
                                    .anySatisfy(
                                            segment -> {
                                                assertThat(segment.startAt())
                                                        .isEqualTo(
                                                                time(extendedEnd.plusSeconds(1)));
                                                assertThat(segment.adoptedAuditLogIds())
                                                        .containsExactly(
                                                                track.policies()
                                                                        .get(0)
                                                                        .auditLogId());
                                            });
                        });
    }

    @Test
    void directCancellationRechecksVersionsAccountAndBrand() throws Exception {
        long target = IDS.incrementAndGet();
        var start = AT.minusHours(4);
        var end = AT.plusDays(1);
        approved(target, start, end, List.of("PDD"), List.of(), false);
        var key = UUID.randomUUID().toString();
        close(admin, target, 2, "活动撤销", key)
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("POLICY_VERSION_CONFLICT"));
        request(
                        admin,
                        target,
                        "close-execution",
                        Map.of("recordVersion", 3, "submissionVersion", 2, "reason", "活动撤销"),
                        key)
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("POLICY_VERSION_CONFLICT"));
        close(buyer, target, 3, " ", key).andExpect(status().isBadRequest());
        close(buyer, target, 3, "字".repeat(513), key).andExpect(status().isBadRequest());
        close(buyer, target, 3, "行", "abc").andExpect(status().isBadRequest());
        close(buyer, target, 3, "行", null).andExpect(status().isBadRequest());
        close(owner, target, 3, "行", key).andExpect(status().isForbidden());
        jdbc.update(
                "UPDATE policy_review_brand_owner SET purchase_user_id=? WHERE tenant_key=? AND brand_id=?",
                admin.id(),
                TENANT,
                goods);
        close(buyer, target, 3, "行", key).andExpect(status().isForbidden());
        jdbc.update(
                "UPDATE policy_review_brand_owner SET purchase_user_id=? WHERE tenant_key=? AND brand_id=?",
                buyer.id(),
                TENANT,
                goods);
        jdbc.update("UPDATE user_info SET is_deleted=1 WHERE id=?", buyer.id());
        close(buyer, target, 3, "行", key).andExpect(status().isForbidden());
        jdbc.update("UPDATE policy_apply SET is_deleted=1 WHERE id=?", target);
        close(admin, target, 3, "行", key).andExpect(status().isNotFound());
        assertThat(closureCount(target)).isZero();
    }

    @Test
    void anAdministratorCannotCancelAnotherCompanysApprovedRound() throws Exception {
        var tenant = "other-tenant";
        long applicant = IDS.incrementAndGet();
        long approver = IDS.incrementAndGet();
        long id = IDS.incrementAndGet();
        ReviewAccounts.create(
                jdbc, roles, applicant, tenant, "op-" + applicant, "其他企业运营", "OPERATIONS");
        ReviewAccounts.create(
                jdbc, roles, approver, tenant, "buyer-" + approver, "其他企业采购", "PURCHASE");
        approved(
                id,
                AT.minusHours(1),
                AT.plusHours(1),
                List.of("PDD"),
                List.of(),
                false,
                "BILLION",
                tenant,
                applicant,
                approver);
        close(admin, id, 3, "撤销活动", UUID.randomUUID().toString())
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.code").value("POLICY_NOT_FOUND"));
        assertThat(closureCount(id)).isZero();
    }

    @Test
    void directCancellationRemovesPastAndPlannedAdoptionAfterAnotherRoundIsApproved()
            throws Exception {
        long target = IDS.incrementAndGet();
        long other = IDS.incrementAndGet();
        var start = AT.minusHours(2);
        var end = AT.plusHours(2);
        approved(target, start, end, List.of("PDD", "TAOBAO"), List.of(), false);
        int version = reviews.find(target, TENANT).getRecordVersion();
        var pair = List.of(target, other);
        approved(
                other,
                start,
                end,
                List.of("PDD"),
                List.of(decision(start, end, pair, pair)),
                false);
        var before = timeline(start, end).tracks().get(0);
        var targetLog = auditId(target);
        var otherLog = auditId(other);
        assertThat(before.plannedSegments().get(0).startAt()).isEqualTo(time(AT.plusSeconds(1)));
        for (var segments : List.of(before.segments(), before.plannedSegments()))
            assertThat(segments)
                    .flatExtracting(PolicySubsidyTimeline.Segment::adoptedAuditLogIds)
                    .containsExactlyInAnyOrder(targetLog, otherLog);
        assertThat(winners("TAOBAO", start)).containsExactly(code(target));
        assertThat(winners("TAOBAO", end)).containsExactly(code(target));

        close(buyer, target, version, "活动撤销", UUID.randomUUID().toString())
                .andExpect(status().isNoContent());

        var after = timeline(start, end).tracks().get(0);
        for (var segments : List.of(after.segments(), after.plannedSegments()))
            assertThat(segments)
                    .flatExtracting(PolicySubsidyTimeline.Segment::adoptedAuditLogIds)
                    .containsExactly(otherLog);
        assertThat(winners("PDD", AT)).containsExactly(code(other));
        assertThat(winners("TAOBAO", start)).isEmpty();
        assertThat(winners("TAOBAO", end)).isEmpty();
    }

    @Test
    void directCancellationSucceedsWhenAnOverlappingRoundsSelectionCannotBeReplayed()
            throws Exception {
        long target = IDS.incrementAndGet();
        long other = IDS.incrementAndGet();
        var start = AT.minusHours(1);
        var end = AT.plusHours(1);
        approved(target, start, end, List.of("PDD"), List.of(), false, "RETAIL");
        approved(other, start, end, List.of("PDD"), List.of(), false, "RETAIL");
        request(
                        admin,
                        target,
                        "closure-preview",
                        Map.of("recordVersion", 3, "submissionVersion", 1),
                        null)
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("POLICY_RECONFIRM_REQUIRED"));
        close(admin, target, 3, "撤销原活动", UUID.randomUUID().toString())
                .andExpect(status().isNoContent());
        assertThat(coverage.effective(TENANT, "RETAIL", "PDD", goods, AT, null).policies())
                .extracting(p -> p.winner().policyCode())
                .containsExactly(code(other));
    }

    @Test
    void independentShorteningAndClosureOnTheSameVersionPermitOneCommit() throws Exception {
        long id = IDS.incrementAndGet();
        var start = LocalDateTime.of(2099, 3, 1, 0, 0);
        var end = start.plusDays(4);
        approved(id, start, end, List.of("PDD"), List.of(), false);
        jdbc.update(
                "INSERT INTO user_platform_assignment(tenant_key,perspective,platform_code,user_id,member_kind) VALUES (?,'BILLION','PDD',?,'SUBMITTER')",
                TENANT,
                owner.id());
        var auditId = auditId(id);
        var target = new PolicyConsent.Target(Long.toString(id), auditId, time(end), 3);
        var changes =
                List.of(new PolicyConsent.EndAdjustment(target, time(start.plusDays(2)), "缩短活动"));
        var adjustment = adjustments.preview(owner.account(), changes);
        var pool = Executors.newFixedThreadPool(2);
        var together = new CountDownLatch(1);
        try {
            var closing =
                    pool.submit(
                            () -> {
                                together.await(5, TimeUnit.SECONDS);
                                return close(admin, id, 3, "撤销", UUID.randomUUID().toString())
                                        .andReturn()
                                        .getResponse()
                                        .getStatus();
                            });
            var shortening =
                    pool.submit(
                            () -> {
                                together.await(5, TimeUnit.SECONDS);
                                try {
                                    adjustments.apply(
                                            owner.account(),
                                            changes,
                                            adjustment.confirmationToken(),
                                            List.of(),
                                            UUID.randomUUID().toString());
                                    return 204;
                                } catch (ApiException refused) {
                                    return refused.getStatus().value();
                                }
                            });
            together.countDown();
            int closureStatus = closing.get(10, TimeUnit.SECONDS);
            assertThat(List.of(closureStatus, shortening.get(10, TimeUnit.SECONDS)))
                    .containsExactlyInAnyOrder(204, 409);
            assertThat(closureCount(id)).isEqualTo(closureStatus == 204 ? 1 : 0);
            assertThat(changeCount(id)).isEqualTo(closureStatus == 204 ? 0 : 1);
            assertThat(
                            jdbc.queryForObject(
                                    "SELECT record_version FROM policy_apply WHERE id=?",
                                    Integer.class,
                                    id))
                    .isEqualTo(4);
        } finally {
            pool.shutdownNow();
        }
    }

    @Test
    void retriesKeepTheirOperationEvenWhenOnePersonCanBothAdjustAndClose() throws Exception {
        long id = IDS.incrementAndGet();
        var start = LocalDateTime.of(2099, 8, 1, 0, 0);
        var end = start.plusDays(4);
        approved(id, start, end, List.of("TAOBAO"), List.of(), false);
        ReviewAccounts.grant(jdbc, owner.id(), TENANT, "ADMIN");
        jdbc.update(
                "INSERT INTO user_platform_assignment(tenant_key,perspective,platform_code,user_id,member_kind) VALUES (?,'BILLION','TAOBAO',?,'SUBMITTER')",
                TENANT,
                owner.id());
        var option =
                adjustments.options(owner.account()).stream()
                        .filter(o -> o.target().policyId().equals(Long.toString(id)))
                        .findFirst()
                        .orElseThrow();
        var changes =
                List.of(
                        new PolicyConsent.EndAdjustment(
                                option.target(), time(start.plusDays(2)), "活动缩短"));
        var token = adjustments.preview(owner.account(), changes).confirmationToken();
        var adjustmentKey = UUID.randomUUID().toString();
        var saved = adjustments.apply(owner.account(), changes, token, List.of(), adjustmentKey);
        close(owner, id, 4, "活动撤销", adjustmentKey).andExpect(status().isConflict());
        var closureKey = UUID.randomUUID().toString();
        close(owner, id, 4, "活动撤销", closureKey).andExpect(status().isNoContent());
        assertThat(adjustments.apply(owner.account(), changes, token, List.of(), adjustmentKey))
                .isEqualTo(saved);
        assertThatThrownBy(
                        () ->
                                adjustments.apply(
                                        owner.account(), changes, token, List.of(), closureKey))
                .isInstanceOfSatisfying(
                        ApiException.class,
                        ex -> assertThat(ex.getCode()).isEqualTo("POLICY_CREATE_CONFLICT"));
        assertThat(adjustments.options(owner.account()))
                .noneMatch(o -> o.target().policyId().equals(Long.toString(id)));
        assertThat(changeCount(id)).isOne();
        assertThat(closureCount(id)).isOne();
    }

    @Test
    void sameSecondTerminationStopsAdoptionAndOnlyTheExtensionNotificationIsDeliverable()
            throws Exception {
        long id = IDS.incrementAndGet();
        var last = AT.minusSeconds(1);
        approved(id, AT.minusDays(2), last, List.of("PDD"), List.of(), false);
        extend(id, last, AT.plusDays(1), AT);
        long source = IDS.incrementAndGet();
        approved(source, AT, AT.plusDays(1), List.of("TAOBAO"), List.of(), false);
        long sharedId = 1_000_000 + id;
        jdbc.update("UPDATE policy_time_change SET id=? WHERE policy_id=?", sharedId, id);
        jdbc.update(
                """
                INSERT INTO policy_execution_closure
                    (id,policy_id,tenant_key,policy_version,audit_log_id,after_record_version,direction,
                     previous_end,requested_end,actual_end,effective_at,changed_at,reason,actor_id,actor_name,
                     attachment_json,consent_json,source_policy_id,source_version)
                SELECT id,policy_id,tenant_key,policy_version,audit_log_id,5,'TERMINATE',
                     actual_end,?,?,?,?, '渠道停办',?,'采购','[]',consent_json,?,1
                FROM policy_time_change WHERE policy_id=?
                """,
                last,
                last,
                AT,
                AT,
                buyer.id(),
                source,
                id);
        jdbc.update("UPDATE policy_apply SET record_version=5,end_time=? WHERE id=?", last, id);
        var body =
                json.createObjectNode()
                        .put("policy", id)
                        .put("version", 1)
                        .put("changeId", sharedId);
        assertThat(notices.message(TENANT, body.put("kind", "EXTENDED"), AT).text())
                .contains("政策已延期", "重新开展");
        assertThatThrownBy(() -> notices.message(TENANT, body.put("kind", "TERMINATED"), AT))
                .isInstanceOfSatisfying(
                        PolicyFeishuSender.Failure.class,
                        ex -> assertThat(ex.kind()).isEqualTo(PolicyFeishuSender.Kind.OBSOLETE));
        assertThatThrownBy(() -> notices.message(TENANT, body.put("kind", "CANCELLED"), AT))
                .isInstanceOf(PolicyFeishuSender.Failure.class);

        // 构造普通改期编号较大的情形，两次办理在同一秒，最终按原单版本 5 停止采用。
        jdbc.update("UPDATE policy_time_change SET id=? WHERE policy_id=?", sharedId + 1, id);
        assertThat(winners("PDD", last)).containsExactly(code(id));
        assertThat(winners("PDD", AT)).isEmpty();
        close(admin, id, 5, "改办撤销", UUID.randomUUID().toString())
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("POLICY_EXECUTION_CLOSED"));
    }

    @Test
    void twoConcurrentConfirmationsWithOneKeyCommitOnceAndNotificationFailureRollsBack()
            throws Exception {
        long id = IDS.incrementAndGet();
        var start = AT.plusDays(1);
        approved(id, start, start.plusHours(1), List.of("PDD"), List.of(), false);
        var key = UUID.randomUUID().toString();
        ExecutionNotices recorder = AopTestUtils.getUltimateTargetObject(notices);
        doAnswer(
                        invocation -> {
                            invocation.callRealMethod();
                            throw new IllegalStateException("模拟登记通知后事务失败");
                        })
                .doCallRealMethod()
                .when(recorder)
                .timeAdjusted(any());
        close(admin, id, 3, "关闭", key).andExpect(status().is5xxServerError());
        assertThat(closureCount(id)).isZero();
        assertThat(changeCount(id)).isZero();
        assertThat(cancellationNoticeCount(id)).isZero();
        assertThat(
                        jdbc.queryForObject(
                                "SELECT record_version FROM policy_apply WHERE id=?",
                                Integer.class,
                                id))
                .isEqualTo(3);
        var pool = Executors.newFixedThreadPool(2);
        var startTogether = new CountDownLatch(1);
        try {
            java.util.concurrent.Callable<Integer> write =
                    () -> {
                        startTogether.await(5, TimeUnit.SECONDS);
                        return close(admin, id, 3, "关闭", key).andReturn().getResponse().getStatus();
                    };
            var first = pool.submit(write);
            var second = pool.submit(write);
            startTogether.countDown();
            assertThat(first.get(10, TimeUnit.SECONDS)).isEqualTo(204);
            assertThat(second.get(10, TimeUnit.SECONDS)).isEqualTo(204);
            assertThat(closureCount(id)).isOne();
            assertThat(changeCount(id)).isZero();
            assertThat(cancellationNoticeCount(id)).isOne();
        } finally {
            pool.shutdownNow();
        }
    }

    private void at(LocalDateTime value) {
        when(clock.instant()).thenReturn(value.toInstant(ZoneOffset.ofHours(8)));
    }

    private Actor actor(String role) {
        long id = IDS.incrementAndGet();
        String open = "open-" + id;
        ReviewAccounts.create(jdbc, roles, id, TENANT, open, open, role);
        var account =
                new CurrentUserResponse(
                        Long.toString(id), open, TENANT, open, List.of(role), List.of(), null);
        var request = new MockHttpServletRequest();
        sessions.establish(
                request,
                new AuthSessionResponse(account, AT.plusYears(1).toInstant(ZoneOffset.ofHours(8))));
        return new Actor(id, (MockHttpSession) request.getSession(), account);
    }

    private void approved(
            long id,
            LocalDateTime start,
            LocalDateTime end,
            List<String> platforms,
            List<PolicyConsent.Decision> decisions,
            boolean late)
            throws Exception {
        approved(id, start, end, platforms, decisions, late, "BILLION");
    }

    private void approved(
            long id,
            LocalDateTime start,
            LocalDateTime end,
            List<String> platforms,
            List<PolicyConsent.Decision> decisions,
            boolean late,
            String channel)
            throws Exception {
        approved(
                id,
                start,
                end,
                platforms,
                decisions,
                late,
                channel,
                TENANT,
                owner.id(),
                admin.id());
    }

    private void approved(
            long id,
            LocalDateTime start,
            LocalDateTime end,
            List<String> platforms,
            List<PolicyConsent.Decision> decisions,
            boolean late,
            String channel,
            String tenant,
            long applicant,
            long approver)
            throws Exception {
        var approvedAt = late ? start.plusHours(2) : AT.minusDays(5);
        var snapshot = json.createObjectNode();
        snapshot.put("id", Long.toString(id))
                .put("policyCode", code(id))
                .put("applicantId", Long.toString(applicant))
                .put("applicantName", "原申请人")
                .put("submissionVersion", 1);
        var form =
                snapshot.putObject("form")
                        .put("perspective", channel)
                        .put("startTime", time(start))
                        .put("endTime", time(end));
        if ("RETAIL".equals(channel))
            form.put("verifyType", "SALES")
                    .put("estimated", false)
                    .put("contentScene", false)
                    .putArray("sceneTypes")
                    .add("LOCAL_SUB");
        form.set("selectedPlatforms", json.valueToTree(platforms));
        var card =
                form.putObject("goodsForm")
                        .putArray("cards")
                        .addObject()
                        .put("key", "card")
                        .put("cardType", "COMMON")
                        .put("followsOrderPlatforms", true);
        var product =
                Map.of(
                        "goodsId",
                        Long.toString(goods),
                        "spuId",
                        Long.toString(goods),
                        "ram",
                        "12GB",
                        "rom",
                        "256GB");
        card.putArray("targets").add(json.<JsonNode>valueToTree(product));
        card.putArray("subsidyPlans")
                .addObject()
                .put("key", "plan")
                .put("subsidyMode", "FIXED")
                .put("fixedAmount", "10.00");
        var assignments = card.putArray("platformAssignments");
        for (String platform : platforms)
            assignments.addObject().put("platformCode", platform).put("planKey", "plan");
        var catalog =
                snapshot.putArray("goods")
                        .addObject()
                        .put("brandId", Long.toString(goods))
                        .put("brandName", "品牌" + goods)
                        .put("seriesId", Long.toString(goods))
                        .put("seriesName", "系列")
                        .put("goodsName", "银色测试机")
                        .put("modelName", "测试机型")
                        .put("colorName", "银色");
        product.forEach(catalog::put);
        snapshot.set("consent", json.valueToTree(new PolicyConsent(2, List.of(), decisions)));
        if (late)
            snapshot.putObject("lateSubmission")
                    .put("reason", "补提")
                    .put("startTime", time(start))
                    .put("submittedAt", time(start.plusHours(1)))
                    .put("recipientId", Long.toString(applicant))
                    .put("recipientName", "统筹");
        jdbc.update(
                "INSERT INTO policy_apply(id,policy_no,tenant_key,applicant_id,applicant_name,brand_id,series_id,channel_type,platforms,start_time,end_time,status,current_version,record_version) VALUES(?,?,?,?,'原申请人',?,?,?,?,?,?,'APPROVED',1,3)",
                id,
                code(id),
                tenant,
                applicant,
                goods,
                goods,
                channel,
                json.writeValueAsString(platforms),
                start,
                end);
        jdbc.update(
                "INSERT INTO policy_audit_log(policy_id,tenant_key,version,brand_id,series_id,perspective,snapshot_data,audit_status,auditor_id,auditor_name,created_at,audit_time) VALUES(?,?,1,?,?,?,?,'APPROVED',?,'前任采购',?,?)",
                id,
                tenant,
                goods,
                goods,
                channel,
                snapshot.toString(),
                approver,
                approvedAt.minusSeconds(1),
                approvedAt);
        jdbc.update(
                "INSERT INTO policy_review_round(policy_id,version,tenant_key,settings_version,stage,route_json) VALUES (?,1,?,1,'FINISHED',?)",
                id,
                tenant,
                json.writeValueAsString(
                        Map.of("financePolicyNames", Map.of(Long.toString(goods), "测试机型 12+256"))));
        for (String platform : platforms) {
            jdbc.update(
                    "INSERT INTO policy_round_platform(policy_id,version,tenant_key,perspective,platform_code) VALUES (?,1,?,?,?)",
                    id,
                    tenant,
                    channel,
                    platform);
            jdbc.update(
                    "INSERT INTO policy_goods_detail(policy_id,version,brand_id,series_id,platform_code,spu_id,goods_id,ram,rom) VALUES (?,1,?,?,?,?,?,'12GB','256GB')",
                    id,
                    goods,
                    goods,
                    platform,
                    goods,
                    goods);
        }
    }

    private PolicyConsent.Decision decision(
            LocalDateTime start, LocalDateTime end, List<Long> candidates, List<Long> selected) {
        var scope = PolicyApplicability.Scope.forGoods("BILLION", "PDD", goods);
        return new PolicyConsent.Decision(
                scope,
                time(start),
                time(end),
                PolicyApplicability.Action.STACK_OR_CHOOSE,
                List.of(),
                candidates.stream().map(Object::toString).toList(),
                selected.stream().map(Object::toString).toList());
    }

    private void extend(
            long id,
            LocalDateTime before,
            LocalDateTime end,
            LocalDateTime handled,
            PolicyConsent.Decision... decisions)
            throws Exception {
        jdbc.update("UPDATE policy_apply SET record_version=4,end_time=? WHERE id=?", end, id);
        jdbc.update(
                "INSERT INTO policy_time_change(policy_id,tenant_key,policy_version,audit_log_id,after_record_version,direction,previous_end,requested_end,actual_end,effective_at,changed_at,reason,actor_id,actor_name,attachment_json,consent_json,request_key,request_hash) SELECT ?,?,1,id,4,'EXTEND',?,?,?,?,?,'重新开展',?,'原运营','[]',?,?,? FROM policy_audit_log WHERE policy_id=?",
                id,
                TENANT,
                before,
                end,
                end,
                before.plusSeconds(1),
                handled,
                owner.id(),
                json.writeValueAsString(new PolicyConsent(4, List.of(), List.of(decisions))),
                UUID.randomUUID().toString(),
                "a".repeat(64),
                id);
    }

    private String auditId(long id) {
        return jdbc.queryForObject(
                "SELECT id FROM policy_audit_log WHERE policy_id=?", String.class, id);
    }

    private int changeCount(long id) {
        return jdbc.queryForObject(
                "SELECT COUNT(*) FROM policy_time_change WHERE policy_id=?", Integer.class, id);
    }

    private int closureCount(long id) {
        return jdbc.queryForObject(
                "SELECT COUNT(*) FROM policy_execution_closure WHERE policy_id=?",
                Integer.class,
                id);
    }

    private int cancellationNoticeCount(long id) {
        return jdbc.queryForObject(
                "SELECT COUNT(*) FROM policy_review_delivery WHERE tenant_key=? AND event_key LIKE ?",
                Integer.class,
                TENANT,
                "P/" + id + "/CANCELLED/%");
    }

    private List<String> winners(String platform, LocalDateTime at) {
        return coverage.effective(TENANT, "BILLION", platform, goods, at, null).policies().stream()
                .map(p -> p.winner().policyCode())
                .toList();
    }

    private PolicySubsidyTimeline timeline(LocalDateTime from, LocalDateTime through) {
        return coverage.subsidyTimeline(
                TENANT,
                new PolicyTimelineQuery(
                        goods,
                        "12GB",
                        "256GB",
                        from.toLocalDate(),
                        through.toLocalDate(),
                        "BILLION",
                        "PDD"),
                List.of(new ChannelPlatform("BILLION", "PDD")),
                null);
    }

    private void assertImpact(
            JsonNode row,
            String platform,
            LocalDateTime start,
            LocalDateTime end,
            List<String> before,
            List<String> after) {
        assertThat(row.path("platformCode").asText()).isEqualTo(platform);
        assertThat(row.path("scopeLabel").asText()).contains("测试机型", "12GB", "256GB");
        assertThat(row.path("from").asText()).isEqualTo(time(start));
        assertThat(row.path("through").asText()).isEqualTo(time(end));
        assertThat(row.path("beforePolicyCodes")).isEqualTo(json.valueToTree(before));
        assertThat(row.path("afterPolicyCodes")).isEqualTo(json.valueToTree(after));
    }

    @org.junit.jupiter.api.Nested
    class ApprovedAmendments {
        @Autowired com.company.policy.support.policy.PolicyBatchExtensions batchExtensions;
        @Autowired com.company.policy.support.policy.PolicySnapshotCodec snapshots;
        @Autowired com.company.policy.service.CatalogAccess accounts;

        @Test
        void shorteningWithAnotherApplicationUsesTheAmendedStartAndTerms() throws Exception {
            long id = IDS.incrementAndGet();
            var start = AT.plusDays(3);
            var earlier = AT.minusDays(3);
            var end = AT.plusDays(9);
            approved(id, start, end, List.of("PDD"), List.of(), false);
            var body = new java.util.LinkedHashMap<String, Object>();
            body.put("recordVersion", 3);
            body.put("submissionVersion", 1);
            body.put("startTime", time(earlier));
            body.put(
                    "subsidyEdits",
                    List.of(
                            Map.of(
                                    "cardKey",
                                    "card",
                                    "planKey",
                                    "plan",
                                    "field",
                                    "fixedAmount",
                                    "value",
                                    "24")));
            confirmChoices(id, body, id);
            request(admin, id, "amendments", body, UUID.randomUUID().toString())
                    .andExpect(status().isNoContent());
            var signed = snapshots.read(reviews.current(id, TENANT, 1).getSnapshotData());
            var cut =
                    new PolicyConsent.EndAdjustment(
                            new PolicyConsent.Target(Long.toString(id), auditId(id), time(end), 4),
                            time(AT.minusHours(1)),
                            "办理原单缩期",
                            List.of());
            var proposed =
                    signed.withConsent(new PolicyConsent(3, List.of(), List.of(), List.of(cut)));
            var parent = new com.company.policy.entity.PolicyApply();
            parent.setTenantKey(TENANT);
            parent.setId(IDS.incrementAndGet());
            parent.setCurrentVersion(1);
            var plan =
                    batchExtensions
                            .planApproval(
                                    parent,
                                    proposed,
                                    accounts.requireActive(admin.account()),
                                    AT,
                                    false)
                            .get(0);
            assertThat(plan.change().getDirection()).isEqualTo("TERMINATE");
            assertThat(plan.source().form().startTime()).isEqualTo(time(earlier));
            assertThat(
                            plan.source()
                                    .form()
                                    .goodsForm()
                                    .cards()
                                    .get(0)
                                    .subsidyPlans()
                                    .get(0)
                                    .fixedAmount())
                    .isEqualTo("24");
        }

        @Test
        void aCancelledPolicyCanBeEditedWithoutRestoringItsExecution() throws Exception {
            long id = IDS.incrementAndGet();
            var start = AT.plusDays(1);
            approved(id, start, start.plusDays(3), List.of("PDD"), List.of(), false);
            var closureKey = UUID.randomUUID().toString();
            close(admin, id, 3, "活动取消", closureKey).andExpect(status().isNoContent());
            var body = new java.util.LinkedHashMap<String, Object>();
            body.put("recordVersion", 4);
            body.put("submissionVersion", 1);
            body.put("startTime", time(start.minusDays(5)));
            body.put(
                    "subsidyEdits",
                    List.of(
                            Map.of(
                                    "cardKey",
                                    "card",
                                    "planKey",
                                    "plan",
                                    "field",
                                    "fixedAmount",
                                    "value",
                                    "15")));
            confirmChoices(id, body, id);
            request(admin, id, "amendments", body, closureKey).andExpect(status().isConflict());
            request(admin, id, "amendments", body, UUID.randomUUID().toString())
                    .andExpect(status().isNoContent());
            assertThat(winners("PDD", AT)).isEmpty();
            assertThat(winners("PDD", start)).isEmpty();
            assertThat(closureCount(id)).isOne();
        }

        @Test
        void overwritesExpiredSubsidyOnceAndKeepsPurchaseEvidence() throws Exception {
            long id = IDS.incrementAndGet();
            var start = AT.minusDays(5);
            approved(id, start, AT.minusDays(1), List.of("PDD", "TAOBAO"), List.of(), false);
            var body =
                    Map.of(
                            "recordVersion",
                            3,
                            "submissionVersion",
                            1,
                            "subsidyEdits",
                            List.of(
                                    Map.of(
                                            "cardKey",
                                            "card",
                                            "planKey",
                                            "plan",
                                            "field",
                                            "fixedAmount",
                                            "value",
                                            "27.50")));
            var key = UUID.randomUUID().toString();
            request(buyer, id, "amendments", body, key).andExpect(status().isForbidden());
            request(admin, id, "amendments", body, key).andExpect(status().isNoContent());
            request(admin, id, "amendments", body, key).andExpect(status().isNoContent());
            request(admin, id, "amendments", body, UUID.randomUUID().toString())
                    .andExpect(status().isConflict());
            assertThat(
                            jdbc.queryForObject(
                                    "SELECT COUNT(*) FROM policy_amendment WHERE policy_id=?",
                                    Integer.class,
                                    id))
                    .isOne();
            assertThat(
                            jdbc.queryForObject(
                                    "SELECT snapshot_data FROM policy_audit_log WHERE policy_id=?",
                                    String.class,
                                    id))
                    .contains("10.00")
                    .doesNotContain("27.50");
            for (var platform : List.of("PDD", "TAOBAO")) {
                var effective = coverage.effective(TENANT, "BILLION", platform, goods, start, null);
                assertThat(
                                new java.math.BigDecimal(
                                        effective
                                                .policies()
                                                .get(0)
                                                .selections()
                                                .get(0)
                                                .subsidy()
                                                .fixedAmount()))
                        .isEqualByComparingTo("27.50");
            }
            var row = timeline(start, start).tracks().get(0).policies().get(0);
            assertThat(new java.math.BigDecimal(row.selections().get(0).subsidy().fixedAmount()))
                    .isEqualByComparingTo("27.50");
            assertThat(
                            jdbc.queryForList(
                                    """
                    SELECT 平台 FROM policy_subsidy_detail
                    WHERE 政策编号=? AND 固定金额元=27.50 AND ? BETWEEN 开始时间 AND 截止时间
                    """,
                                    String.class,
                                    code(id),
                                    start))
                    .containsExactlyInAnyOrder("拼多多", "淘宝");
            var detail =
                    read(mvc.perform(get("/api/admin/policies/{id}", id).session(buyer.session())));
            assertThat(detail.path("canAmend").booleanValue()).isFalse();
            var amount = detail.at("/snapshot/form/goodsForm/cards/0/subsidyPlans/0/fixedAmount");
            assertThat(new java.math.BigDecimal(amount.textValue())).isEqualByComparingTo("27.50");
            String historyPath = "/api/admin/policies/{id}/amendments";
            mvc.perform(
                            get(historyPath, id)
                                    .param("submissionVersion", "1")
                                    .session(buyer.session()))
                    .andExpect(status().isForbidden())
                    .andExpect(jsonPath("$.code").value("POLICY_AMENDMENT_FORBIDDEN"));
            mvc.perform(
                            get(historyPath, id)
                                    .param("submissionVersion", "2")
                                    .session(admin.session()))
                    .andExpect(status().isNotFound());
            var records =
                    read(
                            mvc.perform(
                                    get(historyPath, id)
                                            .param("submissionVersion", "1")
                                            .session(admin.session())));
            var log = records.path("items").get(0);
            assertThat(new java.math.BigDecimal(log.path("changes").get(0).path("after").asText()))
                    .isEqualByComparingTo("27.50");
            assertThat(log.path("changes").get(0).path("platformCodes")).hasSize(2);
        }

        @Test
        void movingStartEarlierRequiresBothConfirmationsAndReplaysTheNewSeconds() throws Exception {
            long id = IDS.incrementAndGet();
            var start = AT.plusDays(2);
            var earlier = start.minusDays(1);
            approved(id, start, start.plusDays(4), List.of("PDD"), List.of(), false);
            mirror.check(code(id));
            var body = new java.util.LinkedHashMap<String, Object>();
            body.put("recordVersion", 3);
            body.put("submissionVersion", 1);
            body.put("startTime", time(earlier));
            body.put("subsidyEdits", List.of());
            var key = UUID.randomUUID().toString();
            request(admin, id, "amendments", body, key).andExpect(status().isConflict());
            var preview = read(request(admin, id, "amendments/preview", body, null));
            assertThat(preview.path("segments")).isNotEmpty();
            assertThat(preview.path("scopeToken").asText()).isNotBlank();
            body.put("scopeToken", preview.path("scopeToken").asText());
            body.put("selections", List.of());
            request(admin, id, "amendments", body, key).andExpect(status().isConflict());
            var confirmed = read(request(admin, id, "amendments/confirm-range", body, null));
            body.put("confirmationToken", confirmed.path("confirmationToken").asText());
            request(admin, id, "amendments", body, key).andExpect(status().isNoContent());
            assertThat(
                            jdbc.queryForObject(
                                    "SELECT MIN(开始时间) FROM policy_subsidy_detail WHERE 政策编号=?",
                                    LocalDateTime.class,
                                    code(id)))
                    .isEqualTo(earlier);
            mirror.check(code(id));
            assertThat(winners("PDD", earlier.minusSeconds(1))).isEmpty();
            assertThat(winners("PDD", earlier)).containsExactly(code(id));
            assertThat(timeline(earlier, earlier).tracks()).isNotEmpty();
        }

        @Test
        void aChangedCandidateInvalidatesTheConfirmedCoverageAndRetryUsesTheNewSelection()
                throws Exception {
            long id = IDS.incrementAndGet();
            long other = IDS.incrementAndGet();
            var start = AT.plusDays(1);
            approved(id, start, start.plusHours(1), List.of("PDD"), List.of(), false);
            approved(
                    other,
                    start.plusHours(2),
                    start.plusHours(4),
                    List.of("PDD"),
                    List.of(),
                    false);
            var body = new java.util.LinkedHashMap<String, Object>();
            body.put("recordVersion", 3);
            body.put("submissionVersion", 1);
            body.put("subsidyEdits", List.of());
            body.put("endTime", time(start.plusHours(3)));
            confirmChoices(id, body, other);
            var amount =
                    Map.of(
                            "cardKey",
                            "card",
                            "planKey",
                            "plan",
                            "field",
                            "fixedAmount",
                            "value",
                            "18");
            request(
                            admin,
                            other,
                            "amendments",
                            Map.of(
                                    "recordVersion",
                                    3,
                                    "submissionVersion",
                                    1,
                                    "subsidyEdits",
                                    List.of(amount)),
                            UUID.randomUUID().toString())
                    .andExpect(status().isNoContent());
            var key = UUID.randomUUID().toString();
            request(admin, id, "amendments", body, key).andExpect(status().isConflict());
            assertThat(
                            jdbc.queryForObject(
                                    "SELECT COUNT(*) FROM policy_amendment WHERE policy_id=?",
                                    Integer.class,
                                    id))
                    .isZero();
            confirmChoices(id, body, other);
            request(admin, id, "amendments", body, key).andExpect(status().isNoContent());
            assertThat(winners("PDD", start.plusHours(1).plusSeconds(1))).containsExactly(code(id));
            assertThat(winners("PDD", start.plusHours(2))).containsExactly(code(other));
        }

        @Test
        void failedTimeWriteRollsBackBothTheMasterAndTheAmendment() throws Exception {
            long id = IDS.incrementAndGet();
            var start = AT.plusDays(1);
            var end = start.plusHours(4);
            approved(id, start, end, List.of("PDD"), List.of(), false);
            var body = new java.util.LinkedHashMap<String, Object>();
            body.put("recordVersion", 3);
            body.put("submissionVersion", 1);
            body.put("endTime", time(end.minusMinutes(1)));
            body.put("subsidyEdits", List.of());
            confirmChoices(id, body, id);
            ExecutionNotices recorder = AopTestUtils.getUltimateTargetObject(notices);
            doAnswer(
                            call -> {
                                throw new IllegalStateException("模拟改期后的登记失败");
                            })
                    .doCallRealMethod()
                    .when(recorder)
                    .policyAmended(TENANT, id, AT);
            var key = UUID.randomUUID().toString();
            request(admin, id, "amendments", body, key).andExpect(status().is5xxServerError());
            assertThat(
                            jdbc.queryForObject(
                                    "SELECT end_time FROM policy_apply WHERE id=?",
                                    LocalDateTime.class,
                                    id))
                    .isEqualTo(end);
            assertThat(
                            jdbc.queryForObject(
                                    "SELECT COUNT(*) FROM policy_amendment WHERE policy_id=?",
                                    Integer.class,
                                    id))
                    .isZero();
            request(admin, id, "amendments", body, key).andExpect(status().isNoContent());
        }

        private void confirmChoices(long id, java.util.Map<String, Object> body, long selected)
                throws Exception {
            body.remove("confirmationToken");
            body.remove("scopeToken");
            body.remove("selections");
            var first = read(request(admin, id, "amendments/preview", body, null));
            var choices = new java.util.ArrayList<Object>();
            for (var row : first.path("segments")) {
                if (row.path("selectable").asBoolean())
                    choices.add(
                            Map.of(
                                    "key",
                                    row.path("key").asText(),
                                    "selectedPolicyIds",
                                    List.of(Long.toString(selected))));
            }
            body.put("selections", choices);
            body.put("scopeToken", first.path("scopeToken").asText());
            var second = read(request(admin, id, "amendments/confirm-range", body, null));
            body.put("confirmationToken", second.path("confirmationToken").asText());
        }

        @Test
        void anOrdinaryExtensionAfterMovingTheWholeApprovedWindowEarlierMatchesTheTimeline()
                throws Exception {
            long id = IDS.incrementAndGet();
            var originalStart = AT.plusDays(20);
            var earlier = AT.plusDays(1);
            var revisedEnd = earlier.plusDays(2);
            approved(
                    id, originalStart, originalStart.plusDays(3), List.of("PDD"), List.of(), false);
            var body = new java.util.LinkedHashMap<String, Object>();
            body.put("recordVersion", 3);
            body.put("submissionVersion", 1);
            body.put("startTime", time(earlier));
            body.put("endTime", time(revisedEnd));
            confirmChoices(id, body, id);
            request(admin, id, "amendments", body, UUID.randomUUID().toString())
                    .andExpect(status().isNoContent());
            var extendedAt = AT.plusMinutes(1);
            extend(id, revisedEnd, revisedEnd.plusDays(5), extendedAt);
            jdbc.update(
                    "UPDATE policy_time_change SET after_record_version=5 WHERE policy_id=?", id);
            jdbc.update("UPDATE policy_apply SET record_version=5 WHERE id=?", id);
            var query = revisedEnd.plusDays(2);
            at(extendedAt.minusSeconds(1));
            assertThat(timeline(query, query).tracks()).isEmpty();
            assertThat(winners("PDD", query)).isEmpty();
            at(extendedAt);
            assertThat(timeline(query, query).tracks()).isNotEmpty();
            assertThat(winners("PDD", query)).containsExactly(code(id));
        }

        @Test
        void aRetroactiveMoveCanBeReplayedWithTheChangesKnownAtEachNoticeTime() throws Exception {
            long id = IDS.incrementAndGet();
            var original = AT.plusDays(12);
            var businessAt = AT.minusDays(1);
            approved(id, original, original.plusDays(1), List.of("PDD"), List.of(), false);
            var scopes = List.of(PolicyApplicability.Scope.forGoods("BILLION", "PDD", goods));
            var first = new java.util.LinkedHashMap<String, Object>();
            first.put("recordVersion", 3);
            first.put("submissionVersion", 1);
            first.put("startTime", time(businessAt));
            first.put("endTime", time(businessAt.plusHours(2)));
            confirmChoices(id, first, id);
            request(admin, id, "amendments", first, UUID.randomUUID().toString())
                    .andExpect(status().isNoContent());
            assertThat(
                            coverage.adoptedScopes(
                                    TENANT, id, "BILLION", scopes, businessAt, AT.minusSeconds(1)))
                    .isEmpty();
            assertThat(coverage.adoptedScopes(TENANT, id, "BILLION", scopes, businessAt, AT))
                    .isEqualTo(scopes);

            at(AT.plusMinutes(1));
            var second = new java.util.LinkedHashMap<String, Object>();
            second.put("recordVersion", 4);
            second.put("submissionVersion", 1);
            second.put("startTime", time(original.plusDays(3)));
            second.put("endTime", time(original.plusDays(4)));
            confirmChoices(id, second, id);
            request(admin, id, "amendments", second, UUID.randomUUID().toString())
                    .andExpect(status().isNoContent());
            assertThat(coverage.adoptedScopes(TENANT, id, "BILLION", scopes, businessAt, AT))
                    .isEqualTo(scopes);
            assertThat(
                            coverage.adoptedScopes(
                                    TENANT, id, "BILLION", scopes, businessAt, AT.plusMinutes(1)))
                    .isEmpty();
        }

        @Test
        void concurrentAdminEditsKeepOneVersionAndOneAuditRecord() throws Exception {
            long id = IDS.incrementAndGet();
            approved(id, AT.minusDays(2), AT.plusDays(1), List.of("PDD"), List.of(), false);
            var otherAdmin = actor("ADMIN");
            var startTogether = new CountDownLatch(1);
            var threads = Executors.newFixedThreadPool(2);
            try {
                var statuses = new java.util.ArrayList<java.util.concurrent.Future<Integer>>();
                for (var handler : List.of(admin, otherAdmin)) {
                    var amount = handler == admin ? "22.0" : "33.00";
                    var body =
                            Map.of(
                                    "recordVersion",
                                    3,
                                    "submissionVersion",
                                    1,
                                    "subsidyEdits",
                                    List.of(
                                            Map.of(
                                                    "cardKey",
                                                    "card",
                                                    "planKey",
                                                    "plan",
                                                    "field",
                                                    "fixedAmount",
                                                    "value",
                                                    amount)));
                    statuses.add(
                            threads.submit(
                                    () -> {
                                        startTogether.await();
                                        return request(
                                                        handler,
                                                        id,
                                                        "amendments",
                                                        body,
                                                        UUID.randomUUID().toString())
                                                .andReturn()
                                                .getResponse()
                                                .getStatus();
                                    }));
                }
                startTogether.countDown();
                assertThat(
                                List.of(
                                        statuses.get(0).get(10, TimeUnit.SECONDS),
                                        statuses.get(1).get(10, TimeUnit.SECONDS)))
                        .containsExactlyInAnyOrder(204, 409);
                assertThat(
                                jdbc.queryForObject(
                                        "SELECT COUNT(*) FROM policy_amendment WHERE policy_id=?",
                                        Integer.class,
                                        id))
                        .isOne();
                assertThat(
                                jdbc.queryForObject(
                                        "SELECT record_version FROM policy_apply WHERE id=?",
                                        Integer.class,
                                        id))
                        .isEqualTo(4);
            } finally {
                threads.shutdownNow();
            }
        }

        private JsonNode read(ResultActions response) throws Exception {
            return json.readTree(
                    response.andExpect(status().isOk())
                            .andReturn()
                            .getResponse()
                            .getContentAsByteArray());
        }
    }

    private JsonNode preview(Actor actor, long id) throws Exception {
        return preview(actor, id, 3);
    }

    private JsonNode preview(Actor actor, long id, int version) throws Exception {
        var result =
                request(
                                actor,
                                id,
                                "closure-preview",
                                Map.of("recordVersion", version, "submissionVersion", 1),
                                null)
                        .andExpect(status().isOk())
                        .andReturn();
        return json.readTree(result.getResponse().getContentAsByteArray());
    }

    private ResultActions close(Actor actor, long id, int recordVersion, String reason, String key)
            throws Exception {
        return request(
                actor,
                id,
                "close-execution",
                Map.of("recordVersion", recordVersion, "submissionVersion", 1, "reason", reason),
                key);
    }

    private ResultActions request(Actor actor, long id, String path, Object body, String key)
            throws Exception {
        var request =
                post("/api/admin/policies/" + id + "/" + path)
                        .session(actor.session())
                        .header("Origin", "http://localhost:5173")
                        .header("X-Policy-Request", "1")
                        .contentType("application/json")
                        .content(json.writeValueAsBytes(body));
        if (key != null) request.header("Idempotency-Key", key);
        return mvc.perform(request);
    }

    private static String time(LocalDateTime time) {
        return time.format(DateTimeFormatter.ofPattern("uuuu-MM-dd'T'HH:mm:ss'+08:00'"));
    }

    private static String code(long id) {
        return "ZC-%06d".formatted(id);
    }
}
