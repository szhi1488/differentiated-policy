package com.company.policy;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.core.ResolvableType;
import org.springframework.core.io.Resource;
import org.springframework.http.ResponseEntity;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.servlet.mvc.method.annotation.RequestMappingHandlerMapping;

@SpringBootTest(properties = {"spring.config.import=", "feishu.app-secret="})
@AutoConfigureMockMvc
class ErpApiContractTest {
    @Autowired MockMvc mvc;
    @Autowired ObjectMapper json;
    @Autowired RequestMappingHandlerMapping requestMappingHandlerMapping;

    private JsonNode openApi() throws Exception {
        var response =
                mvc.perform(get("/v3/api-docs"))
                        .andExpect(status().isOk())
                        .andReturn()
                        .getResponse();
        return json.readTree(response.getContentAsByteArray());
    }

    @Test
    void declaredErpErrorsUseTheJsonErrorBody() throws Exception {
        var api = openApi();
        var paths = api.path("paths");
        assertThat(paths.path("/api/admin/catalog/goods").path("get").path("responses").has("400"))
                .isTrue();
        assertThat(paths.path("/api/admin/policies").path("get").path("responses").has("403"))
                .isTrue();
        for (var path : paths.properties()) {
            if (!path.getKey().startsWith("/api/")) continue;
            for (var method : path.getValue().properties()) {
                var responses = method.getValue().get("responses");
                if (responses == null) continue;
                assertThat(responses.fieldNames())
                        .as("%s %s", method.getKey(), path.getKey())
                        .toIterable()
                        .anyMatch(code -> code.startsWith("2"));
                for (var status : responses.properties()) {
                    if (status.getKey().startsWith("4") || status.getKey().startsWith("5")) {
                        var content = status.getValue().path("content");
                        assertThat(content.fieldNames())
                                .as("%s %s %s", method.getKey(), path.getKey(), status.getKey())
                                .toIterable()
                                .containsExactly("application/json");
                        assertThat(
                                        content.path("application/json")
                                                .path("schema")
                                                .path("$ref")
                                                .asText())
                                .isEqualTo("#/components/schemas/ApiError");
                    }
                }
            }
        }
        assertThat(api.at("/components/schemas/ApiError/properties").fieldNames())
                .toIterable()
                .containsExactlyInAnyOrder("code", "message");
    }

    @Test
    void urlIdsAreDocumentedAsStringsAndEmptySuccessesHaveNoBody() throws Exception {
        var paths = openApi().path("paths");
        for (String path :
                List.of(
                        "/api/admin/catalog/goods",
                        "/api/admin/policies/{id}/audit-logs/{logId}")) {
            var parameters = paths.path(path).path("get").path("parameters");
            for (String name :
                    path.contains("{") ? List.of("id", "logId") : List.of("seriesId", "spuId")) {
                var parameter =
                        parameters
                                .valueStream()
                                .filter(item -> item.path("name").asText().equals(name))
                                .findFirst()
                                .orElseThrow();
                assertThat(parameter.at("/schema/type").asText())
                        .as("%s %s", path, name)
                        .isEqualTo("string");
                assertThat(parameter.at("/schema/format").isMissingNode()).isTrue();
            }
        }
        var active = paths.path("/api/admin/catalog/cleaning/jobs/active").at("/get/responses");
        assertThat(active.has("200")).isTrue();
        assertThat(active.path("204").has("content")).isFalse();
        assertThat(paths.path("/api/attachments").at("/post/responses").fieldNames())
                .toIterable()
                .contains("201")
                .doesNotContain("200");
        assertThat(paths.path("/api/auth/logout").at("/post/responses").fieldNames())
                .toIterable()
                .contains("204")
                .doesNotContain("200");
    }

