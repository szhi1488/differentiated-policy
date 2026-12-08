package com.company.policy.controller;

import com.company.policy.dto.PolicyClosureRequest;
import com.company.policy.service.LoginSessionService;
import com.company.policy.service.PolicyExecutionClosure;
import com.company.policy.vo.PolicyClosurePreview;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.Parameter;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.servlet.http.HttpServletRequest;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequiredArgsConstructor
@RequestMapping("/api/admin/policies")
@Tag(name = "已批政策整轮撤销")
@ApiResponse(responseCode = "403", description = "账号停用或缺少本品牌办理资格")
@ApiResponse(responseCode = "409", description = "目标轮次状态或版本冲突、已办理终态或请求标识冲突")
public class PolicyClosureController {
    private final LoginSessionService sessions;
    private final PolicyExecutionClosure closure;

    @PostMapping("/{id}/closure-preview")
    @Operation(
            summary = "查询拟撤销轮次的执行名单变化",
            description = "可选的只读查询。管理员可查询本企业全部品牌，采购可查询当前负责品牌，按平台、商品及时段查看拟撤销前后的执行名单。")
    @ApiResponse(responseCode = "200", description = "指定轮次撤销前后的执行名单", useReturnTypeSchema = true)
    public PolicyClosurePreview preview(
            @PathVariable long id,
            @RequestBody PolicyClosureRequest.Preview body,
            HttpServletRequest request) {
        return closure.preview(sessions.requireLogin(request).user(), id, body);
    }

    @PostMapping("/{id}/close-execution")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    @Operation(
            summary = "整轮撤销已批政策",
            description =
                    "本企业管理员和当前负责品牌的采购可直接提交待生效、执行中或自然到期的已批轮次。撤销从获批快照的申报开始秒起覆盖所有平台、商品和延期时段，审批记录保留。")
    public void cancel(
            @PathVariable long id,
            @RequestBody PolicyClosureRequest body,
            @Parameter(description = "本次请求的标准 UUID，相同内容重试沿用原标识", required = true)
                    @RequestHeader(value = "Idempotency-Key", required = false)
                    String requestKey,
            HttpServletRequest request) {
        closure.cancel(sessions.requireLogin(request).user(), id, body, requestKey);
    }
}
