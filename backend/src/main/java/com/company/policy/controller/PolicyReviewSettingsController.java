package com.company.policy.controller;

import com.company.policy.dto.PolicyReviewSettingsUpdate;
import com.company.policy.service.LoginSessionService;
import com.company.policy.service.PolicyReviewSettingsService;
import com.company.policy.service.UserManagementService;
import com.company.policy.vo.PageResponse;
import com.company.policy.vo.PolicyReviewSettings;
import com.company.policy.vo.PolicyReviewerCandidate;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.Parameter;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.Valid;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/admin/policy-review-settings")
@Tag(name = "政策审核设置")
public class PolicyReviewSettingsController {
    private final PolicyReviewSettingsService settings;
    private final UserManagementService users;
    private final LoginSessionService sessions;

    public PolicyReviewSettingsController(
            PolicyReviewSettingsService settings,
            UserManagementService users,
            LoginSessionService sessions) {
        this.settings = settings;
        this.users = users;
        this.sessions = sessions;
    }

    @GetMapping
    @Operation(summary = "读取本企业审核人员设置及当前配置版本")
    public PolicyReviewSettings read(HttpServletRequest request) {
        return settings.read(sessions.requireLogin(request).user());
    }

    @PutMapping
    @Operation(
            summary = "提前按品牌和系列指定审核负责人",
            description = "OPPO 和一加按系列指定初审人。每名采购只可负责一个品牌。保存后商品范围立即生效，政策审核分工用于后续首提与重提。")
    @ApiResponse(responseCode = "409", description = "POLICY_REVIEW_SETTINGS_CONFLICT：配置版本已变化")
    @ApiResponse(responseCode = "200", description = "保存后的审核人员设置和版本", useReturnTypeSchema = true)
    public PolicyReviewSettings save(
            @Valid @RequestBody PolicyReviewSettingsUpdate body, HttpServletRequest request) {
        return settings.save(sessions.requireLogin(request).user(), body);
    }

    @GetMapping("/candidates")
    @Operation(
            summary = "按审核岗位搜索本公司启用的候选人员",
            description = "初审只列有初审权限的产品运营，终审只列有终审权限的采购，补提通知只列已绑定飞书的管理员。支持按姓名、部门组合筛选。")
    @ApiResponse(responseCode = "400", description = "岗位、筛选条件或分页参数无效")
    @ApiResponse(responseCode = "401", description = "LOGIN_REQUIRED：无有效登录会话")
    @ApiResponse(
            responseCode = "403",
            description = "USER_ADMIN_REQUIRED 或 USER_SCOPE_DENIED：无设置权限")
    @ApiResponse(responseCode = "200", description = "审核候选人员分页", useReturnTypeSchema = true)
    public PageResponse<PolicyReviewerCandidate> candidates(
            @Parameter(description = "PRODUCT 为产品运营，PURCHASE 为采购，ADMIN 为补提通知的管理员候选") @RequestParam
                    String reviewGroup,
            @RequestParam(required = false) String name,
            @RequestParam(required = false) String department,
            @RequestParam(defaultValue = "1") int page,
            @RequestParam(defaultValue = "10") int pageSize,
            HttpServletRequest request) {
        return users.reviewCandidates(
                sessions.requireLogin(request).user(),
                reviewGroup,
                name,
                department,
                page,
                pageSize);
    }

    @PutMapping("/late-recipient")
    @Operation(
            summary = "指定或清除本企业运营补提通知的私聊收件人",
            description = "运营统筹人须为本企业已启用且已绑定飞书的管理员。userId 为 null 时清除指定。")
    public PolicyReviewSettings saveLateRecipient(
            @Valid @RequestBody PolicyReviewSettingsUpdate.LateRecipient body,
            HttpServletRequest request) {
        return settings.saveLateRecipient(sessions.requireLogin(request).user(), body);
    }
}