    @Test
    void erpRoutesAcceptRequestDtosAndReturnResponseViews() {
        requestMappingHandlerMapping
                .getHandlerMethods()
                .forEach(
                        (route, handler) -> {
                            if (route.getPatternValues().stream()
                                    .noneMatch(path -> path.startsWith("/api/"))) return;
                            for (var parameter : handler.getMethodParameters()) {
                                if (parameter.hasParameterAnnotation(RequestBody.class)) {
                                    assertThat(parameter.getParameterType().getPackageName())
                                            .as("%s 的请求体", route)
                                            .isEqualTo("com.company.policy.dto");
                                }
                            }
                            assertResponseView(
                                    ResolvableType.forMethodReturnType(handler.getMethod()),
                                    route.toString());
                        });
    }

    private static void assertResponseView(ResolvableType type, String route) {
        var raw = type.toClass();
        if (raw == void.class || raw == Void.class || raw == Resource.class) return;
        if (raw != ResponseEntity.class && raw != List.class) {
            assertThat(raw.getPackageName())
                    .as("%s 的响应类型 %s", route, raw.getSimpleName())
                    .isEqualTo("com.company.policy.vo");
        }
        for (var argument : type.getGenerics()) assertResponseView(argument, route);
    }

    @Test
    void openApiDescribesTheSuccessModelsOfGoodsAndPolicyRoutes() throws Exception {
        var api = openApi();
        for (String path :
                List.of(
                        "/api/admin/catalog/goods",
                        "/api/catalog/goods",
                        "/api/admin/source-goods")) {
            assertThat(properties(successSchema(api, "get", path)))
                    .as(path)
                    .containsExactlyInAnyOrder("items", "total");
        }
        var ledger = successSchema(api, "get", "/api/admin/policies");
        assertThat(properties(ledger))
                .containsExactlyInAnyOrder("items", "total", "page", "pageSize", "counts");
        assertThat(properties(resolve(api, ledger.at("/properties/items/items"))))
                .contains("applicant", "platforms", "reviewable");
        for (String path : List.of("/api/policies/mine", "/api/policies/shared")) {
            var application = successSchema(api, "get", path);
            assertThat(properties(application))
                    .as(path)
                    .containsExactlyInAnyOrder("items", "total", "page", "pageSize");
            assertThat(properties(resolve(api, application.at("/properties/items/items"))))
                    .as(path)
                    .contains("selectedPlatforms", "canWithdraw");
        }
        assertThat(properties(successSchema(api, "get", "/api/admin/policies/{id}")))
                .contains("policy", "audit", "snapshot", "canAmend");
        for (String path : List.of("/api/policies/{id}", "/api/policies/shared/{id}")) {
            assertThat(properties(successSchema(api, "get", path)))
                    .as(path)
                    .contains("form", "goods", "canWithdraw");
        }
        var preview = successSchema(api, "post", "/api/admin/policies/{id}/amendments/preview");
        var segment = resolve(api, preview.at("/properties/segments/items"));
        assertThat(properties(segment)).contains("rangeKind", "selectedPolicyIds", "candidates");
        assertThat(properties(resolve(api, segment.at("/properties/candidates/items"))))
                .containsExactlyInAnyOrder("id", "policyCode");
        var historyPage = successSchema(api, "get", "/api/admin/policies/{id}/amendments");
        var entry = resolve(api, historyPage.at("/properties/items/items"));
        assertThat(entry.at("/properties/changes/type").asText()).isEqualTo("array");
        var change = resolve(api, entry.at("/properties/changes/items"));
        assertThat(properties(change))
                .containsExactlyInAnyOrder(
                        "field",
                        "cardKey",
                        "planKey",
                        "before",
                        "after",
                        "platformCodes",
                        "goodsNames",
                        "goodsIds");
        assertThat(change.at("/properties/before/type").asText()).isEqualTo("string");
        assertThat(change.at("/properties/after/type").asText()).isEqualTo("string");
        assertThat(change.at("/properties/goodsIds/items/type").asText()).isEqualTo("string");
        assertThat(entry.at("/properties/segments/type").asText()).isEqualTo("array");
        assertThat(resolve(api, entry.at("/properties/segments/items"))).isEqualTo(segment);
    }

