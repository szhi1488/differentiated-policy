package com.company.policy.controller;

import com.company.policy.dto.CatalogGoodsQuery;
import com.company.policy.dto.CatalogGoodsStatusBatch;
import com.company.policy.dto.CatalogGoodsUpdate;
import com.company.policy.dto.CatalogGoodsWrite;
import com.company.policy.service.CatalogGoodsService;
import com.company.policy.service.LoginSessionService;
import com.company.policy.vo.CatalogGoodsResponse;
import com.company.policy.vo.CatalogGoodsResponse.StatusBatchPreview;
import com.company.policy.vo.CatalogGoodsResponse.StatusBatchResult;
import com.company.policy.vo.CatalogGoodsResponse.Summary;
import com.company.policy.vo.PageResponse;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.Parameter;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.Valid;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/admin/catalog/goods")
@Tag(name = "商品中心", description = "采购可查看负责品牌的商品并批量调整销售状态。具备商品维护权限的账号可管理全公司标准商品。")
@ApiResponse(responseCode = "400", description = "商品字段、筛选条件或分页无效")
@ApiResponse(responseCode = "401", description = "会话无效")
@ApiResponse(responseCode = "403", description = "账号缺少相应读取或维护权限")
@ApiResponse(responseCode = "503", description = "公司租户未配置或数据库不可用")
public class CatalogGoodsController {
    private final CatalogGoodsService goods;
    private final LoginSessionService sessions;

    public CatalogGoodsController(CatalogGoodsService goods, LoginSessionService sessions) {
        this.goods = goods;
        this.sessions = sessions;
    }

    @PostMapping
    @ResponseStatus(HttpStatus.CREATED)
    @Operation(
            summary = "新增标准商品",
            description =
                    "填写完整机型名，选择现有品牌、系列和颜色。RAM 用 GB，ROM 支持 GB、T 或 TB。销售状态必填。手工商品无来源，原始 SKU"
                            + " 为空。可填写财经分类原名 policyName，参与政策终审时必需。")
    @ApiResponse(responseCode = "409", description = "标准商品重复、系列归属冲突或并发修改")
    public CatalogGoodsResponse create(
            @Valid @RequestBody CatalogGoodsWrite body, HttpServletRequest request) {
        return goods.create(sessions.requireLogin(request).user(), body);
    }

    @PostMapping("/status-batch/preview")
    @Operation(
            summary = "预览批量调整销售状态",
            description = "商品维护人员可选择全部品牌。具有商品导入权限的采购可选择本人负责的品牌。支持整个系列、完整机型或指定的一组商品 ID，返回匹配数和实际修改数。")
    @ApiResponse(responseCode = "200", description = "批量调整范围与预览版本", useReturnTypeSchema = true)
    public StatusBatchPreview previewStatusBatch(
            @Valid @RequestBody CatalogGoodsStatusBatch body, HttpServletRequest request) {
        return goods.previewStatusBatch(sessions.requireLogin(request).user(), body);
    }

    @PutMapping("/status-batch")
    @Operation(summary = "批量调整销售状态", description = "重新核验当前权限及采购品牌分工，按预览版本一次性调整命中商品，跳过已处于目标状态的商品。")
    @ApiResponse(responseCode = "409", description = "范围成员、状态或预览参数发生变化，请重新预览")
    @ApiResponse(responseCode = "200", description = "实际修改的商品数量", useReturnTypeSchema = true)
    public StatusBatchResult updateStatusBatch(
            @Valid @RequestBody CatalogGoodsStatusBatch body, HttpServletRequest request) {
        return goods.updateStatusBatch(sessions.requireLogin(request).user(), body);
    }

