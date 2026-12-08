package com.company.policy.controller;

import com.company.policy.dto.PolicyReviewQuery;
import com.company.policy.dto.PolicyReviewRequest;
import com.company.policy.dto.PolicyTimelineQuery;
import com.company.policy.service.LoginSessionService;
import com.company.policy.service.PolicyReviewService;
import com.company.policy.vo.PolicyResponse.AuditDetail;
import com.company.policy.vo.PolicyResponse.AuditSummary;
import com.company.policy.vo.PolicyReviewResponse.Detail;
import com.company.policy.vo.PolicyReviewResponse.Effective;
import com.company.policy.vo.PolicyReviewResponse.OverridePreview;
import com.company.policy.vo.PolicyReviewResponse.Page;
import com.company.policy.vo.PolicyReviewResponse.Review;
import com.company.policy.vo.PolicySubsidyTimeline;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.Parameter;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.servlet.http.HttpServletRequest;
import java.time.LocalDate;
import org.springframework.format.annotation.DateTimeFormat;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/admin/policies")
@Tag(name = "政策审核与生效", description = "按本轮指派办理终审，现任品牌采购和本企业管理员可查已批政策及执行结果")
@ApiResponse(responseCode = "400", description = "筛选、审核参数或时间格式有误")
@ApiResponse(responseCode = "401", description = "会话无效")
@ApiResponse(responseCode = "403", description = "当前身份不可执行此操作")
@ApiResponse(responseCode = "404", description = "申请不存在或不在管理员可见范围内")
@ApiResponse(responseCode = "409", description = "待审状态或提交版本已更新")
@ApiResponse(responseCode = "503", description = "政策存储不可用")
public class PolicyReviewController {
    private final LoginSessionService sessions;
    private final PolicyReviewService policies;

    public PolicyReviewController(LoginSessionService sessions, PolicyReviewService policies) {
        this.sessions = sessions;
        this.policies = policies;
    }