    private static JsonNode successSchema(JsonNode api, String method, String path) {
        var media =
                api.path("paths")
                        .path(path)
                        .path(method)
                        .path("responses")
                        .path("200")
                        .path("content");
        assertThat(media.elements().hasNext()).as("%s %s 的 200 响应", method, path).isTrue();
        return resolve(api, media.elements().next().path("schema"));
    }

    private static JsonNode resolve(JsonNode api, JsonNode schema) {
        return schema.has("$ref") ? api.at(schema.get("$ref").asText().substring(1)) : schema;
    }

    private static Iterable<String> properties(JsonNode schema) {
        return () -> schema.path("properties").fieldNames();
    }

    @Test
    void openApiDescribesTheRequestFieldsAtTheirCatalogAndPolicyRoutes() throws Exception {
        var api = openApi();
        var product = requestSchema(api, "post", "/api/admin/catalog/goods");
        var batch = requestSchema(api, "put", "/api/admin/catalog/goods/status-batch");
        var draftTarget =
                requestSchema(api, "post", "/api/policies/drafts", "goodsForm", "cards", "targets");
        assertThat(properties(draftTarget))
                .containsExactlyInAnyOrder("goodsId", "spuId", "ram", "rom");
        var selection =
                requestSchema(
                        api,
                        "post",
                        "/api/admin/policies/{id}/amendments/confirm-range",
                        "selections");
        assertThat(properties(selection)).containsExactlyInAnyOrder("key", "selectedPolicyIds");
        for (var id :
                List.of(
                        product.at("/properties/brandId"),
                        product.at("/properties/seriesId"),
                        product.at("/properties/colorId"),
                        requestSchema(
                                api, "post", "/api/admin/catalog/dictionary/{type}", "parentId"),
                        batch.at("/properties/goodsIds/items"),
                        batch.at("/properties/excludedGoodsIds/items"),
                        draftTarget.at("/properties/goodsId"),
                        draftTarget.at("/properties/spuId"),
                        selection.at("/properties/selectedPolicyIds/items"))) {
            assertThat(id.path("type").asText()).as("编号的数据类型 %s", id).isEqualTo("string");
            assertThat(id.has("format")).as("编号的字符串格式 %s", id).isFalse();
        }
        assertThat(
                        properties(
                                requestSchema(
                                        api,
                                        "post",
                                        "/api/admin/source-goods/{id}/review",
                                        "target")))
                .containsExactlyInAnyOrder("seriesName", "modelName", "spec", "colorName");
        assertThat(
                        properties(
                                requestSchema(
                                        api,
                                        "post",
                                        "/api/policies/time-adjustments/preview",
                                        "endAdjustments",
                                        "target")))
                .containsExactlyInAnyOrder(
                        "policyId", "auditLogId", "previousEnd", "recordVersion");
        assertThat(
                        properties(
                                requestSchema(
                                        api, "post", "/api/admin/policies/{id}/closure-preview")))
                .containsExactlyInAnyOrder("recordVersion", "submissionVersion");
        String settings = "/api/admin/policy-review-settings";
        assertThat(properties(requestSchema(api, "put", settings, "brands")))
                .containsExactlyInAnyOrder(
                        "brandId", "productMode", "purchaseUserId", "brandProductUserId", "series");
        assertThat(properties(requestSchema(api, "put", settings, "brands", "series")))
                .containsExactlyInAnyOrder("seriesId", "productUserId");
        assertThat(
                        properties(
                                requestSchema(
                                        api,
                                        "put",
                                        "/api/admin/users/platform-assignments/{perspective}/{platformCode}",
                                        "members")))
                .containsExactlyInAnyOrder("userId", "memberKind");
    }

    private static JsonNode requestSchema(
            JsonNode api, String method, String path, String... fields) {
        var body =
                api.path("paths")
                        .path(path)
                        .path(method)
                        .at("/requestBody/content/application~1json/schema");
        assertThat(body.isMissingNode()).as("%s %s 的 JSON 请求体", method, path).isFalse();
        var schema = resolve(api, body);
        for (String field : fields) {
            var property = schema.path("properties").path(field);
            schema = resolve(api, property.has("items") ? property.get("items") : property);
        }
        return schema;
    }
}
