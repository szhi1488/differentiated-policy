package com.company.policy.controller;

import com.company.policy.dto.GoodsSyncRequest;
import com.company.policy.service.GoodsSyncService;
import com.company.policy.service.LoginSessionService;
import com.company.policy.vo.GoodsSyncResponse;
import com.company.policy.vo.GoodsSyncResponse.Overview;
import com.company.policy.vo.GoodsSyncResponse.Source;
import com.company.policy.vo.GoodsSyncResponse.SourceBrands;
import com.company.policy.vo.PageResponse;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.Parameter;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.Valid;
import java.time.LocalDate;
import org.springframework.format.annotation.DateTimeFormat;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/admin")
@Tag(name = "源商品库", description = "按账号负责的品牌导入和查询吉客云商品原文")
@ApiResponse(responseCode = "401", description = "会话无效")
@ApiResponse(responseCode = "403", description = "无相应功能或品牌权限，或写请求来源校验失败")
@ApiResponse(responseCode = "503", description = "账套未配置或数据库不可用")
public class GoodsSyncController {
    private final GoodsSyncService service;
    private final LoginSessionService sessions;

    public GoodsSyncController(GoodsSyncService service, LoginSessionService sessions) {
        this.service = service;
        this.sessions = sessions;
    }

    @GetMapping("/catalog/source-brands")
    @Operation(summary = "读取可导入或清洗的吉客云品牌", description = "未分配品牌时返回空列表。")
    @ApiResponse(responseCode = "200", description = "本人可见的来源品牌", useReturnTypeSchema = true)
    public SourceBrands sourceBrands(HttpServletRequest request) {
        return service.sourceBrands(sessions.requireLogin(request).user());
    }

    @GetMapping("/goods-sync/jobs")
    @Operation(summary = "查看本人品牌各自的最新任务")
    @ApiResponse(responseCode = "200", description = "各品牌的最新同步任务", useReturnTypeSchema = true)
    public Overview overview(HttpServletRequest request) {
        return service.overview(sessions.requireLogin(request).user());
    }

    @PostMapping("/goods-sync/jobs")
    @ResponseStatus(HttpStatus.ACCEPTED)
    @Operation(summary = "发起一个品牌的只读导入", description = "支持全量、按建档日或按修改日。包含停用 SKU，同一账套同时只处理一个任务。")
    @ApiResponse(responseCode = "202", description = "已受理，结果以任务状态为准")
    @ApiResponse(responseCode = "400", description = "品牌、幂等键、导入模式或日期无效")
    @ApiResponse(responseCode = "409", description = "有活动任务、处于冷却期或幂等键冲突")
    public GoodsSyncResponse start(
            @Valid @RequestBody GoodsSyncRequest body, HttpServletRequest request) {
        return service.start(sessions.requireLogin(request).user(), body);
    }

    @PostMapping("/goods-sync/jobs/{id}/resume")
    @Operation(summary = "从已提交的断点继续暂停的任务")
    @ApiResponse(responseCode = "404", description = "当前租户账套不存在该任务")
    @ApiResponse(responseCode = "409", description = "状态或版本冲突、仍在冷却或达到页数上限")
    @ApiResponse(responseCode = "200", description = "恢复后的同步任务", useReturnTypeSchema = true)
    public GoodsSyncResponse resume(
            @PathVariable long id,
            @Valid @RequestBody GoodsSyncRequest.Control body,
            HttpServletRequest request) {
        return service.resume(sessions.requireLogin(request).user(), id, body.recordVersion());
    }

    @PostMapping("/goods-sync/jobs/{id}/cancel")
    @Operation(
            summary = "取消整批导入并清除该任务的暂存商品",
            description =
                    "传入确认时的 recordVersion，可取消排队、运行或暂停的导入。后台领取和暂存分页时仍可使用该版本。取消成功后暂存清空，重放同一次取消返回已取消任务。")
    @ApiResponse(responseCode = "404", description = "当前租户账套不存在该任务")
    @ApiResponse(responseCode = "409", description = "已成功入库或操作版本过期。核对最新进度后再确认可取消的任务")
    @ApiResponse(responseCode = "200", description = "取消后的同步任务", useReturnTypeSchema = true)
    public GoodsSyncResponse cancel(
            @PathVariable long id,
            @Valid @RequestBody GoodsSyncRequest.Control body,
            HttpServletRequest request) {
        return service.cancel(sessions.requireLogin(request).user(), id, body.recordVersion());
    }

    @GetMapping("/source-goods")
    @Operation(summary = "分页读取当前 SKU 的吉客云原文、分类和修改时间")
    @ApiResponse(responseCode = "400", description = "品牌、关键词、建档日或分页参数无效")
    @ApiResponse(responseCode = "200", description = "可见品牌的来源 SKU 分页", useReturnTypeSchema = true)
    public PageResponse<Source> sources(
            @Parameter(description = "不传为全部；可选 OPPO手机、一加手机") @RequestParam(required = false)
                    String brandName,
            @Parameter(description = "按货品名称或货号的任意连续片段查询，忽略字母大小写，最多 128 字符")
                    @RequestParam(required = false)
                    String keyword,
            @Parameter(description = "按吉客云建档日导入命中的日期，北京时间 YYYY-MM-DD")
                    @RequestParam(required = false)
                    @DateTimeFormat(iso = DateTimeFormat.ISO.DATE)
                    LocalDate createdDate,
            @Parameter(description = "从 1 开始") @RequestParam(defaultValue = "1") int page,
            @Parameter(description = "每页 1 至 100 条") @RequestParam(defaultValue = "20") int size,
            HttpServletRequest request) {
        return service.sources(
                sessions.requireLogin(request).user(), brandName, keyword, createdDate, page, size);
    }
}