    @PutMapping("/{id}")
    @Operation(
            summary = "编辑标准商品",
            description =
                    "提交读取时的 editVersion 作为 expectedVersion，并在 product 中提交完整商品字段。未知销售状态可保留。商品 ID、SKU"
                            + " 和货号保持原值。手工商品可补齐 policyName，来源商品沿用来源政策名。")
    @ApiResponse(responseCode = "404", description = "商品不存在")
    @ApiResponse(responseCode = "409", description = "商品已变化或已停用、规格重复、系列冲突或引用限制")
    @ApiResponse(responseCode = "200", description = "保存后的标准商品", useReturnTypeSchema = true)
    public CatalogGoodsResponse update(
            @PathVariable long id,
            @Valid @RequestBody CatalogGoodsUpdate body,
            HttpServletRequest request) {
        return goods.update(sessions.requireLogin(request).user(), id, body);
    }

    @DeleteMapping("/{id}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    @Operation(summary = "永久删除标准商品", description = "永久删除未被引用的标准商品。商品已不存在时返回 204。")
    @ApiResponse(responseCode = "409", description = "商品关联了来源 SKU，或商品及其配置已被政策引用")
    public void delete(@PathVariable long id, HttpServletRequest request) {
        goods.delete(sessions.requireLogin(request).user(), id);
    }

    @GetMapping
    @Operation(
            summary = "分页查看标准商品",
            description =
                    "品牌精确匹配，系列和机型按子串匹配。关键词最多 128 字符，空格分词后每词均须匹配。"
                            + "支持按商品名、品牌、系列、完整机型名、颜色、货号及原始 SKU 查子串，英文字母不区分大小写。"
                            + "每条通过的源 SKU 独立对应一条商品，即使规格颜色相同也不归并，skuId 延续自身来源 SKU。"
                            + "可按系列 ID、机型 ID 或 RAM、ROM 精确筛选，两个容量须同时传入，如 16GB 和 512GB。"
                            + "销售状态取 1 在售、2 待上架、3 已下架、4 已停产。页码从 1 开始，每页最多 100 条。")
    @ApiResponse(responseCode = "200", description = "当前范围内的标准商品分页", useReturnTypeSchema = true)
    public PageResponse<CatalogGoodsResponse> list(
            @RequestParam(required = false) String brandName,
            @RequestParam(required = false) String seriesName,
            @RequestParam(required = false) String modelName,
            @RequestParam(required = false) String keyword,
            @RequestParam(required = false) Integer status,
            @RequestParam(defaultValue = "false") boolean ascending,
            @RequestParam(defaultValue = "1") int page,
            @RequestParam(defaultValue = "20") int size,
            @RequestParam(required = false) Long seriesId,
            @RequestParam(required = false) Long spuId,
            @RequestParam(required = false) String ram,
            @RequestParam(required = false) String rom,
            HttpServletRequest request) {
        return goods.list(
                sessions.requireLogin(request).user(),
                new CatalogGoodsQuery(
                        brandName,
                        seriesName,
                        modelName,
                        keyword,
                        status,
                        ascending,
                        page,
                        size,
                        seriesId,
                        spuId,
                        ram,
                        rom));
    }

    @GetMapping("/summary")
    @Operation(summary = "查看可见品牌的商品统计、系列、机型及配置选项")
    @ApiResponse(responseCode = "200", description = "当前范围内的标准商品统计", useReturnTypeSchema = true)
    public Summary summary(
            @Parameter(description = "附加各机型实际存在的 RAM、ROM，涵盖全部销售状态")
                    @RequestParam(defaultValue = "false")
                    boolean includeModelConfigurations,
            HttpServletRequest request) {
        return goods.summary(sessions.requireLogin(request).user(), includeModelConfigurations);
    }

    @GetMapping("/{id}")
    @Operation(summary = "查看标准商品详情")
    @ApiResponse(responseCode = "404", description = "商品不存在")
    @ApiResponse(responseCode = "200", description = "标准商品详情", useReturnTypeSchema = true)
    public CatalogGoodsResponse detail(@PathVariable long id, HttpServletRequest request) {
        return goods.detail(sessions.requireLogin(request).user(), id);
    }
}