    @GetMapping
    @Operation(
            summary = "分页查看已提交的政策",
            description =
                    "按最近可见提交快照筛选，提交日期按北京时间倒序。status 支持 WITHDRAWN。已批政策的 executionStatus 为"
                            + " SCHEDULED、IN_PERIOD、EXPIRED、CANCELLED 或 TERMINATED。前三种状态按办理权限返回"
                            + " executionAction=CANCEL。reviewStage 可选 PRODUCT_REVIEW 或"
                            + " PURCHASE_REVIEW，仅匹配对应待审轮。")
    @ApiResponse(responseCode = "200", description = "审核台账分页和各状态数量", useReturnTypeSchema = true)
    public Page list(
            @RequestParam(defaultValue = "1") int page,
            @RequestParam(defaultValue = "20") int pageSize,
            @RequestParam(required = false) String status,
            @RequestParam(required = false) String reviewStage,
            @RequestParam(required = false) String perspective,
            @RequestParam(required = false) String platformCode,
            @RequestParam(required = false) String verifyType,
            @Parameter(
                            description =
                                    "NATIONAL_SUB、LOCAL_SUB、SELF_SUB 按单个场景匹配，NONE"
                                            + " 仅匹配明确选择「无」的零售提交轮次")
                    @RequestParam(required = false)
                    String sceneType,
            @RequestParam(required = false) String applicant,
            @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE)
                    LocalDate submittedFrom,
            @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE)
                    LocalDate submittedTo,
            @RequestParam(required = false) String keyword,
            HttpServletRequest request) {
        return policies.list(
                sessions.requireLogin(request).user(),
                new PolicyReviewQuery(
                        page,
                        pageSize,
                        status,
                        reviewStage,
                        perspective,
                        platformCode,
                        verifyType,
                        sceneType,
                        applicant,
                        submittedFrom == null ? null : submittedFrom.atStartOfDay(),
                        submittedTo == null ? null : submittedTo.plusDays(1).atStartOfDay(),
                        keyword));
    }

    @GetMapping("/{id}")
    @Operation(
            summary = "读取最近提交快照及审核状态",
            description = "timeHistory.changes 只含普通改期。executionClosure 返回本轮唯一的撤销或终止记录，尚未办理时为空。")
    @ApiResponse(responseCode = "200", description = "政策审核详情与当前执行条款", useReturnTypeSchema = true)
    public Detail detail(@PathVariable long id, HttpServletRequest request) {
        return policies.detail(sessions.requireLogin(request).user(), id);
    }

    @PostMapping("/{id}/review")
    @Operation(
            summary = "通过或驳回当前提交轮次",
            description =
                    "须提供记录版本、提交轮次和 APPROVE 或 REJECT。随单整单撤销或终止时，通过还须回传本次覆盖预览的"
                            + " closureConfirmationToken。补提轮可在原截止后签署。采购通过时在同一事务写入原时段实际采用的财经明细，审核记录保存实际签署时间。")
    @ApiResponse(responseCode = "200", description = "当前轮次的审核结果", useReturnTypeSchema = true)
    @ApiResponse(responseCode = "409", description = "轮次、版本或执行范围变化，或获批商品缺少可对账的财经分类原名")
    @ApiResponse(responseCode = "503", description = "政策或财经明细写入失败，本次审核已回滚，可重试")
    public Review review(
            @PathVariable long id,
            @RequestBody PolicyReviewRequest body,
            HttpServletRequest request) {
        return policies.review(sessions.requireLogin(request).user(), id, body);
    }

    @GetMapping("/{id}/override-preview")
    @Operation(
            summary = "查看当前待审轮次覆盖预览",
            description = "按政策申报时段和已签署的选单回放。随单整单撤销或终止时，返回从停止执行首秒起各目标全平台商品的前后执行名单和本办理人的确认凭证。")
    @ApiResponse(responseCode = "200", description = "本轮覆盖预览和确认凭证", useReturnTypeSchema = true)
    public OverridePreview preview(
            @PathVariable long id,
            @RequestParam int recordVersion,
            @RequestParam int submissionVersion,
            HttpServletRequest request) {
        return policies.preview(
                sessions.requireLogin(request).user(), id, recordVersion, submissionVersion);
    }

    @GetMapping("/subsidy-timeline")
    @Operation(
            summary = "查询机型配置的零售及百亿补贴时间轴",
            description =
                    "采购只可查询当前负责品牌的机型，管理员可查询全部品牌。configurationGoods"
                            + " 列出当前配置的标准商品，含尚无政策的商品。日期按北京时间含首尾。RAM、ROM 使用目录原值，如"
                            + " 16GB、1024GB。省略平台时返回全部平台。segments 为截至 asOf"
                            + " 的实际名单，按获批政策的申报起止及已批准的改期回放。plannedSegments 为按已通过决定计算的后续各段采用和未采用名单。")
    @ApiResponse(responseCode = "200", description = "商品配置的补贴时间轴", useReturnTypeSchema = true)
    public PolicySubsidyTimeline subsidyTimeline(
            @RequestParam long spuId,
            @RequestParam String ram,
            @RequestParam String rom,
            @RequestParam @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate dateFrom,
            @RequestParam @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate dateTo,
            @RequestParam(required = false) String platformCode,
            HttpServletRequest request) {
        return policies.subsidyTimeline(
                sessions.requireLogin(request).user(),
                new PolicyTimelineQuery(spuId, ram, rom, dateFrom, dateTo, null, platformCode));
    }

    @GetMapping("/effective")
    @Operation(
            summary = "查询渠道、平台及商品在指定时点适用的政策",
            description =
                    "按查询时已获批的轮次及其逐段选择，返回指定时点适用的政策、快照及补贴。可回查申报开始至批准前的采用结果，原单缩期包含批准的截止秒。采购限当前负责品牌，管理员可查全部品牌。")
    @ApiResponse(responseCode = "200", description = "指定时点生效的政策", useReturnTypeSchema = true)
    public Effective effective(
            @RequestParam String perspective,
            @RequestParam String platformCode,
            @RequestParam long goodsId,
            @Parameter(description = "北京时间，例如 2026-11-15T09:00:00+08:00，默认当前时间")
                    @RequestParam(required = false)
                    String at,
            HttpServletRequest request) {
        return policies.effective(
                sessions.requireLogin(request).user(), perspective, platformCode, goodsId, at);
    }

    @GetMapping("/{id}/audit-logs")
    @Operation(summary = "分页查看申请的历轮审核")
    @ApiResponse(responseCode = "200", description = "申请的历轮审核记录分页", useReturnTypeSchema = true)
    public com.company.policy.vo.PolicyResponse.Page<AuditSummary> auditLogs(
            @PathVariable long id,
            @RequestParam(defaultValue = "1") int page,
            @RequestParam(defaultValue = "20") int pageSize,
            HttpServletRequest request) {
        return policies.auditLogs(sessions.requireLogin(request).user(), id, page, pageSize);
    }

    @GetMapping("/{id}/audit-logs/{logId}")
    @Operation(
            summary = "查看指定轮次审核和历史提交快照",
            description =
                    "按 logId 返回该轮正式提交时的表单、商品及附件引用。退回后保存草稿不影响该轮快照。获批轮次分别返回 timeHistory 和"
                            + " executionClosure。")
    @ApiResponse(responseCode = "200", description = "指定轮次的审核详情和提交快照", useReturnTypeSchema = true)
    public AuditDetail auditDetail(
            @PathVariable long id, @PathVariable long logId, HttpServletRequest request) {
        return policies.auditDetail(sessions.requireLogin(request).user(), id, logId);
    }
}
