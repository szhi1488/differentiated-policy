package com.company.policy.service;

import com.company.policy.common.exception.ApiException;
import com.company.policy.entity.UserInfo;
import com.company.policy.mapper.PolicyExecutionMapper;
import com.company.policy.mapper.PolicyReviewSettingsMapper;
import com.company.policy.mapper.RoleAccessMapper;
import com.company.policy.mapper.UserManagementMapper;
import com.company.policy.vo.CurrentUserResponse;
import java.util.List;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;

/** 已批政策的办理范围取当前岗位和品牌交接结果。 */
@Service
@RequiredArgsConstructor
public class PolicyExecutionAccess {
    private final CatalogAccess access;
    private final RoleAccessMapper roles;
    private final PolicyReviewSettingsMapper settings;
    private final UserManagementMapper users;
    private final PolicyExecutionMapper execution;

    public record Brands(boolean all, List<Long> ids) {
        public boolean includes(long brandId) {
            return all || ids.contains(brandId);
        }
    }

    public Brands brands(UserInfo user) {
        var codes = roles.userRoles(user.getTenantKey(), user.getId(), false);
        if (codes.contains("ADMIN")) return new Brands(true, List.of());
        if (codes.contains("PURCHASE")) {
            return new Brands(false, execution.assignedBrands(user.getTenantKey(), user.getId()));
        }
        return new Brands(false, List.of());
    }

    public boolean canManage(UserInfo user, long brandId) {
        return brands(user).includes(brandId);
    }

    /** 与岗位授权、审核分工及停用串行；调用方随后按机型、政策顺序加锁。 */
    public void lockAssignments(UserInfo user) {
        roles.lockAdministration(user.getTenantKey());
        settings.ensureSettings(user.getTenantKey());
        settings.lockVersion(user.getTenantKey());
    }

    public void requireAndLock(CurrentUserResponse session, long brandId) {
        var user = access.requireActive(session);
        lockAssignments(user);
        users.lockUser(user.getTenantKey(), user.getId());
        user = access.requireActive(session);
        if (!canManage(user, brandId)) throw forbidden();
    }

    public static ApiException forbidden() {
        return new ApiException(
                HttpStatus.FORBIDDEN,
                "POLICY_EXECUTION_FORBIDDEN",
                "仅负责该品牌的采购或本企业管理员可办理这张已批政策的执行变更。");
    }
}
