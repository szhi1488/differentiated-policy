package com.company.policy.controller;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.hamcrest.Matchers.aMapWithSize;
import static org.hamcrest.Matchers.contains;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

import com.company.policy.common.exception.JackyunRateLimitException;
import com.company.policy.dto.GoodsSyncRequest;
import com.company.policy.dto.JackyunGoodsQuery;
import com.company.policy.dto.JackyunGoodsQuery.Phase;
import com.company.policy.dto.PolicyReviewRequest;
import com.company.policy.mapper.GoodsSyncJobMapper;
import com.company.policy.mapper.PolicyApplyMapper;
import com.company.policy.mapper.PolicyReviewMapper;
import com.company.policy.mapper.UserPlatformMapper;
import com.company.policy.service.CatalogCleaningWorker;
import com.company.policy.service.GoodsSyncService;
import com.company.policy.service.JackyunGoodsService;
import com.company.policy.service.LoginSessionService;
import com.company.policy.service.PolicyCoverageService;
import com.company.policy.service.PolicyReviewService;
import com.company.policy.service.PolicyReviewWorkflow;
import com.company.policy.service.UserInfoService;
import com.company.policy.support.policy.PolicyExecutionChange.Kind;
import com.company.policy.support.policy.PolicyRouteSummary;
import com.company.policy.support.policy.PolicySnapshotCodec;
import com.company.policy.support.policy.PolicyTimes;
import com.company.policy.vo.AuthSessionResponse;
import com.company.policy.vo.CurrentUserResponse;
import com.company.policy.vo.JackyunGoodsPage;
import com.company.policy.vo.JackyunGoodsPage.Goods;
import com.company.policy.vo.PolicyApplicability.Policy;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpSession;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;
import org.springframework.test.json.JsonCompareMode;
import org.springframework.test.util.AopTestUtils;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

@SpringBootTest(
        properties = {
            "spring.config.import=",
            "spring.datasource.url=jdbc:h2:mem:catalog_import;MODE=MySQL;DB_CLOSE_DELAY=-1;DATABASE_TO_LOWER=TRUE",
            "spring.sql.init.schema-locations=classpath:user-info-schema.sql,classpath:catalog-import-schema.sql",
            "jackyun.app-key=test-app-key",
            "jackyun.app-secret=test-secret",
            "feishu.tenant-key=test-tenant",
            "jackyun.import-scheduling-enabled=false",
            "jackyun.clean-scheduling-enabled=false"
        })
@AutoConfigureMockMvc
class GoodsSyncIntegrationTest {
    @Autowired UserPlatformMapper submissionPlatforms;
    @MockitoSpyBean PolicyReviewWorkflow submissionWorkflow;
    @MockitoSpyBean PolicyTimes policyTimes;
    @TempDir static Path attachmentDirectory;
    private static final String JOBS = "/api/admin/goods-sync/jobs";
    private static final String CLEANING = "/api/admin/catalog/cleaning";
    private static final String GOODS = "/api/admin/catalog/goods";
    private static final String SOURCES = "/api/admin/source-goods";
    private static final String FINANCE = "policy_subsidy_detail";
    private static final String OPPO = "OPPO手机";
    private static final String ONEPLUS = "一加手机";
    private static final Goods ORIGINAL = goods(" 商品 ", "SAMPLE", "8+128", "分类", "", null, "标签");
    private static final String CURSOR = "2216051345374512129";

    @Autowired MockMvc mvc;
    @Autowired ObjectMapper json;
    @Autowired UserInfoService users;
    @Autowired LoginSessionService sessions;
    @Autowired GoodsSyncService sync;
    @Autowired CatalogCleaningWorker cleaning;
    @Autowired PolicyCoverageService coverage;
    @Autowired PolicyReviewService reviews;
    @Autowired PolicyApplyMapper policyMapper;
    @Autowired PolicyReviewMapper reviewMapper;
    @Autowired PolicySnapshotCodec snapshotCodec;
    @Autowired JdbcTemplate jdbc;
    @Autowired PlatformTransactionManager transactions;
    @MockitoBean JackyunGoodsService upstream;
    private MockHttpSession admin;
    private CurrentUserResponse productReviewer;

    private static final String STATUS_BATCH = GOODS + "/status-batch";

    private ObjectNode batchScope(JsonNode good, String scope, int toStatus) {
        var body =
                json.createObjectNode()
                        .put("scopeType", scope)
                        .put("seriesId", good.path("seriesId").asText())
                        .put("brandName", good.path("brandName").asText())
                        .put("toStatus", toStatus);
        if ("MODEL".equals(scope)) body.set("modelName", good.get("modelName"));
        return body;
    }

    private ObjectNode previewStatusChange(ObjectNode scope, int matched, int changes)
            throws Exception {
        return previewStatusChange(admin, scope, matched, changes);
    }

    private ObjectNode previewStatusChange(
            MockHttpSession actor, ObjectNode scope, int matched, int changes) throws Exception {
        var response =
                mvc.perform(
                                mutation(STATUS_BATCH + "/preview")
                                        .session(actor)
                                        .content(scope.toString()))
                        .andExpect(status().isOk())
                        .andExpect(jsonPath("$.matchedCount").value(matched))
                        .andExpect(jsonPath("$.changeCount").value(changes))
                        .andReturn()
                        .getResponse();
        String version =
                json.readTree(response.getContentAsByteArray()).path("scopeVersion").asText();
        assertThat(version).matches("[0-9a-f]{64}");
        return scope.deepCopy().put("expectedVersion", version);
    }

    private MockHttpSession assignedBatchBuyer(long brand) {
        String openId = "status-batch-owner";
        var buyer = session("test-tenant", openId, "PURCHASE");
        jdbc.update(
                "INSERT INTO policy_review_brand_owner(tenant_key,brand_id,purchase_user_id,product_mode) VALUES ('test-tenant',?,?,'BY_SERIES')",
                brand,
                accountId(openId));
        return buyer;
    }

    @Test
    void selectedGoodsStatusOnlyChangesExplicitGoodsAndBindsTheirIdsToPreview() throws Exception {
        var first = importedGoodForEditing();
        var buyer = assignedBatchBuyer(first.path("brandId").asLong());
        addPendingVariants(first.path("id").asLong(), 2);
        var ids = jdbc.queryForList("SELECT id FROM goods ORDER BY id", String.class);
        var scope = json.createObjectNode().put("scopeType", "GOODS").put("toStatus", 1);
        scope.putArray("goodsIds").add(ids.get(2)).add(ids.get(0));
        var confirmed = previewStatusChange(buyer, scope, 2, 2);
        var numericId = confirmed.deepCopy();
        numericId.putArray("goodsIds").add(ids.get(2)).add(Long.parseLong(ids.get(0)));
        mvc.perform(putGoods(STATUS_BATCH, numericId).session(buyer))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("INVALID_REQUEST"));
        var tampered = confirmed.deepCopy();
        tampered.putArray("goodsIds").add(ids.get(0)).add(ids.get(1));
        mvc.perform(putGoods(STATUS_BATCH, tampered).session(buyer))
                .andExpect(status().isConflict());
        confirmed.putArray("goodsIds").add(ids.get(0)).add(ids.get(2));
        mvc.perform(putGoods(STATUS_BATCH, confirmed).session(buyer))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.changedCount").value(2));
        assertThat(jdbc.queryForList("SELECT status FROM goods ORDER BY id", Integer.class))
                .containsExactly(1, 2, 1);
        scope.putArray("goodsIds").add(ids.get(1));
        var single = previewStatusChange(buyer, scope, 1, 1);
        jdbc.update("UPDATE goods SET status=4 WHERE id=?", ids.get(1));
        mvc.perform(putGoods(STATUS_BATCH, single).session(buyer)).andExpect(status().isConflict());
        var range = batchScope(first, "SERIES", 3);
        range.putArray("excludedGoodsIds").add(Long.parseLong(ids.get(1)));
        mvc.perform(mutation(STATUS_BATCH + "/preview").session(buyer).content(range.toString()))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("INVALID_REQUEST"));
        range.putArray("excludedGoodsIds").add(ids.get(1));
        var subset = previewStatusChange(buyer, range, 2, 2);
        mvc.perform(putGoods(STATUS_BATCH, subset).session(buyer)).andExpect(status().isOk());
        assertThat(jdbc.queryForList("SELECT status FROM goods ORDER BY id", Integer.class))
                .containsExactly(3, 4, 3);
        scope.putArray("goodsIds").add(ids.get(0)).add("9999999999");
        mvc.perform(mutation(STATUS_BATCH + "/preview").session(buyer).content(scope.toString()))
                .andExpect(status().is4xxClientError());
        var empty = scope.deepCopy();
        empty.putArray("goodsIds");
        mvc.perform(mutation(STATUS_BATCH + "/preview").session(buyer).content(empty.toString()))
                .andExpect(status().isBadRequest());
    }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void batchStatusCoversAllConfigurationsOfTheExactModelAndAllModelsInTheSeries(boolean asBuyer)
            throws Exception {
        var imported = importedGoodForEditing();
        long id = imported.path("id").asLong();
        addPendingVariants(id, 100);
        var product = (ObjectNode) editBody(imported).get("product");
        product.put("rom", "1T");
        mvc.perform(mutation(GOODS).content(product.toString())).andExpect(status().isCreated());
        product.put("modelName", "Find X8 至尊版");
        mvc.perform(mutation(GOODS).content(product.toString())).andExpect(status().isCreated());
        long brand = imported.path("brandId").asLong();
        var buyer = assignedBatchBuyer(brand);
        var actor = asBuyer ? buyer : admin;
        jdbc.update("INSERT INTO series (brand_id, name) VALUES (?, 'Reno系列')", brand);
        long otherSeries =
                jdbc.queryForObject(
                        "SELECT id FROM series WHERE brand_id=? AND name='Reno系列'",
                        Long.class,
                        brand);
        product.put("seriesId", Long.toString(otherSeries)).put("modelName", "Reno17");
        mvc.perform(mutation(GOODS).content(product.toString())).andExpect(status().isCreated());
        var fromPending = batchScope(imported, "MODEL", 1).put("fromStatus", 2);
        var confirmed = previewStatusChange(actor, fromPending, 102, 102);
        mvc.perform(putGoods(STATUS_BATCH, confirmed).session(actor))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.changedCount").value(102));
        mvc.perform(get("/api/catalog/goods").session(admin))
                .andExpect(jsonPath("$.total").value(102));
        mvc.perform(putGoods(GOODS + "/" + id, editBody(imported)))
                .andExpect(status().isConflict());
        var allModels = batchScope(imported, "SERIES", 1);
        var rest = previewStatusChange(actor, allModels, 103, 1);
        mvc.perform(putGoods(STATUS_BATCH, rest).session(actor))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.changedCount").value(1));
        var nothing = previewStatusChange(actor, allModels, 103, 0);
        mvc.perform(putGoods(STATUS_BATCH, nothing).session(actor))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.changedCount").value(0));
        assertThat(
                        jdbc.queryForList(
                                "SELECT status FROM goods WHERE series_id=?",
                                Integer.class,
                                otherSeries))
                .containsExactly(2);
    }

    private void addPendingVariants(long id, int count) {
        var parameters = new ArrayList<Object[]>();
        for (int n = 1; n <= count; n++) {
            parameters.add(new Object[] {Long.toString(800000L + n), id});
        }
        jdbc.batchUpdate(
                """
                INSERT INTO goods (sku_id,brand_id,series_id,spu_id,goods_name,ram,rom,color_id,status)
                SELECT ?,brand_id,series_id,spu_id,goods_name,ram,rom,color_id,2 FROM goods WHERE id=?
                """,
                parameters);
    }

    @Test
    void batchStatusRequiresPermissionExactScopeAndFreshPreview() throws Exception {
        var imported = importedGoodForEditing();
        var scope = batchScope(imported, "SERIES", 4).put("fromStatus", 2);
        var buyer = session("test-tenant", "status-batch-buyer", "PURCHASE");
        var operator = session("test-tenant", "status-batch-operator", "OPERATIONS");
        var foreignAdmin = session("other-tenant", "status-batch-foreign", "ADMIN");
        var confirm = previewStatusChange(scope, 1, 1);
        for (var denied : List.of(buyer, operator, foreignAdmin)) {
            mvc.perform(
                            mutation(STATUS_BATCH + "/preview")
                                    .session(denied)
                                    .content(scope.toString()))
                    .andExpect(status().isForbidden());
            mvc.perform(putGoods(STATUS_BATCH, confirm).session(denied))
                    .andExpect(status().isForbidden());
        }
        for (var invalid :
                List.of(
                        scope.deepCopy().put("brandName", ONEPLUS),
                        scope.deepCopy().put("scopeType", "MODEL"),
                        scope.deepCopy().put("scopeType", 0),
                        scope.deepCopy().put("modelName", "Find X8"),
                        scope.deepCopy().put("fromStatus", ""),
                        scope.deepCopy().put("fromStatus", "null"),
                        scope.deepCopy().put("toStatus", 2.9),
                        scope.deepCopy().put("toStatus", 5),
                        scope.deepCopy().put("seriesId", imported.path("seriesId").asLong()),
                        scope.deepCopy().putNull("seriesId"))) {
            mvc.perform(mutation(STATUS_BATCH + "/preview").content(invalid.toString()))
                    .andExpect(status().is4xxClientError());
        }
        mvc.perform(putGoods(STATUS_BATCH, confirm.deepCopy().put("toStatus", 1)))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("CATALOG_GOODS_BATCH_CHANGED"));
        // 件数相同但预览中的商品已上架，由另一件新商品补入待上架范围。
        putOnSale(imported);
        var product = (ObjectNode) editBody(imported).get("product");
        product.put("modelName", "Find X8 Pro");
        mvc.perform(mutation(GOODS).content(product.toString())).andExpect(status().isCreated());
        mvc.perform(putGoods(STATUS_BATCH, confirm))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("CATALOG_GOODS_BATCH_CHANGED"));
        assertThat(jdbc.queryForList("SELECT status FROM goods ORDER BY id", Integer.class))
                .containsExactly(1, 2);
    }

    @Test
    void batchStatusBuyerCannotTargetAnotherBrandOrForgeItsSeries() throws Exception {
        var owned = importedGoodForEditing();
        var buyer = assignedBatchBuyer(owned.path("brandId").asLong());
        jdbc.update("INSERT INTO brand(name) VALUES (?)", ONEPLUS);
        long brand = jdbc.queryForObject("SELECT id FROM brand WHERE name=?", Long.class, ONEPLUS);
        jdbc.update(
                "INSERT INTO series (brand_id,name) VALUES (?,?)",
                brand,
                owned.path("seriesName").asText());
        long series =
                jdbc.queryForObject("SELECT id FROM series WHERE brand_id=?", Long.class, brand);
        var product = (ObjectNode) editBody(owned).get("product");
        product.put("brandId", Long.toString(brand)).put("seriesId", Long.toString(series));
        var created =
                mvc.perform(mutation(GOODS).content(product.toString()))
                        .andExpect(status().isCreated())
                        .andReturn();
        var foreign = json.readTree(created.getResponse().getContentAsByteArray());
        var selection = json.createObjectNode().put("scopeType", "GOODS").put("toStatus", 1);
        selection
                .putArray("goodsIds")
                .add(owned.path("id").asText())
                .add(foreign.path("id").asText());
        var allBrands = previewStatusChange(selection, 2, 2);
        mvc.perform(
                        mutation(STATUS_BATCH + "/preview")
                                .session(buyer)
                                .content(selection.toString()))
                .andExpect(status().isConflict());
        mvc.perform(putGoods(STATUS_BATCH, allBrands).session(buyer))
                .andExpect(status().isConflict());
        for (String type : List.of("SERIES", "MODEL")) {
            var scope = batchScope(foreign, type, 1);
            var confirmed = previewStatusChange(scope, 1, 1);
            mvc.perform(
                            mutation(STATUS_BATCH + "/preview")
                                    .session(buyer)
                                    .content(scope.toString()))
                    .andExpect(status().isForbidden());
            mvc.perform(putGoods(STATUS_BATCH, confirmed).session(buyer))
                    .andExpect(status().isForbidden());
            // 保留真实外部系列及其有效预览令牌，伪报成自己负责的品牌。
            var forged = confirmed.deepCopy().put("brandName", owned.path("brandName").asText());
            mvc.perform(
                            mutation(STATUS_BATCH + "/preview")
                                    .session(buyer)
                                    .content(forged.toString()))
                    .andExpect(status().is4xxClientError());
            mvc.perform(putGoods(STATUS_BATCH, forged).session(buyer))
                    .andExpect(status().is4xxClientError());
        }
        assertThat(jdbc.queryForList("SELECT status FROM goods", Integer.class))
                .containsExactly(2, 2);
    }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void batchStatusRechecksPurchaseAssignmentAtCommitAfterPreview(boolean reassign)
            throws Exception {
        var owned = importedGoodForEditing();
        long brand = owned.path("brandId").asLong();
        var buyer = assignedBatchBuyer(brand);
        var scope = batchScope(owned, "SERIES", 1);
        var confirmed = previewStatusChange(buyer, scope, 1, 1);
        if (reassign) {
            var replacement = account("test-tenant", "status-batch-replacement", "PURCHASE");
            jdbc.update(
                    "UPDATE policy_review_brand_owner SET purchase_user_id=? WHERE tenant_key='test-tenant' AND brand_id=?",
                    replacement.id(),
                    brand);
        } else {
            jdbc.update(
                    "DELETE FROM policy_review_brand_owner WHERE tenant_key='test-tenant' AND brand_id=?",
                    brand);
        }
        mvc.perform(putGoods(STATUS_BATCH, confirmed).session(buyer))
                .andExpect(status().isForbidden());
        mvc.perform(mutation(STATUS_BATCH + "/preview").session(buyer).content(scope.toString()))
                .andExpect(status().isForbidden());
        mvc.perform(get(GOODS + "/" + owned.path("id").asText()).session(admin))
                .andExpect(jsonPath("$.status").value(2))
                .andExpect(jsonPath("$.editVersion").value(owned.path("editVersion").asText()));
    }

    @Test
    void batchStatusRechecksPurchaseRoleEvenWhenAssignedUserKeepsImportPermission()
            throws Exception {
        var owned = importedGoodForEditing();
        var buyer = assignedBatchBuyer(owned.path("brandId").asLong());
        var scope = batchScope(owned, "MODEL", 1);
        var confirmed = previewStatusChange(buyer, scope, 1, 1);
        String role = "STATUS_BATCH_IMPORT_ONLY";
        jdbc.update(
                "INSERT INTO sys_role(tenant_key,role_code,role_name) VALUES ('test-tenant',?,'仅限导入')",
                role);
        long roleId =
                jdbc.queryForObject(
                        "SELECT id FROM sys_role WHERE tenant_key='test-tenant' AND role_code=?",
                        Long.class,
                        role);
        try {
            jdbc.update(
                    "INSERT INTO sys_role_permission(tenant_key,role_id,permission_code) VALUES ('test-tenant',?,'catalog.import')",
                    roleId);
            var changed = account("test-tenant", "status-batch-owner", role);
            assertThat(changed.roleCodes()).containsExactly(role);
            assertThat(changed.permissions()).containsExactly("catalog.import");
            // 沿用预览时的采购会话与令牌，即使品牌分工仍在也要重新验证岗位。
            mvc.perform(putGoods(STATUS_BATCH, confirmed).session(buyer))
                    .andExpect(status().isForbidden());
            mvc.perform(
                            mutation(STATUS_BATCH + "/preview")
                                    .session(buyer)
                                    .content(scope.toString()))
                    .andExpect(status().isForbidden());
            mvc.perform(get(GOODS + "/" + owned.path("id").asText()).session(admin))
                    .andExpect(jsonPath("$.status").value(2));
        } finally {
            jdbc.update("DELETE FROM sys_user_role WHERE role_id=?", roleId);
            jdbc.update("DELETE FROM sys_role_permission WHERE role_id=?", roleId);
            jdbc.update("DELETE FROM sys_role WHERE id=?", roleId);
        }
    }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void batchStatusRequiresBothCurrentImportPermissionAndAnEnabledPurchaseRole(boolean disableRole)
            throws Exception {
        var owned = importedGoodForEditing();
        var buyer = assignedBatchBuyer(owned.path("brandId").asLong());
        var scope = batchScope(owned, "MODEL", 4);
        var confirmed = previewStatusChange(buyer, scope, 1, 1);
        long roleId =
                jdbc.queryForObject(
                        "SELECT id FROM sys_role WHERE tenant_key='test-tenant' AND role_code='PURCHASE'",
                        Long.class);
        if (disableRole) {
            jdbc.update("UPDATE sys_role SET is_enabled=0 WHERE id=?", roleId);
        } else {
            jdbc.update(
                    "DELETE FROM sys_role_permission WHERE role_id=? AND permission_code='catalog.import'",
                    roleId);
        }
        try {
            mvc.perform(putGoods(STATUS_BATCH, confirmed).session(buyer))
                    .andExpect(status().isForbidden());
            mvc.perform(
                            mutation(STATUS_BATCH + "/preview")
                                    .session(buyer)
                                    .content(scope.toString()))
                    .andExpect(status().isForbidden());
        } finally {
            if (disableRole) {
                jdbc.update("UPDATE sys_role SET is_enabled=1 WHERE id=?", roleId);
            } else {
                jdbc.update(
                        "INSERT INTO sys_role_permission(tenant_key,role_id,permission_code) VALUES ('test-tenant',?,'catalog.import')",
                        roleId);
            }
        }
        mvc.perform(get(GOODS + "/" + owned.path("id").asText()).session(admin))
                .andExpect(jsonPath("$.status").value(2));
    }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void concurrentBatchStatusCommitsApplyThePreviewOnlyOnce(boolean asBuyer) throws Exception {
        var imported = importedGoodForEditing();
        var actor = asBuyer ? assignedBatchBuyer(imported.path("brandId").asLong()) : admin;
        var confirm =
                previewStatusChange(
                        actor, batchScope(imported, "MODEL", 1).put("fromStatus", 2), 1, 1);
        var start = new CountDownLatch(1);
        var pool = Executors.newFixedThreadPool(2);
        try {
            java.util.concurrent.Callable<Integer> apply =
                    () -> {
                        start.await(10, TimeUnit.SECONDS);
                        return mvc.perform(putGoods(STATUS_BATCH, confirm).session(actor))
                                .andReturn()
                                .getResponse()
                                .getStatus();
                    };
            var first = pool.submit(apply);
            var second = pool.submit(apply);
            start.countDown();
            assertThat(List.of(first.get(10, TimeUnit.SECONDS), second.get(10, TimeUnit.SECONDS)))
                    .containsExactlyInAnyOrder(200, 409);
        } finally {
            pool.shutdownNow();
        }
        assertThat(
                        jdbc.queryForObject(
                                "SELECT status FROM goods WHERE id=?",
                                Integer.class,
                                imported.path("id").asLong()))
                .isEqualTo(1);
    }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void batchStatusRollsBackAllWritesIfOneProductCannotChange(boolean selectedGoods)
            throws Exception {
        var imported = importedGoodForEditing();
        // 让被约束拒绝的商品落入第二段 SQL，验证前一段已执行的更新也会回滚。
        addPendingVariants(imported.path("id").asLong(), 499);
        var product = (ObjectNode) editBody(imported).get("product");
        product.put("modelName", "Find X8 Pro");
        var created =
                mvc.perform(mutation(GOODS).content(product.toString()))
                        .andExpect(status().isCreated())
                        .andReturn()
                        .getResponse();
        long second = json.readTree(created.getContentAsByteArray()).path("id").asLong();
        jdbc.update("UPDATE goods SET status=NULL WHERE id=?", second);
        var scope = batchScope(imported, "SERIES", 3);
        if (selectedGoods) {
            scope = json.createObjectNode().put("scopeType", "GOODS").put("toStatus", 3);
            var ids = scope.putArray("goodsIds");
            jdbc.queryForList("SELECT id FROM goods ORDER BY id", String.class).forEach(ids::add);
        }
        var confirm = previewStatusChange(scope, 501, 501);
        jdbc.execute(
                "ALTER TABLE goods ADD CONSTRAINT ck_test_batch_status CHECK (id <> "
                        + second
                        + " OR status <> 3)");
        try {
            mvc.perform(putGoods(STATUS_BATCH, confirm))
                    .andExpect(
                            result ->
                                    assertThat(result.getResponse().getStatus())
                                            .isGreaterThanOrEqualTo(400));
            assertThat(
                            jdbc.queryForObject(
                                    "SELECT COUNT(*) FROM goods WHERE status=2", Integer.class))
                    .isEqualTo(500);
            assertThat(
                            jdbc.queryForObject(
                                    "SELECT status FROM goods WHERE id=?", Integer.class, second))
                    .isNull();
        } finally {
            jdbc.execute("ALTER TABLE goods DROP CONSTRAINT ck_test_batch_status");
        }
        mvc.perform(putGoods(STATUS_BATCH, confirm))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.changedCount").value(501));
    }

    @Test
    void rejectsCleaningPreviewWithoutBrand() throws Exception {
        mvc.perform(get(CLEANING + "/preview").session(admin))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("CATALOG_CLEAN_INVALID_REQUEST"));
    }

    @Test
    void purchaseImportAndCleaningFollowCurrentBrandAcrossListsJobsAndWrites() throws Exception {
        var buyer = session("test-tenant", "catalog-purchase", "PURCHASE");
        String options = "/api/admin/catalog/source-brands";
        String oppoImport = importForCleaning(List.of(ORIGINAL));
        String oppoClean = startClean(OPPO, null, false, 1);
        long oppoSource = sourceId(ORIGINAL.goodsNo());

        mvc.perform(get(options).session(buyer)).andExpect(jsonPath("$.brandNames").isEmpty());
        mvc.perform(get(SOURCES).session(buyer)).andExpect(jsonPath("$.total").value(0));
        mvc.perform(get(CLEANING + "/jobs").session(buyer)).andExpect(jsonPath("$.total").value(0));
        mvc.perform(get(CLEANING + "/results").session(buyer))
                .andExpect(jsonPath("$.counts.ALL").value(0));
        mvc.perform(startRequest(OPPO, UUID.randomUUID().toString()).session(buyer))
                .andExpect(status().isForbidden());

        jdbc.update("INSERT INTO brand (name) VALUES (?), (?)", OPPO, ONEPLUS);
        jdbc.update(
                """
            INSERT INTO policy_review_brand_owner(tenant_key,brand_id,purchase_user_id,product_mode)
            SELECT u.tenant_key,b.id,u.id,'BY_SERIES' FROM user_info u CROSS JOIN brand b
            WHERE u.tenant_key='test-tenant' AND u.open_id='catalog-purchase' AND b.name=?
            """,
                ONEPLUS);
        mvc.perform(get(options).session(buyer))
                .andExpect(jsonPath("$.brandNames", contains(ONEPLUS)));
        mvc.perform(get(options).session(admin))
                .andExpect(jsonPath("$.brandNames", contains(OPPO, ONEPLUS)));
        mvc.perform(get(JOBS).session(buyer)).andExpect(jsonPath("$.jobs").isEmpty());
        mvc.perform(get(SOURCES).session(buyer).param("brandName", OPPO))
                .andExpect(status().isForbidden());
        mvc.perform(get(CLEANING + "/jobs/" + oppoClean).session(buyer))
                .andExpect(status().isNotFound());
        mvc.perform(get(CLEANING + "/jobs/active").session(buyer))
                .andExpect(status().isNoContent());
        mvc.perform(get(CLEANING + "/preview").param("brandName", OPPO).session(buyer))
                .andExpect(status().isForbidden());
        mvc.perform(cleanRequest(OPPO, null, false, 1, "blocked-clean").session(buyer))
                .andExpect(status().isForbidden());
        mvc.perform(get(SOURCES + "/" + oppoSource).session(buyer))
                .andExpect(status().isNotFound());
        mvc.perform(
                        mutation(SOURCES + "/" + oppoSource + "/review")
                                .session(buyer)
                                .content("{\"recordVersion\":0,\"decision\":\"EXCLUDE\"}"))
                .andExpect(status().isNotFound());
        mvc.perform(
                        mutation(SOURCES + "/" + oppoSource + "/clean-retry")
                                .session(buyer)
                                .content("{\"recordVersion\":0,\"requestKey\":\"cross-brand\"}"))
                .andExpect(status().isNotFound());
        for (String action : List.of("resume", "cancel"))
            mvc.perform(control(oppoImport, action, version(oppoImport)).session(buyer))
                    .andExpect(status().isNotFound());

        var key = UUID.randomUUID().toString();
        mvc.perform(startRequest(ONEPLUS, key).session(buyer)).andExpect(status().isAccepted());
        mvc.perform(get(JOBS).session(buyer))
                .andExpect(jsonPath("$.jobs[*].brandName", contains(ONEPLUS)));
        jdbc.update(
                "UPDATE policy_review_brand_owner SET brand_id=(SELECT id FROM brand WHERE name=?) WHERE tenant_key='test-tenant'",
                OPPO);
        mvc.perform(startRequest(ONEPLUS, key).session(buyer)).andExpect(status().isForbidden());
        mvc.perform(get(SOURCES).session(buyer))
                .andExpect(jsonPath("$.items[*].brandName", contains(OPPO)));
        mvc.perform(get(CLEANING + "/results").session(buyer))
                .andExpect(jsonPath("$.total").value(1));
        mvc.perform(get(CLEANING + "/jobs").session(buyer))
                .andExpect(jsonPath("$.items[*].id", contains(oppoClean)));
        mvc.perform(get(CLEANING + "/jobs/active").session(buyer))
                .andExpect(jsonPath("$.id").value(oppoClean));
        mvc.perform(get(SOURCES + "/" + oppoSource).session(buyer)).andExpect(status().isOk());
    }

    @DynamicPropertySource
    static void optionalDisposableMySql(DynamicPropertyRegistry registry) {
        registry.add("policy.storage.root", () -> attachmentDirectory.toString());
        // 只接受显式开启的独立本机 QA 库；默认始终使用内存 H2，完全忽略应用的 DB_URL。
        String port = System.getProperty("catalog.qa.mysql.port");
        if (port != null) {
            int qaPort = Integer.parseInt(port);
            if (qaPort < 1024 || qaPort > 65535 || qaPort == 3306) {
                throw new IllegalArgumentException("验收必须使用独立 MySQL 端口");
            }
            registry.add(
                    "spring.datasource.url",
                    () ->
                            "jdbc:mysql://127.0.0.1:"
                                    + qaPort
                                    + "/catalog_import_qa?connectionTimeZone=Asia/Shanghai&characterEncoding=UTF-8");
            registry.add("spring.datasource.driver-class-name", () -> "com.mysql.cj.jdbc.Driver");
            registry.add("spring.datasource.username", () -> "root");
            registry.add("spring.datasource.password", () -> "");
            registry.add("spring.sql.init.mode", () -> "never");
        }
    }

    @BeforeEach
    void prepareDatabase() {
        if (System.getProperty("catalog.qa.mysql.port") != null) {
            assertThat(jdbc.queryForObject("SELECT @@datadir", String.class))
                    .matches(
                            "(?i).*[\\\\/]\\.local-cache[\\\\/]catalog-import-mysql-[0-9]+[\\\\/]data[\\\\/]");
        }
        jdbc.update("DELETE FROM platform_delegation");
        jdbc.update("DELETE FROM user_platform_assignment");
        for (String table :
                List.of(
                        FINANCE,
                        "policy_review_delivery",
                        "policy_review_decision",
                        "policy_review_member",
                        "policy_review_round",
                        "policy_review_series_owner",
                        "policy_review_brand_owner",
                        "policy_review_settings")) {
            jdbc.update("DELETE FROM " + table);
        }
        jdbc.update("DELETE FROM policy_goods_detail");
        jdbc.update("DELETE FROM policy_execution_closure");
        jdbc.update("DELETE FROM policy_time_change");
        jdbc.update("DELETE FROM policy_round_platform");
        jdbc.update("DELETE FROM policy_audit_log");
        jdbc.update("DELETE FROM policy_apply");
        jdbc.update("DELETE FROM catalog_operation_log");
        jdbc.update("DELETE FROM catalog_clean_job_item");
        jdbc.update("DELETE FROM source_goods_item");
        jdbc.update("DELETE FROM catalog_clean_job");
        jdbc.update("DELETE FROM goods_sync_stage_item");
        jdbc.update("DELETE FROM goods_sync_job");
        jdbc.update("DELETE FROM goods");
        jdbc.update("DELETE FROM color_dict");
        jdbc.update("DELETE FROM spu");
        jdbc.update("DELETE FROM series");
        jdbc.update("DELETE FROM brand");
        admin = session("test-tenant", "admin", "ADMIN", "PURCHASE");
        productReviewer = account("test-tenant", "product-reviewer", "PRODUCT_OPS");
        var lateRecipient = account("test-tenant", "late-recipient", "ADMIN");
        jdbc.update(
                "INSERT INTO policy_review_settings(tenant_key,version,late_recipient_user_id) VALUES('test-tenant',1,?)",
                lateRecipient.id());
    }

    @ParameterizedTest
    @CsvSource({
        "/api/admin/catalog/goods,size,CATALOG_INVALID_FILTER,商品查询参数无效。",
        "/api/admin/source-goods,size,CATALOG_INVALID_FILTER,品牌、关键词、建档日或分页参数无效。",
        "/api/admin/catalog/cleaning/jobs,size,CATALOG_CLEAN_INVALID_REQUEST,分页页码从 1 开始，每页支持 1 至 100 条。",
        "/api/admin/users,pageSize,USER_LIST_INVALID_REQUEST,页码须为正数，每页 1 至 100 条。",
        "/api/admin/policies,pageSize,POLICY_VALIDATION_FAILED,页码须大于等于 1，每页条数须在 1 至 100 之间。"
    })
    void invalidPageSizePreservesEachEndpointsError(
            String path, String parameter, String code, String message) throws Exception {
        mvc.perform(get(path).session(admin).param(parameter, "101"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$", aMapWithSize(2)))
                .andExpect(jsonPath("$.code").value(code))
                .andExpect(jsonPath("$.message").value(message));
    }

    @Test
    void importsOneBrandAtATimeAndUpdatesSkuInPlaceAcrossReplays() throws Exception {
        var key = UUID.randomUUID().toString();
        String oppo = start(OPPO, key);
        assertThat(start(OPPO, key)).isEqualTo(oppo);
        mvc.perform(startRequest(ONEPLUS, UUID.randomUUID().toString()))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("CATALOG_JOB_ACTIVE"));
        mvc.perform(startRequest(ONEPLUS, key))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("CATALOG_IDEMPOTENCY_CONFLICT"));
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM catalog_operation_log", Integer.class))
                .isEqualTo(1);

        var changed = goods(" 商品 ", "SAMPLE", "8+128", "分类", null, null, "标签");
        when(upstream.queryPage(new JackyunGoodsQuery(OPPO, 50, "0", true)))
                .thenReturn(
                        new JackyunGoodsPage(OPPO, List.of(ORIGINAL, ORIGINAL, changed), CURSOR));
        when(upstream.queryPage(new JackyunGoodsQuery(OPPO, 50, CURSOR, true)))
                .thenReturn(new JackyunGoodsPage(OPPO, List.of(), CURSOR));
        step(oppo);
        assertThat(cursor(oppo)).isEqualTo(CURSOR);
        assertThat(state(oppo)).isEqualTo("RUNNING");
        mvc.perform(get(SOURCES).session(admin))
                .andExpect(status().isOk())
                .andExpect(content().json("{\"items\":[],\"total\":0}", JsonCompareMode.STRICT));
        assertThat(
                        jdbc.queryForList(
                                "SELECT row_no FROM goods_sync_stage_item WHERE job_id=? AND page_no=1 ORDER BY row_no",
                                Integer.class,
                                oppo))
                .containsExactly(0, 1, 2);
        assertThat(
                        jdbc.queryForObject(
                                "SELECT content_count FROM goods_sync_job WHERE id=?",
                                Long.class,
                                oppo))
                .isEqualTo(1);
        step(oppo);
        assertThat(state(oppo)).isEqualTo("SUCCEEDED");
        assertThat(stageRows(oppo)).isZero();

        String oneplus = start(ONEPLUS, UUID.randomUUID().toString());
        when(upstream.queryPage(new JackyunGoodsQuery(ONEPLUS, 50, "0", true)))
                .thenReturn(
                        new JackyunGoodsPage(
                                ONEPLUS,
                                List.of(
                                        goods(
                                                " 商品 ",
                                                "SAMPLE-ONEPLUS",
                                                "8+128",
                                                "分类",
                                                "",
                                                null,
                                                "标签")),
                                CURSOR));
        when(upstream.queryPage(new JackyunGoodsQuery(ONEPLUS, 50, CURSOR, true)))
                .thenReturn(new JackyunGoodsPage(ONEPLUS, List.of(), CURSOR));
        step(oneplus);
        step(oneplus);
        mvc.perform(
                        get(SOURCES)
                                .session(admin)
                                .param("brandName", ONEPLUS)
                                .param("keyword", "SAMP"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.total").value(1))
                .andExpect(jsonPath("$.items[0].id").isString())
                .andExpect(jsonPath("$.items[0].goodsName").value(" 商品 "))
                .andExpect(jsonPath("$.items[0].goodsField4").value(""))
                .andExpect(jsonPath("$.items[0].goodsField5").value("标签"))
                .andExpect(jsonPath("$.items[0].skuId").value(testSku("SAMPLE-ONEPLUS")));

        String replay = start(OPPO, UUID.randomUUID().toString());
        when(upstream.queryPage(new JackyunGoodsQuery(OPPO, 50, "0", true)))
                .thenReturn(new JackyunGoodsPage(OPPO, List.of(changed), CURSOR));
        step(replay);
        step(replay);
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM source_goods_item", Integer.class))
                .isEqualTo(2);
        assertThat(
                        jdbc.queryForObject(
                                "SELECT COUNT(*) FROM catalog_operation_log WHERE action_type='UPDATE'",
                                Integer.class))
                .isEqualTo(1);
        assertThat(
                        jdbc.queryForObject(
                                "SELECT COUNT(*) FROM source_goods_item WHERE first_seen_job_id=? AND last_seen_job_id=?",
                                Integer.class,
                                oppo,
                                replay))
                .isEqualTo(1);
    }

    @Test
    void purchaseSearchesImportedGoodsByNameOrGoodsNo() throws Exception {
        var white =
                new Goods(
                        "一加Turbo 6Xs 白里挑一 6+256",
                        "T6XS6256B",
                        "6GB+256GB",
                        "一加Turbo 6Xs",
                        null,
                        null,
                        null,
                        "2622065662893713408",
                        "一加手机/一加Turbo系列/一加Turbo 6Xs",
                        null,
                        null,
                        null,
                        null);
        importForCleaning(ONEPLUS, List.of(white));
        importForCleaning(
                List.of(goods(white.goodsName(), "T6XS6256B-OTHER", null, null, null, null, null)));
        jdbc.update("INSERT INTO brand (name) VALUES (?)", ONEPLUS);
        var buyer =
                assignedBatchBuyer(
                        jdbc.queryForObject(
                                "SELECT id FROM brand WHERE name=?", Long.class, ONEPLUS));

        for (String keyword : List.of(white.goodsName(), "白里挑一", "T6XS6256B", "xs6256")) {
            mvc.perform(get(SOURCES).session(buyer).param("keyword", keyword))
                    .andExpect(status().isOk())
                    .andExpect(jsonPath("$.total").value(1))
                    .andExpect(jsonPath("$.items[*].goodsNo", contains("T6XS6256B")));
        }
        for (String keyword : List.of(white.skuId(), "一加Turbo系列", "6GB+256GB", "%", "_")) {
            mvc.perform(get(SOURCES).session(buyer).param("keyword", keyword))
                    .andExpect(status().isOk())
                    .andExpect(jsonPath("$.total").value(0))
                    .andExpect(jsonPath("$.items").isEmpty());
        }
    }

    @Test
    void modifiedDayResumesWithinItsPhaseAndKeepsTheExistingMappingForReview() throws Exception {
        long previousTime = 1748428974000L;
        long modifiedTime = 1748428975000L;
        String skuId = "2216051345374512129";
        String path = "OPPO手机/Reno系列/Reno17";
        var previous =
                new Goods(
                        "Reno17 冰月白 12+512",
                        "RENO-W",
                        "12+512",
                        "Reno17",
                        "Reno系列",
                        "Reno17 12+512",
                        null,
                        skuId,
                        path,
                        previousTime,
                        previousTime,
                        false,
                        false);
        importForCleaning(List.of(previous));
        startClean(OPPO, null, false, 1);
        cleaning.processNextBatch();
        long source = sourceId("RENO-W");
        var originalSource = sourceState(source);
        Long mappedColor =
                jdbc.queryForObject(
                        "SELECT goods_id FROM source_goods_item WHERE id=?", Long.class, source);
        assertThat(mappedColor).isNotNull();

        var date = LocalDate.of(2025, 5, 28);
        var scope =
                new GoodsSyncRequest(
                        OPPO, UUID.randomUUID().toString(), GoodsSyncRequest.Mode.MODIFIED, date);
        var body =
                mvc.perform(mutation(JOBS).content(json.writeValueAsBytes(scope)))
                        .andExpect(status().isAccepted())
                        .andExpect(jsonPath("$.syncMode").value("MODIFIED"))
                        .andExpect(jsonPath("$.syncDate").value("2025-05-28"))
                        .andExpect(jsonPath("$.syncPhase").value("GOODS_MODIFIED"))
                        .andReturn()
                        .getResponse()
                        .getContentAsString(StandardCharsets.UTF_8);
        String batch = json.readTree(body).path("id").asText();
        var changed =
                new Goods(
                        "Reno17 月夜黑 12+512",
                        "RENO-B",
                        "12+512",
                        "Reno17",
                        "Reno系列",
                        "Reno17 12+512",
                        null,
                        skuId,
                        path,
                        modifiedTime,
                        modifiedTime,
                        false,
                        false);
        var goodsPhase = JackyunGoodsQuery.Phase.GOODS_MODIFIED;
        var skuPhase = JackyunGoodsQuery.Phase.SKU_MODIFIED;
        when(upstream.queryPage(new JackyunGoodsQuery(OPPO, 50, "0", true, goodsPhase, date)))
                .thenReturn(new JackyunGoodsPage(OPPO, List.of(changed), CURSOR));
        when(upstream.queryPage(new JackyunGoodsQuery(OPPO, 50, CURSOR, true, goodsPhase, date)))
                .thenReturn(new JackyunGoodsPage(OPPO, List.of(), CURSOR));
        when(upstream.queryPage(new JackyunGoodsQuery(OPPO, 50, "0", true, skuPhase, date)))
                .thenThrow(new JackyunRateLimitException(60))
                .thenReturn(new JackyunGoodsPage(OPPO, List.of(changed), CURSOR));
        when(upstream.queryPage(new JackyunGoodsQuery(OPPO, 50, CURSOR, true, skuPhase, date)))
                .thenReturn(new JackyunGoodsPage(OPPO, List.of(), CURSOR));
        step(batch);
        step(batch);
        assertThat(cursor(batch)).isEqualTo("0");
        assertThat(state(batch)).isEqualTo("RUNNING");
        step(batch);
        assertThat(state(batch)).isEqualTo("PAUSED");
        assertThat(stageRows(batch)).isOne();
        assertThat(sourceState(source)).isEqualTo(originalSource);
        assertThat(
                        jdbc.queryForObject(
                                "SELECT COUNT(*) FROM policy_review_delivery WHERE notice_key LIKE ?",
                                Integer.class,
                                "IMPORT/" + batch + "/%"))
                .isEqualTo(1);
        jdbc.update(
                "UPDATE goods_sync_job SET next_request_at=CURRENT_TIMESTAMP WHERE id=?", batch);
        mvc.perform(control(batch, "resume", version(batch)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.syncPhase").value("SKU_MODIFIED"));
        step(batch);
        assertThat(sourceState(source)).isEqualTo(originalSource);
        assertThat(stageRows(batch)).isEqualTo(2);
        mvc.perform(get(JOBS).session(admin))
                .andExpect(jsonPath("$.jobs[0].readCount").value(2))
                .andExpect(jsonPath("$.jobs[0].contentCount").value(1));
        step(batch);
        assertThat(state(batch)).isEqualTo("SUCCEEDED");
        assertThat(stageRows(batch)).isZero();
        mvc.perform(get(JOBS).session(admin))
                .andExpect(jsonPath("$.jobs[0].readCount").value(2))
                .andExpect(jsonPath("$.jobs[0].contentCount").value(1));
        mvc.perform(get(SOURCES).session(admin).param("keyword", changed.goodsNo()))
                .andExpect(jsonPath("$.total").value(1))
                .andExpect(jsonPath("$.items[0].id").value(Long.toString(source)))
                .andExpect(jsonPath("$.items[0].skuId").value(skuId))
                .andExpect(jsonPath("$.items[0].cateFullName").value(path))
                .andExpect(jsonPath("$.items[0].gmtModified").value(modifiedTime))
                .andExpect(jsonPath("$.items[0].isBlockup").value(false));
        startClean(OPPO, null, false, 1);
        cleaning.processNextBatch();
        mvc.perform(get(SOURCES + "/" + source).session(admin))
                .andExpect(jsonPath("$.result.issueCode").value("CATALOG_MAPPING_CHANGED"))
                .andExpect(jsonPath("$.result.colorName").value("月夜黑"));
        assertThat(
                        jdbc.queryForObject(
                                "SELECT goods_id FROM source_goods_item WHERE id=?",
                                Long.class,
                                source))
                .isEqualTo(mappedColor);
        assertThat(
                        jdbc.queryForObject(
                                "SELECT COUNT(*) FROM catalog_operation_log WHERE action_type='UPDATE' AND entity_id=?",
                                Integer.class,
                                source))
                .isOne();

        importForCleaning(List.of(previous));
        mvc.perform(get(SOURCES).session(admin).param("keyword", changed.goodsNo()))
                .andExpect(jsonPath("$.items[0].id").value(Long.toString(source)))
                .andExpect(jsonPath("$.items[0].goodsNo").value("RENO-B"))
                .andExpect(jsonPath("$.items[0].gmtModified").value(modifiedTime));
    }

    @Test
    void showsAndFiltersCreatedDateAfterLaterImports() throws Exception {
        var date = LocalDate.of(2026, 9, 16);
        var scope =
                new GoodsSyncRequest(
                        OPPO, UUID.randomUUID().toString(), GoodsSyncRequest.Mode.CREATED, date);
        var fullOnly = goods("其他商品", "FULL-ONLY", "8+128", "分类", null, null, null);
        importForCleaning(List.of(ORIGINAL, fullOnly));

        var response =
                mvc.perform(mutation(JOBS).content(json.writeValueAsBytes(scope)))
                        .andExpect(status().isAccepted())
                        .andReturn()
                        .getResponse();
        String dated =
                json.readTree(response.getContentAsString(StandardCharsets.UTF_8))
                        .path("id")
                        .asText();
        var first =
                new JackyunGoodsQuery(OPPO, 50, "0", true, JackyunGoodsQuery.Phase.CREATED, date);
        var next =
                new JackyunGoodsQuery(
                        OPPO, 50, CURSOR, true, JackyunGoodsQuery.Phase.CREATED, date);
        when(upstream.queryPage(first))
                .thenReturn(new JackyunGoodsPage(OPPO, List.of(ORIGINAL), CURSOR));
        when(upstream.queryPage(next)).thenReturn(new JackyunGoodsPage(OPPO, List.of(), CURSOR));
        step(dated);
        mvc.perform(get(SOURCES).session(admin).param("createdDate", date.toString()))
                .andExpect(jsonPath("$.total").value(0));
        mvc.perform(get(SOURCES).session(admin).param("keyword", ORIGINAL.goodsNo()))
                .andExpect(jsonPath("$.total").value(1))
                .andExpect(jsonPath("$.items[0].createdDate").doesNotExist());
        step(dated);
        mvc.perform(get(SOURCES).session(admin).param("keyword", ORIGINAL.goodsNo()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.items[0].createdDate").value("2026-09-16"));

        importForCleaning(List.of(ORIGINAL));
        mvc.perform(
                        get(SOURCES)
                                .session(admin)
                                .param("createdDate", "2026-09-16")
                                .param("brandName", OPPO))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.total").value(1))
                .andExpect(jsonPath("$.items[0].skuId").value(ORIGINAL.skuId()))
                .andExpect(jsonPath("$.items[0].createdDate").value("2026-09-16"));
        mvc.perform(get(SOURCES).session(admin).param("createdDate", "2026-09-17"))
                .andExpect(jsonPath("$.total").value(0));
        mvc.perform(
                        get(SOURCES)
                                .session(admin)
                                .param("createdDate", "2026-09-16")
                                .param("keyword", "FULL-ONLY"))
                .andExpect(jsonPath("$.total").value(0));
        mvc.perform(get(SOURCES).session(admin).param("createdDate", "2026-09-99"))
                .andExpect(status().isBadRequest());

        var dateOnly = goods("按日补导", "DATE-ONLY", "8+128", "分类", null, null, null);
        String secondDate =
                json.readTree(
                                mvc.perform(
                                                mutation(JOBS)
                                                        .content(
                                                                json.writeValueAsBytes(
                                                                        new GoodsSyncRequest(
                                                                                OPPO,
                                                                                UUID.randomUUID()
                                                                                        .toString(),
                                                                                GoodsSyncRequest
                                                                                        .Mode
                                                                                        .CREATED,
                                                                                date))))
                                        .andExpect(status().isAccepted())
                                        .andReturn()
                                        .getResponse()
                                        .getContentAsString())
                        .path("id")
                        .asText();
        when(upstream.queryPage(first))
                .thenReturn(new JackyunGoodsPage(OPPO, List.of(dateOnly), CURSOR));
        step(secondDate);
        step(secondDate);

        String oneplus = start(ONEPLUS, UUID.randomUUID().toString());
        when(upstream.queryPage(any()))
                .thenReturn(
                        new JackyunGoodsPage(
                                ONEPLUS,
                                List.of(
                                        goods(
                                                "一加样本",
                                                "ONEPLUS-ONLY",
                                                "8+128",
                                                "分类",
                                                null,
                                                null,
                                                null)),
                                CURSOR))
                .thenReturn(new JackyunGoodsPage(ONEPLUS, List.of(), CURSOR));
        step(oneplus);
        step(oneplus);
        mvc.perform(get(CLEANING + "/results").session(admin))
                .andExpect(jsonPath("$.total").value(4))
                .andExpect(jsonPath("$.counts.PENDING").value(4));
        mvc.perform(get(CLEANING + "/results").session(admin).param("unknownDate", "true"))
                .andExpect(jsonPath("$.total").value(2));
        mvc.perform(
                        get(CLEANING + "/preview")
                                .session(admin)
                                .param("brandName", OPPO)
                                .param("createdDate", date.toString())
                                .param("keyword", "DATE-ONLY"))
                .andExpect(jsonPath("$.total").value(1))
                .andExpect(jsonPath("$.eligible").value(2));
        String task = startClean(OPPO, date, false, 2);
        // 清洗确认后变更原文，已选成员必须跳过，其他成员照常处理。
        jdbc.update(
                "UPDATE source_goods_item SET record_version=record_version+1 WHERE goods_no='DATE-ONLY'");
        cleaning.processNextBatch();
        mvc.perform(get(CLEANING + "/jobs/" + task).session(admin))
                .andExpect(jsonPath("$.status").value("PARTIAL"))
                .andExpect(jsonPath("$.resultCounts.SKIPPED").value(1))
                .andExpect(jsonPath("$.processed").value(2));
        mvc.perform(get(CLEANING + "/results").session(admin).param("status", "PENDING"))
                .andExpect(jsonPath("$.total").value(3))
                .andExpect(jsonPath("$.counts.ALL").value(4));
        mvc.perform(get(CLEANING + "/preview").session(admin).param("brandName", OPPO))
                .andExpect(jsonPath("$.eligible").value(2));
    }

    @Test
    void directlyExcludesMatchingSourceTextBeforeOtherCleaningRules() throws Exception {
        var mixed =
                new Goods(
                        "工厂代发（简易演示样机）FIS",
                        "多字段-全套演示样机-FIS",
                        "简易演示样机",
                        "工厂代发",
                        "全套演示样机",
                        "工厂代发",
                        "简易演示样机",
                        testSku("MIXED"),
                        "OPPO手机/全套演示样机",
                        null,
                        null,
                        true,
                        true);
        var sku =
                goods(
                        "Find X8 星耀黑 16+512",
                        "SKU-DEMO",
                        "16+512 简易演示样机",
                        "Find X8",
                        "Find系列",
                        null,
                        null);
        var policy =
                goods(
                        "Find X8 星耀黑 16+512",
                        "POLICY-DEMO",
                        "16+512",
                        "Find X8",
                        "Find系列",
                        "全套演示样机",
                        null);
        var separate =
                goods(
                        "Find X8 星耀黑 16+512",
                        "NORMAL",
                        "16+512",
                        "Find X8",
                        "Find系列",
                        "Find X8 16+512",
                        "工厂");
        var generic =
                goods(
                        "Find X8 星耀黑 16+512 演示样机",
                        "GENERIC",
                        "16+512",
                        "Find X8",
                        "Find系列",
                        null,
                        null);
        importForCleaning(List.of(mixed, sku, policy, separate, generic));
        String job = startClean(OPPO, null, false, 5);
        cleaning.processNextBatch();
        mvc.perform(get(CLEANING + "/jobs/" + job).session(admin))
                .andExpect(jsonPath("$.status").value("COMPLETED"))
                .andExpect(jsonPath("$.processed").value(5))
                .andExpect(jsonPath("$.resultCounts.EXCLUDED").value(3))
                .andExpect(jsonPath("$.resultCounts.REVIEW_REQUIRED").value(1))
                .andExpect(jsonPath("$.resultCounts.AUTO_PASSED").value(1));
        mvc.perform(get(CLEANING + "/results").session(admin).param("status", "EXCLUDED"))
                .andExpect(jsonPath("$.total").value(3))
                .andExpect(jsonPath("$.counts.EXCLUDED").value(3));
        var path = SOURCES + "/" + sourceId(mixed.goodsNo());
        var detail =
                mvc.perform(get(path).session(admin))
                        .andExpect(jsonPath("$.result.issueCode").value("DIRECT_EXCLUSION"))
                        .andExpect(jsonPath("$.mappingStatus").value("EXCLUDED"))
                        .andExpect(jsonPath("$.goodsId").doesNotExist())
                        .andExpect(jsonPath("$.reviewedBy").doesNotExist())
                        .andExpect(jsonPath("$.reviewedAt").doesNotExist())
                        .andExpect(jsonPath("$.reviewReason").doesNotExist())
                        .andReturn();
        var evidence =
                json.readTree(detail.getResponse().getContentAsByteArray())
                        .path("candidate")
                        .path("evidence");
        var fields = new java.util.HashMap<String, String>();
        evidence.forEach(hit -> fields.put(hit.path("field").asText(), hit.path("value").asText()));
        assertThat(fields)
                .containsExactlyInAnyOrderEntriesOf(
                        java.util.Map.of(
                                "goodsName",
                                "工厂代发、简易演示样机、FIS",
                                "skuName",
                                "简易演示样机",
                                "goodsNo",
                                "全套演示样机、FIS",
                                "cateName",
                                "工厂代发",
                                "cateFullName",
                                "全套演示样机",
                                "goodsField1",
                                "工厂代发",
                                "goodsField4",
                                "全套演示样机",
                                "goodsField5",
                                "简易演示样机"));
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM goods", Integer.class)).isOne();
    }

    @ParameterizedTest
    @CsvSource({
        "Find X8 星耀黑 16+512, Find X8, 工厂代发",
        "Find X8 星耀黑 16+512 FIS, Find X8,",
        "Find X8 星耀黑 16+512, 组合装,"
    })
    void automaticallyExcludesChangedMappedSkuAndRechecksCorrectedSource(
            String goodsName, String category, String field5) throws Exception {
        var good = importedGoodForEditing();
        String id = good.path("id").asText();
        referenceGoods("AUTO-EXCLUDED-SKU", id);
        String number = good.path("productNo").asText();
        var changed = goods(goodsName, number, "16+512", category, "Find系列", null, field5);
        importForCleaning(List.of(changed));
        startClean(OPPO, null, false, 1);
        cleaning.processNextBatch();
        mvc.perform(get(SOURCES + "/" + sourceId(number)).session(admin))
                .andExpect(jsonPath("$.result.status").value("EXCLUDED"))
                .andExpect(jsonPath("$.goodsId").doesNotExist());
        mvc.perform(get(GOODS + "/" + id).session(admin))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.skuId").doesNotExist());
        assertThat(
                        jdbc.queryForObject(
                                "SELECT COUNT(*) FROM policy_goods_detail WHERE goods_id=?",
                                Integer.class,
                                id))
                .isOne();
        importForCleaning(List.of(changed));
        mvc.perform(get(CLEANING + "/preview").param("brandName", OPPO).session(admin))
                .andExpect(jsonPath("$.eligible").value(0));
        importForCleaning(
                List.of(
                        goods(
                                "Find X8 星耀黑 16+512",
                                number,
                                "16+512",
                                "Find X8",
                                "Find系列",
                                "Find X8 16+512",
                                null)));
        startClean(OPPO, null, false, 1);
        cleaning.processNextBatch();
        mvc.perform(get(SOURCES + "/" + sourceId(number)).session(admin))
                .andExpect(jsonPath("$.result.status").value("AUTO_PASSED"))
                .andExpect(jsonPath("$.goodsId").isString());
    }

    @Test
    void reimportedSourceMustRunThroughCurrentExclusionsBeforeReview() throws Exception {
        String number = "CHANGED-DEMO";
        var sample =
                goods("Find X8 星耀黑 16+512 演示样机", number, "16+512", "Find X8", "Find系列", null, null);
        importForCleaning(List.of(sample));
        startClean(OPPO, null, false, 1);
        cleaning.processNextBatch();
        var path = SOURCES + "/" + sourceId(number);
        mvc.perform(get(path).session(admin))
                .andExpect(jsonPath("$.result.status").value("REVIEW_REQUIRED"));

        var changed =
                goods(
                        "Find X8 星耀黑 16+512 简易演示样机",
                        number,
                        "16+512",
                        "Find X8",
                        "Find系列",
                        null,
                        null);
        importForCleaning(List.of(changed));
        mvc.perform(
                        mutation(path + "/review")
                                .content(
                                        """
                {"recordVersion":1,"decision":"APPROVE",
                 "target":{"seriesName":"Find系列","modelName":"Find X8","spec":"16+512","colorName":"星耀黑"}}
                """))
                .andExpect(status().isConflict());
        startClean(OPPO, null, false, 1);
        cleaning.processNextBatch();
        mvc.perform(get(path).session(admin))
                .andExpect(jsonPath("$.result.status").value("EXCLUDED"));
    }

    @Test
    void ignoresCategoryPathForIdentityAndKeepsColorForIneligibleSku() throws Exception {
        importForCleaning(
                List.of(
                        withPath("PATH-CONFLICT", "旗舰手机", "OPPO手机/Reno系列/Reno17 Pro", false, false),
                        withPath("PATH-SERIES", null, "OPPO手机/Reno系列/Reno17", false, false),
                        withPath("BLOCKED", "Reno系列", "OPPO手机/Reno系列/Reno17", true, false),
                        withPath("PACKAGE", "Reno系列", "组合装", false, true)));
        startClean(OPPO, null, false, 4);
        cleaning.processNextBatch();
        mvc.perform(get(SOURCES + "/" + sourceId("PATH-CONFLICT")).session(admin))
                .andExpect(jsonPath("$.result.status").value("AUTO_PASSED"))
                .andExpect(jsonPath("$.result.seriesName").value("旗舰手机"))
                .andExpect(jsonPath("$.result.modelName").value("Reno17"))
                .andExpect(jsonPath("$.result.colorName").value("冰月白"));
        mvc.perform(get(SOURCES + "/" + sourceId("PATH-SERIES")).session(admin))
                .andExpect(jsonPath("$.result.suggestedAction").value("CORRECT_SOURCE"))
                .andExpect(jsonPath("$.result.seriesName").doesNotExist());
        for (String excluded : List.of("BLOCKED", "PACKAGE")) {
            mvc.perform(get(SOURCES + "/" + sourceId(excluded)).session(admin))
                    .andExpect(jsonPath("$.result.suggestedAction").value("EXCLUDE"))
                    .andExpect(jsonPath("$.result.colorName").value("冰月白"));
        }
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM goods", Integer.class)).isOne();
    }

    private static Goods withPath(
            String goodsNo, String series, String path, boolean blocked, boolean packageGood) {
        return new Goods(
                "Reno17 冰月白 12+512",
                goodsNo,
                "12+512",
                "Reno17",
                series,
                "Reno17 12+512",
                null,
                testSku(goodsNo),
                path,
                null,
                null,
                blocked,
                packageGood);
    }

    @Test
    void rateLimitPausesWithoutAutomaticRetryAndResumesFromCommittedCursor() throws Exception {
        String id = start(OPPO, UUID.randomUUID().toString());
        when(upstream.queryPage(new JackyunGoodsQuery(OPPO, 50, "0", true)))
                .thenReturn(new JackyunGoodsPage(OPPO, List.of(ORIGINAL), CURSOR));
        var continuation = new JackyunGoodsQuery(OPPO, 50, CURSOR, true);
        when(upstream.queryPage(continuation))
                .thenThrow(new JackyunRateLimitException(600))
                .thenReturn(new JackyunGoodsPage(OPPO, List.of(), CURSOR));
        step(id);
        step(id);
        assertThat(state(id)).isEqualTo("PAUSED");
        assertThat(cursor(id)).isEqualTo(CURSOR);
        assertThat(stageRows(id)).isOne();
        mvc.perform(get(SOURCES).session(admin)).andExpect(jsonPath("$.total").value(0));
        assertThat(
                        jdbc.queryForObject(
                                "SELECT next_request_at >= TIMESTAMPADD(SECOND, 590, CURRENT_TIMESTAMP) FROM goods_sync_job WHERE id=?",
                                Boolean.class,
                                id))
                .isTrue();
        int version = version(id);
        mvc.perform(control(id, "resume", version))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("CATALOG_COOLDOWN"));
        step(id);
        verify(upstream, times(1)).queryPage(continuation);
        mvc.perform(control(id, "resume", version - 1)).andExpect(status().isConflict());
        mvc.perform(control(id, "resume", version)).andExpect(status().isOk());
        step(id);
        verify(upstream, times(2)).queryPage(continuation);
        assertThat(state(id)).isEqualTo("SUCCEEDED");
        assertThat(stageRows(id)).isZero();
        mvc.perform(get(SOURCES).session(admin))
                .andExpect(jsonPath("$.total").value(1))
                .andExpect(jsonPath("$.items[0].skuId").value(ORIGINAL.skuId()));
    }

    @Test
    void failedStagingInsertRollsBackTheEntirePageAndDoesNotAdvanceTheCursor() throws Exception {
        jdbc.execute(
                "ALTER TABLE goods_sync_stage_item ADD CONSTRAINT ck_test_reject CHECK (row_no <> 1)");
        try {
            String id = start(OPPO, UUID.randomUUID().toString());
            var rejected = goods("拒绝写入", "BREAK_WRITE", null, null, null, null, null);
            when(upstream.queryPage(any()))
                    .thenReturn(new JackyunGoodsPage(OPPO, List.of(ORIGINAL, rejected), CURSOR));
            step(id);
            assertThat(state(id)).isEqualTo("PAUSED");
            assertThat(cursor(id)).isEqualTo("0");
            assertThat(stageRows(id)).isZero();
            assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM source_goods_item", Integer.class))
                    .isZero();
            mvc.perform(control(id, "cancel", version(id))).andExpect(status().isOk());
            mvc.perform(startRequest(ONEPLUS, UUID.randomUUID().toString()))
                    .andExpect(status().isConflict())
                    .andExpect(jsonPath("$.code").value("CATALOG_COOLDOWN"));
        } finally {
            jdbc.execute("ALTER TABLE goods_sync_stage_item DROP CONSTRAINT ck_test_reject");
        }
    }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void finalPublishFailurePreservesEarlierMappingsAndCanBeCancelledOrRetried(boolean cancel)
            throws Exception {
        var published = importedGoodForEditing();
        long source = sourceId("X8-EDIT");
        var before = sourceState(source);
        var changed =
                goods(
                        "Find X8 月夜黑 16+512",
                        "X8-EDIT",
                        "16+512",
                        "Find X8",
                        "Find系列",
                        "Find X8 16+512",
                        null);
        var rejected = goods("第二页商品", "REJECT-PUBLISH", "8+128", "分类", null, null, null);
        var day = LocalDate.of(2026, 11, 11);
        var request =
                new GoodsSyncRequest(
                        OPPO, UUID.randomUUID().toString(), GoodsSyncRequest.Mode.CREATED, day);
        var started =
                mvc.perform(mutation(JOBS).content(json.writeValueAsBytes(request)))
                        .andExpect(status().isAccepted())
                        .andReturn();
        String id =
                json.readTree(started.getResponse().getContentAsByteArray()).path("id").asText();
        String last = "2216051345374512130";
        when(upstream.queryPage(any()))
                .thenReturn(new JackyunGoodsPage(OPPO, List.of(changed, ORIGINAL), CURSOR))
                .thenReturn(new JackyunGoodsPage(OPPO, List.of(rejected), last))
                .thenReturn(new JackyunGoodsPage(OPPO, List.of(), last));
        step(id);
        step(id);
        assertThat(stageRows(id)).isEqualTo(3);
        assertThat(sourceState(source)).isEqualTo(before);
        jdbc.execute(
                "ALTER TABLE source_goods_item ADD CONSTRAINT ck_test_publish CHECK (goods_no <> 'REJECT-PUBLISH')");
        try {
            step(id);
            assertThat(state(id)).isEqualTo("PAUSED");
            assertThat(cursor(id)).isEqualTo(last);
            assertThat(stageRows(id)).isEqualTo(3);
            assertThat(sourceState(source)).isEqualTo(before);
            mvc.perform(get(SOURCES).session(admin)).andExpect(jsonPath("$.total").value(1));
            mvc.perform(get(SOURCES).param("createdDate", day.toString()).session(admin))
                    .andExpect(jsonPath("$.total").value(0));
            assertThat(
                            jdbc.queryForObject(
                                    "SELECT COUNT(*) FROM catalog_operation_log WHERE entity_type='SOURCE_GOODS_ITEM'",
                                    Integer.class))
                    .isZero();
        } finally {
            jdbc.execute("ALTER TABLE source_goods_item DROP CONSTRAINT ck_test_publish");
        }
        if (cancel) {
            int paused = version(id);
            for (int attempt = 0; attempt < 2; attempt++) {
                mvc.perform(control(id, "cancel", paused))
                        .andExpect(status().isOk())
                        .andExpect(jsonPath("$.readCount").value(3))
                        .andExpect(jsonPath("$.contentCount").value(0));
            }
            assertThat(sourceState(source)).isEqualTo(before);
            mvc.perform(get(SOURCES).session(admin)).andExpect(jsonPath("$.total").value(1));
            mvc.perform(get(SOURCES).param("createdDate", day.toString()).session(admin))
                    .andExpect(jsonPath("$.total").value(0));
        } else {
            jdbc.update(
                    "UPDATE goods_sync_job SET next_request_at=CURRENT_TIMESTAMP WHERE id=?", id);
            mvc.perform(control(id, "resume", version(id))).andExpect(status().isOk());
            step(id);
            assertThat(state(id)).isEqualTo("SUCCEEDED");
            mvc.perform(get(SOURCES).param("createdDate", day.toString()).session(admin))
                    .andExpect(jsonPath("$.total").value(3));
            mvc.perform(get(SOURCES + "/" + source).session(admin))
                    .andExpect(jsonPath("$.result.status").value("PENDING"))
                    .andExpect(jsonPath("$.original.goodsName").value(changed.goodsName()))
                    .andExpect(jsonPath("$.goodsId").value(published.path("id").asText()));
            mvc.perform(get(JOBS).session(admin))
                    .andExpect(jsonPath("$.jobs[0].readCount").value(3))
                    .andExpect(jsonPath("$.jobs[0].contentCount").value(3));
            assertThat(
                            jdbc.queryForObject(
                                    "SELECT COUNT(*) FROM catalog_operation_log WHERE action_type='UPDATE' AND entity_id=?",
                                    Integer.class,
                                    source))
                    .isOne();
            step(id);
            verify(upstream, times(2))
                    .queryPage(new JackyunGoodsQuery(OPPO, 50, last, true, Phase.CREATED, day));
        }
        assertThat(stageRows(id)).isZero();
    }

    @Test
    void rollsBackAndReplaysAcrossPublishChunksBeforeExposingDatedCleaningScope() throws Exception {
        var day = LocalDate.of(2026, 11, 15);
        var request =
                new GoodsSyncRequest(
                        OPPO, UUID.randomUUID().toString(), GoodsSyncRequest.Mode.CREATED, day);
        var started =
                mvc.perform(mutation(JOBS).content(json.writeValueAsBytes(request)))
                        .andExpect(status().isAccepted())
                        .andReturn();
        String id =
                json.readTree(started.getResponse().getContentAsByteArray()).path("id").asText();
        var expectedCodes = new ArrayList<String>();
        String cursor = "0";
        // 每页 43 条，让第 250 条回放断点位于一页之中。紧邻断点的两条原文属于同一 SKU。
        for (int first = 0; first < 300; first += 43) {
            var page = new ArrayList<Goods>();
            int end = Math.min(first + 43, 300);
            for (int index = first; index < end; index++) {
                String code = "PAGED-" + (index == 250 ? 249 : index);
                page.add(goods("原文" + index, code, "8+128", "分类", null, null, null));
                if (index != 250) expectedCodes.add(code);
            }
            String nextCursor = Integer.toString(end);
            when(upstream.queryPage(
                            new JackyunGoodsQuery(OPPO, 50, cursor, true, Phase.CREATED, day)))
                    .thenReturn(new JackyunGoodsPage(OPPO, page, nextCursor));
            step(id);
            cursor = nextCursor;
        }
        when(upstream.queryPage(new JackyunGoodsQuery(OPPO, 50, cursor, true, Phase.CREATED, day)))
                .thenReturn(new JackyunGoodsPage(OPPO, List.of(), cursor));
        assertThat(stageRows(id)).isEqualTo(300);
        mvc.perform(get(JOBS).session(admin))
                .andExpect(jsonPath("$.jobs[0].readCount").value(300))
                .andExpect(jsonPath("$.jobs[0].contentCount").value(299));
        mvc.perform(get(SOURCES).session(admin)).andExpect(jsonPath("$.total").value(0));
        mvc.perform(
                        get(CLEANING + "/preview")
                                .session(admin)
                                .param("brandName", OPPO)
                                .param("createdDate", day.toString()))
                .andExpect(jsonPath("$.eligible").value(0));
        jdbc.execute(
                "ALTER TABLE source_goods_item ADD CONSTRAINT ck_test_last_chunk CHECK (goods_no <> 'PAGED-299')");
        try {
            step(id);
            assertThat(state(id)).isEqualTo("PAUSED");
            assertThat(stageRows(id)).isEqualTo(300);
            mvc.perform(get(SOURCES).session(admin)).andExpect(jsonPath("$.total").value(0));
            assertThat(
                            jdbc.queryForObject(
                                    "SELECT COUNT(*) FROM catalog_operation_log WHERE entity_type='SOURCE_GOODS_ITEM'",
                                    Integer.class))
                    .isZero();
            mvc.perform(
                            get(CLEANING + "/results")
                                    .session(admin)
                                    .param("createdDate", day.toString()))
                    .andExpect(jsonPath("$.total").value(0));
        } finally {
            jdbc.execute("ALTER TABLE source_goods_item DROP CONSTRAINT ck_test_last_chunk");
        }
        jdbc.update("UPDATE goods_sync_job SET next_request_at=CURRENT_TIMESTAMP WHERE id=?", id);
        mvc.perform(control(id, "resume", version(id))).andExpect(status().isOk());
        step(id);
        assertThat(state(id)).isEqualTo("SUCCEEDED");
        assertThat(stageRows(id)).isZero();
        assertThat(
                        jdbc.queryForList(
                                "SELECT goods_no FROM source_goods_item WHERE last_seen_job_id=?",
                                String.class,
                                id))
                .containsExactlyInAnyOrderElementsOf(expectedCodes);
        mvc.perform(
                        get(SOURCES)
                                .session(admin)
                                .param("keyword", "PAGED-249")
                                .param("createdDate", day.toString()))
                .andExpect(jsonPath("$.total").value(1))
                .andExpect(jsonPath("$.items[0].goodsName").value("原文250"));
        mvc.perform(
                        get(CLEANING + "/preview")
                                .session(admin)
                                .param("brandName", OPPO)
                                .param("createdDate", day.toString()))
                .andExpect(jsonPath("$.total").value(299))
                .andExpect(jsonPath("$.eligible").value(299));
        assertThat(
                        jdbc.queryForObject(
                                "SELECT COUNT(*) FROM catalog_operation_log WHERE batch_key=?",
                                Integer.class,
                                "CREATED-DATE-" + day))
                .isEqualTo(299);
    }

    @Test
    void cancelImportBeforeClaimIsIdempotentAndReleasesTheSlot() throws Exception {
        String id = start(OPPO, UUID.randomUUID().toString());
        int queued = version(id);
        var buyer = session("test-tenant", "cancel-oneplus-buyer", "PURCHASE");
        jdbc.update("INSERT INTO brand (name) VALUES (?)", ONEPLUS);
        jdbc.update(
                """
                INSERT INTO policy_review_brand_owner(tenant_key,brand_id,purchase_user_id,product_mode)
                SELECT u.tenant_key,b.id,u.id,'BY_SERIES' FROM user_info u CROSS JOIN brand b
                WHERE u.tenant_key='test-tenant' AND u.open_id='cancel-oneplus-buyer' AND b.name=?
                """,
                ONEPLUS);
        mvc.perform(control(id, "cancel", queued).session(buyer)).andExpect(status().isNotFound());
        mvc.perform(
                        control(id, "cancel", queued)
                                .session(session("test-tenant", "cancel-operator", "OPERATIONS")))
                .andExpect(status().isForbidden());
        mvc.perform(
                        control(id, "cancel", queued)
                                .session(session("other-tenant", "cancel-foreign", "ADMIN")))
                .andExpect(status().isForbidden());
        mvc.perform(control(id, "cancel", queued + 1)).andExpect(status().isConflict());
        for (int i = 0; i < 2; i++) {
            mvc.perform(control(id, "cancel", queued))
                    .andExpect(status().isOk())
                    .andExpect(jsonPath("$.status").value("CANCELLED"))
                    .andExpect(jsonPath("$.recordVersion").value(queued + 1));
        }
        step(id);
        verify(upstream, times(0)).queryPage(any());
        mvc.perform(control(id, "cancel", queued).session(buyer)).andExpect(status().isNotFound());
        assertThat(
                        jdbc.queryForObject(
                                "SELECT COUNT(*) FROM catalog_operation_log WHERE entity_type='SYNC_JOB' AND entity_id=? AND action_type='CANCEL'",
                                Integer.class,
                                id))
                .isOne();
        mvc.perform(control(id, "resume", version(id))).andExpect(status().isConflict());
        mvc.perform(startRequest(ONEPLUS, UUID.randomUUID().toString()))
                .andExpect(status().isAccepted());
    }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void cancellingStagedImportDiscardsEverythingIncludingLateSuccessOrFailure(boolean lateFailure)
            throws Exception {
        String id = start(OPPO, UUID.randomUUID().toString());
        int seenVersion = version(id);
        when(upstream.queryPage(new JackyunGoodsQuery(OPPO, 50, "0", true)))
                .thenReturn(new JackyunGoodsPage(OPPO, List.of(ORIGINAL), CURSOR));
        step(id);
        assertThat(state(id)).isEqualTo("RUNNING");
        var requested = new CountDownLatch(1);
        var release = new CountDownLatch(1);
        when(upstream.queryPage(new JackyunGoodsQuery(OPPO, 50, CURSOR, true)))
                .thenAnswer(
                        invocation -> {
                            requested.countDown();
                            if (!release.await(10, TimeUnit.SECONDS))
                                throw new IllegalStateException("测试等待取消超时");
                            if (lateFailure) throw new JackyunRateLimitException(60);
                            return new JackyunGoodsPage(OPPO, List.of(), CURSOR);
                        });
        var pool = Executors.newSingleThreadExecutor();
        try {
            var page = pool.submit(() -> step(id));
            assertThat(requested.await(5, TimeUnit.SECONDS)).isTrue();
            mvc.perform(get(JOBS).session(admin))
                    .andExpect(status().isOk())
                    .andExpect(jsonPath("$.jobs[0].id").value(id))
                    .andExpect(jsonPath("$.jobs[0].status").value("RUNNING"))
                    .andExpect(jsonPath("$.jobs[0].contentCount").value(1));
            mvc.perform(
                            control(id, "cancel", seenVersion)
                                    .session(
                                            session(
                                                    "other-tenant",
                                                    "foreign-stage-owner",
                                                    "ADMIN")))
                    .andExpect(status().isForbidden());
            assertThat(stageRows(id)).isOne();
            mvc.perform(control(id, "cancel", seenVersion))
                    .andExpect(status().isOk())
                    .andExpect(jsonPath("$.status").value("CANCELLED"))
                    .andExpect(jsonPath("$.readCount").value(1))
                    .andExpect(jsonPath("$.contentCount").value(0))
                    .andExpect(jsonPath("$.pageCount").value(1));
            assertThat(stageRows(id)).isZero();
            mvc.perform(control(id, "cancel", seenVersion))
                    .andExpect(status().isOk())
                    .andExpect(jsonPath("$.contentCount").value(0));
            release.countDown();
            page.get(5, TimeUnit.SECONDS);
        } finally {
            release.countDown();
            pool.shutdownNow();
        }
        assertThat(cursor(id)).isEqualTo(CURSOR);
        assertThat(
                        jdbc.queryForObject(
                                "SELECT COUNT(*) FROM policy_review_delivery WHERE notice_key LIKE ?",
                                Integer.class,
                                "IMPORT/" + id + "/%"))
                .isZero();
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM source_goods_item", Integer.class))
                .isZero();
        assertThat(stageRows(id)).isZero();
        assertThat(
                        jdbc.queryForObject(
                                "SELECT COUNT(*) FROM goods_sync_job WHERE id=? AND status='CANCELLED' AND page_count=1 AND worker_token IS NULL AND lease_until IS NULL AND finished_at IS NOT NULL",
                                Integer.class,
                                id))
                .isOne();
        step(id);
        verify(upstream, times(2)).queryPage(any());
    }

    @Test
    void concurrentFinalPublishAndCancellationProduceOneConsistentOutcome() throws Exception {
        String id = start(OPPO, UUID.randomUUID().toString());
        var requested = new CountDownLatch(1);
        var race = new CountDownLatch(1);
        when(upstream.queryPage(any()))
                .thenReturn(new JackyunGoodsPage(OPPO, List.of(ORIGINAL), CURSOR))
                .thenAnswer(
                        invocation -> {
                            requested.countDown();
                            assertThat(race.await(5, TimeUnit.SECONDS)).isTrue();
                            return new JackyunGoodsPage(OPPO, List.of(), CURSOR);
                        });
        step(id);
        var pool = Executors.newFixedThreadPool(2);
        try {
            var finish = pool.submit(() -> step(id));
            assertThat(requested.await(5, TimeUnit.SECONDS)).isTrue();
            var cancel = control(id, "cancel", version(id));
            var response =
                    pool.submit(
                            () -> {
                                race.countDown();
                                return mvc.perform(cancel).andReturn().getResponse().getStatus();
                            });
            int status = response.get(5, TimeUnit.SECONDS);
            finish.get(5, TimeUnit.SECONDS);
            assertThat(status).isIn(200, 409);
            int published = status == 200 ? 0 : 1;
            assertThat(state(id)).isEqualTo(status == 200 ? "CANCELLED" : "SUCCEEDED");
            assertThat(stageRows(id)).isZero();
            mvc.perform(get(SOURCES).session(admin))
                    .andExpect(jsonPath("$.total").value(published));
            mvc.perform(get(JOBS).session(admin))
                    .andExpect(jsonPath("$.jobs[0].contentCount").value(published));
        } finally {
            race.countDown();
            pool.shutdownNow();
        }
    }

    @Test
    void cancelImportRejectsEarlierControlVersionsAndCompletedJobs() throws Exception {
        String id = start(OPPO, UUID.randomUUID().toString());
        int queued = version(id);
        when(upstream.queryPage(any()))
                .thenThrow(new JackyunRateLimitException(60))
                .thenReturn(new JackyunGoodsPage(OPPO, List.of(), "0"));
        step(id);
        int paused = version(id);
        mvc.perform(control(id, "cancel", queued))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("CATALOG_JOB_CHANGED"));
        jdbc.update("UPDATE goods_sync_job SET next_request_at=CURRENT_TIMESTAMP WHERE id=?", id);
        mvc.perform(control(id, "resume", paused)).andExpect(status().isOk());
        mvc.perform(control(id, "cancel", paused)).andExpect(status().isConflict());
        step(id);
        assertThat(state(id)).isEqualTo("SUCCEEDED");
        mvc.perform(control(id, "cancel", version(id)))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("CATALOG_JOB_CHANGED"));
    }

    @Test
    void cancelImportRollsBackIfAuditFailsAndCanBeRetried() throws Exception {
        String id = start(OPPO, UUID.randomUUID().toString());
        when(upstream.queryPage(any()))
                .thenReturn(new JackyunGoodsPage(OPPO, List.of(ORIGINAL), CURSOR));
        step(id);
        int running = version(id);
        jdbc.execute(
                "ALTER TABLE catalog_operation_log ADD CONSTRAINT ck_test_cancel_log CHECK (action_type <> 'CANCEL')");
        try {
            mvc.perform(control(id, "cancel", running)).andExpect(status().is5xxServerError());
            assertThat(state(id)).isEqualTo("RUNNING");
            assertThat(version(id)).isEqualTo(running);
            assertThat(stageRows(id)).isOne();
        } finally {
            jdbc.execute("ALTER TABLE catalog_operation_log DROP CONSTRAINT ck_test_cancel_log");
        }
        mvc.perform(control(id, "cancel", running)).andExpect(status().isOk());
        assertThat(stageRows(id)).isZero();
    }

    @Test
    void stagedPageRejectsAStaleWorkerClaimAndStillAcceptsTheRunningTasksCancelVersion(
            @Autowired GoodsSyncJobMapper jobs, @Value("${jackyun.source-key}") String sourceKey)
            throws Exception {
        String id = start(OPPO, UUID.randomUUID().toString());
        when(upstream.queryPage(any()))
                .thenReturn(new JackyunGoodsPage(OPPO, List.of(ORIGINAL), CURSOR))
                .thenReturn(new JackyunGoodsPage(OPPO, List.of(ORIGINAL), "2216051345374512130"));
        step(id);
        jdbc.update("UPDATE goods_sync_job SET next_request_at=CURRENT_TIMESTAMP WHERE id=?", id);
        var beforeNextPage = jobs.findDue(sourceKey);
        sync.processNextPage();
        jdbc.update("UPDATE goods_sync_job SET next_request_at=CURRENT_TIMESTAMP WHERE id=?", id);
        assertThat(jobs.claim(beforeNextPage, "late-worker")).isZero();
        mvc.perform(control(id, "cancel", beforeNextPage.getRecordVersion()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("CANCELLED"))
                .andExpect(jsonPath("$.readCount").value(2))
                .andExpect(jsonPath("$.contentCount").value(0));
        assertThat(stageRows(id)).isZero();
    }

    @Test
    void staleWorkerCannotCommitAndItsReplacementStartsAtTheLastCommittedCursor() throws Exception {
        String id = start(OPPO, UUID.randomUUID().toString());
        when(upstream.queryPage(any()))
                .thenAnswer(
                        invocation -> {
                            jdbc.update(
                                    "UPDATE goods_sync_job SET lease_until=CURRENT_TIMESTAMP WHERE id=?",
                                    id);
                            return new JackyunGoodsPage(OPPO, List.of(ORIGINAL), CURSOR);
                        })
                .thenReturn(new JackyunGoodsPage(OPPO, List.of(ORIGINAL), CURSOR))
                .thenReturn(new JackyunGoodsPage(OPPO, List.of(), CURSOR));
        step(id);
        assertThat(cursor(id)).isEqualTo("0");
        assertThat(stageRows(id)).isZero();
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM source_goods_item", Integer.class))
                .isZero();
        step(id);
        verify(upstream, times(2)).queryPage(new JackyunGoodsQuery(OPPO, 50, "0", true));
        assertThat(cursor(id)).isEqualTo(CURSOR);
        assertThat(stageRows(id)).isOne();
        step(id);
        assertThat(state(id)).isEqualTo("SUCCEEDED");
        assertThat(stageRows(id)).isZero();
        mvc.perform(get(SOURCES).session(admin)).andExpect(jsonPath("$.total").value(1));
    }

    @Test
    void rejectsUnauthenticatedApplicantOtherTenantAndRevokedAdmin() throws Exception {
        mvc.perform(get(SOURCES)).andExpect(status().isUnauthorized());
        mvc.perform(get(SOURCES).session(session("test-tenant", "applicant", "OPERATIONS")))
                .andExpect(status().isForbidden());
        mvc.perform(get(JOBS).session(session("other-tenant", "other", "ADMIN")))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value("CATALOG_SCOPE_DENIED"));
        mvc.perform(post(JOBS).session(admin).contentType("application/json").content("{}"))
                .andExpect(status().isForbidden());
        mvc.perform(startRequest("全部", UUID.randomUUID().toString()))
                .andExpect(status().isBadRequest());
        jdbc.update(
                "UPDATE user_info SET is_deleted=1 WHERE tenant_key='test-tenant' AND open_id='admin'");
        mvc.perform(startRequest(OPPO, UUID.randomUUID().toString()))
                .andExpect(status().isForbidden());
        jdbc.update(
                "UPDATE user_info SET is_deleted=0 WHERE tenant_key='test-tenant' AND open_id='admin'");
        verifyNoInteractions(upstream);
    }

    @Test
    void keepsEachSourceSkuAsItsOwnGoodsAcrossAdminsAndIdenticalDatedReplay() throws Exception {
        var original =
                goods(
                        "  Ｆｉｎｄ X8　星耀黑 16+1TB  ",
                        "X8-ONE",
                        "16+1024",
                        "Find X8",
                        "Find系列",
                        " Ｆｉｎｄ X8　16+1TB ",
                        null);
        var alias =
                goods(
                        "Find X8 星耀黑 16+1024",
                        "X8-TWO",
                        "16+1TB",
                        "Find X8",
                        "Find系列",
                        "Find X8 16+1024",
                        null);
        importForCleaning(List.of(original, alias));
        String job = startClean(OPPO, null, false, 2);
        cleaning.processNextBatch();
        mvc.perform(get(CLEANING + "/jobs/" + job).session(admin))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.resultCounts.AUTO_PASSED").value(2));
        long source = sourceId("X8-ONE");
        long goodsId =
                jdbc.queryForObject(
                        "SELECT goods_id FROM source_goods_item WHERE id=?", Long.class, source);
        String spuId =
                jdbc.queryForObject("SELECT spu_id FROM goods WHERE id=?", String.class, goodsId);
        var updated = java.sql.Timestamp.valueOf("2026-11-12 12:00:00");
        jdbc.update("UPDATE source_goods_item SET updated_at=? WHERE id=?", updated, source);
        var sourceVersion =
                jdbc.queryForObject(
                        "SELECT record_version FROM source_goods_item WHERE id=?",
                        Integer.class,
                        source);

        assertThat(
                        jdbc.queryForObject(
                                "SELECT COUNT(DISTINCT goods_id) FROM source_goods_item",
                                Integer.class))
                .isEqualTo(2);
        assertThat(jdbc.queryForList("SELECT sku_id FROM goods ORDER BY id", String.class))
                .containsExactly(original.skuId(), alias.skuId());
        var beforeEdit =
                mvc.perform(get(GOODS + "/" + goodsId).session(admin))
                        .andExpect(jsonPath("$.status").value(2))
                        .andExpect(jsonPath("$.goodsName").value(original.goodsName()))
                        .andExpect(jsonPath("$.policyName").value(original.goodsField1()))
                        .andReturn();
        var unchanged = editBody(json.readTree(beforeEdit.getResponse().getContentAsByteArray()));
        mvc.perform(putGoods(GOODS + "/" + goodsId, unchanged)).andExpect(status().isOk());

        var teammate = session("test-tenant", "catalog-teammate", "ADMIN");
        mvc.perform(get(CLEANING + "/jobs/" + job).session(teammate))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.resultCounts.AUTO_PASSED").value(2));
        mvc.perform(
                        get(GOODS)
                                .session(teammate)
                                .param("brandName", OPPO)
                                .param("seriesName", "Find")
                                .param("modelName", "X8")
                                .param("status", "2")
                                .param("ascending", "true"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.total").value(2))
                .andExpect(jsonPath("$.items[0].id").value(Long.toString(goodsId)))
                .andExpect(jsonPath("$.items[0].skuId").value(original.skuId()))
                .andExpect(jsonPath("$.items[0].sourceSkuId").value(original.skuId()))
                .andExpect(jsonPath("$.items[0].ram").value("16GB"))
                .andExpect(jsonPath("$.items[0].rom").value("1024GB"))
                .andExpect(jsonPath("$.items[0].goodsName").value(original.goodsName()))
                .andExpect(jsonPath("$.items[0].policyName").value(original.goodsField1()))
                .andExpect(jsonPath("$.items[0].status").value(2));
        mvc.perform(get(GOODS + "/" + goodsId).session(admin))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.brandName").value(OPPO))
                .andExpect(jsonPath("$.colorName").value("星耀黑"))
                .andExpect(jsonPath("$.skuId").value(original.skuId()))
                .andExpect(jsonPath("$.sourceSkuId").value(original.skuId()))
                .andExpect(jsonPath("$.sourceName").value(original.goodsName()));
        mvc.perform(get(GOODS).session(teammate).param("keyword", alias.skuId()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.total").value(1))
                .andExpect(jsonPath("$.items[0].skuId").value(alias.skuId()))
                .andExpect(jsonPath("$.items[0].sourceSkuId").value(alias.skuId()));
        mvc.perform(get(GOODS + "/summary").session(teammate))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.total").value(2))
                .andExpect(jsonPath("$.active").value(0))
                .andExpect(jsonPath("$.series[0].seriesId").isString())
                .andExpect(jsonPath("$.series[0].seriesName").value("Find系列"))
                .andExpect(jsonPath("$.series[0].total").value(2))
                .andExpect(jsonPath("$.models[0].spuId").value(spuId))
                .andExpect(jsonPath("$.models[0].modelName").value("Find X8"))
                .andExpect(jsonPath("$.models[0].active").value(0))
                .andExpect(jsonPath("$.models[0].total").value(2))
                .andExpect(jsonPath("$.configurations[0].rom").value("1024GB"));
        mvc.perform(get(GOODS).session(teammate).param("spuId", spuId).param("status", "2"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.total").value(2))
                .andExpect(jsonPath("$.items[0].spuId").value(spuId));
        mvc.perform(get(GOODS).session(teammate).param("spuId", spuId).param("brandName", ONEPLUS))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.total").value(0));
        mvc.perform(get(GOODS).session(teammate).param("spuId", "0"))
                .andExpect(status().isBadRequest());
        mvc.perform(get(GOODS).session(teammate).param("ram", "16GB").param("rom", "1024GB"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.total").value(2));
        mvc.perform(get(GOODS).session(teammate).param("ram", "16GB").param("rom", "512GB"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.total").value(0));
        mvc.perform(get(GOODS).session(teammate).param("ram", "16GB"))
                .andExpect(status().isBadRequest());
        mvc.perform(get(GOODS).session(session("other-tenant", "catalog-outsider", "ADMIN")))
                .andExpect(status().isForbidden());
        mvc.perform(get(GOODS + "/0").session(teammate)).andExpect(status().isNotFound());

        LocalDate date = LocalDate.of(2026, 11, 12);
        var query = new JackyunGoodsQuery(OPPO, 50, "0", true, Phase.CREATED, date);
        when(upstream.queryPage(query))
                .thenReturn(new JackyunGoodsPage(OPPO, List.of(original), original.skuId()));
        when(upstream.queryPage(
                        new JackyunGoodsQuery(
                                OPPO, 50, original.skuId(), true, Phase.CREATED, date)))
                .thenReturn(new JackyunGoodsPage(OPPO, List.of(), original.skuId()));
        var scope =
                new GoodsSyncRequest(
                        OPPO, UUID.randomUUID().toString(), GoodsSyncRequest.Mode.CREATED, date);
        var response =
                mvc.perform(mutation(JOBS).content(json.writeValueAsBytes(scope)))
                        .andExpect(status().isAccepted())
                        .andReturn()
                        .getResponse();
        String replay =
                json.readTree(response.getContentAsString(StandardCharsets.UTF_8))
                        .path("id")
                        .asText();
        step(replay);
        step(replay);
        mvc.perform(get(SOURCES).session(teammate).param("createdDate", date.toString()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.total").value(1))
                .andExpect(jsonPath("$.items[0].id").value(Long.toString(source)))
                .andExpect(jsonPath("$.items[0].cleanStatus").value("AUTO_PASSED"));
        assertThat(
                        jdbc.queryForObject(
                                "SELECT record_version FROM source_goods_item WHERE id=?",
                                Integer.class,
                                source))
                .isEqualTo(sourceVersion);
        assertThat(
                        jdbc.queryForObject(
                                "SELECT updated_at FROM source_goods_item WHERE id=?",
                                java.sql.Timestamp.class,
                                source))
                .isEqualTo(updated);
        assertThat(
                        jdbc.queryForObject(
                                "SELECT COUNT(*) FROM catalog_operation_log WHERE action_type='UPDATE'",
                                Integer.class))
                .isZero();
        assertThat(
                        jdbc.queryForObject(
                                "SELECT content_count FROM goods_sync_job WHERE id=?",
                                Long.class,
                                replay))
                .isEqualTo(1L);
    }

    @Test
    void manualReviewKeepsEachSourcesSkuAndTransfersItWithoutChangingPolicyReferences()
            throws Exception {
        var first =
                goods(
                        "Find X8 星耀黑/白色 16+512",
                        "MANUAL-SKU-A",
                        "16+512",
                        "Find X8",
                        "Find系列",
                        "Find X8 16+512",
                        null);
        var second =
                goods(
                        "Find X8 星耀黑/白色 16+512",
                        "MANUAL-SKU-B",
                        "16+512",
                        "Find X8",
                        "Find系列",
                        "Find X8 16+512",
                        null);
        importForCleaning(List.of(first, second));
        startClean(OPPO, null, false, 2);
        cleaning.processNextBatch();
        String approval =
                """
                {"recordVersion":1,"decision":"APPROVE",
                 "target":{"seriesName":"Find系列","modelName":"Find X8","spec":"16+512","colorName":"星耀黑"}}
                """;
        for (var item : List.of(first, second)) {
            long source = sourceId(item.goodsNo());
            mvc.perform(mutation(SOURCES + "/" + source + "/review").content(approval))
                    .andExpect(status().isOk())
                    .andExpect(jsonPath("$.result.status").value("MANUAL_PASSED"));
            assertThat(
                            jdbc.queryForObject(
                                    "SELECT g.sku_id FROM goods g JOIN source_goods_item s ON s.goods_id=g.id WHERE s.id=?",
                                    String.class,
                                    source))
                    .isEqualTo(item.skuId());
        }
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM goods", Integer.class)).isEqualTo(2);
        long firstId =
                jdbc.queryForObject(
                        "SELECT goods_id FROM source_goods_item WHERE sku_id=?",
                        Long.class,
                        first.skuId());
        jdbc.update("UPDATE goods SET status=1 WHERE id=?", firstId);
        referenceGoods("SKU-REFERENCE", Long.toString(firstId));
        importForCleaning(
                List.of(
                        goods(
                                "Find X8 星耀黑/白色 16+256",
                                first.goodsNo(),
                                "16+256",
                                "Find X8",
                                "Find系列",
                                "Find X8 16+256",
                                null)));
        startClean(OPPO, null, false, 1);
        cleaning.processNextBatch();
        var changed = (ObjectNode) json.readTree(approval);
        changed.put("recordVersion", 4);
        ((ObjectNode) changed.path("target")).put("spec", "16+256");
        // 在新映射已保存、旧 SKU 已释放后注入失败，整笔审核仍须回滚。
        jdbc.execute(
                "ALTER TABLE goods ADD CONSTRAINT ck_test_sku_transfer CHECK (sku_id IS NULL OR rom <> '256GB')");
        try {
            mvc.perform(
                            mutation(SOURCES + "/" + sourceId(first.goodsNo()) + "/review")
                                    .content(changed.toString()))
                    .andExpect(status().isServiceUnavailable())
                    .andExpect(jsonPath("$.code").value("CATALOG_STORAGE_UNAVAILABLE"));
            assertThat(
                            jdbc.queryForObject(
                                    "SELECT goods_id FROM source_goods_item WHERE sku_id=?",
                                    Long.class,
                                    first.skuId()))
                    .isEqualTo(firstId);
            assertThat(
                            jdbc.queryForObject(
                                    "SELECT sku_id FROM goods WHERE id=?", String.class, firstId))
                    .isEqualTo(first.skuId());
            assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM goods", Integer.class))
                    .isEqualTo(2);
        } finally {
            jdbc.execute("ALTER TABLE goods DROP CONSTRAINT ck_test_sku_transfer");
        }
        mvc.perform(
                        mutation(SOURCES + "/" + sourceId(first.goodsNo()) + "/review")
                                .content(changed.toString()))
                .andExpect(status().isOk());
        long newId =
                jdbc.queryForObject(
                        "SELECT goods_id FROM source_goods_item WHERE sku_id=?",
                        Long.class,
                        first.skuId());
        assertThat(newId).isNotEqualTo(firstId);
        mvc.perform(get(GOODS + "/" + firstId).session(admin))
                .andExpect(jsonPath("$.status").value(1));
        mvc.perform(get(GOODS + "/" + newId).session(admin))
                .andExpect(jsonPath("$.status").value(2));
        assertThat(
                        jdbc.queryForObject(
                                "SELECT sku_id FROM goods WHERE id=?", String.class, firstId))
                .isNull();
        assertThat(jdbc.queryForObject("SELECT sku_id FROM goods WHERE id=?", String.class, newId))
                .isEqualTo(first.skuId());
        assertThat(
                        jdbc.queryForObject(
                                "SELECT COUNT(*) FROM policy_goods_detail WHERE goods_id=?",
                                Integer.class,
                                firstId))
                .isOne();
        assertThat(
                        jdbc.queryForObject(
                                "SELECT COUNT(*) FROM goods WHERE sku_id=?",
                                Integer.class,
                                second.skuId()))
                .isOne();

        jdbc.update(
                "UPDATE source_goods_item SET clean_status='REVIEW_REQUIRED', clean_error_code='TEST' WHERE sku_id=?",
                second.skuId());
        mvc.perform(
                        mutation(SOURCES + "/" + sourceId(second.goodsNo()) + "/review")
                                .content("{\"recordVersion\":2,\"decision\":\"EXCLUDE\"}"))
                .andExpect(status().isOk());
        assertThat(
                        jdbc.queryForObject(
                                "SELECT COUNT(*) FROM goods WHERE sku_id=?",
                                Integer.class,
                                second.skuId()))
                .isZero();
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM goods", Integer.class)).isEqualTo(3);
        importForCleaning(
                List.of(
                        goods(
                                "Find X8 白色 16+512",
                                second.goodsNo(),
                                "16+512",
                                "Find X8",
                                "Find系列",
                                null,
                                null)));
        mvc.perform(get(SOURCES + "/" + sourceId(second.goodsNo())).session(admin))
                .andExpect(jsonPath("$.result.status").value("EXCLUDED"))
                .andExpect(jsonPath("$.reviewedBy").isString());
    }

    @Test
    void rejectsApprovalsUntilMissingAndConflictingSourceFieldsAreCorrected() throws Exception {
        String name = "Find X8 星耀黑 16+512";
        String policy = "Find X8 16+512";
        var invalid =
                List.of(
                        goods(name, "NO-POLICY", "16+512", "Find X8", "Find系列", null, null),
                        goods(name, "NO-SERIES", "16+512", "Find X8", null, policy, null),
                        goods(name, "NO-CATEGORY", "16+512", null, "Find系列", policy, null),
                        goods(name, "NO-SKU-NAME", null, "Find X8", "Find系列", policy, null),
                        goods(name, "WRONG-CATEGORY", "16+512", "Find X9", "Find系列", policy, null),
                        goods(name, "WRONG-SKU-NAME", "16+256", "Find X8", "Find系列", policy, null));
        importForCleaning(invalid);
        startClean(OPPO, null, false, invalid.size());
        cleaning.processNextBatch();
        for (var item : invalid) {
            String path = SOURCES + "/" + sourceId(item.goodsNo());
            mvc.perform(get(path).session(admin))
                    .andExpect(jsonPath("$.result.status").value("REVIEW_REQUIRED"))
                    .andExpect(jsonPath("$.result.suggestedAction").value("CORRECT_SOURCE"));
            mvc.perform(
                            mutation(path + "/review")
                                    .content(sourceApproval("Find系列", "Find X8", "16+512")))
                    .andExpect(status().isBadRequest())
                    .andExpect(jsonPath("$.code").value("CATALOG_CLEAN_INVALID_REQUEST"));
            mvc.perform(get(path).session(admin))
                    .andExpect(jsonPath("$.mappingStatus").value("UNMAPPED"))
                    .andExpect(jsonPath("$.result.recordVersion").value(1));
        }
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM goods", Integer.class)).isZero();
        importForCleaning(
                List.of(
                        goods(
                                name,
                                "WRONG-SKU-NAME",
                                "16+512",
                                "Find X8",
                                "Find系列",
                                policy,
                                null)));
        startClean(OPPO, null, false, 1);
        cleaning.processNextBatch();
        mvc.perform(get(SOURCES + "/" + sourceId("WRONG-SKU-NAME")).session(admin))
                .andExpect(jsonPath("$.result.status").value("AUTO_PASSED"))
                .andExpect(jsonPath("$.mappingStatus").value("MAPPED"));
        mvc.perform(get(GOODS).session(admin))
                .andExpect(jsonPath("$.total").value(1))
                .andExpect(jsonPath("$.items[0].seriesName").value("Find系列"))
                .andExpect(jsonPath("$.items[0].modelName").value("Find X8"))
                .andExpect(jsonPath("$.items[0].ram").value("16GB"))
                .andExpect(jsonPath("$.items[0].rom").value("512GB"));
    }

    @Test
    void reviewsOldCandidateAgainstOriginalFieldsAndOnlyAcceptsTheirIdentity() throws Exception {
        var item =
                goods(
                        "Find X8 星耀黑/白色 16+512",
                        "LEGACY",
                        "16+512",
                        "Find X8",
                        "Ｆｉｎｄ旗舰",
                        "Find X8 16+512",
                        null);
        importForCleaning(List.of(item));
        startClean(OPPO, null, false, 1);
        cleaning.processNextBatch();
        long source = sourceId(item.goodsNo());
        String path = SOURCES + "/" + source;
        jdbc.update(
                "UPDATE source_goods_item SET clean_candidate=? WHERE id=?",
                """
                {"seriesName":"旧系列","modelName":"Find X9","spec":"8GB+256GB","colorName":"白色",
                 "suggestedAction":"REVIEW","code":"COLOR_UNCERTAIN"}
                """,
                source);
        mvc.perform(get(path).session(admin))
                .andExpect(jsonPath("$.candidate.seriesName").value("Ｆｉｎｄ旗舰"))
                .andExpect(jsonPath("$.candidate.modelName").value("Find X8"))
                .andExpect(jsonPath("$.candidate.spec").value("16GB+512GB"))
                .andExpect(jsonPath("$.candidate.edition").doesNotExist());
        for (String altered :
                List.of(
                        sourceApproval("旧系列", "Find X8", "16+512"),
                        sourceApproval("Ｆｉｎｄ旗舰", "Find X9", "16+512"),
                        sourceApproval("Ｆｉｎｄ旗舰", "Find X8", "8+256"))) {
            mvc.perform(mutation(path + "/review").content(altered))
                    .andExpect(status().isBadRequest())
                    .andExpect(jsonPath("$.code").value("CATALOG_CLEAN_INVALID_REQUEST"));
        }
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM goods", Integer.class)).isZero();
        mvc.perform(
                        mutation(path + "/review")
                                .content(sourceApproval("Ｆｉｎｄ旗舰", "Find X8", "16+512")))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.result.status").value("MANUAL_PASSED"));
        mvc.perform(get(GOODS).session(admin))
                .andExpect(jsonPath("$.total").value(1))
                .andExpect(jsonPath("$.items[0].seriesName").value("Ｆｉｎｄ旗舰"))
                .andExpect(jsonPath("$.items[0].edition").doesNotExist())
                .andExpect(jsonPath("$.items[0].colorName").value("星耀黑"));
    }

    private String sourceApproval(String series, String model, String spec) throws Exception {
        var request = json.createObjectNode().put("recordVersion", 1).put("decision", "APPROVE");
        request.putObject("target")
                .put("seriesName", series)
                .put("modelName", model)
                .put("spec", spec)
                .put("colorName", "星耀黑");
        return json.writeValueAsString(request);
    }

    @Test
    void requiresSourceNameBeforeApprovingAManuallyIdentifiedProduct() throws Exception {
        var unnamed =
                goods("　 ", "X8-NAMELESS", "16+512", "Find X8", "Find系列", "Find X8 16+512", null);
        importForCleaning(List.of(unnamed));
        startClean(OPPO, null, false, 1);
        cleaning.processNextBatch();
        String path = SOURCES + "/" + sourceId(unnamed.goodsNo());
        mvc.perform(
                        mutation(path + "/review")
                                .content(
                                        """
                {"recordVersion":1,"decision":"APPROVE",
                 "target":{"seriesName":"Find系列","modelName":"Find X8","spec":"16+512","colorName":"星耀黑"}}
                """))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("CATALOG_SOURCE_NAME_MISSING"));
        mvc.perform(get(path).session(admin))
                .andExpect(jsonPath("$.result.status").value("REVIEW_REQUIRED"));
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM goods", Integer.class)).isZero();
    }

    @Test
    void refreshesSourceNamesOnReprocessingAndPreservesExplicitStatus() throws Exception {
        var original =
                goods(
                        "Find X8 星耀黑 16+512",
                        "X8-FIRST",
                        "16+512",
                        "Find X8",
                        "Find系列",
                        "Find X8 16+512",
                        null);
        importForCleaning(List.of(original));
        startClean(OPPO, null, false, 1);
        cleaning.processNextBatch();
        long id = jdbc.queryForObject("SELECT id FROM goods", Long.class);
        String newName = "  Find X8 星耀黑 16+512";
        newName += " ".repeat(512 - newName.length());
        String newPolicyName =
                " ".repeat(1024 - original.goodsField1().length()) + original.goodsField1();
        importForCleaning(
                List.of(
                        goods(
                                newName,
                                original.goodsNo(),
                                original.skuName(),
                                original.cateName(),
                                original.goodsField4(),
                                newPolicyName,
                                null)));
        startClean(OPPO, null, false, 1);
        cleaning.processNextBatch();
        String path = GOODS + "/" + id;
        var detail =
                mvc.perform(get(path).session(admin))
                        .andExpect(jsonPath("$.goodsName").value(newName))
                        .andExpect(jsonPath("$.policyName").value(newPolicyName))
                        .andReturn();
        var edit = editBody(json.readTree(detail.getResponse().getContentAsByteArray()));
        ((ObjectNode) edit.path("product")).put("status", 1);
        mvc.perform(putGoods(path, edit))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value(1))
                .andExpect(jsonPath("$.goodsName").value(newName));
        String field1 = original.goodsField1();
        for (Integer state : new Integer[] {null, 1, 2, 4, 3}) {
            field1 = " " + field1;
            jdbc.update("UPDATE goods SET status=? WHERE id=?", state, id);
            jdbc.update(
                    "UPDATE source_goods_item SET goods_field1=?, clean_status='PENDING' WHERE sku_id=?",
                    field1,
                    original.skuId());
            startClean(OPPO, null, false, 1);
            cleaning.processNextBatch();
            mvc.perform(get(GOODS + "/" + id).session(admin))
                    .andExpect(status().isOk())
                    .andExpect(jsonPath("$.skuId").value(original.skuId()))
                    .andExpect(jsonPath("$.status").value(state == null ? 2 : state));
            assertThat(
                            jdbc.queryForObject(
                                    "SELECT policy_name FROM goods WHERE id=?", String.class, id))
                    .isEqualTo(field1);
            assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM goods", Integer.class)).isOne();
        }
        referenceGoods("MISSING-SOURCE-FIELDS", Long.toString(id));
        importForCleaning(
                List.of(
                        goods(
                                newName,
                                original.goodsNo(),
                                "16+512",
                                "Find X8",
                                "Find系列",
                                null,
                                null)));
        startClean(OPPO, null, false, 1);
        cleaning.processNextBatch();
        mvc.perform(get(SOURCES + "/" + sourceId(original.goodsNo())).session(admin))
                .andExpect(jsonPath("$.result.suggestedAction").value("CORRECT_SOURCE"))
                .andExpect(jsonPath("$.goodsId").value(Long.toString(id)));
        mvc.perform(get(path).session(admin))
                .andExpect(jsonPath("$.policyName").value(field1))
                .andExpect(jsonPath("$.status").value(3));
        assertThat(jdbc.queryForObject("SELECT goods_id FROM policy_goods_detail", Long.class))
                .isEqualTo(id);
    }

    @Test
    void maintainsSharedDictionaryAndRejectsStaleAndReferencedChanges() throws Exception {
        String path = "/api/admin/catalog/dictionary";
        mvc.perform(mutation(path + "/brand").content("{\"name\":\"测试品牌\"}"))
                .andExpect(status().isNoContent());
        String brand = jdbc.queryForObject("SELECT id FROM brand WHERE name='测试品牌'", String.class);
        mvc.perform(
                        mutation(path + "/series")
                                .content(
                                        json.writeValueAsString(
                                                java.util.Map.of(
                                                        "name", "测试系列", "parentId", brand))))
                .andExpect(status().isNoContent());
        mvc.perform(mutation(path + "/color").content("{\"name\":\"星耀黑\"}"))
                .andExpect(status().isNoContent());
        mvc.perform(mutation(path + "/color").content("{\"name\":\"星耀黑\"}"))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("CATALOG_DICTIONARY_DUPLICATE"));

        var teammate = session("test-tenant", "dictionary-teammate", "ADMIN");
        mvc.perform(get(path).session(teammate))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$[0].type").value("brand"))
                .andExpect(jsonPath("$[0].inUse").value(true))
                .andExpect(jsonPath("$[2].type").value("series"))
                .andExpect(jsonPath("$[2].parentId").value(brand));
        mvc.perform(get(path).session(session("test-tenant", "dictionary-applicant", "OPERATIONS")))
                .andExpect(status().isForbidden());
        mvc.perform(
                        delete(path + "/brand/" + brand)
                                .session(admin)
                                .header("Origin", "http://localhost:5173")
                                .header("X-Policy-Request", "1")
                                .param("expectedName", "测试品牌"))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("CATALOG_DICTIONARY_IN_USE"));

        String color =
                jdbc.queryForObject(
                        "SELECT id FROM color_dict WHERE color_name='星耀黑'", String.class);
        String colorPath = path + "/color/" + color;
        mvc.perform(
                        put(colorPath)
                                .session(admin)
                                .header("Origin", "http://localhost:5173")
                                .header("X-Policy-Request", "1")
                                .contentType("application/json")
                                .content("{\"name\":\"深黑色\",\"expectedName\":\"星耀黑\"}"))
                .andExpect(status().isNoContent());
        mvc.perform(
                        delete(colorPath)
                                .session(admin)
                                .header("Origin", "http://localhost:5173")
                                .header("X-Policy-Request", "1")
                                .param("expectedName", "星耀黑"))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("CATALOG_DICTIONARY_CHANGED"));
        mvc.perform(
                        delete(colorPath)
                                .session(admin)
                                .header("Origin", "http://localhost:5173")
                                .header("X-Policy-Request", "1")
                                .param("expectedName", "深黑色"))
                .andExpect(status().isNoContent());
        mvc.perform(get(path).session(teammate))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$[?(@.type == 'color')]").isEmpty());
    }

    @Test
    void releasesEmptySeriesAndPreservesModelsReferencedByPolicies() throws Exception {
        var imported = importedGoodForEditing();
        String brand = imported.path("brandId").asText();
        String dictionary = "/api/admin/catalog/dictionary";
        var seriesRequest = json.createObjectNode().put("name", "5555").put("parentId", brand);
        mvc.perform(mutation(dictionary + "/series").content(seriesRequest.toString()))
                .andExpect(status().isNoContent());
        String seriesId =
                jdbc.queryForObject("SELECT id FROM series WHERE name='5555'", String.class);
        String seriesPath = dictionary + "/series/" + seriesId;
        var product =
                ((ObjectNode) editBody(imported).path("product"))
                        .put("seriesId", seriesId)
                        .put("modelName", "测试机型");
        var created =
                mvc.perform(mutation(GOODS).content(product.toString()))
                        .andExpect(status().isCreated())
                        .andReturn();
        var item = json.readTree(created.getResponse().getContentAsByteArray());
        long modelId = item.path("spuId").asLong();
        var rename =
                putGoods(
                        seriesPath,
                        json.createObjectNode().put("name", "空系列").put("expectedName", "5555"));
        var remove = deleteGoods(seriesPath).param("expectedName", "5555");
        String usage = "$[?(@.type == 'series' && @.id == '" + seriesId + "')].inUse";

        mvc.perform(get(dictionary).session(admin)).andExpect(jsonPath(usage, contains(true)));
        mvc.perform(rename).andExpect(status().isConflict());
        mvc.perform(remove).andExpect(status().isConflict());
        String goodsId = item.path("id").asText();
        referenceGoods("SERIES-QA", goodsId);
        mvc.perform(get(dictionary).session(admin)).andExpect(jsonPath(usage, contains(true)));
        mvc.perform(rename).andExpect(status().isConflict());
        mvc.perform(remove)
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("CATALOG_DICTIONARY_IN_USE"));
        assertThat(
                        jdbc.queryForObject(
                                "SELECT COUNT(*) FROM spu WHERE id=?", Integer.class, modelId))
                .isOne();

        jdbc.update("DELETE FROM policy_goods_detail WHERE spu_id=?", modelId);
        jdbc.update(
                "DELETE FROM policy_round_platform WHERE policy_id IN (SELECT id FROM policy_apply WHERE policy_no='SERIES-QA')");
        jdbc.update(
                "DELETE FROM policy_audit_log WHERE policy_id IN (SELECT id FROM policy_apply WHERE policy_no='SERIES-QA')");
        jdbc.update("DELETE FROM policy_apply WHERE policy_no='SERIES-QA'");
        mvc.perform(deleteGoods(GOODS + "/" + goodsId)).andExpect(status().isNoContent());
        mvc.perform(get(dictionary).session(admin)).andExpect(jsonPath(usage, contains(false)));
        mvc.perform(rename).andExpect(status().isNoContent());
        mvc.perform(deleteGoods(seriesPath).param("expectedName", "空系列"))
                .andExpect(status().isNoContent());
        assertThat(
                        jdbc.queryForObject(
                                "SELECT COUNT(*) FROM spu WHERE series_id=?",
                                Integer.class,
                                seriesId))
                .isZero();
        assertThat(
                        jdbc.queryForObject(
                                "SELECT COUNT(*) FROM series WHERE id=?", Integer.class, seriesId))
                .isZero();
        mvc.perform(get(GOODS + "/" + imported.path("id").asText()).session(admin))
                .andExpect(status().isOk());
    }

    @Test
    void purchaseCatalogFollowsCurrentBrandAcrossReadsAndDeniesManagement() throws Exception {
        var oppo = putOnSale(importedGoodForEditing());
        jdbc.update("INSERT INTO brand(name) VALUES (?)", ONEPLUS);
        var oneplusBrand =
                jdbc.queryForObject("SELECT id FROM brand WHERE name=?", Long.class, ONEPLUS);
        jdbc.update("INSERT INTO series (brand_id,name) VALUES (?, 'Ace系列')", oneplusBrand);
        var series =
                jdbc.queryForObject(
                        "SELECT id FROM series WHERE brand_id=?", Long.class, oneplusBrand);
        var buyer = session("test-tenant", "center-purchase", "PURCHASE", "OPERATIONS");
        String subsidyOptions = "/api/catalog/subsidy-options";
        var buyerId =
                jdbc.queryForObject(
                        "SELECT id FROM user_info WHERE tenant_key='test-tenant' AND open_id='center-purchase'",
                        Long.class);

        mvc.perform(get(GOODS).session(buyer)).andExpect(jsonPath("$.total").value(0));
        mvc.perform(get(subsidyOptions).session(buyer))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.brands").isEmpty())
                .andExpect(jsonPath("$.models").isEmpty())
                .andExpect(jsonPath("$.configurations").isEmpty());
        mvc.perform(get(GOODS + "/summary").session(buyer))
                .andExpect(jsonPath("$.brandNames").isEmpty())
                .andExpect(jsonPath("$.configurations").isEmpty());
        mvc.perform(get(GOODS + "/" + oppo.path("id").asText()).session(buyer))
                .andExpect(status().isNotFound());
        jdbc.update(
                "INSERT INTO policy_review_brand_owner(tenant_key,brand_id,purchase_user_id,product_mode) VALUES ('test-tenant',?,?,'BY_SERIES')",
                oneplusBrand,
                buyerId);
        mvc.perform(get(GOODS + "/summary").session(buyer))
                .andExpect(jsonPath("$.brandNames", contains(ONEPLUS)))
                .andExpect(jsonPath("$.total").value(0));

        var body = (ObjectNode) editBody(oppo).path("product");
        body.put("brandId", oneplusBrand.toString())
                .put("seriesId", series.toString())
                .put("name", "一加 Ace")
                .put("modelName", "Ace")
                .put("ram", "8GB")
                .put("rom", "256GB");
        var saved =
                mvc.perform(mutation(GOODS).content(body.toString()))
                        .andExpect(status().isCreated())
                        .andReturn();
        var oneplus = json.readTree(saved.getResponse().getContentAsByteArray());
        String own = GOODS + "/" + oneplus.path("id").asText();
        mvc.perform(get(GOODS).session(buyer))
                .andExpect(jsonPath("$.total").value(1))
                .andExpect(jsonPath("$.items[*].brandName", contains(ONEPLUS)));
        mvc.perform(get(GOODS).session(buyer).param("brandName", OPPO).param("keyword", "Find"))
                .andExpect(jsonPath("$.total").value(0));
        mvc.perform(get(own).session(buyer)).andExpect(status().isOk());
        mvc.perform(
                        get(GOODS + "/summary")
                                .session(buyer)
                                .param("includeModelConfigurations", "true"))
                .andExpect(jsonPath("$.total").value(1))
                .andExpect(jsonPath("$.series[*].brandName", contains(ONEPLUS)))
                .andExpect(jsonPath("$.models[*].modelName", contains("Ace")))
                .andExpect(jsonPath("$.configurations[*].rom", contains("256GB")))
                .andExpect(
                        jsonPath(
                                "$.modelConfigurations[*].spuId",
                                contains(oneplus.path("spuId").asText())));
        mvc.perform(get(GOODS + "/summary").session(admin)).andExpect(jsonPath("$.total").value(2));
        mvc.perform(get(subsidyOptions).session(buyer))
                .andExpect(jsonPath("$.brands[*].name", contains(ONEPLUS)))
                .andExpect(jsonPath("$.series[*].name", contains("Ace系列")))
                .andExpect(jsonPath("$.models[*].name", contains("Ace")))
                .andExpect(
                        jsonPath(
                                "$.configurations[*].spuId",
                                contains(oneplus.path("spuId").asText())));
        mvc.perform(get(subsidyOptions).session(admin))
                .andExpect(jsonPath("$.brands.length()").value(2));
        mvc.perform(
                        get(subsidyOptions)
                                .session(session("test-tenant", "center-operation", "OPERATIONS")))
                .andExpect(jsonPath("$.brands.length()").value(2));
        mvc.perform(get("/api/catalog/goods").session(buyer))
                .andExpect(jsonPath("$.total").value(2));
        mvc.perform(mutation(GOODS).session(buyer).content(body.toString()))
                .andExpect(status().isForbidden());
        mvc.perform(putGoods(own, editBody(oneplus)).session(buyer))
                .andExpect(status().isForbidden());
        mvc.perform(deleteGoods(own).session(buyer)).andExpect(status().isForbidden());
        mvc.perform(get("/api/admin/catalog/dictionary").session(buyer))
                .andExpect(status().isForbidden());

        jdbc.update(
                "UPDATE policy_review_brand_owner SET brand_id=? WHERE tenant_key='test-tenant' AND purchase_user_id=?",
                oppo.path("brandId").asLong(),
                buyerId);
        mvc.perform(get(own).session(buyer)).andExpect(status().isNotFound());
        mvc.perform(get(subsidyOptions).session(buyer))
                .andExpect(jsonPath("$.brands[*].name", contains(OPPO)));
        mvc.perform(get(GOODS + "/" + oppo.path("id").asText()).session(buyer))
                .andExpect(status().isOk());
        jdbc.update(
                "INSERT INTO policy_review_brand_owner(tenant_key,brand_id,purchase_user_id,product_mode) VALUES ('test-tenant',?,?,'BY_SERIES')",
                oneplusBrand,
                buyerId);
        mvc.perform(get(GOODS).session(buyer))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("CATALOG_BRAND_ASSIGNMENT_CONFLICT"));
        mvc.perform(get(subsidyOptions).session(buyer))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("CATALOG_BRAND_ASSIGNMENT_CONFLICT"));
    }

    @Test
    void createsStandardGoodsWithSeparateCapacityAndRejectsEquivalentDuplicate() throws Exception {
        String dictionary = "/api/admin/catalog/dictionary";
        mvc.perform(mutation(dictionary + "/brand").content("{\"name\":\"OPPO手机\"}"))
                .andExpect(status().isNoContent());
        String brand = jdbc.queryForObject("SELECT id FROM brand", String.class);
        var numericParent =
                json.createObjectNode()
                        .put("name", "Find系列")
                        .put("parentId", Long.parseLong(brand));
        mvc.perform(mutation(dictionary + "/series").content(numericParent.toString()))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("INVALID_REQUEST"));
        mvc.perform(
                        mutation(dictionary + "/series")
                                .content(
                                        json.writeValueAsString(
                                                java.util.Map.of(
                                                        "name", "Find系列", "parentId", brand))))
                .andExpect(status().isNoContent());
        mvc.perform(mutation(dictionary + "/color").content("{\"name\":\"钛色\"}"))
                .andExpect(status().isNoContent());
        String series = jdbc.queryForObject("SELECT id FROM series", String.class);
        String color = jdbc.queryForObject("SELECT id FROM color_dict", String.class);
        var body =
                json.createObjectNode()
                        .put("name", "Find X9 16GB+1T 钛色")
                        .put("brandId", brand)
                        .put("seriesId", series)
                        .put("colorId", color)
                        .put("modelName", "Find X9")
                        .put("ram", "16GB")
                        .put("rom", "1T")
                        .put("status", 2);
        for (String field : List.of("brandId", "seriesId", "colorId")) {
            var numericId = body.deepCopy().put(field, body.path(field).asLong());
            mvc.perform(mutation(GOODS).content(numericId.toString()))
                    .andExpect(status().isBadRequest())
                    .andExpect(jsonPath("$.code").value("INVALID_REQUEST"));
        }
        var response =
                mvc.perform(mutation(GOODS).content(body.toString()))
                        .andExpect(status().isCreated())
                        .andExpect(jsonPath("$.goodsName").value("Find X9 16GB+1T 钛色"))
                        .andExpect(jsonPath("$.ram").value("16GB"))
                        .andExpect(jsonPath("$.rom").value("1024GB"))
                        .andExpect(jsonPath("$.edition").doesNotExist())
                        .andExpect(jsonPath("$.status").value(2))
                        .andExpect(jsonPath("$.skuId").isEmpty())
                        .andExpect(jsonPath("$.sourceSkuId").isEmpty())
                        .andExpect(jsonPath("$.productNo").isEmpty())
                        .andReturn();
        String id =
                json.readTree(response.getResponse().getContentAsString(StandardCharsets.UTF_8))
                        .path("id")
                        .asText();
        body.put("rom", "1024GB");
        mvc.perform(mutation(GOODS).content(body.toString()))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("CATALOG_GOODS_DUPLICATE"));
        body.put("ram", "1T");
        mvc.perform(mutation(GOODS).content(body.toString()))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("CATALOG_GOODS_INVALID"));
        body.put("ram", "16").put("rom", "97657TB");
        mvc.perform(mutation(GOODS).content(body.toString())).andExpect(status().isBadRequest());
        body.put("rom", "1TB").put("seriesId", Long.toString(Long.parseLong(series) + 1));
        mvc.perform(mutation(GOODS).content(body.toString()))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("CATALOG_GOODS_INVALID"));
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM goods", Integer.class)).isOne();
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM spu", Integer.class)).isOne();
        mvc.perform(
                        get(GOODS + "/" + id)
                                .session(session("test-tenant", "goods-teammate", "ADMIN")))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.id").value(id))
                .andExpect(jsonPath("$.catalogStatus").doesNotHaveJsonPath());
        mvc.perform(
                        mutation(GOODS)
                                .session(session("test-tenant", "goods-applicant", "OPERATIONS"))
                                .content(body.put("seriesId", series).toString()))
                .andExpect(status().isForbidden());
    }

    @Test
    void searchesCatalogByCopiedChineseNameAlongsideNumericSkuIds() throws Exception {
        importedGoodForEditing();
        var white =
                goods(
                        "一加Turbo 6Xs 白里挑一 6+256",
                        "T6XS6256B",
                        "6+256",
                        "一加Turbo 6Xs",
                        "一加Turbo系列",
                        "一加Turbo 6Xs 6+256",
                        null);
        importForCleaning(ONEPLUS, List.of(white));
        startClean(ONEPLUS, null, false, 1);
        cleaning.processNextBatch();
        var buyer =
                assignedBatchBuyer(
                        jdbc.queryForObject(
                                "SELECT id FROM brand WHERE name=?", Long.class, ONEPLUS));
        for (var actor : List.of(admin, buyer)) {
            for (String keyword :
                    List.of(white.goodsName(), "白里挑一", "6+256", "xs6256", white.skuId())) {
                mvc.perform(get(GOODS).session(actor).param("keyword", keyword))
                        .andExpect(result -> assertThat(result.getResolvedException()).isNull())
                        .andExpect(status().isOk())
                        .andExpect(jsonPath("$.total").value(1))
                        .andExpect(jsonPath("$.items[*].productNo", contains(white.goodsNo())));
            }
        }
        mvc.perform(get(GOODS).session(buyer).param("keyword", "星耀黑"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.total").value(0));
    }

    @Test
    void searchesStandardGoodsByModelAndCombinedKeywords() throws Exception {
        var current = importedGoodForEditing();
        String id = current.path("id").asText();
        var edit = editBody(current);
        ((ObjectNode) edit.path("product")).put("name", "展示机").put("modelName", "一加 Ace7 Pro 典藏版");
        mvc.perform(putGoods(GOODS + "/" + id, edit)).andExpect(status().isOk());

        for (String keyword :
                List.of("一加ACE7", "典藏 星耀黑  Ａｃｅ７", "find系列 x8-edit", "OPPO手机 Ace7", "　")) {
            mvc.perform(get(GOODS).session(admin).param("keyword", keyword))
                    .andExpect(status().isOk())
                    .andExpect(jsonPath("$.total").value(1))
                    .andExpect(jsonPath("$.items[0].id").value(id));
        }
        for (String keyword : List.of("Ace7 白色", "一加%")) {
            mvc.perform(get(GOODS).session(admin).param("keyword", keyword))
                    .andExpect(status().isOk())
                    .andExpect(jsonPath("$.total").value(0))
                    .andExpect(jsonPath("$.items").isEmpty());
        }
        mvc.perform(get(GOODS).session(admin).param("keyword", "Ace7").param("brandName", ONEPLUS))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.total").value(0));
        mvc.perform(
                        get(GOODS)
                                .session(admin)
                                .param("keyword", "Ace7")
                                .param("brandName", OPPO)
                                .param("page", "2")
                                .param("size", "1"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.total").value(1))
                .andExpect(jsonPath("$.items").isEmpty());
    }

    @Test
    void editsSourceGoodsInPlaceAndRejectsOldSnapshots() throws Exception {
        var current = importedGoodForEditing();
        String id = current.path("id").asText();
        String path = GOODS + "/" + id;
        var edit = editBody(current);
        var product = (ObjectNode) edit.path("product");
        product.put("name", "修正商品名")
                .put("modelName", "Find X9 典藏版")
                .put("rom", "1T")
                .put("status", 3);
        mvc.perform(
                        put(path)
                                .session(admin)
                                .contentType("application/json")
                                .content(edit.toString()))
                .andExpect(status().isForbidden());
        mvc.perform(
                        putGoods(path, edit)
                                .session(session("test-tenant", "edit-applicant", "OPERATIONS")))
                .andExpect(status().isForbidden());
        var saved =
                mvc.perform(putGoods(path, edit))
                        .andExpect(status().isOk())
                        .andExpect(jsonPath("$.id").value(id))
                        .andExpect(jsonPath("$.skuId").value(current.path("skuId").asText()))
                        .andExpect(
                                jsonPath("$.sourceSkuId")
                                        .value(current.path("sourceSkuId").asText()))
                        .andExpect(jsonPath("$.productNo").value("X8-EDIT"))
                        .andExpect(jsonPath("$.modelName").value("Find X9 典藏版"))
                        .andExpect(jsonPath("$.edition").doesNotExist())
                        .andExpect(jsonPath("$.rom").value("1024GB"))
                        .andExpect(jsonPath("$.status").value(3))
                        .andReturn();
        var latest = json.readTree(saved.getResponse().getContentAsByteArray());
        assertThat(latest.path("editVersion").asText())
                .isNotEqualTo(current.path("editVersion").asText());
        mvc.perform(putGoods(path, edit))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("CATALOG_GOODS_CHANGED"));
        mvc.perform(get(path).session(admin))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.goodsName").value("修正商品名"));
        mvc.perform(get(GOODS).session(admin).param("status", "3"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.items[0].id").value(id));
        mvc.perform(get(GOODS + "/summary").session(admin))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.active").value(0))
                .andExpect(jsonPath("$.models[0].modelName").value("Find X9 典藏版"));
        mvc.perform(putGoods(path, editBody(latest)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.editVersion").value(latest.path("editVersion").asText()));
    }

    @Test
    void allowsIndependentSourceConfigurationsAndProtectsManualDuplicatesAndPolicyReferences()
            throws Exception {
        var current = importedGoodForEditing();
        String id = current.path("id").asText();
        String path = GOODS + "/" + id;
        jdbc.update("INSERT INTO brand (name) VALUES (?)", ONEPLUS);
        String otherBrand =
                jdbc.queryForObject("SELECT id FROM brand WHERE name=?", String.class, ONEPLUS);
        jdbc.update("INSERT INTO series (brand_id, name) VALUES (?, ?)", otherBrand, "数字系列");
        String otherSeries =
                jdbc.queryForObject(
                        "SELECT id FROM series WHERE brand_id=?", String.class, otherBrand);
        var edit = editBody(current);
        ((ObjectNode) edit.path("product")).put("brandId", otherBrand).put("seriesId", otherSeries);
        mvc.perform(putGoods(path, edit))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("CATALOG_GOODS_SOURCE_BOUND"));
        assertThat(
                        jdbc.queryForObject(
                                "SELECT COUNT(*) FROM spu WHERE brand_id=?",
                                Integer.class,
                                otherBrand))
                .isZero();

        edit = editBody(current);
        var product = (ObjectNode) edit.path("product");
        product.put("rom", "256GB");
        var manualResult =
                mvc.perform(mutation(GOODS).content(product.toString()))
                        .andExpect(status().isCreated())
                        .andReturn();
        var manual = json.readTree(manualResult.getResponse().getContentAsByteArray());
        var duplicateManual = editBody(manual);
        ((ObjectNode) duplicateManual.path("product")).put("rom", "512GB");
        mvc.perform(putGoods(GOODS + "/" + manual.path("id").asText(), duplicateManual))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("CATALOG_GOODS_DUPLICATE"));

        var saved =
                mvc.perform(putGoods(path, edit))
                        .andExpect(status().isOk())
                        .andExpect(jsonPath("$.skuId").value(current.path("skuId").asText()))
                        .andReturn();
        current = json.readTree(saved.getResponse().getContentAsByteArray());

        referenceGoods("EDIT-QA", id);
        edit = editBody(current);
        ((ObjectNode) edit.path("product")).put("rom", "512GB");
        mvc.perform(putGoods(path, edit))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("CATALOG_GOODS_POLICY_BOUND"));
        jdbc.update("INSERT INTO color_dict (color_name) VALUES ('白色')");
        String white =
                jdbc.queryForObject(
                        "SELECT id FROM color_dict WHERE color_name='白色'", String.class);
        edit = editBody(current);
        ((ObjectNode) edit.path("product")).put("colorId", white);
        mvc.perform(putGoods(path, edit))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("CATALOG_GOODS_POLICY_BOUND"));
        edit = editBody(current);
        ((ObjectNode) edit.path("product")).put("name", "仅修改名称");
        mvc.perform(putGoods(path, edit)).andExpect(status().isOk());
    }

    private JsonNode importedGoodForEditing() throws Exception {
        importForCleaning(
                List.of(
                        goods(
                                "Find X8 星耀黑 16+512",
                                "X8-EDIT",
                                "16+512",
                                "Find X8",
                                "Find系列",
                                "Find X8 16+512",
                                null)));
        startClean(OPPO, null, false, 1);
        cleaning.processNextBatch();
        long id = jdbc.queryForObject("SELECT id FROM goods", Long.class);
        var result =
                mvc.perform(get(GOODS + "/" + id).session(admin))
                        .andExpect(status().isOk())
                        .andReturn();
        return json.readTree(result.getResponse().getContentAsByteArray());
    }

    private JsonNode putOnSale(JsonNode good) throws Exception {
        var edit = editBody(good);
        ((ObjectNode) edit.path("product")).put("status", 1);
        var saved =
                mvc.perform(putGoods(GOODS + "/" + good.path("id").asText(), edit))
                        .andExpect(status().isOk())
                        .andExpect(jsonPath("$.status").value(1))
                        .andReturn();
        return json.readTree(saved.getResponse().getContentAsByteArray());
    }

    private ObjectNode editBody(JsonNode current) {
        var body =
                json.createObjectNode()
                        .put("expectedVersion", current.path("editVersion").asText());
        var product = body.putObject("product");
        product.set("name", current.get("goodsName"));
        for (String field :
                List.of("brandId", "seriesId", "modelName", "ram", "rom", "colorId", "status")) {
            product.set(field, current.get(field));
        }
        return body;
    }

    private MockHttpServletRequestBuilder putGoods(String path, ObjectNode body) {
        return put(path)
                .session(admin)
                .header("Origin", "http://localhost:5173")
                .header("X-Policy-Request", "1")
                .contentType("application/json")
                .content(body.toString());
    }

    @Test
    void permanentlyDeletesUnreferencedGoodsAndReleasesSpecification() throws Exception {
        var imported = importedGoodForEditing();
        var product = ((ObjectNode) editBody(imported).path("product")).put("rom", "256GB");
        var created =
                mvc.perform(mutation(GOODS).content(product.toString()))
                        .andExpect(status().isCreated())
                        .andReturn();
        var createdGoods = json.readTree(created.getResponse().getContentAsByteArray());
        String id = createdGoods.path("id").asText();
        String path = GOODS + "/" + id;
        mvc.perform(delete(path).session(admin)).andExpect(status().isForbidden());
        mvc.perform(
                        delete(path)
                                .session(session("test-tenant", "remove-applicant", "OPERATIONS"))
                                .header("Origin", "http://localhost:5173")
                                .header("X-Policy-Request", "1"))
                .andExpect(status().isForbidden());
        for (int attempt = 0; attempt < 2; attempt++) {
            mvc.perform(deleteGoods(path)).andExpect(status().isNoContent());
        }
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM goods WHERE id=?", Integer.class, id))
                .isZero();
        mvc.perform(get(path).session(admin)).andExpect(status().isNotFound());
        mvc.perform(putGoods(path, editBody(createdGoods))).andExpect(status().isNotFound());
        mvc.perform(get(GOODS).session(admin).param("ram", "16GB").param("rom", "256GB"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.total").value(0));
        mvc.perform(get(GOODS + "/summary").session(admin))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.total").value(1));
        mvc.perform(mutation(GOODS).content(product.toString())).andExpect(status().isCreated());
    }

    @Test
    void rejectsDeletingGoodsWithSourceOrPolicyReferences() throws Exception {
        var imported = importedGoodForEditing();
        String importedId = imported.path("id").asText();
        mvc.perform(deleteGoods(GOODS + "/" + importedId))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("CATALOG_GOODS_SOURCE_BOUND"));
        assertThat(jdbc.queryForObject("SELECT goods_id FROM source_goods_item", String.class))
                .isEqualTo(importedId);
        var product = ((ObjectNode) editBody(imported).path("product")).put("rom", "256GB");
        var created =
                mvc.perform(mutation(GOODS).content(product.toString()))
                        .andExpect(status().isCreated())
                        .andReturn();
        String id =
                json.readTree(created.getResponse().getContentAsByteArray()).path("id").asText();
        referenceGoods("DELETE-QA", id);
        mvc.perform(deleteGoods(GOODS + "/" + id))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("CATALOG_GOODS_POLICY_BOUND"));
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM goods", Integer.class)).isEqualTo(2);
    }

    @Test
    void pickerReturnsOnlyTheRequestedOnSaleLevelWithinItsParentScope() throws Exception {
        var good = putOnSale(importedGoodForEditing());
        var owner = session("test-tenant", "picker-options", "OPERATIONS");
        String path = "/api/catalog/options";
        String brand = good.path("brandId").asText();
        String series = good.path("seriesId").asText();
        String model = good.path("spuId").asText();
        mvc.perform(get(path).session(owner))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.brands[0].id").value(brand))
                .andExpect(jsonPath("$.series").isEmpty())
                .andExpect(jsonPath("$.models").isEmpty())
                .andExpect(jsonPath("$.configurations").isEmpty());
        mvc.perform(get(path).session(owner).param("level", "SERIES").param("brandId", brand))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.series[0].id").value(series))
                .andExpect(jsonPath("$.brands").isEmpty())
                .andExpect(jsonPath("$.models").isEmpty())
                .andExpect(jsonPath("$.configurations").isEmpty());
        mvc.perform(
                        get(path)
                                .session(owner)
                                .param("level", "MODELS")
                                .param("brandId", brand)
                                .param("seriesId", series))
                .andExpect(jsonPath("$.models[0].id").value(model))
                .andExpect(jsonPath("$.configurations").isEmpty());
        mvc.perform(
                        get(path)
                                .session(owner)
                                .param("level", "CONFIGURATIONS")
                                .param("brandId", "9999999")
                                .param("seriesId", series)
                                .param("spuId", model))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.configurations").isEmpty());
        mvc.perform(
                        get(path)
                                .session(owner)
                                .param("level", "CONFIGURATIONS")
                                .param("brandId", brand)
                                .param("seriesId", series)
                                .param("spuId", model))
                .andExpect(jsonPath("$.configurations[0].spuId").value(model))
                .andExpect(jsonPath("$.models").isEmpty());
        mvc.perform(
                        get(path)
                                .session(session("other-tenant", "picker-external", "OPERATIONS"))
                                .param("level", "MODELS"))
                .andExpect(status().isForbidden());
    }

    @Test
    void applicantMustConfirmAllOnSaleGoodsOfEachCommonConfigurationAndFreezesTheirNames()
            throws Exception {
        var imported = importedGoodForEditing();
        var owner = session("test-tenant", "policy-owner", "OPERATIONS");
        assignPlatforms("policy-owner", "RETAIL:JD", "RETAIL:PDD");
        String blackId = imported.path("id").asText();
        String spu = imported.path("spuId").asText();
        mvc.perform(get("/api/catalog/options").session(owner).param("spuId", spu))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.configurations").isEmpty());
        mvc.perform(get("/api/catalog/goods").session(owner).param("spuId", spu))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.total").value(0));
        imported = putOnSale(imported);
        mvc.perform(get("/api/catalog/goods").session(owner).param("spuId", spu))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.total").value(1))
                .andExpect(jsonPath("$.items[0].goodsId").value(blackId));
        jdbc.update("INSERT INTO color_dict (color_name) VALUES ('白色'), ('蓝色')");
        var product = (ObjectNode) editBody(imported).path("product");
        var white =
                mvc.perform(
                                mutation(GOODS)
                                        .content(
                                                product.deepCopy()
                                                        .put(
                                                                "colorId",
                                                                jdbc.queryForObject(
                                                                        "SELECT id FROM color_dict WHERE color_name='白色'",
                                                                        String.class))
                                                        .toString()))
                        .andExpect(status().isCreated())
                        .andReturn();
        String whiteId =
                json.readTree(white.getResponse().getContentAsByteArray()).path("id").asText();
        mvc.perform(
                        mutation(GOODS)
                                .content(
                                        product.deepCopy()
                                                .put(
                                                        "colorId",
                                                        jdbc.queryForObject(
                                                                "SELECT id FROM color_dict WHERE color_name='蓝色'",
                                                                String.class))
                                                .put("status", 2)
                                                .toString()))
                .andExpect(status().isCreated());
        presetReviewers();
        var other = session("test-tenant", "policy-other", "OPERATIONS");
        var external = session("other-tenant", "policy-external", "OPERATIONS");
        String policies = "/api/policies";

        mvc.perform(get("/api/catalog/options").session(owner).param("spuId", spu))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.configurations.length()").value(1))
                .andExpect(jsonPath("$.configurations[0].spuId").value(spu));
        mvc.perform(get("/api/catalog/goods").session(external)).andExpect(status().isForbidden());
        mvc.perform(
                        get("/api/catalog/goods")
                                .session(owner)
                                .param("spuId", spu)
                                .param("ram", "16GB")
                                .param("rom", "512GB")
                                .param("page", "2")
                                .param("size", "1"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.total").value(2))
                .andExpect(jsonPath("$.items[0].goodsId").value(whiteId))
                .andExpect(jsonPath("$.items[0].sourceSkuId").doesNotExist());
        mvc.perform(
                        get("/api/catalog/goods")
                                .session(owner)
                                .param("spuId", spu)
                                .param("ram", "16GB")
                                .param("rom", "512GB")
                                .param("page", "2147483647")
                                .param("size", "100"))
                .andExpect(status().isOk())
                .andExpect(content().json("{\"items\":[],\"total\":2}", JsonCompareMode.STRICT));

        var extraConfig =
                mvc.perform(
                                mutation(GOODS)
                                        .content(product.deepCopy().put("rom", "256GB").toString()))
                        .andExpect(status().isCreated())
                        .andReturn();
        String extraId =
                json.readTree(extraConfig.getResponse().getContentAsByteArray())
                        .path("id")
                        .asText();
        mvc.perform(
                        get("/api/catalog/goods")
                                .session(owner)
                                .param("configuration", spu + "/16GB/512GB", spu + "/16GB/256GB")
                                .param("keyword", "Find X8")
                                .param("page", "2")
                                .param("size", "2"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.total").value(3))
                .andExpect(jsonPath("$.items.length()").value(1))
                .andExpect(jsonPath("$.items[0].rom").value("256GB"));
        mvc.perform(
                        get("/api/catalog/goods")
                                .session(owner)
                                .param("configuration", spu + "/16GB", spu + "/16GB/256GB"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("CATALOG_INVALID_FILTER"));

        String key = UUID.randomUUID().toString();
        String incomplete =
                """
                {"perspective":"RETAIL","selectedPlatforms":["JD"]}
                """;
        var saved =
                mvc.perform(
                                policyRequest(post(policies + "/drafts"), owner)
                                        .header("Idempotency-Key", key)
                                        .content(incomplete))
                        .andExpect(status().isCreated())
                        .andExpect(jsonPath("$.recordVersion").value(1))
                        .andReturn();
        String id = json.readTree(saved.getResponse().getContentAsByteArray()).path("id").asText();
        String path = policies + "/" + id;
        mvc.perform(
                        policyRequest(post(policies + "/drafts"), owner)
                                .header("Idempotency-Key", key)
                                .content(incomplete))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.id").value(id));
        mvc.perform(get(path).session(other)).andExpect(status().isNotFound());
        mvc.perform(policyRequest(post(path + "/submit"), owner).content("{\"recordVersion\":1}"))
                .andExpect(status().isBadRequest());
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM policy_audit_log", Integer.class))
                .isZero();

        String full =
                """
                {"recordVersion":1,"perspective":"RETAIL","selectedPlatforms":["JD","PDD"],
                "verifyType":"SALES","sceneTypes":["NATIONAL_SUB"],"estimated":false,"contentScene":false,
                "startTime":"2026-11-10T09:00:00+08:00","endTime":"2099-11-20T18:00:00+08:00",
                "goodsForm":{"cards":[{"key":"common","cardType":"COMMON","followsOrderPlatforms":true,
                "targets":[{"goodsId":"%s","spuId":"%s","ram":"16GB","rom":"512GB"}],
                "subsidyPlans":[{"key":"fixed","subsidyMode":"FIXED","fixedAmount":"0.10"}],
                "platformAssignments":[{"platformCode":"JD","planKey":"fixed"},{"platformCode":"PDD","planKey":"fixed"}]},
                {"key":"common-2","cardType":"COMMON","followsOrderPlatforms":false,
                "targets":[{"goodsId":"%s","spuId":"%s","ram":"16GB","rom":"256GB"}],
                "subsidyPlans":[{"key":"fixed","subsidyMode":"FIXED","fixedAmount":"20.00"}],
                "platformAssignments":[{"platformCode":"JD","planKey":"fixed"}]}]}}
                """
                        .formatted(blackId, spu, extraId, spu);
        String duplicate =
                full.replace("\"goodsId\":\"" + extraId + "\"", "\"goodsId\":\"" + blackId + "\"");
        mvc.perform(policyRequest(put(path + "/draft"), owner).content(duplicate))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.message").value("同一平台重复选择了同一商品，请整理商品卡片。"));
        var mixedCards = json.readTree(duplicate);
        var specified = (ObjectNode) mixedCards.path("goodsForm").withArray("cards").get(1);
        specified.put("cardType", "SPECIFIED");
        ((ObjectNode) specified.withArray("targets").get(0)).put("rom", "512GB");
        mvc.perform(policyRequest(put(path + "/draft"), owner).content(mixedCards.toString()))
                .andExpect(status().isBadRequest())
                .andExpect(
                        jsonPath("$.message")
                                .value("同一平台的商品已同时选入普通卡和指定卡，请移除重复的指定卡，或将该配置改为仅用指定卡申报。"));
        var sameConfiguration = json.readTree(full);
        var cards = sameConfiguration.path("goodsForm").withArray("cards");
        var first = (ObjectNode) cards.get(0);
        first.put("followsOrderPlatforms", false);
        first.withArray("platformAssignments").remove(0);
        var secondTarget = (ObjectNode) cards.get(1).withArray("targets").get(0);
        secondTarget.put("goodsId", whiteId).put("rom", "512GB");
        mvc.perform(
                        policyRequest(put(path + "/draft"), owner)
                                .content(sameConfiguration.toString()))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.message").value("同一机型配置只能加入一张普通商品卡，请编辑已有卡片。"));
        mvc.perform(policyRequest(put(path + "/draft"), owner).content(full))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.recordVersion").value(2));
        mvc.perform(policyRequest(put(path + "/draft"), owner).content(full))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("POLICY_VERSION_CONFLICT"));
        mvc.perform(get(path).session(owner))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.form.startTime").value("2026-11-10T09:00:00+08:00"))
                .andExpect(jsonPath("$.form.goodsForm.cards[0].targets[0].goodsId").value(blackId))
                .andExpect(jsonPath("$.form.goodsForm.cards[1].targets[0].goodsId").value(extraId));
        for (int unavailable : List.of(2, 3)) {
            jdbc.update("UPDATE goods SET status = ? WHERE id = ?", unavailable, blackId);
            mvc.perform(
                            policyRequest(post(path + "/submit"), owner)
                                    .content("{\"recordVersion\":2}"))
                    .andExpect(status().isConflict())
                    .andExpect(jsonPath("$.code").value("POLICY_GOODS_CHANGED"));
        }
        assertThat(jdbc.queryForObject("SELECT status FROM policy_apply", String.class))
                .isEqualTo("DRAFT");
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM policy_audit_log", Integer.class))
                .isZero();
        jdbc.update("UPDATE goods SET status = 1 WHERE id = ?", blackId);
        mvc.perform(get(path + "/submission-preview").session(other).param("recordVersion", "2"))
                .andExpect(status().isNotFound());
        mvc.perform(get(path + "/submission-preview").session(owner).param("recordVersion", "1"))
                .andExpect(status().isConflict());
        mvc.perform(get(path + "/submission-preview").session(owner).param("recordVersion", "2"))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("POLICY_COMMON_SCOPE_CHANGED"));
        // 即使缺少的商品另填了指定卡，也不能用该指定卡凑齐普通卡的整组范围。
        var mixed = (ObjectNode) json.readTree(full);
        mixed.remove("recordVersion");
        var mixedCardsArray = ((ObjectNode) mixed.get("goodsForm")).withArray("cards");
        var whiteCard = ((ObjectNode) mixedCardsArray.get(0)).deepCopy();
        whiteCard.put("key", "white").put("cardType", "SPECIFIED");
        ((ObjectNode) whiteCard.withArray("targets").get(0)).put("goodsId", whiteId);
        mixedCardsArray.add(whiteCard);
        String mixedId = createPolicy(owner, mixed.toString()).path("id").asText();
        mvc.perform(
                        policyRequest(post("/api/policies/" + mixedId + "/submit"), owner)
                                .content("{\"recordVersion\":1}"))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("POLICY_COMMON_SCOPE_CHANGED"));
        jdbc.update("UPDATE goods SET status = 2 WHERE id = ?", whiteId);
        mvc.perform(get(path + "/submission-preview").session(owner).param("recordVersion", "2"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.applicability.status").value("DIRECT"));
        jdbc.update("UPDATE goods SET status = 1 WHERE id = ?", whiteId);
        mvc.perform(policyRequest(post(path + "/submit"), owner).content("{\"recordVersion\":2}"))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("POLICY_COMMON_SCOPE_CHANGED"));
        var corrected = (ObjectNode) json.readTree(full);
        corrected.put("recordVersion", 2);
        var targets = ((ObjectNode) corrected.at("/goodsForm/cards/0")).withArray("targets");
        targets.add(((ObjectNode) targets.get(0)).deepCopy().put("goodsId", whiteId));
        mvc.perform(policyRequest(put(path + "/draft"), owner).content(corrected.toString()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.recordVersion").value(3));
        mvc.perform(
                        policyRequest(post(path + "/submit"), owner)
                                .content(
                                        "{\"recordVersion\":3,\"confirmationToken\":\"old\",\"lateReason\":\"补录已开始的活动\"}"))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("POLICY_COVERAGE_CHANGED"));
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM policy_audit_log", Integer.class))
                .isZero();
        mvc.perform(
                        policyRequest(post(path + "/submit"), owner)
                                .content("{\"recordVersion\":3,\"lateReason\":\"补录已开始的活动\"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("PENDING"))
                .andExpect(jsonPath("$.submissionVersion").value(1));
        mvc.perform(policyRequest(post(path + "/submit"), owner).content("{\"recordVersion\":3}"))
                .andExpect(status().isConflict());
        assertThat(
                        jdbc.queryForList(
                                "SELECT goods_id FROM policy_goods_detail ORDER BY platform_code",
                                String.class))
                .containsExactlyInAnyOrder(blackId, blackId, whiteId, whiteId, extraId);
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM policy_audit_log", Integer.class))
                .isOne();
        mvc.perform(deleteGoods(GOODS + "/" + whiteId)).andExpect(status().isConflict());
        jdbc.update("UPDATE goods SET goods_name = '修改后的名称' WHERE id = ?", blackId);
        mvc.perform(get(path).session(owner))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.goods.length()").value(3))
                .andExpect(jsonPath("$.goods[0].goodsId").value(blackId))
                .andExpect(
                        jsonPath("$.goods[0].goodsName")
                                .value(imported.path("goodsName").asText()));
    }

    @Test
    void listsOnlyOwnedPoliciesWithServerSideFiltersAndStablePagination() throws Exception {
        var owner = session("test-tenant", "mine-owner", "OPERATIONS");
        assignPlatforms("mine-owner", "RETAIL:JD", "RETAIL:PDD", "BILLION:TAOBAO");
        var other = session("test-tenant", "mine-other", "OPERATIONS");
        assignPlatforms("mine-other", "RETAIL:KUAISHOU");
        var external = session("other-tenant", "mine-external", "OPERATIONS");
        String base = "/api/policies";
        String retail = "{\"perspective\":\"RETAIL\",\"selectedPlatforms\":[\"JD\",\"PDD\"]}";
        String billion = "{\"perspective\":\"BILLION\",\"selectedPlatforms\":[\"TAOBAO\"]}";
        String first = createPolicy(owner, retail).path("id").asText();
        String newest = createPolicy(owner, billion).path("id").asText();
        String deleted = createPolicy(owner, retail).path("id").asText();
        createPolicy(other, "{\"perspective\":\"RETAIL\",\"selectedPlatforms\":[\"KUAISHOU\"]}");
        jdbc.update("UPDATE policy_apply SET is_deleted = 1 WHERE id = ?", deleted);
        jdbc.update("UPDATE policy_apply SET created_at = '2026-11-14 10:00:00'");

        mvc.perform(get(base + "/mine").session(owner).param("pageSize", "1"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.total").value(2))
                .andExpect(jsonPath("$.page").value(1))
                .andExpect(jsonPath("$.pageSize").value(1))
                .andExpect(jsonPath("$.items[0].id").value(newest))
                .andExpect(jsonPath("$.items[0].createdAt").value("2026-11-14T10:00:00+08:00"));
        mvc.perform(get(base + "/mine").session(owner).param("pageSize", "1").param("page", "2"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.items[0].id").value(first));
        mvc.perform(
                        get(base + "/mine")
                                .session(owner)
                                .param("status", "DRAFT")
                                .param("perspective", "RETAIL")
                                .param("platformCode", "JD"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.total").value(1))
                .andExpect(jsonPath("$.items[0].id").value(first))
                .andExpect(jsonPath("$.items[0].selectedPlatforms[1]").value("PDD"));
        mvc.perform(get(base + "/mine").session(owner).param("status", "APPROVED"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.items").isEmpty());
        mvc.perform(get(base + "/mine").session(owner).param("status", "INVALID"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("POLICY_VALIDATION_FAILED"));
        mvc.perform(get(base + "/mine").session(owner).param("pageSize", "101"))
                .andExpect(status().isBadRequest());
        mvc.perform(get(base + "/mine").session(external)).andExpect(status().isForbidden());
        mvc.perform(get(base + "/mine").session(admin))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.total").value(0));
        mvc.perform(get(base + "/mine")).andExpect(status().isUnauthorized());
        mvc.perform(get(base + "/" + deleted + "/audit-logs").session(owner))
                .andExpect(status().isNotFound());
        mvc.perform(get(base + "/" + first + "/audit-logs").session(owner))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.items").isEmpty());
    }

    @Test
    void rejectedPolicyResubmitsUnderOriginalIdAndPreservesEachAuditSnapshot() throws Exception {
        var good = putOnSale(importedGoodForEditing());
        var owner = session("test-tenant", "resubmit-owner", "OPERATIONS");
        assignPlatforms("resubmit-owner", "BILLION:PDD");
        var other = session("test-tenant", "resubmit-other", "OPERATIONS");
        var external = session("other-tenant", "resubmit-external", "OPERATIONS");
        String full =
                """
                {"perspective":"BILLION","selectedPlatforms":["PDD"],"specialRemark":"首轮说明",
                "startTime":"2026-11-10T09:00:00+08:00","endTime":"2099-11-20T18:00:00+08:00",
                "goodsForm":{"cards":[{"key":"common","cardType":"COMMON","followsOrderPlatforms":true,
                "targets":[{"goodsId":"%s","spuId":"%s","ram":"%s","rom":"%s"}],
                "subsidyPlans":[{"key":"fixed","subsidyMode":"FIXED","fixedAmount":"0.10"}],
                "platformAssignments":[{"platformCode":"PDD","planKey":"fixed"}]}]}}
                """
                        .formatted(
                                good.path("id").asText(), good.path("spuId").asText(),
                                good.path("ram").asText(), good.path("rom").asText());
        var created = createPolicy(owner, full);
        String id = created.path("id").asText();
        String path = "/api/policies/" + id;
        String logs = path + "/audit-logs";
        String otherId = createPolicy(owner, full).path("id").asText();
        mvc.perform(confirmedSubmission(path, owner, 1)).andExpect(status().isOk());
        String oldLog =
                jdbc.queryForObject(
                        "SELECT id FROM policy_audit_log WHERE policy_id=?", String.class, id);
        String adminName =
                jdbc.queryForObject(
                        "SELECT name FROM user_info WHERE tenant_key='test-tenant' AND open_id='admin'",
                        String.class);
        var rejection =
                mvc.perform(
                                policyRequest(post("/api/admin/policies/" + id + "/review"), admin)
                                        .content(
                                                """
                                {"recordVersion":2,"submissionVersion":1,"decision":"REJECT","reviewRemark":"请补充说明"}
                                """))
                        .andExpect(status().isOk())
                        .andExpect(jsonPath("$.status").value("REJECTED"))
                        .andReturn();
        String rejectedAt =
                json.readTree(rejection.getResponse().getContentAsByteArray())
                        .path("reviewTime")
                        .asText();
        jdbc.update("UPDATE goods SET goods_name='第二轮商品名称' WHERE id=?", good.path("id").asText());

        mvc.perform(get(path).session(owner))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("REJECTED"))
                .andExpect(jsonPath("$.recordVersion").value(3))
                .andExpect(jsonPath("$.goods[0].goodsName").value("第二轮商品名称"));
        String edited =
                ((ObjectNode) json.readTree(full))
                        .put("recordVersion", 3)
                        .put("specialRemark", "补充后的说明")
                        .toString();
        mvc.perform(policyRequest(put(path + "/draft"), owner).content(edited))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("REJECTED"))
                .andExpect(jsonPath("$.recordVersion").value(4));
        mvc.perform(confirmedSubmission(path, owner, 4))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.policyCode").value(created.path("policyCode").asText()))
                .andExpect(jsonPath("$.id").value(id))
                .andExpect(jsonPath("$.submissionVersion").value(2));
        mvc.perform(get(path).session(owner))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("PENDING"))
                .andExpect(jsonPath("$.form.specialRemark").value("补充后的说明"));
        mvc.perform(get(logs).session(owner).param("pageSize", "1"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.total").value(2))
                .andExpect(jsonPath("$.items[0].submissionVersion").value(2))
                .andExpect(jsonPath("$.items[0].auditStatus").value("SUBMITTED"))
                .andExpect(jsonPath("$.items[0].auditorName").isEmpty())
                .andExpect(jsonPath("$.items[0].snapshot").doesNotExist());
        mvc.perform(get(logs).session(owner).param("pageSize", "1").param("page", "2"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.items[0].id").value(oldLog))
                .andExpect(jsonPath("$.items[0].auditComment").value("请补充说明"));
        mvc.perform(get(logs + "/" + oldLog).session(owner))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.log.auditTime").value(rejectedAt))
                .andExpect(jsonPath("$.log.auditorName").value(adminName))
                .andExpect(jsonPath("$.snapshot.form.specialRemark").value("首轮说明"))
                .andExpect(
                        jsonPath("$.snapshot.goods[0].goodsName")
                                .value(good.path("goodsName").asText()));
        mvc.perform(get(logs).session(other)).andExpect(status().isNotFound());
        mvc.perform(get(logs + "/" + oldLog).session(other)).andExpect(status().isNotFound());
        mvc.perform(get(logs + "/" + oldLog).session(external)).andExpect(status().isForbidden());
        mvc.perform(get("/api/policies/" + otherId + "/audit-logs/" + oldLog).session(owner))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.code").value("POLICY_AUDIT_NOT_FOUND"));
    }

    @Test
    void contentSceneIsRetailOnlyAndFrozenForEachSubmission() throws Exception {
        var owner = session("test-tenant", "content-scene-owner", "OPERATIONS");
        assignPlatforms("content-scene-owner", "BILLION:PDD", "RETAIL:PDD");
        var form = attachmentPolicyForm(putOnSale(importedGoodForEditing()), "unused");
        form.remove("attachmentInfo");
        form.put("contentScene", false);
        mvc.perform(policyRequest(post("/api/policies/drafts"), owner).content(form.toString()))
                .andExpect(status().isBadRequest());

        form.put("perspective", "RETAIL").put("verifyType", "SALES").put("estimated", false);
        form.putArray("sceneTypes").add("LOCAL_SUB");
        form.remove("contentScene");
        String id = createPolicy(owner, form.toString()).path("id").asText();
        String path = "/api/policies/" + id;
        mvc.perform(get(path + "/submission-preview").session(owner).param("recordVersion", "1"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.message").value("请选择是否为内容场。"));
        mvc.perform(policyRequest(post(path + "/submit"), owner).content("{\"recordVersion\":1}"))
                .andExpect(status().isBadRequest());
        mvc.perform(get(path).session(owner))
                .andExpect(jsonPath("$.status").value("DRAFT"))
                .andExpect(jsonPath("$.submissionVersion").value(0));

        form.put("recordVersion", 1).put("contentScene", "false");
        mvc.perform(policyRequest(put(path + "/draft"), owner).content(form.toString()))
                .andExpect(status().isBadRequest());
        form.put("contentScene", false);
        mvc.perform(policyRequest(put(path + "/draft"), owner).content(form.toString()))
                .andExpect(status().isOk());
        mvc.perform(get(path).session(owner))
                .andExpect(jsonPath("$.form.contentScene").value(false));
        mvc.perform(confirmedSubmission(path, owner, 2)).andExpect(status().isOk());
        String firstLog =
                jdbc.queryForObject(
                        "SELECT id FROM policy_audit_log WHERE policy_id=? AND version=1",
                        String.class,
                        id);

        mvc.perform(
                        policyRequest(post("/api/admin/policies/" + id + "/review"), admin)
                                .content(
                                        "{\"recordVersion\":3,\"submissionVersion\":1,\"decision\":\"REJECT\"}"))
                .andExpect(status().isOk());
        form.put("recordVersion", 4).put("contentScene", true);
        mvc.perform(policyRequest(put(path + "/draft"), owner).content(form.toString()))
                .andExpect(status().isOk());
        mvc.perform(confirmedSubmission(path, owner, 5))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.submissionVersion").value(2));
        mvc.perform(get("/api/admin/policies/" + id).session(admin))
                .andExpect(jsonPath("$.snapshot.form.contentScene").value(true));
        mvc.perform(get(path + "/audit-logs/" + firstLog).session(owner))
                .andExpect(jsonPath("$.snapshot.form.contentScene").value(false));
    }

    @Test
    void retailSceneSelectionsRoundTripAndFilterTheSubmittedSnapshot() throws Exception {
        var owner = session("test-tenant", "multi-scene-owner", "OPERATIONS");
        assignPlatforms("multi-scene-owner", "RETAIL:PDD", "BILLION:PDD");
        var form =
                attachmentPolicyForm(
                        putOnSale(importedGoodForEditing()), UUID.randomUUID().toString());
        form.putArray("attachmentInfo");
        form.put("perspective", "RETAIL")
                .put("verifyType", "SALES")
                .put("estimated", false)
                .put("contentScene", false);
        form.remove("sceneTypes");
        String id = createPolicy(owner, form.toString()).path("id").asText();
        String path = "/api/policies/" + id;
        mvc.perform(get(path + "/submission-preview").session(owner).param("recordVersion", "1"))
                .andExpect(status().isBadRequest());
        form.put("recordVersion", 1);
        for (var invalid :
                List.of(
                        List.of("ALL"),
                        List.of("NONE"),
                        List.of("NONE", "SELF_SUB"),
                        List.of("SELF_SUB", "SELF_SUB"))) {
            form.set("sceneTypes", json.valueToTree(invalid));
            mvc.perform(policyRequest(put(path + "/draft"), owner).content(form.toString()))
                    .andExpect(status().isBadRequest());
        }
        form.putArray("sceneTypes").add("SELF_SUB").add("LOCAL_SUB");
        mvc.perform(policyRequest(put(path + "/draft"), owner).content(form.toString()))
                .andExpect(status().isOk());
        mvc.perform(get(path).session(owner))
                .andExpect(jsonPath("$.form.sceneTypes").value(contains("LOCAL_SUB", "SELF_SUB")))
                .andExpect(jsonPath("$.form.sceneType").doesNotExist());
        form.put("recordVersion", 2);
        form.put("perspective", "BILLION")
                .putNull("verifyType")
                .putNull("estimated")
                .putNull("contentScene");
        form.putArray("sceneTypes");
        mvc.perform(policyRequest(put(path + "/draft"), owner).content(form.toString()))
                .andExpect(status().isBadRequest());
        form.withArray("sceneTypes").add("LOCAL_SUB");
        mvc.perform(policyRequest(put(path + "/draft"), owner).content(form.toString()))
                .andExpect(status().isBadRequest());

        mvc.perform(confirmedSubmission(path, owner, 2)).andExpect(status().isOk());
        mvc.perform(get(path).session(owner))
                .andExpect(jsonPath("$.form.sceneTypes").value(contains("LOCAL_SUB", "SELF_SUB")));
        for (String scene : List.of("LOCAL_SUB", "SELF_SUB", "NATIONAL_SUB", "NONE")) {
            int expected = List.of("LOCAL_SUB", "SELF_SUB").contains(scene) ? 1 : 0;
            var result =
                    mvc.perform(get("/api/admin/policies").session(admin).param("sceneType", scene))
                            .andExpect(status().isOk())
                            .andExpect(jsonPath("$.total").value(expected));
            if (expected == 1) {
                result.andExpect(jsonPath("$.counts.PENDING").value(1))
                        .andExpect(
                                jsonPath("$.items[0].sceneTypes")
                                        .value(contains("LOCAL_SUB", "SELF_SUB")));
            }
        }
        mvc.perform(get("/api/admin/policies/" + id).session(admin))
                .andExpect(
                        jsonPath("$.snapshot.form.sceneTypes")
                                .value(contains("LOCAL_SUB", "SELF_SUB")));
        String log =
                jdbc.queryForObject(
                        "SELECT id FROM policy_audit_log WHERE policy_id=?", String.class, id);
        mvc.perform(get("/api/admin/policies/" + id + "/audit-logs/" + log).session(admin))
                .andExpect(
                        jsonPath("$.snapshot.form.sceneTypes")
                                .value(contains("LOCAL_SUB", "SELF_SUB")));
    }

    @ParameterizedTest
    @ValueSource(booleans = {true, false})
    void savesIncompleteRatioDraftsButRequiresEveryCapForSubmission(boolean assigned)
            throws Exception {
        var good = putOnSale(importedGoodForEditing());
        var owner = session("test-tenant", "partial-ratio", "OPERATIONS");
        var other = session("test-tenant", "other-ratio", "OPERATIONS");
        assignPlatforms("partial-ratio", "BILLION:PDD");
        var form = attachmentPolicyForm(good, "unused");
        form.remove("attachmentInfo");
        var card = (ObjectNode) form.at("/goodsForm/cards/0");
        var plan =
                card.withArray("subsidyPlans")
                        .addObject()
                        .put("key", "ratio")
                        .put("subsidyMode", "RATIO")
                        .put("ratio", "9.25")
                        .put("priceBase", "HAND_PRICE");
        if (assigned) ((ObjectNode) card.at("/platformAssignments/0")).put("planKey", "ratio");
        String path = "/api/policies/" + createPolicy(owner, form.toString()).path("id").asText();
        String savedPlan = "$.form.goodsForm.cards[0].subsidyPlans[1]";
        mvc.perform(get(path).session(owner))
                .andExpect(status().isOk())
                .andExpect(jsonPath(savedPlan + ".ratio").value("9.25"))
                .andExpect(jsonPath(savedPlan + ".priceBase").value("HAND_PRICE"))
                .andExpect(jsonPath(savedPlan + ".maxSubsidyAmount").doesNotExist());
        mvc.perform(policyRequest(post("/api/policies/drafts"), other).content(form.toString()))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value("POLICY_PLATFORM_FORBIDDEN"));

        plan.put("maxSubsidyAmount", "0.00");
        form.put("recordVersion", 1);
        mvc.perform(policyRequest(put(path + "/draft"), owner).content(form.toString()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.recordVersion").value(2));
        plan.putNull("maxSubsidyAmount");
        mvc.perform(policyRequest(put(path + "/draft"), owner).content(form.toString()))
                .andExpect(status().isConflict());
        mvc.perform(get(path).session(owner))
                .andExpect(jsonPath(savedPlan + ".maxSubsidyAmount").value("0.00"));
        form.put("recordVersion", 2);
        mvc.perform(policyRequest(put(path + "/draft"), owner).content(form.toString()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.recordVersion").value(3));

        mvc.perform(get(path + "/submission-preview").session(owner).param("recordVersion", "3"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.message").value("请填写每台补贴上限。"));
        mvc.perform(policyRequest(post(path + "/submit"), owner).content("{\"recordVersion\":3}"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("POLICY_VALIDATION_FAILED"))
                .andExpect(jsonPath("$.message").value("请填写每台补贴上限。"));
        mvc.perform(get(path).session(owner))
                .andExpect(jsonPath("$.status").value("DRAFT"))
                .andExpect(jsonPath("$.recordVersion").value(3))
                .andExpect(jsonPath("$.submissionVersion").value(0))
                .andExpect(jsonPath(savedPlan + ".ratio").value("9.25"))
                .andExpect(jsonPath(savedPlan + ".maxSubsidyAmount").doesNotExist());
    }

    @ParameterizedTest
    @CsvSource({"RETAIL,0.00", "RETAIL,150.25", "BILLION,0.00", "BILLION,247.60"})
    void ratioAmountCapsValidatePrecisionAndFreezeWithEachRound(String channel, String approvedCap)
            throws Exception {
        var good = putOnSale(importedGoodForEditing());
        var owner = session("test-tenant", "ratio-terms", "OPERATIONS");
        assignPlatforms("ratio-terms", channel + ":PDD");
        var form = attachmentPolicyForm(good, "unused");
        form.remove("attachmentInfo");
        form.put("startTime", "2099-11-01T00:00:00+08:00");
        boolean retail = "RETAIL".equals(channel);
        if (retail) {
            form.put("perspective", channel)
                    .put("verifyType", "SALES")
                    .put("estimated", false)
                    .put("contentScene", false);
            form.putArray("sceneTypes");
            ((ObjectNode) form.at("/goodsForm/cards/0")).put("cardType", "SPECIFIED");
            ((ObjectNode) form.at("/goodsForm/cards/0/platformAssignments/0")).put("quantity", 0);
        }
        var plans = ((ObjectNode) form.at("/goodsForm/cards/0")).withArray("subsidyPlans");
        var plan = (ObjectNode) plans.get(0);
        plans.addObject()
                .put("key", "unused")
                .put("subsidyMode", "RATIO")
                .put("ratio", "1.00")
                .put("priceBase", "HAND_PRICE")
                .put("maxSubsidyAmount", "0.00");
        plan.put("maxSubsidyAmount", "0.00");
        mvc.perform(policyRequest(post("/api/policies/drafts"), owner).content(form.toString()))
                .andExpect(status().isBadRequest());
        plan.put("subsidyMode", "RATIO").put("ratio", "9.25").put("priceBase", "POLICY_PRICE");
        plan.remove("fixedAmount");
        for (String invalid : List.of("", " ", "-1", "1.001", "1e2", "100000000.00")) {
            plan.put("maxSubsidyAmount", invalid);
            mvc.perform(policyRequest(post("/api/policies/drafts"), owner).content(form.toString()))
                    .andExpect(status().isBadRequest());
        }
        plan.put("maxSubsidyAmount", 1);
        mvc.perform(policyRequest(post("/api/policies/drafts"), owner).content(form.toString()))
                .andExpect(status().isBadRequest());
        plan.put("maxSubsidyAmount", "99999999.99");
        for (String incompatible : List.of("fixedAmount", "maxSubsidyRatio")) {
            plan.put(incompatible, "0");
            mvc.perform(policyRequest(post("/api/policies/drafts"), owner).content(form.toString()))
                    .andExpect(status().isBadRequest());
            plan.remove(incompatible);
        }
        plan.putNull("maxSubsidyRatio");
        mvc.perform(policyRequest(post("/api/policies/drafts"), owner).content(form.toString()))
                .andExpect(status().isBadRequest());
        plan.remove("maxSubsidyRatio");
        var draft = createPolicy(owner, form.toString());
        String id = draft.path("id").asText();
        String path = "/api/policies/" + id;
        String cap = ".form.goodsForm.cards[0].subsidyPlans[0].maxSubsidyAmount";
        plan.put("maxSubsidyAmount", "99999999.999");
        mvc.perform(
                        policyRequest(put(path + "/draft"), owner)
                                .content(form.put("recordVersion", 1).toString()))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("POLICY_VALIDATION_FAILED"));
        mvc.perform(get(path).session(owner))
                .andExpect(jsonPath("$.recordVersion").value(1))
                .andExpect(jsonPath("$" + cap).value("99999999.99"))
                .andExpect(
                        jsonPath("$.form.goodsForm.cards[0].subsidyPlans[0].maxSubsidyRatio")
                                .doesNotHaveJsonPath());
        mvc.perform(confirmedSubmission(path, owner, 1)).andExpect(status().isOk());
        var filtered =
                mvc.perform(get("/api/admin/policies").session(admin).param("sceneType", "NONE"))
                        .andExpect(status().isOk())
                        .andExpect(jsonPath("$.total").value(retail ? 1 : 0));
        if (retail) {
            filtered.andExpect(jsonPath("$.counts.PENDING").value(1))
                    .andExpect(jsonPath("$.items[0].sceneTypes").isArray())
                    .andExpect(jsonPath("$.items[0].sceneTypes").isEmpty());
        }
        String log =
                jdbc.queryForObject(
                        "SELECT id FROM policy_audit_log WHERE policy_id=?", String.class, id);
        mvc.perform(reviewRound(id, 2, 1, "REJECT")).andExpect(status().isOk());
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM " + FINANCE, Integer.class)).isZero();
        plan.put("maxSubsidyAmount", approvedCap);
        if (retail) form.put("contentScene", true);
        mvc.perform(
                        policyRequest(put(path + "/draft"), owner)
                                .content(form.put("recordVersion", 3).toString()))
                .andExpect(status().isOk());
        mvc.perform(confirmedSubmission(path, owner, 4)).andExpect(status().isOk());
        var first =
                mvc.perform(get(path + "/audit-logs/" + log).session(owner))
                        .andExpect(status().isOk())
                        .andExpect(jsonPath("$.snapshot" + cap).value("99999999.99"));
        if (retail)
            first.andExpect(jsonPath("$.snapshot.form.sceneTypes").isArray())
                    .andExpect(jsonPath("$.snapshot.form.sceneTypes").isEmpty())
                    .andExpect(jsonPath("$.snapshot.form.contentScene").value(false));
        mvc.perform(reviewRound(id, 5, 1, "APPROVE")).andExpect(status().isConflict());
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM " + FINANCE, Integer.class)).isZero();
        mvc.perform(reviewRound(id, 5, 2, "APPROVE")).andExpect(status().isOk());
        var expectedColumns =
                List.of(
                        "政策编号", "政策名", "商品名称", "品牌", "系列", "型号", "适用范围", "开始时间", "截止时间", "渠道", "平台",
                        "核销类型", "补贴方式", "固定金额元", "补贴比例", "计算基数", "补贴上限元", "适用国补", "适用地补", "适用自补",
                        "是否预估", "平台申报数量", "是否为内容场");
        var financeRows =
                jdbc.query(
                        "SELECT * FROM " + FINANCE,
                        (rs, index) -> {
                            var columns = rs.getMetaData();
                            assertThat(columns.getColumnCount()).isEqualTo(expectedColumns.size());
                            List<String> values = new ArrayList<>();
                            for (int i = 1; i <= columns.getColumnCount(); i++) {
                                assertThat(columns.getColumnLabel(i))
                                        .isEqualTo(expectedColumns.get(i - 1));
                                values.add(rs.getString(i));
                            }
                            return values;
                        });
        assertThat(financeRows)
                .containsExactly(
                        java.util.Arrays.asList(
                                draft.path("policyCode").asText(),
                                "Find X8 16+512",
                                retail ? "Find X8 星耀黑 16+512" : "",
                                OPPO,
                                "Find系列",
                                "Find X8",
                                retail ? "指定商品" : "配置通用",
                                "2099-11-01 00:00:00",
                                "2099-11-30 18:00:00",
                                retail ? "零售补贴" : "百亿补贴",
                                "拼多多",
                                retail ? "销售" : null,
                                "比例",
                                null,
                                "9.25",
                                "政策价",
                                approvedCap,
                                retail ? "0" : null,
                                retail ? "0" : null,
                                retail ? "0" : null,
                                retail ? "0" : null,
                                retail ? "0" : null,
                                retail ? "1" : null));
        var timeline =
                mvc.perform(timelineRequest(good, "2099-11-01", "2099-11-30").session(admin))
                        .andExpect(status().isOk())
                        .andExpect(jsonPath("$.tracks[0].policies[0].submissionVersion").value(2))
                        .andExpect(
                                jsonPath(
                                                "$.tracks[0].policies[0].selections[0].subsidy.maxSubsidyAmount")
                                        .value(approvedCap));
        if (retail) {
            timeline.andExpect(jsonPath("$.tracks[0].policies[0].sceneTypes").isArray())
                    .andExpect(jsonPath("$.tracks[0].policies[0].sceneTypes").isEmpty())
                    .andExpect(jsonPath("$.tracks[0].policies[0].contentScene").value(true));
        } else {
            timeline.andExpect(jsonPath("$.tracks[0].policies[0].contentScene").doesNotExist());
        }
        mvc.perform(
                        get("/api/admin/policies/effective")
                                .session(admin)
                                .param("perspective", channel)
                                .param("platformCode", "PDD")
                                .param("goodsId", good.path("id").asText())
                                .param("at", "2099-11-01T00:00:00+08:00"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.policies[0].winner.id").value(id))
                .andExpect(
                        jsonPath("$.policies[0].selections[0].subsidy.maxSubsidyAmount")
                                .value(approvedCap));
    }

    @Test
    void purchasingCanRetryAfterTheAdministratorFillsInAManualGoodsFinanceName() throws Exception {
        var imported = putOnSale(importedGoodForEditing());
        var product = (ObjectNode) editBody(imported).path("product");
        product.put("name", "测试机 深蓝 16+256").put("rom", "256GB");
        var created =
                mvc.perform(mutation(GOODS).content(product.toString()))
                        .andExpect(status().isCreated())
                        .andReturn()
                        .getResponse();
        var manual = json.readTree(created.getContentAsByteArray());
        var owner = session("test-tenant", "finance-goods-owner", "OPERATIONS");
        assignPlatforms("finance-goods-owner", "BILLION:PDD");
        var form = attachmentPolicyForm(manual, "unused");
        form.remove("attachmentInfo");
        form.put("startTime", "2099-11-01T00:00:00+08:00");
        ((ObjectNode) form.at("/goodsForm/cards/0")).put("cardType", "SPECIFIED");
        var draft = createPolicy(owner, form.toString());
        String id = draft.path("id").asText();
        String path = "/api/policies/" + id;
        mvc.perform(confirmedSubmission(path, owner, 1)).andExpect(status().isOk());
        mvc.perform(reviewRound(id, 2, 1, "APPROVE"))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("POLICY_FINANCE_NAME_MISSING"));
        mvc.perform(get(path).session(owner))
                .andExpect(jsonPath("$.status").value("PENDING"))
                .andExpect(jsonPath("$.recordVersion").value(2));
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM " + FINANCE, Integer.class)).isZero();

        var edit = editBody(manual);
        ((ObjectNode) edit.path("product")).put("policyName", "专供分类 16+256");
        mvc.perform(putGoods(GOODS + "/" + manual.path("id").asText(), edit))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.policyName").value("专供分类 16+256"));
        mvc.perform(reviewRound(id, 2, 1, "APPROVE")).andExpect(status().isOk());
        assertThat(jdbc.queryForMap("SELECT * FROM " + FINANCE))
                .containsEntry("政策编号", draft.path("policyCode").asText())
                .containsEntry("政策名", "专供分类 16+256")
                .containsEntry("商品名称", "测试机 深蓝 16+256")
                .containsEntry("适用范围", "指定商品")
                .containsEntry("补贴上限元", null)
                .containsEntry("固定金额元", new java.math.BigDecimal("0.10"));
    }

    @Test
    void cloudUnicomHasItsOwnRetailSubmitterAndSharedReadScope() throws Exception {
        var owner = session("test-tenant", "cloud-owner", "OPERATIONS");
        var unicom = session("test-tenant", "unicom-owner", "OPERATIONS");
        assignPlatforms("unicom-owner", "RETAIL:UNICOM");
        var team = "/api/admin/users/platform-assignments/";
        var body = json.createObjectNode().put("expectedVersion", 0);
        body.putArray("members")
                .addObject()
                .put("userId", accountId("cloud-owner"))
                .put("memberKind", "SUBMITTER");
        mvc.perform(policyRequest(put(team + "BILLION/YUN_UNICOM"), admin).content(body.toString()))
                .andExpect(status().isBadRequest());
        mvc.perform(policyRequest(put(team + "RETAIL/YUN_UNICOM"), admin).content(body.toString()))
                .andExpect(status().isNoContent());
        mvc.perform(get("/api/policies/platforms").session(owner))
                .andExpect(jsonPath("$[*].platformCode").value(contains("YUN_UNICOM")));
        mvc.perform(get("/api/policies/platforms").session(unicom))
                .andExpect(jsonPath("$[*].platformCode").value(contains("UNICOM")));
        var good = putOnSale(importedGoodForEditing());
        var form = attachmentPolicyForm(good, "unused");
        form.remove("attachmentInfo");
        form.putArray("selectedPlatforms").add("YUN_UNICOM");
        ((ObjectNode) form.at("/goodsForm/cards/0/platformAssignments/0"))
                .put("platformCode", "YUN_UNICOM");
        mvc.perform(policyRequest(post("/api/policies/drafts"), owner).content(form.toString()))
                .andExpect(status().isBadRequest());
        form.put("perspective", "RETAIL")
                .put("verifyType", "SALES")
                .put("estimated", false)
                .put("contentScene", false);
        form.putArray("sceneTypes").add("LOCAL_SUB");
        mvc.perform(policyRequest(post("/api/policies/drafts"), unicom).content(form.toString()))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value("POLICY_PLATFORM_FORBIDDEN"));
        String id = createPolicy(owner, form.toString()).path("id").asText();
        mvc.perform(confirmedSubmission("/api/policies/" + id, owner, 1))
                .andExpect(status().isOk());
        mvc.perform(get("/api/policies/shared/" + id).session(owner))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.form.selectedPlatforms").value(contains("YUN_UNICOM")));
        mvc.perform(get("/api/policies/shared/" + id).session(unicom))
                .andExpect(status().isNotFound());
        mvc.perform(
                        applicantTimelineRequest(good)
                                .session(unicom)
                                .param("platformCode", "YUN_UNICOM"))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value("POLICY_PLATFORM_FORBIDDEN"));
    }

    @Test
    void adminListAndFiltersKeepLastSubmissionUntilRejectedPolicyIsResubmitted() throws Exception {
        var good = putOnSale(importedGoodForEditing());
        var owner = session("test-tenant", "submitted-view-owner", "OPERATIONS");
        assignPlatforms("submitted-view-owner", "RETAIL:PDD", "BILLION:TAOBAO");
        var form = attachmentPolicyForm(good, UUID.randomUUID().toString());
        form.putArray("attachmentInfo");
        form.put("perspective", "RETAIL");
        form.put("verifyType", "SALES");
        form.putArray("sceneTypes").add("NATIONAL_SUB");
        form.put("estimated", false).put("contentScene", false);
        String id = createPolicy(owner, form.toString()).path("id").asText();
        String ownPath = "/api/policies/" + id;
        String adminPath = "/api/admin/policies";
        mvc.perform(confirmedSubmission(ownPath, owner, 1)).andExpect(status().isOk());
        mvc.perform(
                        policyRequest(post(adminPath + "/" + id + "/review"), admin)
                                .content(
                                        "{\"recordVersion\":2,\"submissionVersion\":1,\"decision\":\"REJECT\"}"))
                .andExpect(status().isOk());
        var before =
                json.readTree(
                        mvc.perform(get(adminPath).session(admin))
                                .andExpect(status().isOk())
                                .andReturn()
                                .getResponse()
                                .getContentAsByteArray());

        form.put("recordVersion", 3);
        form.put("perspective", "BILLION");
        form.putArray("selectedPlatforms").add("TAOBAO");
        form.putNull("verifyType");
        form.putNull("sceneTypes");
        form.putNull("estimated").putNull("contentScene");
        ((ObjectNode)
                        form.path("goodsForm")
                                .path("cards")
                                .get(0)
                                .path("platformAssignments")
                                .get(0))
                .put("platformCode", "TAOBAO");
        mvc.perform(policyRequest(put(ownPath + "/draft"), owner).content(form.toString()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.recordVersion").value(4));
        mvc.perform(get(ownPath).session(owner))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.form.perspective").value("BILLION"))
                .andExpect(jsonPath("$.form.selectedPlatforms[0]").value("TAOBAO"));

        // 管理员仍看到首轮拼多多及原渠道，四类筛选和状态计数使用同一份快照。
        mvc.perform(
                        get(adminPath)
                                .session(admin)
                                .param("perspective", "RETAIL")
                                .param("platformCode", "PDD")
                                .param("verifyType", "SALES")
                                .param("sceneType", "NATIONAL_SUB")
                                .param("status", "REJECTED"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.total").value(1))
                .andExpect(jsonPath("$.counts.REJECTED").value(1))
                .andExpect(jsonPath("$.items[0].perspective").value("RETAIL"))
                .andExpect(jsonPath("$.items[0].platforms[0]").value("PDD"))
                .andExpect(jsonPath("$.items[0].verifyType").value("SALES"))
                .andExpect(jsonPath("$.items[0].sceneTypes").value(contains("NATIONAL_SUB")))
                .andExpect(jsonPath("$.items[0].recordVersion").value(4))
                .andExpect(jsonPath("$.items[0].submissionVersion").value(1))
                .andExpect(
                        jsonPath("$.items[0].submittedAt")
                                .value(before.path("items").get(0).path("submittedAt").asText()));
        for (String[] filter :
                List.of(
                        new String[] {"perspective", "BILLION"},
                        new String[] {"platformCode", "TAOBAO"})) {
            mvc.perform(get(adminPath).session(admin).param(filter[0], filter[1]))
                    .andExpect(status().isOk())
                    .andExpect(jsonPath("$.total").value(0))
                    .andExpect(jsonPath("$.counts").isEmpty());
        }
        mvc.perform(get(adminPath + "/" + id).session(admin))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.policy.perspective").value("RETAIL"))
                .andExpect(jsonPath("$.policy.platforms[0]").value("PDD"))
                .andExpect(jsonPath("$.policy.verifyType").value("SALES"))
                .andExpect(jsonPath("$.policy.sceneTypes").value(contains("NATIONAL_SUB")))
                .andExpect(jsonPath("$.policy.sceneTypes").value(contains("NATIONAL_SUB")))
                .andExpect(jsonPath("$.snapshot.form.sceneTypes").value(contains("NATIONAL_SUB")))
                .andExpect(jsonPath("$.snapshot.form.selectedPlatforms[0]").value("PDD"))
                .andExpect(jsonPath("$.policy.reviewable").value(false));

        mvc.perform(confirmedSubmission(ownPath, owner, 4))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.submissionVersion").value(2));
        mvc.perform(
                        get(adminPath)
                                .session(admin)
                                .param("perspective", "BILLION")
                                .param("platformCode", "TAOBAO"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.total").value(1))
                .andExpect(jsonPath("$.counts.PENDING").value(1))
                .andExpect(jsonPath("$.items[0].perspective").value("BILLION"))
                .andExpect(jsonPath("$.items[0].platforms[0]").value("TAOBAO"))
                .andExpect(jsonPath("$.items[0].verifyType").isEmpty())
                .andExpect(jsonPath("$.items[0].sceneType").doesNotExist())
                .andExpect(jsonPath("$.items[0].submissionVersion").value(2));
        for (String[] filter :
                List.of(
                        new String[] {"perspective", "RETAIL"},
                        new String[] {"platformCode", "PDD"},
                        new String[] {"verifyType", "SALES"},
                        new String[] {"sceneType", "NATIONAL_SUB"})) {
            mvc.perform(get(adminPath).session(admin).param(filter[0], filter[1]))
                    .andExpect(status().isOk())
                    .andExpect(jsonPath("$.total").value(0));
        }
        mvc.perform(get(adminPath + "/" + id).session(admin))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.policy.perspective").value("BILLION"))
                .andExpect(jsonPath("$.policy.platforms[0]").value("TAOBAO"))
                .andExpect(jsonPath("$.policy.verifyType").isEmpty())
                .andExpect(jsonPath("$.policy.sceneType").doesNotExist())
                .andExpect(jsonPath("$.policy.sceneTypes").isEmpty())
                .andExpect(jsonPath("$.snapshot.form.sceneTypes").isEmpty())
                .andExpect(jsonPath("$.snapshot.form.selectedPlatforms[0]").value("TAOBAO"))
                .andExpect(jsonPath("$.policy.reviewable").value(true));
    }

    @Test
    void storesThePublicShortNumberInTheSnapshotAndKeepsCreationIdempotent() throws Exception {
        var good = putOnSale(importedGoodForEditing());
        var owner = session("test-tenant", "short-policy-number-owner", "OPERATIONS");
        assignPlatforms("short-policy-number-owner", "BILLION:PDD");
        var form = attachmentPolicyForm(good, UUID.randomUUID().toString());
        form.putArray("attachmentInfo");
        String key = UUID.randomUUID().toString();
        var created =
                mvc.perform(
                                policyRequest(post("/api/policies/drafts"), owner)
                                        .header("Idempotency-Key", key)
                                        .content(form.toString()))
                        .andExpect(status().isCreated())
                        .andReturn();
        var record = json.readTree(created.getResponse().getContentAsByteArray());
        String id = record.path("id").asText();
        String code = String.format(java.util.Locale.ROOT, "ZC-%06d", Long.parseLong(id));
        assertThat(record.path("policyCode").asText()).isEqualTo(code);
        mvc.perform(
                        policyRequest(post("/api/policies/drafts"), owner)
                                .header("Idempotency-Key", key)
                                .content(form.toString()))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.id").value(id))
                .andExpect(jsonPath("$.policyCode").value(code));
        mvc.perform(get("/api/policies/" + id).session(owner))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.policyCode").value(code));
        mvc.perform(get("/api/policies/mine").session(owner))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.items[0].policyCode").value(code))
                .andExpect(jsonPath("$.items[0].earliestEnd").doesNotHaveJsonPath())
                .andExpect(jsonPath("$.items[0].canExtend").doesNotHaveJsonPath())
                .andExpect(jsonPath("$.items[0].canShorten").doesNotHaveJsonPath());
        mvc.perform(confirmedSubmission("/api/policies/" + id, owner, 1))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.policyCode").value(code));
        mvc.perform(
                        get("/api/admin/policies")
                                .session(admin)
                                .param("keyword", code.toLowerCase(java.util.Locale.ROOT)))
                .andExpect(result -> assertThat(result.getResolvedException()).isNull())
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.total").value(1))
                .andExpect(jsonPath("$.items[0].policyCode").value(code));
        String internal =
                jdbc.queryForObject(
                        "SELECT policy_no FROM policy_apply WHERE id=?", String.class, id);
        assertThat(internal).matches("[0-9A-F]{32}");
        String stored =
                jdbc.queryForObject(
                        "SELECT snapshot_data FROM policy_audit_log WHERE policy_id=?",
                        String.class,
                        id);
        var snapshot = (ObjectNode) json.readTree(stored);
        assertThat(snapshot.path("policyCode").asText()).isEqualTo(code);
        ((ObjectNode) snapshot.path("form")).putNull("sceneType");
        String saved = snapshot.toString();
        jdbc.update("UPDATE policy_audit_log SET snapshot_data=? WHERE policy_id=?", saved, id);
        mvc.perform(get("/api/admin/policies/" + id).session(admin))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.policy.policyCode").value(code))
                .andExpect(jsonPath("$.snapshot.policyCode").value(code))
                .andExpect(
                        jsonPath("$.snapshot.form.goodsForm.cards[0].subsidyPlans[0].subsidyMode")
                                .isString())
                .andExpect(jsonPath("$.snapshot.goods[0].goodsId").isString());
        assertThat(
                        jdbc.queryForObject(
                                "SELECT snapshot_data FROM policy_audit_log WHERE policy_id=?",
                                String.class,
                                id))
                .isEqualTo(saved);
    }

    @Test
    void billionPreviewSplitsFutureGoodsMatchesAndShowsOnlyFiledWhite() throws Exception {
        var black = putOnSale(importedGoodForEditing());
        jdbc.update("INSERT INTO color_dict (color_name) VALUES ('白色')");
        var product = (ObjectNode) editBody(black).path("product");
        product.put("name", "Find X8 白色 16+512").put("policyName", "Find X8 16+512");
        product.put(
                "colorId",
                jdbc.queryForObject(
                        "SELECT id FROM color_dict WHERE color_name='白色'", String.class));
        var owner = session("test-tenant", "interval-owner", "OPERATIONS");
        assignPlatforms("interval-owner", "BILLION:PDD");
        var response =
                mvc.perform(mutation(GOODS).content(product.toString()))
                        .andExpect(status().isCreated())
                        .andReturn();
        var white = json.readTree(response.getResponse().getContentAsByteArray());
        var history = attachmentPolicyForm(black, UUID.randomUUID().toString());
        history.remove("attachmentInfo");
        var targets = ((ObjectNode) history.at("/goodsForm/cards/0")).withArray("targets");
        targets.add(((ObjectNode) targets.get(0)).deepCopy());
        ((ObjectNode) targets.get(1)).put("goodsId", white.path("id").asText());
        String approve = "{\"recordVersion\":2,\"submissionVersion\":1,\"decision\":\"APPROVE\"}";
        var priorIds = new ArrayList<String>();
        for (String[] dates : List.of(new String[] {"03", "08"}, new String[] {"15", "20"})) {
            history.put("startTime", "2099-11-" + dates[0] + "T00:00:00+08:00");
            history.put("endTime", "2099-11-" + dates[1] + "T09:00:00+08:00");
            String id = createPolicy(owner, history.toString()).path("id").asText();
            priorIds.add(id);
            mvc.perform(confirmedSubmission("/api/policies/" + id, owner, 1))
                    .andExpect(status().isOk());
            mvc.perform(
                            policyRequest(post("/api/admin/policies/" + id + "/review"), admin)
                                    .content(approve))
                    .andExpect(status().isOk());
        }
        // 以已提交快照的截止日期为准，主表日期不同也不能改变试算结果。
        jdbc.update(
                "UPDATE policy_apply SET end_time='2099-12-31 23:59:59' WHERE id=?",
                priorIds.get(0));
        var draft = attachmentPolicyForm(white, UUID.randomUUID().toString());
        draft.remove("attachmentInfo");
        draft.put("startTime", "2099-11-01T00:00:00+08:00")
                .put("endTime", "2099-11-30T12:00:00+08:00");
        var card = (ObjectNode) draft.path("goodsForm").path("cards").get(0);
        card.put("cardType", "SPECIFIED");
        ((ObjectNode) card.path("platformAssignments").get(0)).put("quantity", 0);
        String id = createPolicy(owner, draft.toString()).path("id").asText();
        String path = "/api/policies/" + id;
        mvc.perform(get(path + "/submission-preview").session(owner).param("recordVersion", "1"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.applicability.scopes.length()").value(1))
                .andExpect(
                        jsonPath("$.applicability.scopes[0].scope.goodsId")
                                .value(white.path("id").asText()))
                .andExpect(jsonPath("$.applicability.scopes[0].segments.length()").value(2))
                .andExpect(
                        jsonPath("$.applicability.scopes[0].segments[0].action")
                                .value("STACK_OR_CHOOSE"))
                .andExpect(
                        jsonPath("$.applicability.scopes[0].segments[0].eligiblePolicyIds")
                                .value(contains(id, priorIds.get(0))))
                .andExpect(
                        jsonPath("$.applicability.scopes[0].segments[0].through")
                                .value("2099-11-08T09:00:00+08:00"))
                .andExpect(
                        jsonPath("$.applicability.scopes[0].segments[1].from")
                                .value("2099-11-15T00:00:00+08:00"))
                .andExpect(
                        jsonPath("$.applicability.scopes[0].segments[1].eligiblePolicyIds")
                                .value(contains(id, priorIds.get(1))))
                .andExpect(
                        jsonPath("$.applicability.scopes[0].policies[0].selections[0].cardType")
                                .value("SPECIFIED"))
                .andExpect(
                        jsonPath("$.applicability.scopes[0].policies[0].selections[0].quantity")
                                .value(0))
                .andExpect(
                        jsonPath(
                                        "$.applicability.scopes[0].policies[0].selections[0].products[0].colorName")
                                .value("白色"));
        mvc.perform(get(path).session(owner))
                .andExpect(jsonPath("$.status").value("DRAFT"))
                .andExpect(jsonPath("$.recordVersion").value(1));
    }

    @Test
    void confirmationIncludesEachProductsPriorSubsidyFromItsApprovedRound() throws Exception {
        var black = putOnSale(importedGoodForEditing());
        jdbc.update("INSERT INTO color_dict (color_name) VALUES ('白色')");
        var product = (ObjectNode) editBody(black).path("product");
        product.put("name", "Find X8 白色 16+512").put("policyName", "Find X8 16+512");
        product.put(
                "colorId",
                jdbc.queryForObject(
                        "SELECT id FROM color_dict WHERE color_name='白色'", String.class));
        var whiteResult =
                mvc.perform(mutation(GOODS).content(product.toString()))
                        .andExpect(status().isCreated())
                        .andReturn();
        var white = json.readTree(whiteResult.getResponse().getContentAsByteArray());
        var owner = session("test-tenant", "coverage-color-owner", "OPERATIONS");
        assignPlatforms("coverage-color-owner", "BILLION:PDD");
        var form = attachmentPolicyForm(black, UUID.randomUUID().toString());
        form.putArray("attachmentInfo");
        var cards =
                (com.fasterxml.jackson.databind.node.ArrayNode)
                        form.path("goodsForm").path("cards");
        ((ObjectNode) cards.get(0)).put("cardType", "SPECIFIED");
        var second = ((ObjectNode) cards.get(0)).deepCopy();
        second.put("key", "white");
        ((ObjectNode) second.path("targets").get(0)).put("goodsId", white.path("id").asText());
        ((ObjectNode) second.path("subsidyPlans").get(0)).put("fixedAmount", "0.30");
        cards.add(second);
        String prior = createPolicy(owner, form.toString()).path("id").asText();
        mvc.perform(confirmedSubmission("/api/policies/" + prior, owner, 1))
                .andExpect(status().isOk());
        ((ObjectNode) cards.get(0).path("subsidyPlans").get(0)).put("fixedAmount", "0.50");
        ((ObjectNode) cards.get(0)).put("cardType", "COMMON");
        ((com.fasterxml.jackson.databind.node.ArrayNode) cards.get(0).path("targets"))
                .add(second.path("targets").get(0).deepCopy());
        cards.remove(1);
        String current = createPolicy(owner, form.toString()).path("id").asText();
        var path = "/api/policies/" + current;
        var stale = confirmedSubmission(path, owner, 1);
        mvc.perform(
                        policyRequest(post("/api/admin/policies/" + prior + "/review"), admin)
                                .content(
                                        "{\"recordVersion\":2,\"submissionVersion\":1,\"decision\":\"APPROVE\"}"))
                .andExpect(status().isOk());
        // 改主表补贴原文模拟数据差异，预览的旧补贴必须继续来自正式提交快照。
        jdbc.update("UPDATE policy_apply SET goods_form_json='{}' WHERE id=?", prior);
        mvc.perform(stale)
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("POLICY_COVERAGE_CHANGED"));
        mvc.perform(get(path).session(owner)).andExpect(jsonPath("$.status").value("DRAFT"));
        var scopes =
                json.readTree(
                                mvc.perform(
                                                get(path + "/submission-preview")
                                                        .param("recordVersion", "1")
                                                        .session(owner))
                                        .andExpect(status().isOk())
                                        .andReturn()
                                        .getResponse()
                                        .getContentAsByteArray())
                        .at("/applicability/scopes");
        assertThat(scopes.size()).isEqualTo(2);
        var priorAmounts = new java.util.HashMap<String, String>();
        for (var row : scopes) {
            var key = row.at("/scope/goodsId").asText();
            var old = row.at("/policies/1");
            assertThat(old.path("policyId").asText()).isEqualTo(prior);
            assertThat(old.path("selections").size()).isEqualTo(1);
            assertThat(old.at("/selections/0/products/0/goodsId").asText()).isEqualTo(key);
            priorAmounts.put(key, old.at("/selections/0/subsidy/fixedAmount").asText());
        }
        assertThat(priorAmounts)
                .isEqualTo(
                        java.util.Map.of(
                                black.path("id").asText(),
                                "0.10",
                                white.path("id").asText(),
                                "0.30"));
        mvc.perform(confirmedSubmission("/api/policies/" + current, owner, 1))
                .andExpect(status().isOk());
        mvc.perform(get("/api/admin/policies/" + prior).session(admin))
                .andExpect(status().isOk())
                .andExpect(
                        jsonPath("$.snapshot.form.goodsForm.cards[*].subsidyPlans[0].fixedAmount")
                                .value(contains("0.10", "0.30")));
    }

    @ParameterizedTest
    @CsvSource({"PDD,TAOBAO,MEMBER", "TAOBAO,PDD,SUBMITTER"})
    void billionMarketplaceMembersCanReadTheOtherPlatformsSubmittedPolicy(
            String memberPlatform, String policyPlatform, String memberKind) throws Exception {
        var owner = session("test-tenant", "market-owner", "OPERATIONS");
        var reader = session("test-tenant", "market-reader", "OPERATIONS");
        var outsider = session("test-tenant", "market-outsider", "OPERATIONS");
        assignPlatforms("market-owner", "BILLION:" + policyPlatform);
        assignPlatforms("market-outsider", "BILLION:UNICOM", "RETAIL:" + policyPlatform);
        jdbc.update(
                "INSERT INTO user_platform_assignment (tenant_key,perspective,platform_code,user_id,member_kind) VALUES ('test-tenant','BILLION',?,?,?)",
                memberPlatform,
                accountId("market-reader"),
                memberKind);

        var good = putOnSale(importedGoodForEditing());
        var file = uploadChangeFile(owner, "政策.pdf");
        var form = attachmentPolicyForm(good, file);
        form.putArray("selectedPlatforms").add(policyPlatform);
        ((ObjectNode) form.at("/goodsForm/cards/0/platformAssignments/0"))
                .put("platformCode", policyPlatform);
        String id = createPolicy(owner, form.toString()).path("id").asText();
        String list = "/api/policies/shared", detail = list + "/" + id;
        String attachment = detail + "/attachments/" + file + "/content";
        mvc.perform(get(detail).session(reader)).andExpect(status().isNotFound());
        mvc.perform(confirmedSubmission("/api/policies/" + id, owner, 1))
                .andExpect(status().isOk());

        mvc.perform(get(list).session(reader))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.total").value(1))
                .andExpect(jsonPath("$.items[*].id").value(contains(id)));
        mvc.perform(
                        get(list)
                                .session(reader)
                                .param("perspective", "BILLION")
                                .param("platformCode", policyPlatform))
                .andExpect(jsonPath("$.items[*].id").value(contains(id)));
        mvc.perform(get(list).session(reader).param("platformCode", memberPlatform))
                .andExpect(jsonPath("$.total").value(0));
        mvc.perform(get(detail).session(reader))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.form.selectedPlatforms").value(contains(policyPlatform)));
        mvc.perform(get(attachment).param("submissionVersion", "1").session(reader))
                .andExpect(status().isOk());
        mvc.perform(get(attachment).param("submissionVersion", "2").session(reader))
                .andExpect(status().isNotFound());
        mvc.perform(policyRequest(post("/api/policies/drafts"), reader).content(form.toString()))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value("POLICY_PLATFORM_FORBIDDEN"));
        mvc.perform(get(list).session(outsider)).andExpect(jsonPath("$.total").value(0));
        mvc.perform(get(detail).session(outsider)).andExpect(status().isNotFound());
        mvc.perform(get(attachment).param("submissionVersion", "1").session(outsider))
                .andExpect(status().isNotFound());

        assignPlatforms("market-owner", "BILLION:" + memberPlatform);
        mvc.perform(get(detail).session(reader)).andExpect(status().isNotFound());
        mvc.perform(get(attachment).param("submissionVersion", "1").session(reader))
                .andExpect(status().isNotFound());
        mvc.perform(get(list).session(owner)).andExpect(jsonPath("$.total").value(1));
    }

    @Test
    void sharedPolicyPlatformOptionsExpandOnlyTheBillionPairAndDeduplicateMemberships()
            throws Exception {
        var reader = session("test-tenant", "market-options", "OPERATIONS");
        assignPlatforms("market-options", "BILLION:PDD", "RETAIL:PDD");
        var path = "/api/policies/platforms";
        for (String usage : List.of("SUBMIT", "READ")) {
            mvc.perform(get(path).param("usage", usage).session(reader))
                    .andExpect(jsonPath("$[*].platformCode").value(contains("PDD", "PDD")));
        }
        var sharedOptions = get(path).param("usage", "SHARED").session(reader);
        mvc.perform(sharedOptions)
                .andExpect(status().isOk())
                .andExpect(
                        jsonPath("$[*].perspective")
                                .value(contains("BILLION", "BILLION", "RETAIL")))
                .andExpect(jsonPath("$[*].platformCode").value(contains("PDD", "TAOBAO", "PDD")));
        assignPlatforms("market-options", "BILLION:TAOBAO");
        mvc.perform(sharedOptions)
                .andExpect(jsonPath("$[*].platformCode").value(contains("PDD", "TAOBAO", "PDD")));
        mvc.perform(
                        get(path)
                                .param("usage", "SHARED")
                                .session(session("test-tenant", "market-product", "PRODUCT_OPS")))
                .andExpect(status().isForbidden());
    }

    @Test
    void platformTeamSeparatesSubmittingAndReadingTheLastFormalRound() throws Exception {
        var owner = session("test-tenant", "team-owner", "OPERATIONS");
        var peer = session("test-tenant", "team-peer", "OPERATIONS");
        var outside = session("test-tenant", "other-channel", "OPERATIONS");
        assignPlatforms("other-channel", "RETAIL:PDD");
        String ownerId = accountId("team-owner"), peerId = accountId("team-peer");
        String team = "/api/admin/users/platform-assignments/BILLION/PDD";
        int version =
                jdbc.queryForObject(
                        "SELECT version FROM platform_team WHERE tenant_key='test-tenant' AND perspective='BILLION' AND platform_code='PDD'",
                        Integer.class);
        var members = json.createArrayNode();
        members.addObject().put("userId", ownerId).put("memberKind", "SUBMITTER");
        members.addObject().put("userId", peerId).put("memberKind", "MEMBER");
        var body = json.createObjectNode().put("expectedVersion", version);
        body.set("members", members);
        mvc.perform(policyRequest(put(team), peer).content(body.toString()))
                .andExpect(status().isForbidden());
        mvc.perform(policyRequest(put(team), admin).content(body.toString()))
                .andExpect(status().isNoContent());
        mvc.perform(get("/api/policies/platforms").session(peer))
                .andExpect(jsonPath("$").isEmpty());
        mvc.perform(get("/api/policies/platforms").param("usage", "READ").session(peer))
                .andExpect(jsonPath("$[0].platformCode").value("PDD"));
        var good = putOnSale(importedGoodForEditing());
        var file = uploadChangeFile(owner, "政策.pdf");
        var form = attachmentPolicyForm(good, file);
        form.put("specialRemark", "本轮的政策");
        mvc.perform(policyRequest(post("/api/policies/drafts"), peer).content(form.toString()))
                .andExpect(status().isForbidden());
        String id = createPolicy(owner, form.toString()).path("id").asText();
        String path = "/api/policies/" + id, shared = "/api/policies/shared/" + id;
        mvc.perform(get(shared).session(peer)).andExpect(status().isNotFound());
        mvc.perform(confirmedSubmission(path, owner, 1)).andExpect(status().isOk());
        mvc.perform(get("/api/policies/shared").session(peer))
                .andExpect(jsonPath("$.total").value(1));
        mvc.perform(get(shared).session(peer))
                .andExpect(jsonPath("$.reviewProgress.submissionVersion").value(1))
                .andExpect(jsonPath("$.reviewProgress.status").value("PENDING"))
                .andExpect(jsonPath("$.reviewProgress.reviewStage").value("PURCHASE_REVIEW"))
                .andExpect(jsonPath("$.reviewProgress.requiresProductReview").value(false))
                .andExpect(jsonPath("$.reviewProgress.submittedAt").isString())
                .andExpect(jsonPath("$.reviewProgress.applicantName").isString())
                .andExpect(jsonPath("$.reviewProgress.productReviewers").isEmpty())
                .andExpect(jsonPath("$.form.specialRemark").value("本轮的政策"));
        mvc.perform(get(path + "/audit-logs").session(peer)).andExpect(status().isNotFound());
        mvc.perform(get("/api/policy-reviews/" + id).param("submissionVersion", "1").session(peer))
                .andExpect(status().isNotFound());
        mvc.perform(get(shared).session(outside)).andExpect(status().isNotFound());
        var attachment = shared + "/attachments/" + file + "/content";
        mvc.perform(get(attachment).param("submissionVersion", "1").session(peer))
                .andExpect(status().isOk());
        mvc.perform(get(attachment).param("submissionVersion", "2").session(peer))
                .andExpect(status().isNotFound());
        mvc.perform(get(attachment).param("submissionVersion", "1").session(outside))
                .andExpect(status().isNotFound());
        mvc.perform(reviewRound(id, 2, 1, "REJECT")).andExpect(status().isOk());
        mvc.perform(
                        policyRequest(put(path + "/draft"), owner)
                                .content(
                                        form.put("recordVersion", 3)
                                                .put("specialRemark", "尚未重提的修改")
                                                .toString()))
                .andExpect(status().isOk());
        mvc.perform(get(shared).session(peer))
                .andExpect(jsonPath("$.reviewProgress.submissionVersion").value(1))
                .andExpect(jsonPath("$.reviewProgress.rejectedAtStage").value("PURCHASE_REVIEW"))
                .andExpect(
                        jsonPath("$.reviewProgress.purchaseReviewers[0].decision").value("REJECT"))
                .andExpect(jsonPath("$.form.specialRemark").value("本轮的政策"));
        ((ObjectNode) members.get(0)).put("memberKind", "MEMBER");
        ((ObjectNode) members.get(1)).put("memberKind", "SUBMITTER");
        body.put("expectedVersion", version + 1);
        mvc.perform(policyRequest(put(team), admin).content(body.toString()))
                .andExpect(status().isNoContent());
        mvc.perform(get(path + "/submission-preview").session(owner).param("recordVersion", "4"))
                .andExpect(status().isForbidden());
        mvc.perform(get(shared).session(owner)).andExpect(status().isOk());
        members.remove(0);
        body.put("expectedVersion", version + 2);
        mvc.perform(policyRequest(put(team), admin).content(body.toString()))
                .andExpect(status().isNoContent());
        mvc.perform(get(shared).session(owner)).andExpect(status().isNotFound());
    }

    @Test
    void seriesLimitsApplyToEveryCardAndToAccompanyingTimeChanges() throws Exception {
        var first = putOnSale(importedGoodForEditing());
        var owner = session("test-tenant", "scope-operator", "OPERATIONS");
        assignPlatforms("scope-operator", "BILLION:PDD");
        var old =
                coveragePolicy(
                        owner, first, "2099-03-01", "2099-03-09", "2026-01-01 12:00:00", false);
        mvc.perform(reviewRound(old, 2, 1, "APPROVE")).andExpect(status().isOk());
        var addSeries =
                json.createObjectNode()
                        .put("name", "第二系列")
                        .put("parentId", first.path("brandId").asText());
        mvc.perform(mutation("/api/admin/catalog/dictionary/series").content(addSeries.toString()))
                .andExpect(status().isNoContent());
        var secondSeries =
                jdbc.queryForObject("SELECT id FROM series WHERE name='第二系列'", String.class);
        var product =
                ((ObjectNode) editBody(first).path("product"))
                        .put("seriesId", secondSeries)
                        .put("modelName", "第二款");
        var added =
                mvc.perform(mutation(GOODS).content(product.toString()))
                        .andExpect(status().isCreated())
                        .andReturn();
        var second = json.readTree(added.getResponse().getContentAsByteArray());
        var form = attachmentPolicyForm(second, "unused");
        form.remove("attachmentInfo");
        var id = createPolicy(owner, form.toString()).path("id").asText();
        mvc.perform(
                        get("/api/policies/" + id + "/submission-preview")
                                .session(owner)
                                .param("recordVersion", "1"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.applicability.adjustmentOptions").isEmpty());
        mvc.perform(get("/api/policies/time-adjustments/options").session(owner))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$[0].target.policyId").value(old));
        var foreignCard =
                ((ObjectNode) attachmentPolicyForm(first, "unused").at("/goodsForm/cards/0"))
                        .put("key", "other")
                        .put("cardType", "SPECIFIED");
        ((com.fasterxml.jackson.databind.node.ArrayNode) form.at("/goodsForm/cards"))
                .add(foreignCard);
        mvc.perform(
                        policyRequest(put("/api/policies/" + id + "/draft"), owner)
                                .content(form.put("recordVersion", 1).toString()))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("POLICY_VALIDATION_FAILED"));
        mvc.perform(get("/api/policies/" + id).session(owner))
                .andExpect(jsonPath("$.recordVersion").value(1));
    }

    @Test
    void temporarySubmitterUsesOwnApplicationAndCanResubmitAfterAnotherShift() throws Exception {
        var primary = session("test-tenant", "shift-primary", "OPERATIONS");
        var backup = session("test-tenant", "shift-backup", "OPERATIONS");
        String team = "/api/admin/users/platform-assignments/BILLION/PDD";
        String backupId = accountId("shift-backup");
        int version =
                jdbc.queryForObject(
                        "SELECT version FROM platform_team WHERE tenant_key='test-tenant' AND perspective='BILLION' AND platform_code='PDD'",
                        Integer.class);
        var config = json.createObjectNode().put("expectedVersion", version);
        var members = config.putArray("members");
        members.addObject()
                .put("userId", accountId("shift-primary"))
                .put("memberKind", "SUBMITTER");
        members.addObject().put("userId", backupId).put("memberKind", "BACKUP");
        mvc.perform(policyRequest(put(team), admin).content(config.toString()))
                .andExpect(status().isNoContent());
        var form = attachmentPolicyForm(putOnSale(importedGoodForEditing()), "unused");
        form.remove("attachmentInfo");
        var primaryForm =
                form.deepCopy()
                        .put("startTime", "2099-12-01T00:00:00+08:00")
                        .put("endTime", "2099-12-31T23:59:59+08:00");
        String primaryPolicy = createPolicy(primary, primaryForm.toString()).path("id").asText();
        mvc.perform(confirmedSubmission("/api/policies/" + primaryPolicy, primary, 1))
                .andExpect(status().isOk());
        mvc.perform(reviewRound(primaryPolicy, 2, 1, "APPROVE")).andExpect(status().isOk());
        mvc.perform(policyRequest(post("/api/policies/drafts"), backup).content(form.toString()))
                .andExpect(status().isForbidden());

        var start =
                json.createObjectNode()
                        .put("expectedVersion", version + 1)
                        .put("backupUserId", backupId)
                        .put("endAt", "2099-01-01T18:00:00");
        mvc.perform(policyRequest(post(team + "/delegations"), admin).content(start.toString()))
                .andExpect(status().isNoContent());
        mvc.perform(get("/api/policies/platforms").session(backup))
                .andExpect(jsonPath("$[*].platformCode").value(contains("PDD")));
        mvc.perform(get("/api/policies/platforms").session(primary))
                .andExpect(jsonPath("$").isEmpty());
        mvc.perform(get("/api/policies/" + primaryPolicy).session(backup))
                .andExpect(status().isNotFound());
        mvc.perform(get("/api/policies/time-adjustments/options").session(backup))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$").isEmpty());
        var atEnd = java.time.LocalDateTime.parse(start.path("endAt").asText());
        var pdd = new com.company.policy.dto.ChannelPlatform("BILLION", "PDD");
        assertThat(
                        submissionPlatforms.effectiveAssigned(
                                "test-tenant", Long.parseLong(backupId), atEnd))
                .containsExactly(pdd);
        assertThat(
                        submissionPlatforms.effectiveAssigned(
                                "test-tenant", Long.parseLong(backupId), atEnd.plusSeconds(1)))
                .isEmpty();
        assertThat(
                        submissionPlatforms.effectiveAssigned(
                                "test-tenant",
                                Long.parseLong(accountId("shift-primary")),
                                atEnd.plusSeconds(1)))
                .containsExactly(pdd);
        var combined = form.deepCopy();
        combined.withArray("selectedPlatforms").add("TAOBAO");
        combined.remove("goodsForm");
        mvc.perform(
                        policyRequest(post("/api/policies/drafts"), backup)
                                .content(combined.toString()))
                .andExpect(status().isForbidden());
        String id = createPolicy(backup, form.toString()).path("id").asText();
        String path = "/api/policies/" + id;
        var stale = confirmedSubmission(path, backup, 1);
        var history =
                mvc.perform(get(team + "/delegations").session(admin))
                        .andExpect(status().isOk())
                        .andReturn();
        String shift =
                json.readTree(history.getResponse().getContentAsByteArray())
                        .get(0)
                        .path("id")
                        .asText();
        var end =
                policyRequest(post(team + "/delegations/" + shift + "/end"), admin)
                        .content(
                                json.createObjectNode()
                                        .put("expectedVersion", version + 2)
                                        .toString());
        assertSubmissionDuringHandoverIsRejected(end, stale);
        mvc.perform(get(path).session(backup)).andExpect(jsonPath("$.recordVersion").value(1));
        start.put("expectedVersion", version + 3);
        mvc.perform(policyRequest(post(team + "/delegations"), admin).content(start.toString()))
                .andExpect(status().isNoContent());
        mvc.perform(confirmedSubmission(path, backup, 1)).andExpect(status().isOk());
        mvc.perform(reviewRound(id, 2, 1, "REJECT")).andExpect(status().isOk());
        // 将 H2 中的当班时间调整为已经自然到期，验证没有后台清理也会立即切回主办。
        jdbc.update(
                "UPDATE platform_delegation SET started_at='2020-01-01 10:00:00',end_at='2020-01-01 12:00:00' WHERE backup_user_id=? AND ended_at IS NULL",
                backupId);
        mvc.perform(get("/api/policies/platforms").session(primary))
                .andExpect(jsonPath("$[*].platformCode").value(contains("PDD")));
        mvc.perform(get(path + "/submission-preview").param("recordVersion", "3").session(backup))
                .andExpect(status().isForbidden());
        start.put("expectedVersion", version + 4);
        mvc.perform(policyRequest(post(team + "/delegations"), admin).content(start.toString()))
                .andExpect(status().isNoContent());
        // 模拟上一轮修改待办完成时刚刚跨过替班截止，检查整轮写入和待办一起回滚。
        doReturn(atEnd).when(policyTimes).now();
        PolicyReviewWorkflow workflowSpy = AopTestUtils.getUltimateTargetObject(submissionWorkflow);
        doAnswer(
                        invocation -> {
                            var stage = invocation.callRealMethod();
                            assertThat(
                                            jdbc.queryForObject(
                                                    "SELECT COUNT(*) FROM policy_review_delivery WHERE policy_id=? AND version=2",
                                                    Integer.class,
                                                    id))
                                    .isPositive();
                            doReturn(atEnd.plusSeconds(1)).when(policyTimes).now();
                            return stage;
                        })
                .doCallRealMethod()
                .when(workflowSpy)
                .submitted(any(), any(), any());
        mvc.perform(confirmedSubmission(path, backup, 3))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value("POLICY_PLATFORM_FORBIDDEN"));
        mvc.perform(get(path).session(backup)).andExpect(jsonPath("$.recordVersion").value(3));
        for (var table :
                List.of(
                        "policy_round_platform",
                        "policy_goods_detail",
                        "policy_audit_log",
                        "policy_review_round",
                        "policy_review_delivery")) {
            assertThat(
                            jdbc.queryForObject(
                                    "SELECT COUNT(*) FROM "
                                            + table
                                            + " WHERE policy_id=? AND version=2",
                                    Integer.class,
                                    id))
                    .as(table)
                    .isZero();
        }
        start.put("expectedVersion", version + 5).put("endAt", "2099-01-01T19:00:00");
        mvc.perform(policyRequest(post(team + "/delegations"), admin).content(start.toString()))
                .andExpect(status().isNoContent());
        mvc.perform(confirmedSubmission(path, backup, 3)).andExpect(status().isOk());
        assertThat(
                        jdbc.queryForObject(
                                "SELECT applicant_id FROM policy_apply WHERE id=?",
                                String.class,
                                id))
                .isEqualTo(backupId);
        assertThat(
                        jdbc.queryForObject(
                                "SELECT current_version FROM policy_apply WHERE id=?",
                                Integer.class,
                                id))
                .isEqualTo(2);
    }

    @Test
    void expiredBackupCanWithdrawOwnRoundAndResubmitOnlyStillAssignedPlatforms() throws Exception {
        session("test-tenant", "both-primary", "OPERATIONS");
        var backup = session("test-tenant", "both-backup", "OPERATIONS");
        assignPlatforms("both-primary", "BILLION:PDD");
        assignPlatforms("both-backup", "BILLION:TAOBAO");
        var backupId = accountId("both-backup");
        jdbc.update(
                "INSERT INTO user_platform_assignment(tenant_key,perspective,platform_code,user_id,member_kind) VALUES('test-tenant','BILLION','PDD',?,'BACKUP')",
                backupId);
        jdbc.update(
                """
                INSERT INTO platform_delegation(tenant_key,perspective,platform_code,primary_user_id,
                 primary_user_name,backup_user_id,backup_user_name,started_by,started_by_name,started_at,end_at)
                VALUES('test-tenant','BILLION','PDD',?,'主办',?,'备班',?,'管理员','2020-01-01 08:00:00','2099-01-01 18:00:00')
                """,
                accountId("both-primary"),
                backupId,
                accountId("admin"));
        var form = attachmentPolicyForm(putOnSale(importedGoodForEditing()), "unused");
        form.remove("attachmentInfo");
        form.withArray("selectedPlatforms").add("TAOBAO");
        var assignments =
                ((ObjectNode) form.at("/goodsForm/cards/0")).withArray("platformAssignments");
        assignments.addObject().put("platformCode", "TAOBAO").put("planKey", "fixed");
        String id = createPolicy(backup, form.toString()).path("id").asText();
        String path = "/api/policies/" + id;
        mvc.perform(confirmedSubmission(path, backup, 1)).andExpect(status().isOk());
        jdbc.update(
                "UPDATE platform_delegation SET end_at='2020-02-01 08:00:00' WHERE backup_user_id=?",
                backupId);
        mvc.perform(
                        policyRequest(post(path + "/withdraw"), backup)
                                .content("{\"recordVersion\":2,\"submissionVersion\":1}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("WITHDRAWN"));
        form.put("recordVersion", 3);
        mvc.perform(policyRequest(put(path + "/draft"), backup).content(form.toString()))
                .andExpect(status().isForbidden());
        form.putArray("selectedPlatforms").add("TAOBAO");
        assignments.remove(0);
        mvc.perform(policyRequest(put(path + "/draft"), backup).content(form.toString()))
                .andExpect(status().isOk());
        mvc.perform(confirmedSubmission(path, backup, 4)).andExpect(status().isOk());
        var platformsByRound =
                "SELECT platform_code FROM policy_round_platform WHERE policy_id=? AND version=? ORDER BY platform_code";
        assertThat(jdbc.queryForList(platformsByRound, String.class, id, 1))
                .containsExactly("PDD", "TAOBAO");
        assertThat(jdbc.queryForList(platformsByRound, String.class, id, 2))
                .containsExactly("TAOBAO");
    }

    private String accountId(String openId) {
        return jdbc.queryForObject(
                "SELECT id FROM user_info WHERE tenant_key='test-tenant' AND open_id=?",
                String.class,
                openId);
    }

    private void assertSubmissionDuringHandoverIsRejected(
            MockHttpServletRequestBuilder endShift, MockHttpServletRequestBuilder submit)
            throws Exception {
        var worker = Executors.newSingleThreadExecutor();
        var started = new CountDownLatch(1);
        try {
            var pending =
                    new TransactionTemplate(transactions)
                            .execute(
                                    transaction -> {
                                        try {
                                            mvc.perform(endShift).andExpect(status().isNoContent());
                                            // 提交请求与尚未提交的交班事务同时存在，须在交班完成后取最新资格。
                                            var attempt =
                                                    worker.submit(
                                                            () -> {
                                                                started.countDown();
                                                                return mvc.perform(submit)
                                                                        .andReturn()
                                                                        .getResponse()
                                                                        .getStatus();
                                                            });
                                            assertThat(started.await(10, TimeUnit.SECONDS))
                                                    .isTrue();
                                            return attempt;
                                        } catch (Exception e) {
                                            throw new IllegalStateException(e);
                                        }
                                    });
            assertThat(pending.get(10, TimeUnit.SECONDS)).isEqualTo(403);
        } finally {
            worker.shutdownNow();
        }
    }

    @Test
    void onlyOneConcurrentPlatformTeamUpdateCommits() throws Exception {
        var secondAdmin = session("test-tenant", "assignment-admin", "ADMIN");
        session("test-tenant", "assignment-first", "OPERATIONS");
        session("test-tenant", "assignment-second", "OPERATIONS");
        String team = "/api/admin/users/platform-assignments/RETAIL/JD";
        int version =
                jdbc.queryForObject(
                        "SELECT version FROM platform_team WHERE tenant_key='test-tenant' AND perspective='RETAIL' AND platform_code='JD'",
                        Integer.class);
        var start = new CountDownLatch(1);
        var executor = Executors.newFixedThreadPool(2);
        try {
            var attempts = new java.util.ArrayList<java.util.concurrent.Future<Integer>>();
            for (var entry :
                    java.util.Map.of("assignment-first", admin, "assignment-second", secondAdmin)
                            .entrySet()) {
                var body = json.createObjectNode().put("expectedVersion", version);
                body.putArray("members")
                        .addObject()
                        .put("userId", accountId(entry.getKey()))
                        .put("memberKind", "SUBMITTER");
                attempts.add(
                        executor.submit(
                                () -> {
                                    start.await();
                                    return mvc.perform(
                                                    policyRequest(put(team), entry.getValue())
                                                            .content(body.toString()))
                                            .andReturn()
                                            .getResponse()
                                            .getStatus();
                                }));
            }
            start.countDown();
            assertThat(
                            List.of(
                                    attempts.get(0).get(10, TimeUnit.SECONDS),
                                    attempts.get(1).get(10, TimeUnit.SECONDS)))
                    .containsExactlyInAnyOrder(204, 409);
            assertThat(
                            jdbc.queryForObject(
                                    "SELECT COUNT(*) FROM user_platform_assignment WHERE tenant_key='test-tenant' AND perspective='RETAIL' AND platform_code='JD' AND member_kind='SUBMITTER'",
                                    Integer.class))
                    .isEqualTo(1);
        } finally {
            executor.shutdownNow();
        }
    }

    @Test
    void applicantConfirmsPlatformHistoryAcrossOwnersWithinTheSameChannel() throws Exception {
        var good = putOnSale(importedGoodForEditing());
        var owner = session("test-tenant", "platform-owner", "OPERATIONS");
        assignPlatforms("platform-owner", "RETAIL:JD", "RETAIL:PDD", "BILLION:PDD");
        var colleague = session("test-tenant", "platform-colleague", "OPERATIONS");
        var form = attachmentPolicyForm(good, UUID.randomUUID().toString());
        form.remove("attachmentInfo");
        form.put("startTime", "2020-01-01T00:00:00+08:00");
        form.put("endTime", "2099-11-30T18:00:00+08:00");
        form.put("perspective", "RETAIL")
                .put("verifyType", "SALES")
                .put("estimated", false)
                .put("contentScene", false);
        form.putArray("sceneTypes").add("NATIONAL_SUB");
        form.putArray("selectedPlatforms").add("JD");
        var card = (ObjectNode) form.path("goodsForm").path("cards").get(0);
        var assignments = card.putArray("platformAssignments");
        assignments.addObject().put("platformCode", "JD").put("planKey", "fixed");
        String ownId = createPolicy(owner, form.toString()).path("id").asText();
        String approve = "{\"recordVersion\":2,\"submissionVersion\":1,\"decision\":\"APPROVE\"}";
        mvc.perform(confirmedSubmission("/api/policies/" + ownId, owner, 1))
                .andExpect(status().isOk());
        mvc.perform(
                        policyRequest(post("/api/admin/policies/" + ownId + "/review"), admin)
                                .content(approve))
                .andExpect(status().isOk());

        // 百亿与零售分别确定同一商品的适用范围。
        String billionId =
                coveragePolicy(
                        owner, good, "2020-01-01", "2099-12-31", "2020-01-01 09:00:00", false);
        mvc.perform(
                        policyRequest(post("/api/admin/policies/" + billionId + "/review"), admin)
                                .content(approve))
                .andExpect(status().isOk());
        var billionDraft = attachmentPolicyForm(good, UUID.randomUUID().toString());
        billionDraft.remove("attachmentInfo");
        String billionDraftId = createPolicy(owner, billionDraft.toString()).path("id").asText();
        mvc.perform(
                        get("/api/policies/" + billionDraftId + "/submission-preview")
                                .session(owner)
                                .param("recordVersion", "1"))
                .andExpect(status().isOk())
                .andExpect(
                        jsonPath("$.applicability.scopes[0].policies[1].policyId")
                                .value(billionId));

        form.withArray("selectedPlatforms").add("PDD");
        assignments.addObject().put("platformCode", "PDD").put("planKey", "fixed");
        ((ObjectNode) card.path("subsidyPlans").get(0)).put("fixedAmount", "85.00");
        assignPlatforms("platform-colleague", "RETAIL:JD", "RETAIL:PDD");
        String colleagueId = createPolicy(colleague, form.toString()).path("id").asText();
        mvc.perform(confirmedSubmission("/api/policies/" + colleagueId, colleague, 1))
                .andExpect(status().isOk());
        assignPlatforms("platform-owner", "RETAIL:JD", "RETAIL:PDD");
        String path = "/api/policies/" + createPolicy(owner, form.toString()).path("id").asText();
        var confirmedBeforeApproval = confirmedSubmission(path, owner, 1);
        mvc.perform(reviewRound(colleagueId, 2, 1, "APPROVE")).andExpect(status().isOk());

        // 两个平台都包含接手前获批的同渠道记录，京东另含本人的较早申请。
        presetReviewers();
        var result =
                mvc.perform(
                                get(path + "/submission-preview")
                                        .session(owner)
                                        .param("recordVersion", "1"))
                        .andExpect(status().isOk())
                        .andReturn();
        var applicability =
                json.readTree(result.getResponse().getContentAsByteArray()).path("applicability");
        assertThat(applicability.path("canDirectSubmit").asBoolean()).isFalse();
        assertThat(applicability.path("dateBasis").asText()).isEqualTo("SNAPSHOT_DATES");
        assertThat(applicability.path("scopes").size()).isEqualTo(2);
        for (var scope : applicability.path("scopes")) {
            assertThat(scope.path("policies").findValuesAsText("policyId"))
                    .contains(colleagueId)
                    .doesNotContain(billionId);
            assertThat(scope.path("segments").get(0).path("action").asText())
                    .isEqualTo("SELECT_RETAIL_POLICIES");
            assertThat(scope.has("applicantName")).isFalse();
        }
        assertThat(applicability.toString())
                .doesNotContain("attachmentInfo", "specialRemark", "applicantId", "applicantName");
        for (var scope : applicability.path("scopes")) {
            var ids = scope.path("policies").findValuesAsText("policyId");
            if ("JD".equals(scope.path("scope").path("platformCode").asText())) {
                assertThat(ids).contains(ownId);
            } else {
                assertThat(ids).doesNotContain(ownId);
            }
        }
        mvc.perform(
                        get("/api/admin/policies/effective")
                                .session(admin)
                                .param("perspective", "RETAIL")
                                .param("platformCode", "JD")
                                .param("goodsId", good.path("id").asText()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.policies[*].winner.id").value(contains(colleagueId)));
        // 移交前后负责人的政策均参与整单确认。原标识不能确认新增的平台组合。
        mvc.perform(confirmedBeforeApproval)
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("POLICY_COVERAGE_CHANGED"));
        mvc.perform(confirmedSubmission(path, owner, 1))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("PENDING"));
    }

    @Test
    void appliesApprovedRoundsAtTheirOwnStartAndThroughTheLastSecond() throws Exception {
        var good = putOnSale(importedGoodForEditing());
        var owner = session("test-tenant", "coverage-owner", "OPERATIONS");
        assignPlatforms("coverage-owner", "BILLION:PDD", "BILLION:TAOBAO");
        var outside = session("other-tenant", "coverage-external", "ADMIN");
        String base = "/api/admin/policies";
        var older =
                coveragePolicy(
                        owner, good, "2099-01-02", "2099-01-05", "2020-01-01 09:00:00", true);
        var later =
                coveragePolicy(
                        owner, good, "2099-01-06", "2099-01-07", "2020-01-02 09:00:00", false);
        String goodsId = good.path("id").asText();
        String approve = "{\"recordVersion\":2,\"submissionVersion\":1,\"decision\":\"APPROVE\"}";
        mvc.perform(get(base).session(owner)).andExpect(status().isForbidden());
        mvc.perform(get(base).session(outside)).andExpect(status().isForbidden());
        mvc.perform(
                        get(base)
                                .session(admin)
                                .param("status", "PENDING")
                                .param("submittedFrom", "2020-01-01"))
                .andExpect(jsonPath("$.total").value(2))
                .andExpect(jsonPath("$.items[0].id").value(later));
        mvc.perform(policyRequest(post(base + "/" + older + "/review"), admin).content(approve))
                .andExpect(status().isOk());
        mvc.perform(
                        get(base + "/" + later + "/override-preview")
                                .session(admin)
                                .param("recordVersion", "2")
                                .param("submissionVersion", "1"))
                .andExpect(jsonPath("$.applicability.canDirectSubmit").value(true))
                .andExpect(jsonPath("$.requiresResubmission").value(false));
        mvc.perform(policyRequest(post(base + "/" + later + "/review"), admin).content(approve))
                .andExpect(status().isOk());
        mvc.perform(policyRequest(post(base + "/" + later + "/review"), admin).content(approve))
                .andExpect(status().isConflict());
        mvc.perform(effectiveRequest(goodsId, "PDD", "2099-01-02T08:59:59+08:00"))
                .andExpect(jsonPath("$.policies").isEmpty());
        mvc.perform(effectiveRequest(goodsId, "TAOBAO", "2099-01-05T18:00:00+08:00"))
                .andExpect(jsonPath("$.policies[*].winner.id").value(contains(older)));
        mvc.perform(effectiveRequest(goodsId, "TAOBAO", "2099-01-05T18:00:01+08:00"))
                .andExpect(jsonPath("$.policies").isEmpty());
        mvc.perform(effectiveRequest(goodsId, "PDD", "2099-01-06T00:00:00+08:00"))
                .andExpect(jsonPath("$.policies").isEmpty());
        mvc.perform(effectiveRequest(goodsId, "PDD", "2099-01-06T09:00:00+08:00"))
                .andExpect(jsonPath("$.policies[*].winner.id").value(contains(later)));
        mvc.perform(effectiveRequest(goodsId, "PDD", "2099-01-08T00:00:00+08:00"))
                .andExpect(jsonPath("$.policies").isEmpty());
    }

    @Test
    void concurrentApprovalsRecheckTheSameGoodsAndPreserveBothRounds() throws Exception {
        var black = putOnSale(importedGoodForEditing());
        jdbc.update("INSERT INTO color_dict (color_name) VALUES ('白色')");
        var product = (ObjectNode) editBody(black).path("product");
        product.put("name", "Find X8 白色 16+512").put("policyName", "Find X8 16+512");
        product.put(
                "colorId",
                jdbc.queryForObject(
                        "SELECT id FROM color_dict WHERE color_name='白色'", String.class));
        var white =
                json.readTree(
                        mvc.perform(mutation(GOODS).content(product.toString()))
                                .andExpect(status().isCreated())
                                .andReturn()
                                .getResponse()
                                .getContentAsByteArray());
        presetReviewers();
        var owner = session("test-tenant", "decision-race", "OPERATIONS");
        assignPlatforms("decision-race", "BILLION:PDD");
        var ids = new ArrayList<String>();
        for (int i = 0; i < 2; i++) {
            var form = attachmentPolicyForm(black, UUID.randomUUID().toString());
            form.remove("attachmentInfo");
            ((ObjectNode) form.at("/goodsForm/cards/0")).put("cardType", "SPECIFIED");
            form.put("startTime", "2099-03-01T00:00:00+08:00")
                    .put("endTime", "2099-03-31T09:00:00+08:00");
            var id = createPolicy(owner, form.toString()).path("id").asText();
            ids.add(id);
            mvc.perform(
                            policyRequest(post("/api/policies/" + id + "/submit"), owner)
                                    .content("{\"recordVersion\":1}"))
                    .andExpect(status().isOk());
        }
        var start = new CountDownLatch(1);
        var pool = Executors.newFixedThreadPool(2);
        var responses = new ArrayList<java.util.concurrent.Future<Integer>>();
        try {
            for (var id : ids)
                responses.add(
                        pool.submit(
                                () -> {
                                    start.await();
                                    return mvc.perform(reviewRound(id, 2, 1, "APPROVE"))
                                            .andReturn()
                                            .getResponse()
                                            .getStatus();
                                }));
            start.countDown();
            int first = responses.get(0).get(10, TimeUnit.SECONDS);
            int second = responses.get(1).get(10, TimeUnit.SECONDS);
            assertThat(List.of(first, second)).containsExactlyInAnyOrder(200, 409);
            String approved = ids.get(first == 200 ? 0 : 1);
            String pending = ids.get(first == 409 ? 0 : 1);
            String path = "/api/policies/" + pending;
            mvc.perform(reviewRound(pending, 2, 1, "APPROVE"))
                    .andExpect(status().isConflict())
                    .andExpect(jsonPath("$.code").value("POLICY_RECONFIRM_REQUIRED"));
            mvc.perform(
                            get("/api/admin/policies/" + pending + "/override-preview")
                                    .session(admin)
                                    .param("recordVersion", "2")
                                    .param("submissionVersion", "1"))
                    .andExpect(jsonPath("$.nextAction").value("REJECT_FOR_RESUBMISSION"))
                    .andExpect(jsonPath("$.consent.decisions").isEmpty())
                    .andExpect(jsonPath("$.applicability.scopes[0].policies.length()").value(2));
            mvc.perform(reviewRound(pending, 2, 1, "REJECT"))
                    .andExpect(jsonPath("$.status").value("REJECTED"));
            var preview =
                    json.readTree(
                            mvc.perform(
                                            get(path + "/submission-preview")
                                                    .session(owner)
                                                    .param("recordVersion", "3"))
                                    .andExpect(status().isOk())
                                    .andReturn()
                                    .getResponse()
                                    .getContentAsByteArray());
            var body =
                    json.createObjectNode()
                            .put("recordVersion", 3)
                            .put("confirmationToken", preview.path("confirmationToken").asText());
            mvc.perform(policyRequest(post(path + "/submit"), owner).content(body.toString()))
                    .andExpect(status().isConflict())
                    .andExpect(jsonPath("$.code").value("POLICY_CONFIRMATION_REQUIRED"));
            var scope = preview.path("applicability").path("scopes").get(0);
            var decision =
                    body.putArray("decisions")
                            .addObject()
                            .put("through", scope.path("segments").get(0).path("through").asText());
            decision.set("scope", scope.path("scope"));
            decision.put("choice", "SELECT")
                    .putArray("selectedPolicyIds")
                    .add(Long.parseLong(approved));
            mvc.perform(policyRequest(post(path + "/submit"), owner).content(body.toString()))
                    .andExpect(status().isBadRequest())
                    .andExpect(jsonPath("$.code").value("INVALID_REQUEST"));
            decision.remove("selectedPolicyIds");
            decision.put("choice", "CHOOSE_ONE").put("policyId", Long.parseLong(approved));
            mvc.perform(policyRequest(post(path + "/submit"), owner).content(body.toString()))
                    .andExpect(status().isBadRequest())
                    .andExpect(jsonPath("$.code").value("INVALID_REQUEST"));
            decision.put("policyId", approved);
            var numericScope = (ObjectNode) scope.path("scope").deepCopy();
            numericScope.put("goodsId", numericScope.path("goodsId").asLong());
            decision.set("scope", numericScope);
            mvc.perform(policyRequest(post(path + "/submit"), owner).content(body.toString()))
                    .andExpect(status().isBadRequest())
                    .andExpect(jsonPath("$.code").value("INVALID_REQUEST"));
            decision.set("scope", scope.path("scope"));
            decision.remove("policyId");
            decision.put("choice", "RETURN_TO_EDIT");
            mvc.perform(policyRequest(post(path + "/submit"), owner).content(body.toString()))
                    .andExpect(status().isConflict())
                    .andExpect(jsonPath("$.code").value("POLICY_RETURN_TO_EDIT"));
            decision.put("choice", "CHOOSE_ONE").put("policyId", "999999999");
            mvc.perform(policyRequest(post(path + "/submit"), owner).content(body.toString()))
                    .andExpect(status().isConflict())
                    .andExpect(jsonPath("$.code").value("POLICY_CONFIRMATION_REQUIRED"));
            decision.put("policyId", approved);
            mvc.perform(policyRequest(post(path + "/submit"), owner).content(body.toString()))
                    .andExpect(status().isOk())
                    .andExpect(jsonPath("$.submissionVersion").value(2));
            mvc.perform(reviewRound(pending, 4, 2, "APPROVE")).andExpect(status().isOk());
            var audits =
                    jdbc.queryForList(
                            "SELECT snapshot_data FROM policy_audit_log WHERE policy_id=? ORDER BY version",
                            String.class,
                            pending);
            assertThat(audits).hasSize(2);
            assertThat(json.readTree(audits.get(0)).path("consent").path("decisions").size())
                    .isZero();
            assertThat(
                            json.readTree(audits.get(1))
                                    .path("consent")
                                    .path("decisions")
                                    .get(0)
                                    .path("selectedPolicyIds")
                                    .get(0)
                                    .asText())
                    .isEqualTo(approved);
            mvc.perform(
                            effectiveRequest(
                                    black.path("id").asText(), "PDD", "2099-03-15T09:00:00+08:00"))
                    .andExpect(jsonPath("$.policies[*].winner.id").value(contains(approved)));
            mvc.perform(
                            effectiveRequest(
                                    white.path("id").asText(), "PDD", "2099-03-15T09:00:00+08:00"))
                    .andExpect(jsonPath("$.policies").isEmpty());

            var extra = attachmentPolicyForm(black, UUID.randomUUID().toString());
            extra.remove("attachmentInfo");
            ((ObjectNode) extra.at("/goodsForm/cards/0")).put("cardType", "SPECIFIED");
            extra.put("startTime", "2099-03-10T00:00:00+08:00")
                    .put("endTime", "2099-03-20T00:00:00+08:00");
            String third = createPolicy(owner, extra.toString()).path("id").asText();
            mvc.perform(confirmedSubmission("/api/policies/" + third, owner, 1))
                    .andExpect(status().isOk())
                    .andExpect(jsonPath("$.reviewStage").value("PRODUCT_REVIEW"));
            approveProduct(third, 2, 1);
            mvc.perform(reviewRound(third, 3, 1, "APPROVE")).andExpect(status().isOk());
            mvc.perform(
                            effectiveRequest(
                                    black.path("id").asText(), "PDD", "2099-03-20T00:00:00+08:00"))
                    .andExpect(
                            jsonPath("$.policies[*].winner.id").value(contains(third, approved)));
            mvc.perform(
                            effectiveRequest(
                                    black.path("id").asText(), "PDD", "2099-03-20T00:00:01+08:00"))
                    .andExpect(jsonPath("$.policies[*].winner.id").value(contains(approved)));
        } finally {
            pool.shutdownNow();
        }
    }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void retailSelectionsAreSavedPerPeriodAndRestoredAfterEachOverlap(boolean noScenes)
            throws Exception {
        var good = putOnSale(importedGoodForEditing());
        var owner = session("test-tenant", "retail-segments", "OPERATIONS");
        assignPlatforms("retail-segments", "RETAIL:PDD");
        var form = attachmentPolicyForm(good, UUID.randomUUID().toString());
        form.remove("attachmentInfo");
        form.put("perspective", "RETAIL")
                .put("estimated", false)
                .put("contentScene", false)
                .put("verifyType", "SALES");
        var firstScenes = form.putArray("sceneTypes");
        if (!noScenes) firstScenes.add("NATIONAL_SUB").add("LOCAL_SUB");
        var ids = new ArrayList<String>();
        for (var dates : List.of(List.of("01", "30"), List.of("10", "20"), List.of("15", "25"))) {
            form.put("startTime", "2099-06-" + dates.get(0) + "T00:00:00+08:00")
                    .put("endTime", "2099-06-" + dates.get(1) + "T11:00:00+08:00");
            if (!ids.isEmpty()) form.putArray("sceneTypes").add("NATIONAL_SUB");
            if (ids.size() == 2) form.putArray("sceneTypes").add("SELF_SUB");
            var id = createPolicy(owner, form.toString()).path("id").asText();
            var request =
                    confirmedSubmission(
                            "/api/policies/" + id,
                            owner,
                            1,
                            (segment, row) -> {
                                if (ids.size() != 2) return;
                                var selected = row.putArray("selectedPolicyIds");
                                if (segment.path("through").asText().startsWith("2099-06-20")) {
                                    ids.forEach(selected::add);
                                } else selected.add(id);
                            });
            mvc.perform(request).andExpect(status().isOk());
            if (!ids.isEmpty()) approveProduct(id, 2, 1);
            mvc.perform(reviewRound(id, ids.isEmpty() ? 2 : 3, 1, "APPROVE"))
                    .andExpect(status().isOk());
            ids.add(id);
        }
        var expected =
                java.util.Map.of(
                        "01",
                        List.of(ids.get(0)),
                        "10",
                        List.of(ids.get(0), ids.get(1)),
                        "20",
                        List.of(ids.get(0), ids.get(1)),
                        "21",
                        List.of(ids.get(2)),
                        "26",
                        List.of(ids.get(0)));
        // 只查首日也展示这张原单完整期间的选择，后面两份获批单作对照。
        var track =
                json.readTree(
                                mvc.perform(
                                                timelineRequest(good, "2099-06-01", "2099-06-01")
                                                        .param("platformCode", "PDD")
                                                        .session(admin))
                                        .andExpect(status().isOk())
                                        .andReturn()
                                        .getResponse()
                                        .getContentAsByteArray())
                        .at("/tracks/0");
        var policyIds = new java.util.HashMap<String, String>();
        track.path("policies")
                .forEach(
                        p ->
                                policyIds.put(
                                        p.path("auditLogId").asText(),
                                        p.path("policyId").asText()));
        assertThat(track.path("segments").size()).isZero();
        for (var day : expected.entrySet()) {
            String at = "2099-06-" + day.getKey() + "T11:00:00+08:00";
            var plan =
                    java.util.stream.StreamSupport.stream(
                                    track.path("plannedSegments").spliterator(), false)
                            .filter(
                                    s ->
                                            s.path("startAt").asText().compareTo(at) <= 0
                                                    && s.path("endAt").asText().compareTo(at) > 0)
                            .findFirst()
                            .orElseThrow();
            var planned = new ArrayList<String>();
            plan.path("adoptedAuditLogIds").forEach(a -> planned.add(policyIds.get(a.asText())));
            assertThat(planned).containsExactlyInAnyOrderElementsOf(day.getValue());
            if ("20".equals(day.getKey())) {
                assertThat(plan.path("excludedAuditLogIds").size()).isOne();
                assertThat(policyIds.get(plan.path("excludedAuditLogIds").get(0).asText()))
                        .isEqualTo(ids.get(2));
            }
            var result =
                    mvc.perform(
                                    get("/api/admin/policies/effective")
                                            .session(admin)
                                            .param("perspective", "RETAIL")
                                            .param("goodsId", good.path("id").asText())
                                            .param("platformCode", "PDD")
                                            .param("at", at))
                            .andExpect(status().isOk())
                            .andReturn();
            var policies =
                    json.readTree(result.getResponse().getContentAsByteArray()).path("policies");
            var actual = new ArrayList<String>();
            policies.forEach(p -> actual.add(p.path("winner").path("id").asText()));
            assertThat(actual).containsExactlyInAnyOrderElementsOf(day.getValue());
        }
    }

    @Test
    void modelSummaryAndTimelineReadApprovedSnapshotsForAdminsIncludingOffSaleGoods()
            throws Exception {
        var good = putOnSale(importedGoodForEditing());
        var owner = session("test-tenant", "timeline-owner", "OPERATIONS");
        assignPlatforms("timeline-owner", "BILLION:PDD");
        var id =
                coveragePolicy(
                        owner, good, "2020-01-01", "2099-12-31", "2020-01-02 08:00:00", false);
        mvc.perform(timelineRequest(good, "2020-01-01", "2099-12-31").session(admin))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.configurationGoodsCount").value(1))
                .andExpect(
                        jsonPath("$.configurationGoods[0].goodsId").value(good.path("id").asText()))
                .andExpect(
                        jsonPath("$.configurationGoods[0].goodsName")
                                .value(good.path("goodsName").asText()))
                .andExpect(
                        jsonPath("$.configurationGoods[0].colorName")
                                .value(good.path("colorName").asText()))
                .andExpect(jsonPath("$.tracks").isEmpty());
        mvc.perform(reviewRound(id, 2, 1, "APPROVE")).andExpect(status().isOk());
        jdbc.update("UPDATE goods SET status=4 WHERE id=?", good.path("id").asLong());
        mvc.perform(get(GOODS + "/summary").session(admin))
                .andExpect(jsonPath("$.modelConfigurations").doesNotExist());
        mvc.perform(
                        get(GOODS + "/summary")
                                .session(admin)
                                .param("includeModelConfigurations", "true"))
                .andExpect(jsonPath("$.modelConfigurations.length()").value(1))
                .andExpect(
                        jsonPath("$.modelConfigurations[0].spuId")
                                .value(good.path("spuId").asText()))
                .andExpect(
                        jsonPath("$.modelConfigurations[0].ram").value(good.path("ram").asText()))
                .andExpect(
                        jsonPath("$.modelConfigurations[0].rom").value(good.path("rom").asText()));
        var history =
                json.readTree(
                        mvc.perform(
                                        timelineRequest(good, "2020-01-01", "2099-12-31")
                                                .session(admin))
                                .andExpect(status().isOk())
                                .andExpect(jsonPath("$.tracks.length()").value(1))
                                .andExpect(jsonPath("$.tracks[0].perspective").value("BILLION"))
                                .andExpect(jsonPath("$.configurationGoodsCount").value(1))
                                .andExpect(
                                        jsonPath("$.configurationGoods[0].goodsId")
                                                .value(good.path("id").asText()))
                                .andExpect(jsonPath("$.tracks[0].policies[0].policyId").value(id))
                                .andExpect(
                                        jsonPath(
                                                        "$.tracks[0].policies[0].selections[0].subsidy.fixedAmount")
                                                .value("0.10"))
                                .andReturn()
                                .getResponse()
                                .getContentAsByteArray());
        var track = history.path("tracks").get(0);
        var auditId = track.path("policies").get(0).path("auditLogId").asText();
        var planned = track.path("plannedSegments").get(0);
        assertThat(Instant.parse(planned.path("startAt").asText()))
                .isEqualTo(Instant.parse(history.path("asOf").asText()).plusSeconds(1));
        assertThat(planned.path("adoptedAuditLogIds").get(0).asText()).isEqualTo(auditId);
        var actual = track.path("segments");
        assertThat(actual.size()).isOne();
        assertThat(actual.get(0).path("startAt").asText()).isEqualTo("2020-01-01T09:00:00+08:00");
        assertThat(actual.get(0).path("endAt").isNull()).isTrue();
        assertThat(actual.get(0).path("adoptedAuditLogIds").get(0).asText()).isEqualTo(auditId);
        assertThat(actual.get(0).path("excludedAuditLogIds").size()).isZero();
        mvc.perform(
                        effectiveRequest(
                                good.path("id").asText(), "PDD", history.path("asOf").asText()))
                .andExpect(jsonPath("$.policies[0].winner.auditLogId").value(auditId));
        mvc.perform(
                        timelineRequest(good, "2020-01-01", "2099-12-31")
                                .session(admin)
                                .param("platformCode", "JD"))
                .andExpect(jsonPath("$.tracks").isEmpty());
        mvc.perform(timelineRequest(good, "2099-12-01", "2099-12-31").session(admin))
                .andExpect(jsonPath("$.tracks[0].policies[0].policyId").value(id))
                .andExpect(jsonPath("$.tracks[0].segments").isEmpty());
        mvc.perform(timelineRequest(good, "2026-02-28", "2026-01-01").session(admin))
                .andExpect(status().isBadRequest());
        mvc.perform(timelineRequest(good, "2026-02-30", "2026-03-01").session(admin))
                .andExpect(status().isBadRequest());
        mvc.perform(
                        timelineRequest(good, "2026-01-01", "2026-01-01")
                                .session(admin)
                                .param("platformCode", "OTHER"))
                .andExpect(status().isBadRequest());
        mvc.perform(timelineRequest(good, "2020-01-01", "2099-12-31").session(owner))
                .andExpect(status().isForbidden());
        mvc.perform(
                        timelineRequest(good, "2020-01-01", "2099-12-31")
                                .session(session("other-tenant", "timeline-external", "ADMIN")))
                .andExpect(status().isForbidden());
        mvc.perform(timelineRequest(good, "2020-01-01", "2099-12-31"))
                .andExpect(status().isUnauthorized());
        jdbc.update("UPDATE policy_apply SET is_deleted=1 WHERE id=?", id);
        mvc.perform(timelineRequest(good, "2020-01-01", "2099-12-31").session(admin))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.tracks").isEmpty());
    }

    @Test
    void applicantTimelineFollowsCurrentChannelAssignmentsAcrossAuthorsAndMultiPlatformPolicies()
            throws Exception {
        var good = putOnSale(importedGoodForEditing());
        // 百亿整组提交后新增同配置商品，零售使用指定卡仅申报原商品。
        jdbc.update("INSERT INTO color_dict (color_name) VALUES ('白色')");
        var sibling = (ObjectNode) editBody(good).path("product");
        sibling.put("name", "Find X8 白色 16+512").put("policyName", "Find X8 16+512");
        sibling.put(
                "colorId",
                jdbc.queryForObject(
                        "SELECT id FROM color_dict WHERE color_name='白色'", String.class));
        var author = session("test-tenant", "timeline-author", "OPERATIONS");
        var viewer = session("test-tenant", "timeline-reader", "OPERATIONS");
        assignPlatforms("timeline-author", "RETAIL:PDD", "RETAIL:TAOBAO", "BILLION:PDD");
        var billionId =
                coveragePolicy(
                        author, good, "2020-01-01", "2099-12-31", "2020-01-01 08:00:00", false);
        mvc.perform(reviewRound(billionId, 2, 1, "APPROVE")).andExpect(status().isOk());

        mvc.perform(mutation(GOODS).content(sibling.toString())).andExpect(status().isCreated());
        var form = attachmentPolicyForm(good, "unused");
        form.remove("attachmentInfo");
        form.put("perspective", "RETAIL")
                .put("estimated", false)
                .put("contentScene", false)
                .put("verifyType", "SALES");
        form.put("startTime", "2020-01-01T09:00:00+08:00");
        form.putArray("sceneTypes").add("NATIONAL_SUB");
        form.withArray("selectedPlatforms").add("TAOBAO");
        var card = (ObjectNode) form.at("/goodsForm/cards/0");
        card.put("cardType", "SPECIFIED");
        card.withArray("subsidyPlans")
                .addObject()
                .put("key", "taobao")
                .put("subsidyMode", "FIXED")
                .put("fixedAmount", "88.88");
        card.withArray("platformAssignments")
                .addObject()
                .put("platformCode", "TAOBAO")
                .put("planKey", "taobao");
        var retailId = createPolicy(author, form.toString()).path("id").asText();
        mvc.perform(confirmedSubmission("/api/policies/" + retailId, author, 1))
                .andExpect(status().isOk());
        mvc.perform(reviewRound(retailId, 2, 1, "APPROVE")).andExpect(status().isOk());

        assignPlatforms("timeline-reader", "RETAIL:PDD");
        var history =
                json.readTree(
                        mvc.perform(applicantTimelineRequest(good).session(viewer))
                                .andExpect(status().isOk())
                                .andExpect(jsonPath("$.tracks.length()").value(1))
                                .andExpect(jsonPath("$.tracks[0].perspective").value("RETAIL"))
                                .andExpect(jsonPath("$.tracks[0].platformCode").value("PDD"))
                                .andExpect(jsonPath("$.configurationGoodsCount").value(2))
                                .andExpect(
                                        jsonPath("$.configurationGoods[*].colorName")
                                                .value(
                                                        contains(
                                                                good.path("colorName").asText(),
                                                                "白色")))
                                .andExpect(
                                        jsonPath("$.tracks[0].goodsIds")
                                                .value(contains(good.path("id").asText())))
                                .andExpect(
                                        jsonPath("$.tracks[0].policies[*].policyId")
                                                .value(contains(retailId)))
                                .andExpect(
                                        jsonPath(
                                                        "$.tracks[0].policies[0].selections[*].subsidy.fixedAmount")
                                                .value(contains("0.10")))
                                .andReturn()
                                .getResponse()
                                .getContentAsByteArray());
        var track = history.at("/tracks/0");
        var auditId = track.at("/policies/0/auditLogId").asText();
        for (String period : List.of("segments", "plannedSegments")) {
            var adopted = new ArrayList<String>();
            for (var segment : track.path(period)) {
                segment.path("adoptedAuditLogIds").forEach(id -> adopted.add(id.asText()));
                segment.path("excludedAuditLogIds")
                        .forEach(id -> assertThat(id.asText()).isEqualTo(auditId));
            }
            assertThat(adopted).containsOnly(auditId);
        }
        mvc.perform(applicantTimelineRequest(good).session(viewer).param("platformCode", "PDD"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.tracks[*].perspective").value(contains("RETAIL")));
        mvc.perform(
                        applicantTimelineRequest(good)
                                .session(viewer)
                                .param("platformCode", "PDD")
                                .param("perspective", "BILLION"))
                .andExpect(status().isForbidden());
        mvc.perform(applicantTimelineRequest(good).session(viewer).param("platformCode", "TAOBAO"))
                .andExpect(status().isForbidden());
        mvc.perform(timelineRequest(good, "2020-01-01", "2099-12-31").session(admin))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.tracks.length()").value(3));

        // 同一登录会话先增加同名平台的另一个渠道，再逐项移回原负责人。
        assignPlatforms("timeline-reader", "BILLION:PDD");
        mvc.perform(applicantTimelineRequest(good).session(viewer).param("platformCode", "PDD"))
                .andExpect(jsonPath("$.tracks.length()").value(2));
        mvc.perform(
                        applicantTimelineRequest(good)
                                .session(viewer)
                                .param("platformCode", "PDD")
                                .param("perspective", "BILLION"))
                .andExpect(jsonPath("$.tracks[*].policies[*].policyId").value(contains(billionId)));
        assignPlatforms("timeline-author", "RETAIL:PDD");
        mvc.perform(applicantTimelineRequest(good).session(viewer))
                .andExpect(jsonPath("$.tracks[*].perspective").value(contains("BILLION")));
        assignPlatforms("timeline-author", "BILLION:PDD");
        mvc.perform(applicantTimelineRequest(good).session(viewer))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.configurationGoodsCount").value(0))
                .andExpect(jsonPath("$.configurationGoods").isArray())
                .andExpect(jsonPath("$.configurationGoods").isEmpty())
                .andExpect(jsonPath("$.tracks").isEmpty());
        mvc.perform(applicantTimelineRequest(good).session(viewer).param("platformCode", "PDD"))
                .andExpect(status().isForbidden());
    }

    @Test
    void applicantSubsidyReadsRequireAnActiveApplicantAndIncludeOffSaleConfigurations()
            throws Exception {
        var good = importedGoodForEditing();
        var viewer = session("test-tenant", "timeline-catalogue", "OPERATIONS");
        assignPlatforms("timeline-catalogue", "RETAIL:JD");
        jdbc.update("UPDATE goods SET status=4 WHERE id=?", good.path("id").asLong());
        String options = "/api/catalog/subsidy-options";
        mvc.perform(get(options).session(viewer))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.configurations[0].spuId").value(good.path("spuId").asText()))
                .andExpect(jsonPath("$.configurations[0].ram").value(good.path("ram").asText()))
                .andExpect(jsonPath("$.configurations[0].rom").value(good.path("rom").asText()));
        mvc.perform(get("/api/catalog/options").session(viewer))
                .andExpect(jsonPath("$.configurations").isEmpty());
        var external = session("other-tenant", "timeline-catalogue-external", "OPERATIONS");
        var productOnly = session("test-tenant", "timeline-product-only", "PRODUCT_OPS");
        mvc.perform(get(options).session(admin)).andExpect(status().isOk());
        for (var request : List.of(get(options), applicantTimelineRequest(good))) {
            mvc.perform(request).andExpect(status().isUnauthorized());
            mvc.perform(request.session(productOnly)).andExpect(status().isForbidden());
            mvc.perform(request.session(external)).andExpect(status().isForbidden());
        }
        jdbc.update("UPDATE user_info SET is_deleted=1 WHERE open_id='timeline-catalogue'");
        mvc.perform(get(options).session(viewer)).andExpect(status().isForbidden());
        mvc.perform(applicantTimelineRequest(good).session(viewer))
                .andExpect(status().isForbidden());
    }

    @Test
    void approvedFuturePolicyAppearsInFutureAndMixedQueriesWithoutAdoptionHistory()
            throws Exception {
        var good = putOnSale(importedGoodForEditing());
        var owner = session("test-tenant", "scheduled-owner", "OPERATIONS");
        assignPlatforms("scheduled-owner", "BILLION:PDD");
        var today = LocalDate.now(java.time.ZoneId.of("Asia/Shanghai"));
        var month = today.plusMonths(1).withDayOfMonth(1);
        var form = attachmentPolicyForm(good, "unused");
        form.remove("attachmentInfo");
        form.put("startTime", month.plusDays(1) + "T00:00:00+08:00")
                .put("endTime", month.plusDays(4) + "T00:00:00+08:00");
        var plan = (ObjectNode) form.at("/goodsForm/cards/0/subsidyPlans/0");
        plan.put("fixedAmount", "100.00");
        var id = createPolicy(owner, form.toString()).path("id").asText();
        mvc.perform(confirmedSubmission("/api/policies/" + id, owner, 1))
                .andExpect(status().isOk());
        var end = month.plusDays(23).toString();
        mvc.perform(timelineRequest(good, month.toString(), end).session(admin))
                .andExpect(jsonPath("$.tracks").isEmpty());
        mvc.perform(reviewRound(id, 2, 1, "APPROVE")).andExpect(status().isOk());
        for (var start :
                List.of(
                        month.toString(),
                        today.minusDays(1).toString(),
                        month.plusDays(4).toString())) {
            mvc.perform(
                            timelineRequest(good, start, end)
                                    .param("platformCode", "PDD")
                                    .session(admin))
                    .andExpect(status().isOk())
                    .andExpect(jsonPath("$.tracks.length()").value(1))
                    .andExpect(jsonPath("$.tracks[0].perspective").value("BILLION"))
                    .andExpect(jsonPath("$.tracks[0].policies[0].policyId").value(id))
                    .andExpect(jsonPath("$.tracks[0].policies[0].matchesQuery").value(true))
                    .andExpect(
                            jsonPath("$.tracks[0].policies[0].selections[0].subsidy.fixedAmount")
                                    .value("100.00"))
                    .andExpect(
                            jsonPath(
                                            "$.tracks[0].policies[0].selections[0].subsidy.maxSubsidyAmount")
                                    .doesNotHaveJsonPath())
                    .andExpect(jsonPath("$.tracks[0].segments").isEmpty())
                    .andExpect(
                            jsonPath("$.tracks[0].plannedSegments[0].startAt")
                                    .value(month.plusDays(1) + "T00:00:00+08:00"))
                    .andExpect(
                            jsonPath("$.tracks[0].plannedSegments[0].endAt")
                                    .value(month.plusDays(4) + "T00:00:01+08:00"))
                    .andExpect(
                            jsonPath("$.tracks[0].plannedSegments[0].adoptedAuditLogIds.length()")
                                    .value(1))
                    .andExpect(
                            jsonPath("$.tracks[0].plannedSegments[0].excludedAuditLogIds")
                                    .isEmpty());
        }
        mvc.perform(timelineRequest(good, month.plusDays(5).toString(), end).session(admin))
                .andExpect(jsonPath("$.tracks").isEmpty());
        mvc.perform(
                        timelineRequest(good, month.toString(), end)
                                .param("platformCode", "JD")
                                .session(admin))
                .andExpect(jsonPath("$.tracks").isEmpty());
    }

    @org.junit.jupiter.params.ParameterizedTest
    @org.junit.jupiter.params.provider.ValueSource(strings = {"RETAIL", "BILLION"})
    void approvedAdjustmentEndsTheEntirePolicyAcrossProductsAndPlatforms(String channel)
            throws Exception {
        var good = putOnSale(importedGoodForEditing());
        jdbc.update("INSERT INTO color_dict (color_name) VALUES ('浅青色')");
        var product = (ObjectNode) editBody(good).path("product");
        product.put("name", "Find X8 浅青色 16+512").put("policyName", "Find X8 16+512");
        product.put(
                "colorId",
                jdbc.queryForObject(
                        "SELECT id FROM color_dict WHERE color_name='浅青色'", String.class));
        var other =
                json.readTree(
                        mvc.perform(mutation(GOODS).content(product.toString()))
                                .andExpect(status().isCreated())
                                .andReturn()
                                .getResponse()
                                .getContentAsByteArray());
        String applicant = "cutoff-" + channel;
        var owner = session("test-tenant", applicant, "OPERATIONS");
        assignPlatforms(applicant, channel + ":PDD", channel + ":TAOBAO");
        var form = attachmentPolicyForm(good, "unused");
        form.remove("attachmentInfo");
        form.put("perspective", channel);
        if ("RETAIL".equals(channel)) {
            form.put("estimated", false).put("contentScene", false).put("verifyType", "SALES");
            form.putArray("sceneTypes").add("NATIONAL_SUB");
        }
        form.put("startTime", "2099-03-01T00:00:00+08:00")
                .put("endTime", "2099-03-30T23:59:59+08:00");
        form.withArray("selectedPlatforms").add("TAOBAO");
        var card = (ObjectNode) form.at("/goodsForm/cards/0");
        card.withArray("platformAssignments")
                .addObject()
                .put("platformCode", "TAOBAO")
                .put("planKey", "fixed");
        var targets = card.withArray("targets");
        targets.add(
                ((ObjectNode) targets.get(0)).deepCopy().put("goodsId", other.path("id").asText()));
        String prior = createPolicy(owner, form.toString()).path("id").asText();
        mvc.perform(confirmedSubmission("/api/policies/" + prior, owner, 1))
                .andExpect(status().isOk());
        mvc.perform(reviewRound(prior, 2, 1, "APPROVE")).andExpect(status().isOk());
        form.withArray("selectedPlatforms").remove(1);
        card.withArray("platformAssignments").remove(1);
        targets.remove(1);
        card.put("cardType", "SPECIFIED");
        form.put("startTime", "2099-03-04T00:00:00+08:00")
                .put("endTime", "2099-03-09T23:59:59+08:00");
        if ("RETAIL".equals(channel)) form.putArray("sceneTypes").add("LOCAL_SUB");
        String id = createPolicy(owner, form.toString()).path("id").asText();
        String path = "/api/policies/" + id;
        var initial =
                json.readTree(
                        mvc.perform(
                                        get(path + "/submission-preview")
                                                .session(owner)
                                                .param("recordVersion", "1"))
                                .andExpect(status().isOk())
                                .andReturn()
                                .getResponse()
                                .getContentAsByteArray());
        assertThat(initial.at("/applicability/adjustmentOptions").size()).isOne();
        var body = json.createObjectNode().put("recordVersion", 1);
        var change =
                body.putArray("endAdjustments")
                        .addObject()
                        .put("endTime", "2099-03-06T14:15:16+08:00")
                        .put("reason", "  ");
        change.set("target", initial.at("/applicability/adjustmentOptions/0/target"));
        mvc.perform(
                        policyRequest(post(path + "/submission-preview"), owner)
                                .content(body.toString()))
                .andExpect(status().isBadRequest());
        change.put("reason", "原活动整单结束");
        var target = (ObjectNode) change.path("target");
        for (String field : List.of("policyId", "auditLogId")) {
            change.set("target", target.deepCopy().put(field, target.path(field).asLong()));
            mvc.perform(
                            policyRequest(post(path + "/submission-preview"), owner)
                                    .content(body.toString()))
                    .andExpect(status().isBadRequest())
                    .andExpect(jsonPath("$.code").value("INVALID_REQUEST"));
        }
        change.set("target", target);
        var validGoodsId = good.path("id").asText();
        target.put("policyId", id);
        mvc.perform(
                        policyRequest(post(path + "/submission-preview"), owner)
                                .content(body.toString()))
                .andExpect(status().isConflict());
        target.put("policyId", prior);
        change.put("endTime", target.path("previousEnd").asText());
        mvc.perform(
                        policyRequest(post(path + "/submission-preview"), owner)
                                .content(body.toString()))
                .andExpect(status().isBadRequest());
        change.put("endTime", "2099-03-06T14:15:16+08:00");
        var adjusted =
                json.readTree(
                        mvc.perform(
                                        policyRequest(post(path + "/submission-preview"), owner)
                                                .content(body.toString()))
                                .andExpect(status().isOk())
                                .andReturn()
                                .getResponse()
                                .getContentAsByteArray());
        addDecisions(body, adjusted, (segment, row) -> {});
        body.put("confirmationToken", adjusted.path("confirmationToken").asText());
        mvc.perform(policyRequest(post(path + "/submit"), owner).content(body.toString()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.reviewStage").value("PURCHASE_REVIEW"));
        // 两张待审单基于相同的旧截止，批准第一张后第二张必须重提。
        String secondId = createPolicy(owner, form.toString()).path("id").asText();
        String secondPath = "/api/policies/" + secondId;
        var secondBody = json.createObjectNode().put("recordVersion", 1);
        secondBody.set("endAdjustments", body.path("endAdjustments").deepCopy());
        var secondPreview =
                json.readTree(
                        mvc.perform(
                                        policyRequest(
                                                        post(secondPath + "/submission-preview"),
                                                        owner)
                                                .content(secondBody.toString()))
                                .andExpect(status().isOk())
                                .andReturn()
                                .getResponse()
                                .getContentAsByteArray());
        secondBody.put("confirmationToken", secondPreview.path("confirmationToken").asText());
        addDecisions(secondBody, secondPreview, (segment, row) -> {});
        mvc.perform(
                        policyRequest(post(secondPath + "/submit"), owner)
                                .content(secondBody.toString()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.reviewStage").value("PURCHASE_REVIEW"));
        var at = "2099-03-06T14:15:17+08:00";
        mvc.perform(get(path).session(owner))
                .andExpect(jsonPath("$.endAdjustments[0].reason").value("原活动整单结束"));
        mvc.perform(get("/api/admin/policies/" + id).session(admin))
                .andExpect(
                        jsonPath("$.snapshot.consent.endAdjustments[0].target.previousEnd")
                                .value("2099-03-30T23:59:59+08:00"));
        assertThat(effectiveIds(channel, validGoodsId, "PDD", at)).containsExactly(prior);
        mvc.perform(reviewRound(id, 2, 1, "APPROVE")).andExpect(status().isOk());
        assertThat(effectiveIds(channel, validGoodsId, "PDD", "2099-03-06T14:15:16+08:00"))
                .contains(prior, id);
        assertThat(effectiveIds(channel, validGoodsId, "PDD", at)).containsExactly(id);
        mvc.perform(reviewRound(secondId, 2, 1, "APPROVE"))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("POLICY_RECONFIRM_REQUIRED"));
        mvc.perform(reviewRound(secondId, 2, 1, "REJECT")).andExpect(status().isOk());
        String afterOwnerEnds = "2099-03-11T00:00:00+08:00";
        assertThat(effectiveIds(channel, validGoodsId, "PDD", afterOwnerEnds)).isEmpty();
        assertThat(effectiveIds(channel, validGoodsId, "TAOBAO", afterOwnerEnds)).isEmpty();
        assertThat(effectiveIds(channel, other.path("id").asText(), "PDD", afterOwnerEnds))
                .isEmpty();
        mvc.perform(get("/api/policies/" + prior).session(owner))
                .andExpect(jsonPath("$.timeHistory.currentEnd").value("2099-03-06T14:15:16+08:00"));
        mvc.perform(get("/api/admin/policies/" + prior).session(admin))
                .andExpect(jsonPath("$.timeHistory.changes[0].reason").value("原活动整单结束"));
        var available =
                json.readTree(
                        mvc.perform(get("/api/policies/time-adjustments/options").session(owner))
                                .andExpect(status().isOk())
                                .andReturn()
                                .getResponse()
                                .getContentAsByteArray());
        var options = available.valueStream().toList();
        assertThat(options).extracting(o -> o.at("/target/policyId").asText()).contains(prior);
        var receipt =
                options.stream()
                        .filter(
                                o ->
                                        "2099-03-06T14:15:16+08:00"
                                                .equals(o.at("/target/previousEnd").asText()))
                        .findFirst()
                        .orElseThrow();
        String receiptId = receipt.at("/target/policyId").asText();
        assertThat(receiptId).isEqualTo(prior);
        assertThat(receipt.path("canExtend").asBoolean()).isTrue();
        var timeline =
                json.readTree(
                        mvc.perform(
                                        timelineRequest(good, "2099-03-11", "2099-03-11")
                                                .session(admin)
                                                .param("platformCode", "PDD"))
                                .andExpect(status().isOk())
                                .andReturn()
                                .getResponse()
                                .getContentAsByteArray());
        assertThat(timeline.path("tracks").isEmpty()).isTrue();
        var otherPlatform =
                json.readTree(
                        mvc.perform(
                                        timelineRequest(good, "2099-03-06", "2099-03-06")
                                                .session(admin)
                                                .param("platformCode", "TAOBAO"))
                                .andExpect(status().isOk())
                                .andReturn()
                                .getResponse()
                                .getContentAsByteArray());
        assertThat(otherPlatform.at("/tracks/0/policies/0/policyThrough").asText())
                .isEqualTo("2099-03-30T23:59:59+08:00");
        assertThat(otherPlatform.at("/tracks/0/policies/0/effectiveThrough").asText())
                .isEqualTo("2099-03-06T14:15:16+08:00");
        assertThat(
                        jdbc.queryForObject(
                                "SELECT COUNT(*) FROM policy_time_change WHERE policy_id=?",
                                Integer.class,
                                prior))
                .isOne();
    }

    @Test
    void applicantCanEndAnUnrelatedApprovedPolicyWithinAssignedPlatforms() throws Exception {
        var oldGood = putOnSale(importedGoodForEditing());
        var newProduct = (ObjectNode) editBody(oldGood).path("product");
        newProduct
                .put("modelName", "另一款测试机型")
                .put("name", "另一款测试机型 星耀黑 16+512")
                .put("policyName", "另一款测试机型 16+512");
        var newGood =
                json.readTree(
                        mvc.perform(mutation(GOODS).content(newProduct.toString()))
                                .andExpect(status().isCreated())
                                .andReturn()
                                .getResponse()
                                .getContentAsByteArray());
        assertThat(newGood.path("spuId")).isNotEqualTo(oldGood.path("spuId"));

        var formerOwner = session("test-tenant", "previous-policy-owner", "OPERATIONS");
        assignPlatforms("previous-policy-owner", "BILLION:PDD", "BILLION:TAOBAO");
        var prior =
                coveragePolicy(
                        formerOwner,
                        oldGood,
                        "2099-03-01",
                        "2099-03-09",
                        "2026-01-01 12:00:00",
                        true);
        mvc.perform(reviewRound(prior, 2, 1, "APPROVE")).andExpect(status().isOk());
        var applicant = session("test-tenant", "new-policy-owner", "OPERATIONS");
        assignPlatforms("new-policy-owner", "BILLION:PDD", "RETAIL:JD");
        var form = attachmentPolicyForm(newGood, "unused");
        form.remove("attachmentInfo");
        form.put("perspective", "RETAIL")
                .put("verifyType", "SALES")
                .put("estimated", false)
                .put("contentScene", false);
        form.putArray("sceneTypes").add("NATIONAL_SUB");
        form.putArray("selectedPlatforms").add("JD");
        ((ObjectNode) form.at("/goodsForm/cards/0/platformAssignments/0"))
                .put("platformCode", "JD");
        form.put("startTime", "2099-04-01T00:00:00+08:00")
                .put("endTime", "2099-04-03T23:59:59+08:00");
        var id = createPolicy(applicant, form.toString()).path("id").asText();
        var path = "/api/policies/" + id;
        var preview =
                get(path + "/submission-preview").session(applicant).param("recordVersion", "1");
        var result =
                mvc.perform(preview)
                        .andExpect(status().isOk())
                        .andExpect(jsonPath("$.applicability.scopes").isEmpty())
                        .andExpect(jsonPath("$.applicability.status").value("DIRECT"))
                        .andExpect(jsonPath("$.applicability.adjustmentOptions.length()").value(1))
                        .andExpect(
                                jsonPath("$.applicability.adjustmentOptions[0].target.policyId")
                                        .value(prior))
                        .andReturn();
        var option =
                json.readTree(result.getResponse().getContentAsByteArray())
                        .at("/applicability/adjustmentOptions/0");
        var end = "2099-03-06T14:15:16+08:00";
        var afterEnd = "2099-03-06T14:15:17+08:00";
        var body = json.createObjectNode().put("recordVersion", 1);
        body.putArray("endAdjustments")
                .addObject()
                .put("endTime", end)
                .put("reason", "百亿活动结束，与本次零售申请独立")
                .set("target", option.path("target"));
        var recalculate =
                policyRequest(post(path + "/submission-preview"), applicant)
                        .content(body.toString());

        // 旧单作者移交负责平台后，接受方可以发起；移走最后一个命中平台立即阻止重用旧选项。
        assignPlatforms("previous-policy-owner", "BILLION:PDD");
        mvc.perform(preview).andExpect(jsonPath("$.applicability.adjustmentOptions").isEmpty());
        mvc.perform(recalculate)
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("POLICY_ADJUSTMENT_CHANGED"));
        assignPlatforms("new-policy-owner", "BILLION:PDD");
        var adjusted =
                mvc.perform(recalculate)
                        .andExpect(status().isOk())
                        .andExpect(jsonPath("$.applicability.scopes").isEmpty())
                        .andExpect(jsonPath("$.applicability.status").value("DIRECT"))
                        .andReturn();
        body.put(
                "confirmationToken",
                json.readTree(adjusted.getResponse().getContentAsByteArray())
                        .path("confirmationToken")
                        .asText());
        body.putArray("decisions");
        mvc.perform(policyRequest(post(path + "/submit"), applicant).content(body.toString()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("PENDING"));
        var route = workflowRoute(id);
        assertThat(route.requiresProductReview()).isFalse();
        assertThat(route.triggerSegments()).isZero();
        assertThat(route.summary()).contains("采购直审", "提前至", option.path("policyCode").asText());
        assertThat(route.adjustments())
                .singleElement()
                .satisfies(
                        adjustment -> {
                            assertThat(adjustment.target().policyId()).isEqualTo(prior);
                            assertThat(adjustment.endTime()).isEqualTo(end);
                        });
        var oldId = oldGood.path("id").asText();
        assertThat(effectiveIds("BILLION", oldId, "TAOBAO", afterEnd)).containsExactly(prior);
        mvc.perform(reviewRound(id, 2, 1, "APPROVE")).andExpect(status().isOk());
        assertThat(effectiveIds("BILLION", oldId, "TAOBAO", end)).containsExactly(prior);
        assertThat(effectiveIds("BILLION", oldId, "TAOBAO", afterEnd)).isEmpty();
        assertThat(
                        effectiveIds(
                                "RETAIL",
                                newGood.path("id").asText(),
                                "JD",
                                "2099-04-02T12:00:00+08:00"))
                .containsExactly(id);
    }

    @Test
    void accompanyingRetailExtensionContinuesOneSelectionThroughTheOriginalDeadline()
            throws Exception {
        var good = putOnSale(importedGoodForEditing());
        var owner = session("test-tenant", "retail-continuation-owner", "OPERATIONS");
        assignPlatforms("retail-continuation-owner", "RETAIL:PDD");
        var form = attachmentPolicyForm(good, "unused");
        form.remove("attachmentInfo");
        var start = "2099-01-01T00:00:00+08:00";
        var oldEnd = "2099-01-10T00:00:00+08:00";
        var continuation = "2099-01-10T00:00:01+08:00";
        var mainEnd = "2099-01-13T00:00:00+08:00";
        var extendedEnd = "2099-01-14T00:00:00+08:00";
        form.put("perspective", "RETAIL")
                .put("estimated", false)
                .put("contentScene", false)
                .put("verifyType", "ACTIVATION");
        form.putArray("sceneTypes").add("NATIONAL_SUB");
        form.put("startTime", start).put("endTime", oldEnd);
        var original = createPolicy(owner, form.toString()).path("id").asText();
        mvc.perform(confirmedSubmission("/api/policies/" + original, owner, 1))
                .andExpect(status().isOk());
        mvc.perform(reviewRound(original, 2, 1, "REJECT")).andExpect(status().isOk());
        mvc.perform(confirmedSubmission("/api/policies/" + original, owner, 3))
                .andExpect(status().isOk());
        mvc.perform(reviewRound(original, 4, 2, "APPROVE")).andExpect(status().isOk());

        form.put("verifyType", "SALES").put("endTime", mainEnd);
        var parent = createPolicy(owner, form.toString()).path("id").asText();
        var path = "/api/policies/" + parent;
        var response =
                mvc.perform(
                                get(path + "/submission-preview")
                                        .session(owner)
                                        .param("recordVersion", "1"))
                        .andExpect(status().isOk())
                        .andReturn()
                        .getResponse();
        var target =
                json.readTree(response.getContentAsByteArray())
                        .at("/applicability/adjustmentOptions/0/target");
        var body = json.createObjectNode().put("recordVersion", 1);
        var adjustment = body.putArray("endAdjustments").addObject().put("reason", "活动改期");
        adjustment.set("target", target);
        var shortened = "2099-01-07T00:00:00+08:00";
        adjustment.put("endTime", shortened);
        mvc.perform(
                        policyRequest(post(path + "/submission-preview"), owner)
                                .content(body.toString()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.applicability.scopes[0].segments.length()").value(1))
                .andExpect(
                        jsonPath("$.applicability.scopes[0].segments[0].through").value(shortened));

        adjustment.put("endTime", extendedEnd);
        var result =
                mvc.perform(
                                policyRequest(post(path + "/submission-preview"), owner)
                                        .content(body.toString()))
                        .andExpect(status().isOk())
                        .andReturn();
        var preview = json.readTree(result.getResponse().getContentAsByteArray());
        var segments = preview.at("/applicability/scopes/0/segments");
        assertThat(
                        preview.at("/applicability/scopes/0/policies")
                                .valueStream()
                                .filter(
                                        p ->
                                                p.path("policyId")
                                                        .asText()
                                                        .equals(
                                                                "extension:"
                                                                        + parent
                                                                        + ":"
                                                                        + original))
                                .toList())
                .singleElement()
                .satisfies(p -> assertThat(p.path("submissionVersion").asInt()).isEqualTo(2));
        assertThat(segments.size()).isEqualTo(2);
        assertThat(segments.get(0).path("continuesPrevious").asBoolean()).isFalse();
        assertThat(segments.get(1).path("continuesPrevious").asBoolean()).isTrue();
        assertThat(segments.get(0).path("through").asText()).isEqualTo(oldEnd);
        assertThat(segments.get(1).path("through").asText()).isEqualTo(mainEnd);
        // 界面只勾一次，提交时两个原始范围都选择同一组业务单号。
        body.put("confirmationToken", preview.path("confirmationToken").asText());
        addDecisions(body, preview, (segment, choice) -> {});
        mvc.perform(policyRequest(post(path + "/submit"), owner).content(body.toString()))
                .andExpect(status().isOk());
        approveProduct(parent, 2, 1);
        var review =
                mvc.perform(
                                get("/api/policy-reviews/" + parent)
                                        .param("submissionVersion", "1")
                                        .session(admin))
                        .andExpect(status().isOk())
                        .andExpect(jsonPath("$.changeSummary.triggerSegments").value(1))
                        .andExpect(jsonPath("$.adjustments[0].target.policyId").value(original))
                        .andReturn()
                        .getResponse();
        var detail = json.readTree(review.getContentAsByteArray());
        assertThat(detail.path("changes").toString()).doesNotContain("extension:", "（延期）");
        var solo =
                detail.path("changes")
                        .valueStream()
                        .filter(
                                change ->
                                        change.path("from")
                                                .asText()
                                                .equals("2099-01-13T00:00:01+08:00"))
                        .findFirst()
                        .orElseThrow();
        assertThat(solo.at("/after/0/policyId").asText()).isEqualTo(original);
        assertThat(solo.at("/after/0/submissionVersion").asInt()).isEqualTo(2);
        var stacked =
                detail.path("changes")
                        .valueStream()
                        .filter(change -> change.path("after").size() == 2)
                        .toList();
        assertThat(stacked)
                .singleElement()
                .satisfies(
                        change -> {
                            assertThat(change.path("from").asText()).isEqualTo(start);
                            assertThat(change.path("through").asText()).isEqualTo(mainEnd);
                            assertThat(change.path("after").findValuesAsText("policyId"))
                                    .containsExactlyInAnyOrder(original, parent);
                        });
        assertThat(detail.at("/changeSummary/summary").asText())
                .contains("2099-01-01 00:00:00 至 2099-01-13 00:00:00")
                .doesNotContain("（延期）");
        mvc.perform(reviewRound(parent, 3, 1, "APPROVE")).andExpect(status().isOk());
        mvc.perform(get("/api/policies/" + original).session(owner))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.timeHistory.changes.length()").value(1))
                .andExpect(jsonPath("$.timeHistory.changes[0].previousEnd").value(oldEnd))
                .andExpect(jsonPath("$.timeHistory.changes[0].actualEnd").value(extendedEnd))
                .andExpect(jsonPath("$.timeHistory.changes[0].reason").value("活动改期"));
        assertThat(
                        jdbc.queryForObject(
                                "SELECT COUNT(*) FROM policy_review_delivery WHERE notice_key LIKE ?",
                                Integer.class,
                                "P/" + original + "/EXTENDED/%"))
                .isOne();
        var goodsId = good.path("id").asText();
        for (var point : List.of(start, oldEnd, continuation, mainEnd)) {
            assertThat(effectiveIds("RETAIL", goodsId, "PDD", point))
                    .containsExactlyInAnyOrder(original, parent);
        }
        for (var point : List.of("2099-01-13T00:00:01+08:00", extendedEnd)) {
            assertThat(effectiveIds("RETAIL", goodsId, "PDD", point)).containsExactly(original);
        }
        assertThat(effectiveIds("RETAIL", goodsId, "PDD", "2099-01-14T00:00:01+08:00")).isEmpty();
        mvc.perform(
                        timelineRequest(good, "2099-01-01", "2099-01-14")
                                .session(admin)
                                .param("platformCode", "PDD"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.tracks[0].policies.length()").value(2))
                .andExpect(jsonPath("$.tracks[0].plannedSegments.length()").value(2))
                .andExpect(
                        jsonPath("$.tracks[0].plannedSegments[0].adoptedAuditLogIds.length()")
                                .value(2))
                .andExpect(
                        jsonPath("$.tracks[0].plannedSegments[1].adoptedAuditLogIds.length()")
                                .value(1));
    }

    @Test
    void batchExtensionRequiresTheApprovedSourcesRoundProductsPlatformsAndPlanReferences()
            throws Exception {
        var good = putOnSale(importedGoodForEditing());
        var owner = session("test-tenant", "extension-source-snapshot", "OPERATIONS");
        assignPlatforms("extension-source-snapshot", "BILLION:PDD");
        var source =
                coveragePolicy(
                        owner, good, "2099-04-01", "2099-04-03", "2026-01-01 09:00:00", false);
        mvc.perform(reviewRound(source, 2, 1, "APPROVE")).andExpect(status().isOk());
        var form = attachmentPolicyForm(good, "unused");
        form.remove("attachmentInfo");
        form.put("startTime", "2099-07-01T00:00:00+08:00")
                .put("endTime", "2099-07-02T23:59:59+08:00");
        var parent = createPolicy(owner, form.toString()).path("id").asText();
        var path = "/api/policies/" + parent + "/submission-preview";
        var response =
                mvc.perform(get(path).session(owner).param("recordVersion", "1"))
                        .andExpect(status().isOk())
                        .andReturn()
                        .getResponse();
        var target =
                json.readTree(response.getContentAsByteArray())
                        .at("/applicability/adjustmentOptions/0/target");
        var body = json.createObjectNode().put("recordVersion", 1);
        body.putArray("endAdjustments")
                .addObject()
                .put("endTime", "2099-04-08T15:30:00+08:00")
                .put("reason", "原活动延长")
                .set("target", target);
        var preview = policyRequest(post(path), owner).content(body.toString());
        mvc.perform(preview).andExpect(status().isOk());

        var saved =
                (ObjectNode)
                        json.readTree(
                                reviewMapper
                                        .current(Long.parseLong(source), "test-tenant", 1)
                                        .getSnapshotData());
        for (var field :
                List.of("id", "submissionVersion", "targets", "platformAssignments", "planKey")) {
            var damaged = saved.deepCopy();
            var card = (ObjectNode) damaged.at("/form/goodsForm/cards/0");
            switch (field) {
                case "id" -> damaged.put(field, parent);
                case "submissionVersion" -> damaged.put(field, 2);
                case "planKey" ->
                        ((ObjectNode) card.at("/platformAssignments/0")).put(field, "缺失方案");
                default -> card.putArray(field);
            }
            jdbc.update(
                    "UPDATE policy_audit_log SET snapshot_data=? WHERE policy_id=?",
                    damaged.toString(),
                    source);
            mvc.perform(preview)
                    .andExpect(status().isConflict())
                    .andExpect(jsonPath("$.code").value("POLICY_ADJUSTMENT_CHANGED"));
        }
        // 旧快照可以缺少目录展示信息，按其已确认的商品与平台承接延期。
        saved.remove("goods");
        jdbc.update(
                "UPDATE policy_audit_log SET snapshot_data=? WHERE policy_id=?",
                saved.toString(),
                source);
        mvc.perform(preview).andExpect(status().isOk());
    }

    @Test
    void batchExtensionsConfirmTheParentSiblingsAndOtherApprovedPoliciesInOneTransaction()
            throws Exception {
        var good = putOnSale(importedGoodForEditing());
        var owner = session("test-tenant", "batch-extension-owner", "OPERATIONS");
        session("test-tenant", "batch-transfer", "OPERATIONS");
        assignPlatforms("batch-extension-owner", "BILLION:PDD", "BILLION:TAOBAO");
        var first =
                coveragePolicy(
                        owner, good, "2099-05-01", "2099-05-03", "2026-01-02 09:00:00", false);
        mvc.perform(reviewRound(first, 2, 1, "APPROVE")).andExpect(status().isOk());
        var second =
                coveragePolicy(
                        owner, good, "2099-05-01", "2099-05-05", "2026-01-03 09:00:00", true);
        approveProduct(second, 2, 1);
        mvc.perform(reviewRound(second, 3, 1, "APPROVE")).andExpect(status().isOk());
        var later =
                coveragePolicy(
                        owner, good, "2099-05-11", "2099-05-31", "2026-01-04 09:00:00", false);
        mvc.perform(reviewRound(later, 2, 1, "APPROVE")).andExpect(status().isOk());
        var form = attachmentPolicyForm(good, "unused");
        form.remove("attachmentInfo");
        form.put("startTime", "2099-05-07T00:00:00+08:00")
                .put("endTime", "2099-05-09T23:59:59+08:00");
        var parent = createPolicy(owner, form.toString()).path("id").asText();
        var path = "/api/policies/" + parent;
        var initial =
                mvc.perform(
                                get(path + "/submission-preview")
                                        .session(owner)
                                        .param("recordVersion", "1"))
                        .andExpect(status().isOk())
                        .andReturn();
        var body = json.createObjectNode().put("recordVersion", 1);
        var changes = body.putArray("endAdjustments");
        for (var option :
                json.readTree(initial.getResponse().getContentAsByteArray())
                        .at("/applicability/adjustmentOptions")) {
            var id = option.at("/target/policyId").asText();
            if (id.equals(later)) {
                changes.addObject()
                        .put("endTime", "2099-05-12T12:30:45+08:00")
                        .put("reason", "缩短五月活动")
                        .set("target", option.path("target"));
                continue;
            }
            assertThat(option.path("canExtend").asBoolean()).isTrue();
            changes.addObject()
                    .put(
                            "endTime",
                            id.equals(first)
                                    ? "2099-05-10T16:17:18+08:00"
                                    : "2099-05-15T19:20:21+08:00")
                    .put("reason", "延长活动 " + id)
                    .set("target", option.path("target"));
        }
        assertThat(changes.size()).isEqualTo(3);
        var result =
                mvc.perform(
                                policyRequest(post(path + "/submission-preview"), owner)
                                        .content(body.toString()))
                        .andExpect(status().isOk())
                        .andReturn();
        var preview = json.readTree(result.getResponse().getContentAsByteArray());
        var secondKey = "extension:" + parent + ":" + second;
        var firstKey = "extension:" + parent + ":" + first;
        var all = new ArrayList<List<String>>();
        for (var scope : preview.at("/applicability/scopes")) {
            for (var segment : scope.path("segments")) {
                var ids = new ArrayList<String>();
                segment.path("eligiblePolicyIds").forEach(node -> ids.add(node.asText()));
                all.add(ids);
            }
        }
        assertThat(all)
                .anySatisfy(
                        ids ->
                                assertThat(ids)
                                        .containsExactlyInAnyOrder(parent, firstKey, secondKey));
        assertThat(all)
                .anySatisfy(ids -> assertThat(ids).containsExactlyInAnyOrder(later, secondKey));
        body.put("confirmationToken", preview.path("confirmationToken").asText());
        mvc.perform(policyRequest(post(path + "/submit"), owner).content(body.toString()))
                .andExpect(status().isConflict());
        addDecisions(
                body,
                preview,
                (segment, choice) -> {
                    var ids = new ArrayList<String>();
                    segment.path("eligiblePolicyIds").forEach(id -> ids.add(id.asText()));
                    if (ids.contains(parent))
                        choice.put("choice", "CHOOSE_ONE").put("policyId", secondKey);
                    if (ids.contains(later))
                        choice.put("choice", "CHOOSE_ONE").put("policyId", later);
                });
        mvc.perform(policyRequest(post(path + "/submit"), owner).content(body.toString()))
                .andExpect(status().isOk());
        var route = workflowRoute(parent);
        assertThat(route.requiresProductReview()).isTrue();
        assertThat(route.adjustments()).hasSize(3);
        assertThat(route.changes())
                .anySatisfy(
                        segment -> {
                            // 第一张开始延期后即与第二张叠加；第二张随后跨过原截止，仍是同一组合。
                            assertThat(segment.from()).isEqualTo("2099-05-03T18:00:01");
                            assertThat(segment.through()).isEqualTo("2099-05-06T23:59:59");
                            assertThat(segment.kind()).isEqualTo(Kind.STACK);
                            assertThat(segment.before())
                                    .extracting(Policy::policyId)
                                    .containsExactly(second);
                            assertThat(segment.after())
                                    .extracting(Policy::policyId)
                                    .containsExactlyInAnyOrder(first, second);
                        });
        assignPlatforms("batch-transfer", "BILLION:TAOBAO");
        approveProduct(parent, 2, 1);
        mvc.perform(reviewRound(parent, 3, 1, "APPROVE"))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("POLICY_RECONFIRM_REQUIRED"));
        assertThat(
                        jdbc.queryForObject(
                                "SELECT COUNT(*) FROM policy_time_change WHERE direction='EXTEND'",
                                Integer.class))
                .isZero();
        assignPlatforms("batch-extension-owner", "BILLION:TAOBAO");
        mvc.perform(reviewRound(parent, 3, 1, "APPROVE")).andExpect(status().isOk());
        assertThat(
                        jdbc.queryForObject(
                                "SELECT COUNT(*) FROM policy_time_change WHERE direction='EXTEND'",
                                Integer.class))
                .isEqualTo(2);
        mvc.perform(get("/api/policies/" + second).session(owner))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.timeHistory.changes[0].reason").value("延长活动 " + second))
                .andExpect(
                        jsonPath("$.timeHistory.changes[0].effectiveAt")
                                .value("2099-05-05T18:00:01+08:00"));
        var goodsId = good.path("id").asText();
        mvc.perform(effectiveRequest(goodsId, "PDD", "2099-05-08T12:00:00+08:00"))
                .andExpect(jsonPath("$.policies[*].winner.id").value(contains(second)));
        mvc.perform(effectiveRequest(goodsId, "PDD", "2099-05-12T12:00:00+08:00"))
                .andExpect(jsonPath("$.policies[*].winner.id").value(contains(later)));
        mvc.perform(effectiveRequest(goodsId, "PDD", "2099-05-12T12:30:46+08:00"))
                .andExpect(jsonPath("$.policies[*].winner.id").value(contains(second)));
        mvc.perform(effectiveRequest(goodsId, "TAOBAO", "2099-05-15T19:20:21+08:00"))
                .andExpect(jsonPath("$.policies[*].winner.id").value(contains(second)));
        mvc.perform(effectiveRequest(goodsId, "TAOBAO", "2099-05-15T19:20:22+08:00"))
                .andExpect(jsonPath("$.policies").isEmpty());
        mvc.perform(
                        timelineRequest(good, "2099-05-14", "2099-05-15")
                                .session(admin)
                                .param("platformCode", "TAOBAO"))
                .andExpect(jsonPath("$.tracks[0].policies[0].policyId").value(second));
    }

    @Test
    void directlyAdjustsMultiplePoliciesOnceAndKeepsTheSelectedExecutionPeriods() throws Exception {
        var good = putOnSale(importedGoodForEditing());
        var owner = session("test-tenant", "direct-adjust-owner", "OPERATIONS");
        var other = session("test-tenant", "direct-adjust-other", "OPERATIONS");
        assignPlatforms("direct-adjust-owner", "BILLION:PDD");
        var original =
                coveragePolicy(
                        owner, good, "2099-04-01", "2099-04-05", "2099-01-01 09:00:00", false);
        var later =
                coveragePolicy(
                        owner, good, "2099-04-06", "2099-04-20", "2099-01-02 09:00:00", false);
        for (var id : List.of(original, later)) {
            mvc.perform(reviewRound(id, 2, 1, "APPROVE")).andExpect(status().isOk());
        }
        var path = "/api/policies/time-adjustments";
        mvc.perform(get(path + "/options").session(other))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$").isEmpty());
        var options =
                json.readTree(
                        mvc.perform(get(path + "/options").session(owner))
                                .andExpect(status().isOk())
                                .andReturn()
                                .getResponse()
                                .getContentAsByteArray());
        assertThat(options.size()).isEqualTo(2);
        var body = json.createObjectNode();
        var changes = body.putArray("endAdjustments");
        String cutoff = "2099-04-09T16:30:15+08:00";
        for (var option : options) {
            boolean extend = original.equals(option.at("/target/policyId").asText());
            changes.addObject()
                    .put("endTime", extend ? "2099-04-15T21:30:00+08:00" : cutoff)
                    .put("reason", extend ? "延续原补贴" : "渠道活动提前结束")
                    .set("target", option.get("target"));
        }
        var preview =
                json.readTree(
                        mvc.perform(
                                        policyRequest(post(path + "/preview"), owner)
                                                .content(body.toString()))
                                .andExpect(status().isOk())
                                .andReturn()
                                .getResponse()
                                .getContentAsByteArray());
        assertThat(preview.at("/applicability/scopes").size()).isPositive();
        body.put("confirmationToken", preview.get("confirmationToken").asText());
        String key = UUID.randomUUID().toString();
        mvc.perform(
                        policyRequest(post(path), owner)
                                .header("Idempotency-Key", key)
                                .content(body.toString()))
                .andExpect(status().isConflict());
        addDecisions(
                body,
                preview,
                (segment, choice) -> choice.put("choice", "CHOOSE_ONE").put("policyId", later));

        // 分工在预览后变更，整批回滚。恢复原分工后可继续核对同一批。
        assignPlatforms("direct-adjust-other", "BILLION:PDD");
        var apply =
                policyRequest(post(path), owner)
                        .header("Idempotency-Key", key)
                        .content(body.toString());
        mvc.perform(apply).andExpect(status().is4xxClientError());
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM policy_apply", Integer.class))
                .isEqualTo(2);
        assignPlatforms("direct-adjust-owner", "BILLION:PDD");
        var saved =
                mvc.perform(apply)
                        .andExpect(status().isOk())
                        .andExpect(jsonPath("$[0].status").value("APPROVED"))
                        .andExpect(jsonPath("$[1].status").value("APPROVED"))
                        .andReturn()
                        .getResponse()
                        .getContentAsByteArray();
        mvc.perform(apply).andExpect(status().isOk()).andExpect(content().bytes(saved));
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM policy_apply", Integer.class))
                .isEqualTo(2);
        mvc.perform(get("/api/policies/" + original).session(owner))
                .andExpect(jsonPath("$.timeHistory.changes[0].reason").value("延续原补贴"))
                .andExpect(
                        jsonPath("$.timeHistory.changes[0].effectiveAt")
                                .value("2099-04-05T18:00:01+08:00"));
        mvc.perform(get("/api/policies/" + later).session(owner))
                .andExpect(jsonPath("$.timeHistory.currentEnd").value(cutoff))
                .andExpect(jsonPath("$.timeHistory.changes[0].reason").value("渠道活动提前结束"));
        var goodsId = good.path("id").asText();
        assertThat(effectiveIds("BILLION", goodsId, "PDD", cutoff)).containsExactly(later);
        assertThat(effectiveIds("BILLION", goodsId, "PDD", "2099-04-09T16:30:16+08:00"))
                .containsExactly(original);
        for (var row : json.readTree(saved)) {
            var url = "/api/policy-reviews/" + row.get("id").asText();
            mvc.perform(get(url).param("submissionVersion", "1").session(owner))
                    .andExpect(status().isOk())
                    .andExpect(jsonPath("$.allowedActions").isEmpty());
            mvc.perform(get(url).param("submissionVersion", "1").session(other))
                    .andExpect(status().isNotFound());
        }
    }

    @Test
    void twoEarlyEndAdjustmentsAreApprovedTogetherWithTheirOwnTimesAndReasons() throws Exception {
        var good = putOnSale(importedGoodForEditing());
        var owner = session("test-tenant", "batch-end-owner", "OPERATIONS");
        var other = session("test-tenant", "batch-end-other", "OPERATIONS");
        assignPlatforms("batch-end-owner", "BILLION:PDD", "BILLION:TAOBAO");
        var form = attachmentPolicyForm(good, "unused");
        form.remove("attachmentInfo");
        form.put("startTime", "2099-03-01T00:00:00+08:00")
                .put("endTime", "2099-03-31T23:59:59+08:00");

        record Cut(String platform, String end, String reason) {}
        var expected = new java.util.LinkedHashMap<String, Cut>();
        for (var cut :
                List.of(
                        new Cut("PDD", "2099-03-06T14:15:16+08:00", "拼多多活动结束"),
                        new Cut("TAOBAO", "2099-03-08T10:20:30+08:00", "淘宝补贴额度用完"))) {
            form.putArray("selectedPlatforms").add(cut.platform());
            ((ObjectNode) form.at("/goodsForm/cards/0/platformAssignments/0"))
                    .put("platformCode", cut.platform());
            var prior = createPolicy(owner, form.toString()).path("id").asText();
            mvc.perform(confirmedSubmission("/api/policies/" + prior, owner, 1))
                    .andExpect(status().isOk());
            mvc.perform(reviewRound(prior, 2, 1, "APPROVE")).andExpect(status().isOk());
            expected.put(prior, cut);
        }
        form.put("startTime", "2099-04-01T00:00:00+08:00")
                .put("endTime", "2099-04-12T23:59:59+08:00");
        var requestId = createPolicy(owner, form.toString()).path("id").asText();
        var path = "/api/policies/" + requestId;
        var preview =
                mvc.perform(
                                get(path + "/submission-preview")
                                        .param("recordVersion", "1")
                                        .session(owner))
                        .andExpect(status().isOk())
                        .andReturn();
        var options =
                json.readTree(preview.getResponse().getContentAsByteArray())
                        .at("/applicability/adjustmentOptions");
        assertThat(options.size()).isEqualTo(2);
        var body = json.createObjectNode().put("recordVersion", 1);
        var changes = body.putArray("endAdjustments");
        for (var option : options) {
            var target = option.path("target");
            var cut = expected.get(target.path("policyId").asText());
            changes.addObject()
                    .put("endTime", cut.end())
                    .put("reason", cut.reason())
                    .set("target", target);
        }
        var fileId = uploadChangeFile(owner, "活动证明.pdf");
        var otherFile = uploadChangeFile(other, "其他人的证明.pdf");
        var first = (ObjectNode) changes.get(0);
        var attachment = first.putArray("attachmentInfo").addObject();
        attachment.put("type", "FILE").put("id", otherFile);
        mvc.perform(
                        policyRequest(post(path + "/submission-preview"), owner)
                                .content(body.toString()))
                .andExpect(status().isNotFound());
        attachment.put("type", "LINK").put("url", "https://example.org");
        mvc.perform(
                        policyRequest(post(path + "/submission-preview"), owner)
                                .content(body.toString()))
                .andExpect(status().isBadRequest());
        attachment.remove("url");
        attachment.put("type", "FILE").put("id", fileId).put("originalName", "客户端文件名.pdf");
        var recalculated =
                mvc.perform(
                                policyRequest(post(path + "/submission-preview"), owner)
                                        .content(body.toString()))
                        .andExpect(status().isOk())
                        .andReturn();
        body.put(
                "confirmationToken",
                json.readTree(recalculated.getResponse().getContentAsByteArray())
                        .path("confirmationToken")
                        .asText());
        body.putArray("decisions");
        var files = first.remove("attachmentInfo");
        mvc.perform(policyRequest(post(path + "/submit"), owner).content(body.toString()))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("POLICY_COVERAGE_CHANGED"));
        first.set("attachmentInfo", files);
        attachment.put("originalName", "另一份客户端文件名.pdf");
        mvc.perform(policyRequest(post(path + "/submit"), owner).content(body.toString()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("PENDING"));
        mvc.perform(get(path).session(owner))
                .andExpect(
                        jsonPath("$.endAdjustments[0].attachmentInfo[0].originalName")
                                .value("活动证明.pdf"))
                .andExpect(jsonPath("$.endAdjustments[1].attachmentInfo").doesNotExist());
        String logId =
                jdbc.queryForObject(
                        "SELECT id FROM policy_audit_log WHERE policy_id=?",
                        String.class,
                        requestId);
        String suffix = "/attachments/" + fileId + "/content";
        String history = "/audit-logs/" + logId + suffix;
        mvc.perform(get(path + suffix).session(owner)).andExpect(status().isOk());
        mvc.perform(get(path + history).session(owner)).andExpect(status().isOk());
        mvc.perform(get(path + history).session(other)).andExpect(status().isNotFound());
        mvc.perform(get("/api/admin/policies/" + requestId + history).session(admin))
                .andExpect(status().isOk());
        mvc.perform(policyRequest(delete("/api/attachments/" + fileId), owner))
                .andExpect(status().isConflict());
        // 一张目标失去授权时，整个待审轮次均不能生效。
        assignPlatforms("batch-end-other", "BILLION:PDD");
        mvc.perform(reviewRound(requestId, 2, 1, "APPROVE"))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("POLICY_RECONFIRM_REQUIRED"));
        for (var prior : expected.keySet()) {
            mvc.perform(get("/api/policies/" + prior).session(owner))
                    .andExpect(jsonPath("$.timeHistory.changes").isEmpty());
        }
        assignPlatforms("batch-end-owner", "BILLION:PDD");
        mvc.perform(reviewRound(requestId, 2, 1, "APPROVE")).andExpect(status().isOk());
        for (var entry : expected.entrySet()) {
            var cut = entry.getValue();
            mvc.perform(get("/api/policies/" + entry.getKey()).session(owner))
                    .andExpect(jsonPath("$.timeHistory.currentEnd").value(cut.end()))
                    .andExpect(jsonPath("$.timeHistory.changes[0].reason").value(cut.reason()));
            mvc.perform(get("/api/policies/" + entry.getKey() + suffix).session(owner))
                    .andExpect(status().isNotFound());
        }
        var goodsId = good.path("id").asText();
        var between = "2099-03-07T12:00:00+08:00";
        assertThat(effectiveIds("BILLION", goodsId, "PDD", between)).isEmpty();
        assertThat(effectiveIds("BILLION", goodsId, "TAOBAO", between)).hasSize(1);
    }

    private String uploadChangeFile(MockHttpSession owner, String name) throws Exception {
        var file =
                new MockMultipartFile(
                        "file",
                        name,
                        "application/pdf",
                        "%PDF-1.7".getBytes(StandardCharsets.UTF_8));
        var upload =
                mvc.perform(
                                multipart("/api/attachments")
                                        .file(file)
                                        .session(owner)
                                        .header("Origin", "http://localhost:5173")
                                        .header("X-Policy-Request", "1"))
                        .andExpect(status().isCreated())
                        .andReturn();
        return json.readTree(upload.getResponse().getContentAsByteArray()).path("id").asText();
    }

    private List<String> effectiveIds(String channel, String goods, String platform, String at)
            throws Exception {
        var request =
                get("/api/admin/policies/effective")
                        .session(admin)
                        .param("perspective", channel)
                        .param("platformCode", platform)
                        .param("goodsId", goods)
                        .param("at", at);
        var result =
                json.readTree(
                        mvc.perform(request)
                                .andExpect(status().isOk())
                                .andReturn()
                                .getResponse()
                                .getContentAsByteArray());
        var ids = new ArrayList<String>();
        for (var p : result.path("policies")) ids.add(p.at("/winner/id").asText());
        return ids;
    }

    @Test
    void standaloneAdjustmentsAuthorizeProofsAndKeepTheApprovedSnapshot() throws Exception {
        var good = putOnSale(importedGoodForEditing());
        var owner = session("test-tenant", "change-owner", "OPERATIONS");
        var other = session("test-tenant", "other-owner", "OPERATIONS");
        assignPlatforms("change-owner", "BILLION:PDD");
        var id =
                coveragePolicy(
                        owner, good, "2096-02-01", "2096-02-28", "2026-01-11 00:00:00", false);
        mvc.perform(reviewRound(id, 2, 1, "APPROVE")).andExpect(status().isOk());
        var endpoint = "/api/policies/time-adjustments";
        var options =
                mvc.perform(get(endpoint + "/options").session(owner))
                        .andExpect(status().isOk())
                        .andReturn();
        var target = json.readTree(options.getResponse().getContentAsByteArray()).at("/0/target");
        var body = json.createObjectNode();
        var change =
                body.putArray("endAdjustments")
                        .addObject()
                        .put("endTime", "2096-02-28T18:00:01+08:00");
        change.set("target", target);
        mvc.perform(policyRequest(post(endpoint + "/preview"), owner).content(body.toString()))
                .andExpect(status().isBadRequest());
        change.put("reason", "活动延续一秒");
        var attachment = change.putArray("attachmentInfo").addObject().put("type", "FILE");
        attachment.put("id", uploadChangeFile(other, "另一账号的依据.pdf"));
        mvc.perform(policyRequest(post(endpoint + "/preview"), owner).content(body.toString()))
                .andExpect(status().isNotFound());
        var evidence = uploadChangeFile(owner, "延续证明.pdf");
        attachment.put("id", evidence);
        var draft = json.createObjectNode().put("perspective", "BILLION");
        draft.putObject("goodsForm").set("timeAdjustment", change);
        mvc.perform(policyRequest(post("/api/policies/drafts"), owner).content(draft.toString()))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.message").value("请从调整政策时间入口办理原单改期。"));
        var preview =
                mvc.perform(
                                policyRequest(post(endpoint + "/preview"), owner)
                                        .content(body.toString()))
                        .andExpect(status().isOk())
                        .andReturn();
        body.put(
                "confirmationToken",
                json.readTree(preview.getResponse().getContentAsByteArray())
                        .path("confirmationToken")
                        .asText());
        mvc.perform(policyRequest(post(endpoint), owner).content(body.toString()))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$", aMapWithSize(2)))
                .andExpect(jsonPath("$.code").value("INVALID_REQUEST"))
                .andExpect(jsonPath("$.message").isString());
        mvc.perform(
                        policyRequest(post(endpoint), owner)
                                .header("Idempotency-Key", UUID.randomUUID().toString())
                                .content(body.toString()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$[0].id").value(id));
        var detail =
                mvc.perform(get("/api/policies/" + id).session(owner))
                        .andExpect(status().isOk())
                        .andExpect(jsonPath("$.form.endTime").value("2096-02-28T18:00:00+08:00"))
                        .andExpect(
                                jsonPath("$.timeHistory.currentEnd")
                                        .value("2096-02-28T18:00:01+08:00"))
                        .andExpect(
                                jsonPath("$.timeHistory.changes[0].attachmentInfo[0].originalName")
                                        .value("延续证明.pdf"))
                        .andReturn();
        var changeId =
                json.readTree(detail.getResponse().getContentAsByteArray())
                        .at("/timeHistory/changes/0/id")
                        .asText();
        var url =
                "/api/policy-reviews/"
                        + id
                        + "/time-changes/"
                        + changeId
                        + "/attachments/"
                        + evidence
                        + "/content";
        mvc.perform(get(url).param("submissionVersion", "1").session(owner))
                .andExpect(status().isOk());
        mvc.perform(get(url).param("submissionVersion", "1").session(other))
                .andExpect(status().isNotFound());
        mvc.perform(
                        get("/api/policy-reviews/" + id + "/attachments/" + evidence + "/content")
                                .param("submissionVersion", "1")
                                .session(owner))
                .andExpect(status().isNotFound());
        mvc.perform(policyRequest(delete("/api/attachments/" + evidence), owner))
                .andExpect(status().isConflict());
        assertThat(
                        effectiveIds(
                                "BILLION",
                                good.path("id").asText(),
                                "PDD",
                                "2096-02-28T18:00:01+08:00"))
                .containsExactly(id);
        assertThat(
                        effectiveIds(
                                "BILLION",
                                good.path("id").asText(),
                                "PDD",
                                "2096-02-28T18:00:02+08:00"))
                .isEmpty();
    }

    private MockHttpServletRequestBuilder timelineRequest(JsonNode good, String from, String to) {
        return timelineRequest("/api/admin/policies/subsidy-timeline", good, from, to);
    }

    private MockHttpServletRequestBuilder applicantTimelineRequest(JsonNode good) {
        return timelineRequest("/api/policies/subsidy-timeline", good, "2020-01-01", "2099-12-31");
    }

    private MockHttpServletRequestBuilder timelineRequest(
            String path, JsonNode good, String from, String to) {
        return get(path)
                .param("spuId", good.path("spuId").asText())
                .param("ram", good.path("ram").asText())
                .param("rom", good.path("rom").asText())
                .param("dateFrom", from)
                .param("dateTo", to);
    }

    private void approveProduct(String id, int record, int round) {
        var transferred =
                reviews.productReview(
                        productReviewer,
                        Long.parseLong(id),
                        new PolicyReviewRequest(record, round, "APPROVE", null));
        assertThat(transferred.status()).isEqualTo("PENDING");
        assertThat(transferred.reviewStage()).isEqualTo("PURCHASE_REVIEW");
        assertThat(transferred.submissionVersion()).isEqualTo(round);
        assertThat(transferred.recordVersion()).isEqualTo(record + 1);
    }

    private MockHttpServletRequestBuilder reviewRound(
            String id, int record, int round, String decision) {
        return policyRequest(post("/api/admin/policies/" + id + "/review"), admin)
                .content(
                        json.createObjectNode()
                                .put("recordVersion", record)
                                .put("submissionVersion", round)
                                .put("decision", decision)
                                .toString());
    }

    private String coveragePolicy(
            MockHttpSession owner,
            JsonNode good,
            String start,
            String end,
            String submitted,
            boolean secondPlatform)
            throws Exception {
        String extraPlatform = secondPlatform ? ",\"TAOBAO\"" : "";
        String extraAssignment =
                secondPlatform ? ",{\"platformCode\":\"TAOBAO\",\"planKey\":\"fixed\"}" : "";
        String form =
                """
                {"perspective":"BILLION","selectedPlatforms":["PDD"%s],
                "startTime":"%sT09:00:00+08:00","endTime":"%sT18:00:00+08:00",
                "goodsForm":{"cards":[{"key":"common","cardType":"COMMON","followsOrderPlatforms":true,
                "targets":[{"goodsId":"%s","spuId":"%s","ram":"%s","rom":"%s"}],
                "subsidyPlans":[{"key":"fixed","subsidyMode":"FIXED","fixedAmount":"0.10"}],
                "platformAssignments":[{"platformCode":"PDD","planKey":"fixed"}%s]}]}}
                """
                        .formatted(
                                extraPlatform,
                                start,
                                end,
                                good.path("id").asText(),
                                good.path("spuId").asText(),
                                good.path("ram").asText(),
                                good.path("rom").asText(),
                                extraAssignment);
        String id = createPolicy(owner, form).path("id").asText();
        mvc.perform(confirmedSubmission("/api/policies/" + id, owner, 1))
                .andExpect(status().isOk());
        jdbc.update(
                "UPDATE policy_audit_log SET created_at=? WHERE policy_id=?",
                java.sql.Timestamp.valueOf(submitted),
                id);
        return id;
    }

    private MockHttpServletRequestBuilder effectiveRequest(
            String goodsId, String platform, String at) {
        return get("/api/admin/policies/effective")
                .session(admin)
                .param("perspective", "BILLION")
                .param("platformCode", platform)
                .param("goodsId", goodsId)
                .param("at", at);
    }

    private PolicyRouteSummary workflowRoute(String policyId) {
        long id = Long.parseLong(policyId);
        var log = reviewMapper.current(id, "test-tenant", 1);
        var snapshot = snapshotCodec.read(log.getSnapshotData());
        var entry = policyMapper.find(id, "test-tenant", Long.parseLong(snapshot.applicantId()));
        return coverage.workflowRoute(entry, snapshot, log.getCreatedAt());
    }

    private MockHttpServletRequestBuilder confirmedSubmission(
            String path, MockHttpSession owner, int version) throws Exception {
        return confirmedSubmission(path, owner, version, (segment, row) -> {});
    }

    private MockHttpServletRequestBuilder confirmedSubmission(
            String path,
            MockHttpSession owner,
            int version,
            java.util.function.BiConsumer<JsonNode, ObjectNode> adjustChoice)
            throws Exception {
        presetReviewers();
        var result =
                mvc.perform(
                                get(path + "/submission-preview")
                                        .session(owner)
                                        .param("recordVersion", Integer.toString(version)))
                        .andExpect(status().isOk())
                        .andReturn();
        var preview = json.readTree(result.getResponse().getContentAsByteArray());
        var body =
                json.createObjectNode()
                        .put("recordVersion", version)
                        .put("confirmationToken", preview.path("confirmationToken").asText());
        addDecisions(body, preview, adjustChoice);
        return policyRequest(post(path + "/submit"), owner).content(body.toString());
    }

    private void addDecisions(
            ObjectNode body,
            JsonNode preview,
            java.util.function.BiConsumer<JsonNode, ObjectNode> adjustChoice) {
        if (preview.path("lateSubmission").path("required").asBoolean())
            body.put("lateReason", "补录已开始的活动");
        var choices = body.putArray("decisions");
        for (var scope : preview.path("applicability").path("scopes")) {
            for (var segment : scope.path("segments")) {
                var row = choices.addObject().put("through", segment.path("through").asText());
                if ("SELECT_RETAIL_POLICIES".equals(segment.path("action").asText())) {
                    row.put("choice", "SELECT");
                    var selected = row.putArray("selectedPolicyIds");
                    segment.path("groups")
                            .forEach(
                                    group -> selected.add(group.path("policyIds").get(0).asText()));
                } else row.put("choice", "STACK");
                row.set("scope", scope.path("scope"));
                adjustChoice.accept(segment, row);
            }
        }
    }

    private JsonNode createPolicy(MockHttpSession owner, String form) throws Exception {
        var result =
                mvc.perform(policyRequest(post("/api/policies/drafts"), owner).content(form))
                        .andExpect(status().isCreated())
                        .andReturn();
        return json.readTree(result.getResponse().getContentAsByteArray());
    }

    @Test
    void uploadsBindsRestoresAndPreservesPolicyAttachmentsWithScopedDownloads() throws Exception {
        var good = putOnSale(importedGoodForEditing());
        var owner = session("test-tenant", "attachment-owner", "OPERATIONS");
        assignPlatforms("attachment-owner", "BILLION:PDD");
        var other = session("test-tenant", "attachment-other", "OPERATIONS");
        assignPlatforms("attachment-other", "BILLION:TAOBAO");
        var file =
                new MockMultipartFile(
                        "file",
                        "政策说明.pdf",
                        "application/pdf",
                        "%PDF-1.7\n政策附件".getBytes(StandardCharsets.UTF_8));
        var uploaded =
                mvc.perform(
                                multipart("/api/attachments")
                                        .file(file)
                                        .session(owner)
                                        .header("Origin", "http://localhost:5173")
                                        .header("X-Policy-Request", "1"))
                        .andExpect(status().isCreated())
                        .andReturn();
        String attachmentId =
                json.readTree(uploaded.getResponse().getContentAsByteArray()).path("id").asText();
        var form = attachmentPolicyForm(good, attachmentId);
        mvc.perform(
                        policyRequest(post("/api/policies/drafts"), other)
                                .content(form.toString().replace("\"PDD\"", "\"TAOBAO\"")))
                .andExpect(status().isNotFound());
        String id = createPolicy(owner, form.toString()).path("id").asText();
        String path = "/api/policies/" + id;
        mvc.perform(get(path).session(owner))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.form.attachmentInfo[0].id").value(attachmentId))
                .andExpect(jsonPath("$.form.attachmentInfo[0].originalName").value("政策说明.pdf"));
        mvc.perform(get(path + "/attachments/" + attachmentId + "/content").session(owner))
                .andExpect(status().isOk())
                .andExpect(content().bytes(file.getBytes()));
        mvc.perform(get(path + "/attachments/" + attachmentId + "/content").session(other))
                .andExpect(status().isNotFound());
        mvc.perform(policyRequest(delete("/api/attachments/" + attachmentId), owner))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("ATTACHMENT_REFERENCED"));
        mvc.perform(confirmedSubmission(path, owner, 1)).andExpect(status().isOk());
        String logId =
                jdbc.queryForObject(
                        "SELECT id FROM policy_audit_log WHERE policy_id=?", String.class, id);
        String history =
                path + "/audit-logs/" + logId + "/attachments/" + attachmentId + "/content";
        // 待审当前内容必须取提交快照，即使主表附件与该轮不一致。
        jdbc.update("UPDATE policy_apply SET attachment_urls='[]' WHERE id=?", id);
        mvc.perform(get(path + "/attachments/" + attachmentId + "/content").session(owner))
                .andExpect(status().isOk())
                .andExpect(content().bytes(file.getBytes()));
        mvc.perform(get(history).session(other))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.code").value("POLICY_NOT_FOUND"));
        String adminDownload =
                "/api/admin/policies/"
                        + id
                        + "/audit-logs/"
                        + logId
                        + "/attachments/"
                        + attachmentId
                        + "/content";
        mvc.perform(get(history).session(owner))
                .andExpect(status().isOk())
                .andExpect(content().bytes(file.getBytes()));
        mvc.perform(get(adminDownload).session(admin))
                .andExpect(status().isOk())
                .andExpect(content().bytes(file.getBytes()));
        mvc.perform(get(adminDownload).session(other)).andExpect(status().isNotFound());
        mvc.perform(
                        get(adminDownload.replace("/audit-logs/" + logId + "/", "/audit-logs/0/"))
                                .session(admin))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.code").value("POLICY_AUDIT_NOT_FOUND"));
        mvc.perform(get("/api/attachments/" + attachmentId + "/content").session(admin))
                .andExpect(status().isNotFound());
        String otherId = createPolicy(owner, form.toString()).path("id").asText();
        mvc.perform(
                        get(adminDownload.replace(
                                        "/" + id + "/audit-logs/", "/" + otherId + "/audit-logs/"))
                                .session(admin))
                .andExpect(status().isNotFound());
        mvc.perform(
                        policyRequest(post("/api/admin/policies/" + id + "/review"), admin)
                                .content(
                                        "{\"recordVersion\":2,\"submissionVersion\":1,\"decision\":\"REJECT\"}"))
                .andExpect(status().isOk());
        form.put("recordVersion", 3);
        form.putArray("attachmentInfo");
        mvc.perform(policyRequest(put(path + "/draft"), owner).content(form.toString()))
                .andExpect(status().isOk());
        mvc.perform(get(path + "/attachments/" + attachmentId + "/content").session(owner))
                .andExpect(status().isNotFound());
        mvc.perform(get(history).session(owner))
                .andExpect(status().isOk())
                .andExpect(content().bytes(file.getBytes()));
        mvc.perform(policyRequest(delete("/api/attachments/" + attachmentId), owner))
                .andExpect(status().isConflict());
        jdbc.update("UPDATE policy_apply SET is_deleted=1 WHERE id=?", id);
        mvc.perform(get(history).session(owner))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.code").value("POLICY_NOT_FOUND"));
        mvc.perform(get(adminDownload).session(admin))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.code").value("POLICY_AUDIT_NOT_FOUND"));
    }

    @ParameterizedTest
    @CsvSource({"false, 1", "true, 5"})
    void fiveRejectedRoundsReferenceTheirOwnSubmissionAndOnlyStoreUploadedFiles(
            boolean reuploadEachRound, int expectedFileCount) throws Exception {
        var owner = session("test-tenant", "attachment-resubmit", "OPERATIONS");
        assignPlatforms("attachment-resubmit", "BILLION:PDD");
        var good = putOnSale(importedGoodForEditing());
        long filesBefore = storedAttachmentFileCount();
        String name = "政策说明.pdf";
        String fileId = uploadChangeFile(owner, name);
        var draft = createPolicy(owner, attachmentPolicyForm(good, fileId).toString());
        String id = draft.required("id").asText();
        String path = "/api/policies/" + id;
        int recordVersion = draft.required("recordVersion").asInt();
        var roundFiles = new ArrayList<String>();
        for (int round = 1; round <= 5; round++) {
            if (round > 1 && reuploadEachRound) fileId = uploadChangeFile(owner, name);
            var form =
                    attachmentPolicyForm(good, fileId)
                            .put("recordVersion", recordVersion)
                            .put("specialRemark", "第" + round + "轮说明");
            mvc.perform(policyRequest(put(path + "/draft"), owner).content(form.toString()))
                    .andExpect(status().isOk());
            mvc.perform(confirmedSubmission(path, owner, recordVersion + 1))
                    .andExpect(status().isOk());
            mvc.perform(reviewRound(id, recordVersion + 2, round, "REJECT"))
                    .andExpect(status().isOk())
                    .andExpect(jsonPath("$.status").value("REJECTED"));
            recordVersion += 3;
            roundFiles.add(fileId);
        }

        String history = "/api/admin/policies/" + id + "/audit-logs";
        var result =
                mvc.perform(get(history).session(admin))
                        .andExpect(status().isOk())
                        .andExpect(jsonPath("$.total").value(5))
                        .andExpect(jsonPath("$.items.length()").value(5))
                        .andReturn();
        var logs = json.readTree(result.getResponse().getContentAsByteArray()).required("items");
        for (int round = 1; round <= 5; round++) {
            var log = logs.get(logs.size() - round);
            String roundPath = history + "/" + log.required("id").asText();
            String expectedFile = roundFiles.get(round - 1);
            mvc.perform(get(roundPath).session(admin))
                    .andExpect(status().isOk())
                    .andExpect(jsonPath("$.log.submissionVersion").value(round))
                    .andExpect(jsonPath("$.log.auditStatus").value("REJECTED"))
                    .andExpect(jsonPath("$.snapshot.form.specialRemark").value("第" + round + "轮说明"))
                    .andExpect(jsonPath("$.snapshot.form.attachmentInfo.length()").value(1))
                    .andExpect(
                            jsonPath("$.snapshot.form.attachmentInfo[0].id").value(expectedFile));
            mvc.perform(get(roundPath + "/attachments/" + expectedFile + "/content").session(admin))
                    .andExpect(status().isOk())
                    .andExpect(content().bytes("%PDF-1.7".getBytes(StandardCharsets.UTF_8)));
        }
        assertThat(roundFiles.stream().distinct().count()).isEqualTo(expectedFileCount);
        assertThat(storedAttachmentFileCount() - filesBefore).isEqualTo(expectedFileCount);
    }

    private long storedAttachmentFileCount() throws IOException {
        try (var files = Files.walk(attachmentDirectory)) {
            return files.filter(path -> path.endsWith("content") && Files.isRegularFile(path))
                    .count();
        }
    }

    @Test
    void attachmentDeletionWaitsForBindingTransactionAndRejectsCommittedReference()
            throws Exception {
        var owner = session("test-tenant", "attachment-race", "OPERATIONS");
        assignPlatforms("attachment-race", "BILLION:PDD");
        var uploaded =
                mvc.perform(
                                multipart("/api/attachments")
                                        .file(
                                                new MockMultipartFile(
                                                        "file",
                                                        "并发.pdf",
                                                        "application/pdf",
                                                        "%PDF-1.7"
                                                                .getBytes(StandardCharsets.UTF_8)))
                                        .session(owner)
                                        .header("Origin", "http://localhost:5173")
                                        .header("X-Policy-Request", "1"))
                        .andExpect(status().isCreated())
                        .andReturn();
        String fileId =
                json.readTree(uploaded.getResponse().getContentAsByteArray()).path("id").asText();
        String form =
                "{\"perspective\":\"BILLION\",\"attachmentInfo\":[{\"type\":\"FILE\",\"id\":\""
                        + fileId
                        + "\"}]}";
        var bound = new CountDownLatch(1);
        var commit = new CountDownLatch(1);
        var deletingStarted = new CountDownLatch(1);
        var executor = Executors.newFixedThreadPool(2);
        try {
            var binding =
                    executor.submit(
                            () ->
                                    new TransactionTemplate(transactions)
                                            .execute(
                                                    status -> {
                                                        try {
                                                            var created = createPolicy(owner, form);
                                                            bound.countDown();
                                                            if (!commit.await(10, TimeUnit.SECONDS))
                                                                throw new IllegalStateException(
                                                                        "等待事务提交超时");
                                                            return created.path("id").asText();
                                                        } catch (Exception error) {
                                                            throw new IllegalStateException(error);
                                                        }
                                                    }));
            assertThat(bound.await(10, TimeUnit.SECONDS)).isTrue();
            var deleting =
                    executor.submit(
                            () -> {
                                deletingStarted.countDown();
                                return mvc.perform(
                                                policyRequest(
                                                        delete("/api/attachments/" + fileId),
                                                        owner))
                                        .andReturn()
                                        .getResponse()
                                        .getStatus();
                            });
            assertThat(deletingStarted.await(5, TimeUnit.SECONDS)).isTrue();
            assertThatThrownBy(() -> deleting.get(200, TimeUnit.MILLISECONDS))
                    .isInstanceOf(java.util.concurrent.TimeoutException.class);
            commit.countDown();
            assertThat(binding.get(10, TimeUnit.SECONDS)).isNotBlank();
            assertThat(deleting.get(10, TimeUnit.SECONDS)).isEqualTo(409);
            mvc.perform(get("/api/attachments/" + fileId + "/content").session(owner))
                    .andExpect(status().isOk());
        } finally {
            commit.countDown();
            executor.shutdownNow();
        }
    }

    @Test
    void keepsSpecialRemarkInTheDraftAndSubmittedRound() throws Exception {
        var good = putOnSale(importedGoodForEditing());
        var owner = session("test-tenant", "remark-only-owner", "OPERATIONS");
        assignPlatforms("remark-only-owner", "BILLION:PDD");
        var form = attachmentPolicyForm(good, UUID.randomUUID().toString());
        form.putArray("attachmentInfo");
        form.put("specialRemark", "唯一特别备注");
        String id = createPolicy(owner, form.toString()).path("id").asText();
        String path = "/api/policies/" + id;
        mvc.perform(get(path).session(owner))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.form.specialRemark").value("唯一特别备注"))
                .andExpect(jsonPath("$.form.otherExplanation").doesNotExist());
        assertThat(
                        jdbc.queryForObject(
                                "SELECT remark FROM policy_apply WHERE id=?", String.class, id))
                .isEqualTo("唯一特别备注");
        form.put("recordVersion", 1).put("specialRemark", "更新后的特别备注");
        mvc.perform(policyRequest(put(path + "/draft"), owner).content(form.toString()))
                .andExpect(status().isOk());
        mvc.perform(confirmedSubmission(path, owner, 2)).andExpect(status().isOk());
        String logId =
                jdbc.queryForObject(
                        "SELECT id FROM policy_audit_log WHERE policy_id=?", String.class, id);
        mvc.perform(get(path).session(owner))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.form.specialRemark").value("更新后的特别备注"))
                .andExpect(jsonPath("$.form.otherExplanation").doesNotExist());
        mvc.perform(get(path + "/audit-logs/" + logId).session(owner))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.snapshot.form.specialRemark").value("更新后的特别备注"));
        mvc.perform(get("/api/admin/policies/" + id).session(admin))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.snapshot.form.specialRemark").value("更新后的特别备注"))
                .andExpect(jsonPath("$.snapshot.form.otherExplanation").doesNotExist());
    }

    @Test
    void physicallyDeletesOnlyOwnedUnsubmittedDraftAtTheExpectedVersion() throws Exception {
        var owner = session("test-tenant", "draft-delete-owner", "OPERATIONS");
        assignPlatforms("draft-delete-owner", "BILLION:PDD");
        var other = session("test-tenant", "draft-delete-other", "OPERATIONS");
        String id = createPolicy(owner, "{\"perspective\":\"BILLION\"}").path("id").asText();
        String path = "/api/policies/" + id + "/draft";
        mvc.perform(policyRequest(delete(path), other).param("recordVersion", "1"))
                .andExpect(status().isNotFound());
        mvc.perform(policyRequest(delete(path), admin).param("recordVersion", "1"))
                .andExpect(status().isNotFound());
        mvc.perform(
                        delete(path)
                                .param("recordVersion", "1")
                                .header("Origin", "http://localhost:5173")
                                .header("X-Policy-Request", "1"))
                .andExpect(status().isUnauthorized());
        mvc.perform(delete(path).session(owner).param("recordVersion", "1"))
                .andExpect(status().isForbidden());
        mvc.perform(policyRequest(delete(path), owner)).andExpect(status().isBadRequest());
        for (String version : List.of("0", "-1", "bad")) {
            mvc.perform(policyRequest(delete(path), owner).param("recordVersion", version))
                    .andExpect(status().isBadRequest());
        }
        mvc.perform(
                        policyRequest(put(path), owner)
                                .content("{\"perspective\":\"BILLION\",\"recordVersion\":1}"))
                .andExpect(status().isOk());
        mvc.perform(policyRequest(delete(path), owner).param("recordVersion", "1"))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("POLICY_VERSION_CONFLICT"));
        assertThat(
                        jdbc.queryForObject(
                                "SELECT COUNT(*) FROM policy_apply WHERE id=?", Integer.class, id))
                .isEqualTo(1);
        mvc.perform(policyRequest(delete(path), owner).param("recordVersion", "2"))
                .andExpect(status().isNoContent());
        assertThat(
                        jdbc.queryForObject(
                                "SELECT COUNT(*) FROM policy_apply WHERE id=?", Integer.class, id))
                .isZero();
        mvc.perform(get("/api/policies/" + id).session(owner)).andExpect(status().isNotFound());
        mvc.perform(get("/api/policies/mine").session(owner))
                .andExpect(jsonPath("$.total").value(0));
        mvc.perform(policyRequest(delete(path), owner).param("recordVersion", "2"))
                .andExpect(status().isNotFound());
    }

    @Test
    void rejectsDeletionAfterSubmissionOrWhenSubmissionHistoryExists() throws Exception {
        var owner = session("test-tenant", "draft-delete-history", "OPERATIONS");
        assignPlatforms("draft-delete-history", "BILLION:PDD");
        var good = putOnSale(importedGoodForEditing());
        for (String state : List.of("PENDING", "APPROVED", "REJECTED")) {
            String id = createPolicy(owner, "{\"perspective\":\"BILLION\"}").path("id").asText();
            jdbc.update(
                    "UPDATE policy_apply SET status=?, current_version=1,brand_id=?,series_id=? WHERE id=?",
                    state,
                    good.path("brandId").asText(),
                    good.path("seriesId").asText(),
                    id);
            mvc.perform(
                            policyRequest(delete("/api/policies/" + id + "/draft"), owner)
                                    .param("recordVersion", "1"))
                    .andExpect(status().isConflict())
                    .andExpect(jsonPath("$.code").value("POLICY_STATE_CONFLICT"));
            assertThat(
                            jdbc.queryForObject(
                                    "SELECT COUNT(*) FROM policy_apply WHERE id=?",
                                    Integer.class,
                                    id))
                    .isEqualTo(1);
        }
        String id = createPolicy(owner, "{\"perspective\":\"BILLION\"}").path("id").asText();
        jdbc.update(
                "INSERT INTO policy_audit_log (policy_id,tenant_key,version,snapshot_data,brand_id,series_id,perspective) VALUES (?,'test-tenant',1,'{}',?,?,'BILLION')",
                id,
                good.path("brandId").asText(),
                good.path("seriesId").asText());
        mvc.perform(
                        policyRequest(delete("/api/policies/" + id + "/draft"), owner)
                                .param("recordVersion", "1"))
                .andExpect(status().isConflict());
        assertThat(
                        jdbc.queryForObject(
                                "SELECT COUNT(*) FROM policy_audit_log WHERE policy_id=?",
                                Integer.class,
                                id))
                .isEqualTo(1);
    }

    @Test
    void deletingDraftReleasesOnlyItsAttachmentReference() throws Exception {
        var owner = session("test-tenant", "draft-delete-files", "OPERATIONS");
        assignPlatforms("draft-delete-files", "BILLION:PDD");
        var uploaded =
                mvc.perform(
                                multipart("/api/attachments")
                                        .file(
                                                new MockMultipartFile(
                                                        "file",
                                                        "共享附件.pdf",
                                                        "application/pdf",
                                                        "%PDF-1.7"
                                                                .getBytes(StandardCharsets.UTF_8)))
                                        .session(owner)
                                        .header("Origin", "http://localhost:5173")
                                        .header("X-Policy-Request", "1"))
                        .andExpect(status().isCreated())
                        .andReturn();
        String fileId =
                json.readTree(uploaded.getResponse().getContentAsByteArray()).path("id").asText();
        String form =
                "{\"perspective\":\"BILLION\",\"attachmentInfo\":[{\"type\":\"FILE\",\"id\":\""
                        + fileId
                        + "\"}]}";
        String first = createPolicy(owner, form).path("id").asText();
        String second = createPolicy(owner, form).path("id").asText();
        mvc.perform(
                        policyRequest(delete("/api/policies/" + first + "/draft"), owner)
                                .param("recordVersion", "1"))
                .andExpect(status().isNoContent());
        mvc.perform(get("/api/attachments/" + fileId + "/content").session(owner))
                .andExpect(status().isOk());
        mvc.perform(policyRequest(delete("/api/attachments/" + fileId), owner))
                .andExpect(status().isConflict());
        mvc.perform(
                        policyRequest(delete("/api/policies/" + second + "/draft"), owner)
                                .param("recordVersion", "1"))
                .andExpect(status().isNoContent());
        mvc.perform(policyRequest(delete("/api/attachments/" + fileId), owner))
                .andExpect(status().isNoContent());
    }

    @Test
    void draftDeletionAndSubmissionCannotBothSucceed() throws Exception {
        var good = putOnSale(importedGoodForEditing());
        var owner = session("test-tenant", "draft-delete-race", "OPERATIONS");
        assignPlatforms("draft-delete-race", "BILLION:PDD");
        var form = attachmentPolicyForm(good, UUID.randomUUID().toString());
        form.putArray("attachmentInfo");
        String id = createPolicy(owner, form.toString()).path("id").asText();
        var start = new CountDownLatch(1);
        var request = confirmedSubmission("/api/policies/" + id, owner, 1);
        var executor = Executors.newFixedThreadPool(2);
        try {
            var submit =
                    executor.submit(
                            () -> {
                                start.await();
                                return mvc.perform(request).andReturn().getResponse().getStatus();
                            });
            var deleting =
                    executor.submit(
                            () -> {
                                start.await();
                                return mvc.perform(
                                                policyRequest(
                                                                delete(
                                                                        "/api/policies/"
                                                                                + id
                                                                                + "/draft"),
                                                                owner)
                                                        .param("recordVersion", "1"))
                                        .andReturn()
                                        .getResponse()
                                        .getStatus();
                            });
            start.countDown();
            int submitted = submit.get(10, TimeUnit.SECONDS);
            int deleted = deleting.get(10, TimeUnit.SECONDS);
            if (submitted == 200) {
                assertThat(deleted).isEqualTo(409);
                assertThat(
                                jdbc.queryForObject(
                                        "SELECT status FROM policy_apply WHERE id=?",
                                        String.class,
                                        id))
                        .isEqualTo("PENDING");
                assertThat(
                                jdbc.queryForObject(
                                        "SELECT COUNT(*) FROM policy_audit_log WHERE policy_id=?",
                                        Integer.class,
                                        id))
                        .isEqualTo(1);
                assertThat(
                                jdbc.queryForObject(
                                        "SELECT COUNT(*) FROM policy_goods_detail WHERE policy_id=?",
                                        Integer.class,
                                        id))
                        .isEqualTo(1);
            } else {
                assertThat(deleted).isEqualTo(204);
                assertThat(submitted).isIn(404, 409);
                assertThat(
                                jdbc.queryForObject(
                                        "SELECT COUNT(*) FROM policy_apply WHERE id=?",
                                        Integer.class,
                                        id))
                        .isZero();
                assertThat(
                                jdbc.queryForObject(
                                        "SELECT COUNT(*) FROM policy_audit_log WHERE policy_id=?",
                                        Integer.class,
                                        id))
                        .isZero();
                assertThat(
                                jdbc.queryForObject(
                                        "SELECT COUNT(*) FROM policy_goods_detail WHERE policy_id=?",
                                        Integer.class,
                                        id))
                        .isZero();
            }
        } finally {
            executor.shutdownNow();
        }
    }

    private ObjectNode attachmentPolicyForm(JsonNode good, String attachmentId) throws Exception {
        var form =
                (ObjectNode)
                        json.readTree(
                                """
                {"perspective":"BILLION","selectedPlatforms":["PDD"],
                "startTime":"2026-11-15T09:00:00+08:00","endTime":"2099-11-30T18:00:00+08:00",
                "goodsForm":{"cards":[{"key":"common","cardType":"COMMON","followsOrderPlatforms":true,
                "targets":[{"goodsId":"%s","spuId":"%s","ram":"%s","rom":"%s"}],
                "subsidyPlans":[{"key":"fixed","subsidyMode":"FIXED","fixedAmount":"0.10"}],
                "platformAssignments":[{"platformCode":"PDD","planKey":"fixed"}]}]}}
                """
                                        .formatted(
                                                good.path("id").asText(),
                                                good.path("spuId").asText(),
                                                good.path("ram").asText(),
                                                good.path("rom").asText()));
        form.putArray("attachmentInfo")
                .addObject()
                .put("type", "FILE")
                .put("id", attachmentId)
                .put("originalName", "前端伪造的文件名.pdf");
        return form;
    }

    @Test
    void submittingAndDeletingTheSameProductCannotBothSucceed() throws Exception {
        var imported = importedGoodForEditing();
        var product =
                ((ObjectNode) editBody(imported).path("product"))
                        .put("rom", "256GB")
                        .put("status", 1);
        var created =
                mvc.perform(mutation(GOODS).content(product.toString()))
                        .andExpect(status().isCreated())
                        .andReturn();
        var selected = json.readTree(created.getResponse().getContentAsByteArray());
        String goodsId = selected.path("id").asText();
        var owner = session("test-tenant", "policy-race", "OPERATIONS");
        assignPlatforms("policy-race", "BILLION:PDD");
        String full =
                """
                {"perspective":"BILLION","selectedPlatforms":["PDD"],
                "startTime":"2026-11-10T09:00:00+08:00","endTime":"2099-11-20T18:00:00+08:00",
                "goodsForm":{"cards":[{"key":"specified","cardType":"SPECIFIED","followsOrderPlatforms":true,
                "targets":[{"goodsId":"%s","spuId":"%s","ram":"16GB","rom":"256GB"}],
                "subsidyPlans":[{"key":"ratio","subsidyMode":"RATIO","ratio":"9.25","priceBase":"POLICY_PRICE","maxSubsidyAmount":"120.00"}],
                "platformAssignments":[{"platformCode":"PDD","planKey":"ratio","quantity":null}]}]}}
                """
                        .formatted(goodsId, selected.path("spuId").asText());
        var saved =
                mvc.perform(policyRequest(post("/api/policies/drafts"), owner).content(full))
                        .andExpect(status().isCreated())
                        .andReturn();
        String id = json.readTree(saved.getResponse().getContentAsByteArray()).path("id").asText();

        var request = confirmedSubmission("/api/policies/" + id, owner, 1);
        var executor = Executors.newFixedThreadPool(2);
        var start = new CountDownLatch(1);
        try {
            var submit =
                    executor.submit(
                            () -> {
                                start.await();
                                return mvc.perform(request).andReturn().getResponse().getStatus();
                            });
            var delete =
                    executor.submit(
                            () -> {
                                start.await();
                                return mvc.perform(deleteGoods(GOODS + "/" + goodsId))
                                        .andReturn()
                                        .getResponse()
                                        .getStatus();
                            });
            start.countDown();
            int submitted = submit.get(10, TimeUnit.SECONDS);
            int deleted = delete.get(10, TimeUnit.SECONDS);
            if (submitted == 200) {
                assertThat(deleted).isEqualTo(409);
                assertThat(
                                jdbc.queryForObject(
                                        "SELECT status FROM policy_apply WHERE id=?",
                                        String.class,
                                        id))
                        .isEqualTo("PENDING");
                assertThat(
                                jdbc.queryForList(
                                        "SELECT goods_id FROM policy_goods_detail", String.class))
                        .containsExactly(goodsId);
            } else {
                assertThat(submitted).isEqualTo(409);
                assertThat(deleted).isEqualTo(204);
                assertThat(
                                jdbc.queryForObject(
                                        "SELECT status FROM policy_apply WHERE id=?",
                                        String.class,
                                        id))
                        .isEqualTo("DRAFT");
                assertThat(
                                jdbc.queryForObject(
                                        "SELECT COUNT(*) FROM policy_audit_log", Integer.class))
                        .isZero();
                assertThat(
                                jdbc.queryForObject(
                                        "SELECT COUNT(*) FROM policy_goods_detail", Integer.class))
                        .isZero();
            }
        } finally {
            executor.shutdownNow();
        }
    }

    private MockHttpServletRequestBuilder policyRequest(
            MockHttpServletRequestBuilder request, MockHttpSession owner) {
        return request.session(owner)
                .header("Origin", "http://localhost:5173")
                .header("X-Policy-Request", "1")
                .contentType("application/json");
    }

    private void referenceGoods(String code, String goodsId) {
        jdbc.update(
                """
                INSERT INTO policy_apply (tenant_key, policy_no, applicant_id, applicant_name, channel_type, status, current_version, brand_id, series_id)
                SELECT u.tenant_key, ?, u.id, u.name, 'RETAIL', 'PENDING', 1, g.brand_id, g.series_id FROM user_info u CROSS JOIN goods g
                WHERE u.tenant_key='test-tenant' AND u.open_id='admin' AND g.id=?
                """,
                code,
                goodsId);
        jdbc.update(
                """
                INSERT INTO policy_audit_log (policy_id,tenant_key,version,snapshot_data,brand_id,series_id,perspective)
                SELECT id,tenant_key,1,'{}',brand_id,series_id,channel_type FROM policy_apply WHERE policy_no=?
                """,
                code);
        jdbc.update(
                """
                INSERT INTO policy_round_platform (policy_id,version,tenant_key,perspective,platform_code)
                SELECT id,1,tenant_key,channel_type,'JD' FROM policy_apply WHERE policy_no=?
                """,
                code);
        jdbc.update(
                """
                INSERT INTO policy_goods_detail (policy_id,version,platform_code,goods_id,spu_id,ram,rom,brand_id,series_id)
                SELECT p.id,1,'JD',g.id,g.spu_id,g.ram,g.rom,g.brand_id,g.series_id FROM policy_apply p CROSS JOIN goods g WHERE p.policy_no=? AND g.id=?
                """,
                code,
                goodsId);
    }

    private MockHttpServletRequestBuilder deleteGoods(String path) {
        return delete(path)
                .session(admin)
                .header("Origin", "http://localhost:5173")
                .header("X-Policy-Request", "1");
    }

    private String start(String brand, String key) throws Exception {
        var result =
                mvc.perform(startRequest(brand, key))
                        .andExpect(status().isAccepted())
                        .andExpect(jsonPath("$.id").isString())
                        .andExpect(jsonPath("$.lastMaxId").doesNotExist())
                        .andReturn();
        return json.readTree(result.getResponse().getContentAsString(StandardCharsets.UTF_8))
                .path("id")
                .asText();
    }

    @Test
    void persistsAllTextBeforeTheFinalConfigurationForAnUnlistedModel() throws Exception {
        String model = "星河 Q7 (星图联名) 2+8";
        String policy = model + " 12+512";
        var source = goods(model + " 清风蓝 12+512", "Q7-NEW", "12+512", model, "星河系列", policy, null);
        importForCleaning(List.of(source));
        startClean(OPPO, null, false, 1);
        cleaning.processNextBatch();

        mvc.perform(get(GOODS).session(admin).param("keyword", "Q7-NEW"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.total").value(1))
                .andExpect(jsonPath("$.items[0].modelName").value(model))
                .andExpect(jsonPath("$.items[0].policyName").value(policy))
                .andExpect(jsonPath("$.items[0].seriesName").value("星河系列"))
                .andExpect(jsonPath("$.items[0].ram").value("12GB"))
                .andExpect(jsonPath("$.items[0].rom").value("512GB"))
                .andExpect(jsonPath("$.items[0].status").value(2));
        assertThat(jdbc.queryForObject("SELECT name FROM spu", String.class)).isEqualTo(model);
    }

    @Test
    void importsAndReviewsTrailingAPoliciesAsASeparateCatalogModel() throws Exception {
        String model = "Find X9s Pro";
        String marked = "Find X9s Pro（A）";
        String policy = "Find X9s Pro 12+256";
        String title = "Find X9s Pro 白色 12+256";
        String series = "FindX系列";
        importForCleaning(
                List.of(
                        goods(title, "X9-STD", "12+256", model, series, policy, null),
                        goods(title, "X9-AUTO", "12+256", model, series, policy + "A", null),
                        goods(
                                "Find X9s Pro 白色/星耀黑 12+256",
                                "X9-REVIEW",
                                "12+256",
                                model,
                                series,
                                policy + "A",
                                null)));
        startClean(OPPO, null, false, 3);
        cleaning.processNextBatch();

        mvc.perform(get(GOODS).session(admin).param("keyword", "X9-STD"))
                .andExpect(jsonPath("$.items[0].modelName").value(model));
        var result =
                mvc.perform(get(GOODS).session(admin).param("keyword", "X9-AUTO"))
                        .andExpect(jsonPath("$.items[0].modelName").value(marked))
                        .andExpect(jsonPath("$.items[0].goodsName").value(title))
                        .andExpect(jsonPath("$.items[0].policyName").value(policy + "A"))
                        .andExpect(jsonPath("$.items[0].ram").value("12GB"))
                        .andExpect(jsonPath("$.items[0].rom").value("256GB"))
                        .andReturn();
        var auto = json.readTree(result.getResponse().getContentAsByteArray()).path("items").get(0);
        String markedSpuId = auto.path("spuId").asText();
        var edit = editBody(auto);
        ((ObjectNode) edit.path("product")).put("modelName", marked + "\u00a0").put("status", 1);
        mvc.perform(putGoods(GOODS + "/" + auto.path("id").asText(), edit))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.modelName").value(marked))
                .andExpect(jsonPath("$.spuId").value(markedSpuId));

        String path = SOURCES + "/" + sourceId("X9-REVIEW");
        mvc.perform(get(path).session(admin))
                .andExpect(jsonPath("$.candidate.modelName").value(marked))
                .andExpect(jsonPath("$.candidate.suggestedAction").value("REVIEW"));
        mvc.perform(mutation(path + "/review").content(sourceApproval(series, model, "12+256")))
                .andExpect(status().isBadRequest());
        mvc.perform(mutation(path + "/review").content(sourceApproval(series, marked, "12+256")))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.result.status").value("MANUAL_PASSED"));

        mvc.perform(get(GOODS).session(admin).param("keyword", marked))
                .andExpect(jsonPath("$.total").value(2))
                .andExpect(jsonPath("$.items[*].spuId", contains(markedSpuId, markedSpuId)));
        assertThat(jdbc.queryForList("SELECT name FROM spu", String.class))
                .containsExactlyInAnyOrder(model, marked);
    }

    @Test
    void importsCompleteOnePlusModelsAndKeepsTheirVariantsAndSourceErrorsSeparate()
            throws Exception {
        String series = "一加Ace系列";
        String base = "一加Ace5";
        String model = "一加Ace5 至尊版";
        String policy = model + " 16+256";
        var sources =
                List.of(
                        goods(
                                model + " 清风蓝 16+256",
                                "ACE-BLUE",
                                "16+256",
                                model,
                                series,
                                policy,
                                null),
                        goods(
                                model + " 幻影黑 16+256",
                                "ACE-BLACK",
                                "16+256",
                                model,
                                series,
                                policy,
                                null),
                        goods(
                                model + " 燃力钛 16+1T",
                                "ACE-TB",
                                "16+1T",
                                model,
                                series,
                                model + " 16+1T",
                                null),
                        goods(
                                base + " 清风蓝 16+256",
                                "ACE-BASE",
                                "16+256",
                                base,
                                series,
                                base + " 16+256",
                                null),
                        goods(
                                model + " 幻影黑 16+256",
                                "ACE-BAD-MODEL",
                                "16+256",
                                base,
                                series,
                                policy,
                                null),
                        goods(
                                model + " 幻影黑 16+256",
                                "ACE-BAD-SKU",
                                "12+256",
                                model,
                                series,
                                policy,
                                null));
        importForCleaning(ONEPLUS, sources);
        startClean(ONEPLUS, null, false, sources.size());
        cleaning.processNextBatch();
        assertThat(jdbc.queryForList("SELECT name FROM spu", String.class))
                .containsExactlyInAnyOrder(base, model);
        assertThat(jdbc.queryForObject("SELECT name FROM series", String.class)).isEqualTo(series);
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM goods WHERE status=2", Integer.class))
                .isEqualTo(4);
        assertThat(
                        jdbc.queryForList(
                                """
                SELECT c.color_name FROM goods g JOIN spu p ON p.id=g.spu_id JOIN color_dict c ON c.id=g.color_id
                WHERE p.name=? AND g.ram='16GB' AND g.rom='256GB'
                """,
                                String.class,
                                model))
                .containsExactlyInAnyOrder("清风蓝", "幻影黑");
        mvc.perform(get(GOODS).session(admin).param("keyword", "ACE-TB"))
                .andExpect(jsonPath("$.items[0].modelName").value(model))
                .andExpect(jsonPath("$.items[0].policyName").value(model + " 16+1T"))
                .andExpect(jsonPath("$.items[0].rom").value("1024GB"))
                .andExpect(jsonPath("$.items[0].edition").doesNotHaveJsonPath());
        for (String number : List.of("ACE-BAD-MODEL", "ACE-BAD-SKU")) {
            mvc.perform(get(SOURCES + "/" + sourceId(number)).session(admin))
                    .andExpect(jsonPath("$.result.suggestedAction").value("CORRECT_SOURCE"))
                    .andExpect(jsonPath("$.mappingStatus").value("UNMAPPED"));
        }
        var misplaced =
                goods(
                        model + " 星耀黑 16+256",
                        "ACE-BAD-SERIES",
                        "16+256",
                        model,
                        "另一系列",
                        policy,
                        null);
        importForCleaning(ONEPLUS, List.of(misplaced));
        startClean(ONEPLUS, null, false, 1);
        cleaning.processNextBatch();
        String path = SOURCES + "/" + sourceId(misplaced.goodsNo());
        mvc.perform(get(path).session(admin))
                .andExpect(jsonPath("$.result.suggestedAction").value("CORRECT_SOURCE"))
                .andExpect(jsonPath("$.mappingStatus").value("UNMAPPED"));
        mvc.perform(mutation(path + "/review").content(sourceApproval("另一系列", model, "16+256")))
                .andExpect(status().isBadRequest());
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM goods", Integer.class)).isEqualTo(4);
    }

    @Test
    void cleansRealNameShapesAndReviewsConflictsAndExclusions() throws Exception {
        importForCleaning(
                List.of(
                        goods(
                                "A5 活力版 琥珀黑 8+256",
                                "A5-H",
                                "8+256",
                                "A5 活力版",
                                "A系列",
                                "A5 活力版8+256",
                                "手机-一加（高成本折扣）"),
                        goods(
                                "A5 活力版 (8GB+256GB) 琥珀黑",
                                "A5-H2",
                                "8+256",
                                "A5 活力版",
                                "A系列",
                                "A5 活力版 8+256",
                                null),
                        goods(
                                "A5 活力版 琥珀黑 8+128",
                                "A5-H3",
                                "12+256",
                                "A5 活力版",
                                "A系列",
                                "A5 活力版 12+256",
                                null),
                        goods("A11 暮辰紫 8+256", "A11-Z", "8+256", "A11", "A系列", "A11 6+256", null),
                        goods(
                                "Reno16 星河紫 12+256 简装版",
                                "R16-Z",
                                "12+256 简装版",
                                "Reno16",
                                "Reno系列",
                                "Reno16 12+256 简装",
                                null),
                        goods("Reno12 周边", "R12-X", "0", "IOT&配件", "Reno系列", null, null),
                        goods(
                                "A55 律动黑 6+128",
                                "A55-H",
                                "6+128",
                                "A55",
                                "手机-一加（高成本折扣）",
                                "A55 6+128",
                                null)));
        cleaning.processNextBatch();
        mvc.perform(get(CLEANING + "/jobs/active").session(admin))
                .andExpect(status().isNoContent());
        mvc.perform(get(CLEANING + "/preview").session(admin).param("brandName", OPPO))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.total").value(7))
                .andExpect(jsonPath("$.eligible").value(7))
                .andExpect(jsonPath("$.items[0].status").value("PENDING"));
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM goods", Integer.class)).isZero();
        String batch = startClean(OPPO, null, false, 7);
        cleaning.processNextBatch();
        mvc.perform(get(CLEANING + "/jobs/" + batch).session(admin))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.progress").value(100))
                .andExpect(jsonPath("$.status").value("COMPLETED"))
                .andExpect(jsonPath("$.resultCounts.AUTO_PASSED").value(3))
                .andExpect(jsonPath("$.resultCounts.REVIEW_REQUIRED").value(4));
        mvc.perform(get(GOODS).session(admin).param("keyword", "A5-H3"))
                .andExpect(jsonPath("$.total").value(1))
                .andExpect(jsonPath("$.items[0].ram").value("12GB"))
                .andExpect(jsonPath("$.items[0].rom").value("256GB"));
        mvc.perform(
                        get("/api/admin/catalog/cleaning/results")
                                .session(admin)
                                .param("keyword", "A11")
                                .param("status", "REVIEW_REQUIRED"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.total").value(1))
                .andExpect(jsonPath("$.items[0].suggestedAction").value("CORRECT_SOURCE"))
                .andExpect(jsonPath("$.items[0].spec").value("6GB+256GB"));
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM color_dict", Integer.class)).isOne();
        long excluded = sourceId("R12-X");
        mvc.perform(get(SOURCES + "/" + excluded).session(admin))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.result.suggestedAction").value("EXCLUDE"));
        mvc.perform(
                        mutation(SOURCES + "/" + excluded + "/review")
                                .content("{\"recordVersion\":1,\"decision\":\"EXCLUDE\"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.result.status").value("EXCLUDED"))
                .andExpect(jsonPath("$.original.goodsField4").value("Reno系列"));
        mvc.perform(
                        mutation(SOURCES + "/" + excluded + "/review")
                                .content("{\"recordVersion\":1,\"decision\":\"EXCLUDE\"}"))
                .andExpect(status().isConflict());
        long shortPack = sourceId("R16-Z");
        mvc.perform(get(SOURCES + "/" + shortPack).session(admin))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.result.suggestedAction").value("CORRECT_SOURCE"))
                .andExpect(jsonPath("$.original.goodsField1").value("Reno16 12+256 简装"));
        mvc.perform(
                        mutation(SOURCES + "/" + shortPack + "/review")
                                .content(
                                        """
                {"recordVersion":1,"decision":"APPROVE",
                 "target":{"seriesName":"Reno系列","modelName":"Reno16","spec":"12GB+256GB","colorName":"星河紫"}}
                """))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("CATALOG_CLEAN_INVALID_REQUEST"));
        mvc.perform(get(GOODS).session(admin).param("keyword", "R16-Z"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.total").value(0));
        assertThat(
                        jdbc.queryForObject(
                                "SELECT COUNT(*) FROM catalog_operation_log WHERE entity_type = 'CLEAN_JOB' OR action_type LIKE 'CLEAN_%'",
                                Integer.class))
                .isZero();
        assertThat(
                        jdbc.queryForObject(
                                "SELECT COUNT(*) FROM policy_review_delivery WHERE action_type='GROUP_MESSAGE'",
                                Integer.class))
                .isZero();
        mvc.perform(
                        get(SOURCES + "/" + shortPack)
                                .session(session("other-tenant", "other-cleaning", "ADMIN")))
                .andExpect(status().isForbidden());
    }

    @Test
    void startsManualJobAndRetriesWithoutLeavingPartialMappings() throws Exception {
        importForCleaning(
                List.of(
                        goods(
                                "K10活力版 星耀黑 12+256",
                                "K10-H",
                                "12+256",
                                "K10活力版",
                                "K系列",
                                "K10活力版 12+256",
                                null)));
        mvc.perform(cleanRequest(OPPO, null, false, 2, "stale"))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("CATALOG_CLEAN_SCOPE_CHANGED"));
        String batch = startClean(OPPO, null, false, 1);
        mvc.perform(cleanRequest(OPPO, null, false, 1, "same-scope"))
                .andExpect(status().isAccepted())
                .andExpect(jsonPath("$.id").value(batch));
        mvc.perform(cleanRequest(ONEPLUS, null, false, 1, "other-scope"))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("CATALOG_CLEAN_ACTIVE"));
        jdbc.execute(
                "ALTER TABLE goods ADD CONSTRAINT ck_test_goods CHECK (product_no <> 'K10-H')");
        try {
            cleaning.processNextBatch();
            assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM goods", Integer.class)).isZero();
            assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM spu", Integer.class)).isZero();
            assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM color_dict", Integer.class))
                    .isZero();
            mvc.perform(get(CLEANING + "/jobs/" + batch).session(admin))
                    .andExpect(status().isOk())
                    .andExpect(jsonPath("$.status").value("FAILED"))
                    .andExpect(jsonPath("$.resultCounts.ERROR").value(1));
        } finally {
            jdbc.execute("ALTER TABLE goods DROP CONSTRAINT ck_test_goods");
        }
        long source = sourceId("K10-H");
        mvc.perform(
                        mutation(SOURCES + "/" + source + "/clean-retry")
                                .content("{\"recordVersion\":1,\"requestKey\":\"retry-test\"}"))
                .andExpect(status().isAccepted());
        cleaning.processNextBatch();
        mvc.perform(get(SOURCES + "/" + source).session(admin))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.result.status").value("AUTO_PASSED"))
                .andExpect(jsonPath("$.result.modelName").value("K10活力版"))
                .andExpect(jsonPath("$.result.colorName").value("星耀黑"));
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM color_dict", Integer.class)).isOne();
        assertThat(
                        jdbc.queryForObject(
                                "SELECT COUNT(*) FROM policy_review_delivery WHERE action_type='GROUP_MESSAGE'",
                                Integer.class))
                .isZero();
    }

    @Test
    void reprocessesUnmappedReviewsAndKeepsColorEvidenceWhenOtherFieldsConflict() throws Exception {
        importForCleaning(
                List.of(
                        goods(
                                "Reno17 冰月白 12+512",
                                "ALIAS",
                                "12+512",
                                "Reno17",
                                "Reno系列",
                                "Reon17 12+512",
                                null),
                        goods(
                                "Reno17 Pro 初雪白 12+256",
                                "ALIAS-PRO",
                                "12+256",
                                "Reno17 Pro",
                                "Reno系列",
                                "Reon17 Pro 12+256",
                                null),
                        goods(
                                "Reno17 月夜黑 12+512",
                                "SPEC-CONFLICT",
                                "12+512",
                                "Reno17",
                                "Reno系列",
                                "Reno17 12+256",
                                null),
                        goods(
                                "Reno17 冰月白 12+512",
                                "OTHER-MODEL",
                                "12+512",
                                "Reno17",
                                "Reno系列",
                                "Reno17 Pro 12+512",
                                null),
                        goods(
                                "Reno17 12+512 蓝/紫",
                                "MULTIPLE",
                                "12+512",
                                "Reno17",
                                "Reno系列",
                                "Reno17 12+512",
                                null),
                        goods(
                                "Reno17（奇遇喵）",
                                "NO-CONFIG-IN-TITLE",
                                "12+512",
                                "Reno17",
                                "Reno系列",
                                null,
                                null),
                        goods(
                                "Reno17 12+512",
                                "NO-COLOR",
                                "12+512",
                                "Reno17",
                                "Reno系列",
                                "Reno17 12+512",
                                null),
                        goods(
                                "Reno17 12+512 蓝/紫",
                                "PROTECTED",
                                "12+512",
                                "Reno17",
                                "Reno系列",
                                "Reno17 12+512",
                                null)));
        String initial = startClean(OPPO, null, false, 8);
        cleaning.processNextBatch();
        long protectedId = sourceId("PROTECTED");
        mvc.perform(
                        mutation(SOURCES + "/" + protectedId + "/review")
                                .content(
                                        """
                {"recordVersion":1,"decision":"APPROVE",
                 "target":{"seriesName":"Reno系列","modelName":"Reno17","spec":"12+512","colorName":"冰月白"}}
                """))
                .andExpect(status().isOk());
        mvc.perform(get(CLEANING + "/preview").session(admin).param("brandName", OPPO))
                .andExpect(jsonPath("$.eligible").value(0));
        mvc.perform(
                        get(CLEANING + "/preview")
                                .session(admin)
                                .param("brandName", OPPO)
                                .param("includeReviews", "true"))
                .andExpect(jsonPath("$.eligible").value(7));
        String rerun = startClean(OPPO, null, true, 7);
        assertThat(rerun).isNotEqualTo(initial);
        cleaning.processNextBatch();
        mvc.perform(get(SOURCES + "/" + sourceId("ALIAS")).session(admin))
                .andExpect(jsonPath("$.result.suggestedAction").value("CORRECT_SOURCE"))
                .andExpect(jsonPath("$.result.modelName").value("Reon17"))
                .andExpect(jsonPath("$.result.colorName").value("冰月白"))
                .andExpect(jsonPath("$.original.goodsField1").value("Reon17 12+512"));
        mvc.perform(get(SOURCES + "/" + sourceId("ALIAS-PRO")).session(admin))
                .andExpect(jsonPath("$.result.suggestedAction").value("CORRECT_SOURCE"))
                .andExpect(jsonPath("$.result.modelName").value("Reon17 Pro"))
                .andExpect(jsonPath("$.result.colorName").value("初雪白"));
        mvc.perform(get(SOURCES + "/" + sourceId("SPEC-CONFLICT")).session(admin))
                .andExpect(jsonPath("$.result.suggestedAction").value("CORRECT_SOURCE"))
                .andExpect(jsonPath("$.result.spec").value("12GB+256GB"))
                .andExpect(jsonPath("$.result.colorName").value("月夜黑"));
        mvc.perform(get(SOURCES + "/" + sourceId("OTHER-MODEL")).session(admin))
                .andExpect(jsonPath("$.result.status").value("REVIEW_REQUIRED"))
                .andExpect(jsonPath("$.result.colorName").value("冰月白"));
        mvc.perform(get(SOURCES + "/" + sourceId("MULTIPLE")).session(admin))
                .andExpect(jsonPath("$.result.status").value("REVIEW_REQUIRED"))
                .andExpect(jsonPath("$.result.colorCandidates[0]").value("蓝"))
                .andExpect(jsonPath("$.result.colorCandidates[1]").value("紫"));
        mvc.perform(get(SOURCES + "/" + sourceId("NO-CONFIG-IN-TITLE")).session(admin))
                .andExpect(jsonPath("$.result.status").value("REVIEW_REQUIRED"))
                .andExpect(jsonPath("$.result.colorName").value("奇遇喵"));
        mvc.perform(get(SOURCES + "/" + sourceId("NO-COLOR")).session(admin))
                .andExpect(jsonPath("$.result.colorCandidates").isEmpty());
        mvc.perform(get(SOURCES + "/" + protectedId).session(admin))
                .andExpect(jsonPath("$.result.status").value("MANUAL_PASSED"))
                .andExpect(jsonPath("$.result.recordVersion").value(2));
        mvc.perform(get(CLEANING + "/jobs/" + rerun).session(admin))
                .andExpect(jsonPath("$.total").value(7));
    }

    private MockHttpServletRequestBuilder cleanRequest(
            String brand, LocalDate date, boolean reviews, long count, String key)
            throws Exception {
        return mutation(CLEANING + "/jobs")
                .content(
                        json.writeValueAsBytes(
                                new com.company.policy.dto.CatalogCleaningRequest.Start(
                                        brand, date, reviews, count, key)));
    }

    private String startClean(String brand, LocalDate date, boolean reviews, long count)
            throws Exception {
        var response =
                mvc.perform(cleanRequest(brand, date, reviews, count, UUID.randomUUID().toString()))
                        .andExpect(status().isAccepted())
                        .andReturn()
                        .getResponse();
        return json.readTree(response.getContentAsString(StandardCharsets.UTF_8))
                .path("id")
                .asText();
    }

    @Test
    void incompleteOrCancelledImportsNeverEnterTheCleaningPool() throws Exception {
        String importId = start(OPPO, UUID.randomUUID().toString());
        when(upstream.queryPage(any()))
                .thenReturn(new JackyunGoodsPage(OPPO, List.of(ORIGINAL), CURSOR))
                .thenThrow(new JackyunRateLimitException(60));
        step(importId);
        step(importId);
        assertThat(state(importId)).isEqualTo("PAUSED");
        mvc.perform(get(CLEANING + "/preview").session(admin).param("brandName", OPPO))
                .andExpect(jsonPath("$.total").value(0))
                .andExpect(jsonPath("$.eligible").value(0));
        mvc.perform(control(importId, "cancel", version(importId))).andExpect(status().isOk());
        mvc.perform(get(CLEANING + "/preview").session(admin).param("brandName", OPPO))
                .andExpect(jsonPath("$.total").value(0))
                .andExpect(jsonPath("$.eligible").value(0));
        mvc.perform(cleanRequest(OPPO, null, false, 1, "after-cancel"))
                .andExpect(status().isConflict());
        mvc.perform(get(CLEANING + "/results").session(admin))
                .andExpect(jsonPath("$.total").value(0));
        mvc.perform(get(SOURCES).session(admin)).andExpect(jsonPath("$.total").value(0));
        assertThat(stageRows(importId)).isZero();
    }

    private int stageRows(String jobId) {
        return jdbc.queryForObject(
                "SELECT COUNT(*) FROM goods_sync_stage_item WHERE job_id=?", Integer.class, jobId);
    }

    private java.util.Map<String, Object> sourceState(long id) {
        return jdbc.queryForMap(
                "SELECT goods_name, goods_no, sku_name, cate_name, goods_field1, goods_field4, gmt_modified, last_seen_job_id, record_version, clean_status, mapping_status, goods_id FROM source_goods_item WHERE id=?",
                id);
    }

    private static String testSku(String goodsNo) {
        return Long.toString(
                1_000_000_000_000_000_000L + Integer.toUnsignedLong(goodsNo.hashCode()));
    }

    private static Goods goods(
            String name,
            String goodsNo,
            String sku,
            String category,
            String field4,
            String field1,
            String field5) {
        return new Goods(
                name,
                goodsNo,
                sku,
                category,
                field4,
                field1,
                field5,
                testSku(goodsNo),
                null,
                null,
                null,
                null,
                null);
    }

    private String importForCleaning(List<Goods> goods) throws Exception {
        return importForCleaning(OPPO, goods);
    }

    private String importForCleaning(String brand, List<Goods> goods) throws Exception {
        String id = start(brand, UUID.randomUUID().toString());
        when(upstream.queryPage(any()))
                .thenReturn(new JackyunGoodsPage(brand, goods, CURSOR))
                .thenReturn(new JackyunGoodsPage(brand, List.of(), CURSOR));
        step(id);
        step(id);
        return id;
    }

    private long sourceId(String goodsNo) {
        return jdbc.queryForObject(
                "SELECT id FROM source_goods_item WHERE goods_no = ?", Long.class, goodsNo);
    }

    private MockHttpServletRequestBuilder startRequest(String brand, String key) throws Exception {
        return mutation(JOBS)
                .content(json.writeValueAsBytes(new GoodsSyncRequest(brand, key, null, null)));
    }

    private MockHttpServletRequestBuilder control(String id, String action, int version)
            throws Exception {
        return mutation(JOBS + "/" + id + "/" + action)
                .content(json.writeValueAsBytes(new GoodsSyncRequest.Control(version)));
    }

    private MockHttpServletRequestBuilder mutation(String path) {
        return post(path)
                .session(admin)
                .header("Origin", "http://localhost:5173")
                .header("X-Policy-Request", "1")
                .contentType("application/json");
    }

    // 为历史场景准备当时的测试分工，包含同一渠道平台在不同时点的交接。
    private void assignPlatforms(String openId, String... scopes) {
        for (var scope : scopes) {
            var pair = scope.split(":");
            jdbc.update(
                    "DELETE FROM user_platform_assignment WHERE tenant_key='test-tenant' AND perspective=? AND platform_code=?",
                    pair[0],
                    pair[1]);
            jdbc.update(
                    "INSERT INTO user_platform_assignment (tenant_key,perspective,platform_code,user_id,member_kind) SELECT tenant_key,?,?,id,'SUBMITTER' FROM user_info WHERE tenant_key='test-tenant' AND open_id=?",
                    pair[0],
                    pair[1],
                    openId);
        }
    }

    private CurrentUserResponse account(String tenant, String openId, String... roleCodes) {
        var identity = users.saveVerifiedIdentity(tenant, openId, null, "测试用户", null);
        jdbc.update(
                "DELETE FROM sys_user_role WHERE tenant_key=? AND user_id=?",
                tenant,
                identity.id());
        for (String role : roleCodes)
            com.company.policy.ReviewAccounts.grant(
                    jdbc, Long.parseLong(identity.id()), tenant, role);
        return users.saveVerifiedIdentity(tenant, openId, null, "测试用户", null);
    }

    private void presetReviewers() {
        jdbc.update(
                """
                INSERT INTO policy_review_brand_owner(tenant_key,brand_id,purchase_user_id,product_mode,brand_product_user_id)
                SELECT u.tenant_key,b.id,u.id,'BY_SERIES',NULL FROM brand b CROSS JOIN user_info u
                WHERE u.tenant_key='test-tenant' AND u.open_id='admin'
                AND NOT EXISTS(SELECT 1 FROM policy_review_brand_owner x WHERE x.tenant_key=u.tenant_key AND x.brand_id=b.id)
                """);
        jdbc.update(
                """
                INSERT INTO policy_review_series_owner(tenant_key,brand_id,series_id,product_user_id)
                SELECT b.tenant_key,b.brand_id,s.id,u.id FROM policy_review_brand_owner b JOIN series s ON s.brand_id=b.brand_id
                JOIN user_info u ON u.tenant_key=b.tenant_key AND u.open_id='product-reviewer'
                WHERE b.tenant_key='test-tenant' AND b.product_mode='BY_SERIES'
                AND NOT EXISTS(SELECT 1 FROM policy_review_series_owner x WHERE x.tenant_key=b.tenant_key AND x.series_id=s.id)
                """);
    }

    private MockHttpSession session(String tenant, String openId, String... roleCodes) {
        var user = account(tenant, openId, roleCodes);
        var request = new MockHttpServletRequest();
        sessions.establish(request, new AuthSessionResponse(user, Instant.now().plusSeconds(600)));
        return (MockHttpSession) request.getSession();
    }

    private void step(String id) {
        jdbc.update("UPDATE goods_sync_job SET next_request_at=CURRENT_TIMESTAMP WHERE id=?", id);
        sync.processNextPage();
    }

    private String cursor(String id) {
        return jdbc.queryForObject(
                "SELECT last_max_id FROM goods_sync_job WHERE id=?", String.class, id);
    }

    private String state(String id) {
        return jdbc.queryForObject(
                "SELECT status FROM goods_sync_job WHERE id=?", String.class, id);
    }

    private int version(String id) {
        return jdbc.queryForObject(
                "SELECT record_version FROM goods_sync_job WHERE id=?", Integer.class, id);
    }
}
