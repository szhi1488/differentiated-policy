package com.company.policy.controller;

import com.company.policy.dto.PolicyAmendmentRequest;
import com.company.policy.service.LoginSessionService;
import com.company.policy.service.PolicyAmendmentService;
import com.company.policy.vo.PolicyAmendmentResponse.Confirmation;
import com.company.policy.vo.PolicyAmendmentResponse.HistoryEntry;
import com.company.policy.vo.PolicyAmendmentResponse.Preview;
import com.company.policy.vo.PolicyResponse;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.servlet.http.HttpServletRequest;
import java.util.UUID;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.util.WebUtils;

@RestController
@RequiredArgsConstructor
@RequestMapping("/api/admin/policies/{id}/amendments")
@Tag(name = "管理员修改已通过政策")
@ApiResponse(responseCode = "403", description = "账号或权限不足")
@ApiResponse(responseCode = "409", description = "版本、选单依据或覆盖确认发生变化，保留输入后重核")
public class PolicyAmendmentController {
    private final LoginSessionService sessions;
    private final PolicyAmendmentService amendments;

    @PostMapping("/preview")
    @Operation(summary = "核对改前改后完整范围，含无交叉、保留和移出时段")
    @ApiResponse(responseCode = "200", description = "改前改后的逐段执行范围", useReturnTypeSchema = true)
    public Preview preview(
            @PathVariable long id,
            @RequestBody PolicyAmendmentRequest body,
            HttpServletRequest request) {
        return amendments.preview(sessions.requireLogin(request).user(), id, body, nonce(request));
    }

    @PostMapping("/confirm-range")
    @Operation(summary = "确认逐段选择，返回供最终覆盖使用的二次确认凭证")
    @ApiResponse(responseCode = "200", description = "确认后的逐段选单和覆盖凭证", useReturnTypeSchema = true)
    public Confirmation confirm(
            @PathVariable long id,
            @RequestBody PolicyAmendmentRequest body,
            HttpServletRequest request) {
        return amendments.confirm(sessions.requireLogin(request).user(), id, body, nonce(request));
    }

    @PostMapping
    @ResponseStatus(HttpStatus.NO_CONTENT)
    @Operation(
            summary = "覆盖获批政策并逐项留痕",
            description = "补贴改变直接保存，时间改变须同时回传范围凭证、逐段选择和覆盖凭证；相同 UUID 可安全重试。")
    public void save(
            @PathVariable long id,
            @RequestBody PolicyAmendmentRequest body,
            @RequestHeader(value = "Idempotency-Key", required = false) String key,
            HttpServletRequest request) {
        amendments.save(sessions.requireLogin(request).user(), id, body, key, nonce(request));
    }

    @GetMapping
    @Operation(summary = "本企业系统管理员按获批轮次分页查看修改人、差异和已确认的叠加明细")
    @ApiResponse(responseCode = "200", description = "指定获批轮次的修改记录分页", useReturnTypeSchema = true)
    public PolicyResponse.Page<HistoryEntry> history(
            @PathVariable long id,
            @RequestParam int submissionVersion,
            @RequestParam(defaultValue = "1") int page,
            @RequestParam(defaultValue = "10") int pageSize,
            HttpServletRequest request) {
        return amendments.records(
                sessions.requireLogin(request).user(), id, submissionVersion, page, pageSize);
    }

    private static String nonce(HttpServletRequest request) {
        var session = request.getSession(false);
        synchronized (WebUtils.getSessionMutex(session)) {
            String key = PolicyAmendmentController.class.getName() + ".confirmation";
            var value = (String) session.getAttribute(key);
            if (value == null) {
                value = UUID.randomUUID().toString();
                session.setAttribute(key, value);
            }
            return value;
        }
    }
}
