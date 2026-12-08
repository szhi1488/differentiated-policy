package com.company.policy.support;

import com.company.policy.common.exception.ApiException;
import com.company.policy.dto.ChannelPlatform;
import com.company.policy.entity.UserInfo;
import com.company.policy.mapper.PlatformDelegationMapper;
import com.company.policy.mapper.RoleAccessMapper;
import com.company.policy.mapper.UserPlatformMapper;
import com.company.policy.service.ExecutionNotices;
import com.company.policy.support.policy.PolicyTimes;
import java.time.LocalDateTime;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Component;

/** 撤回岗位或停用账号时，在同一事务收回失去资格的平台席位。 */
@Component
@RequiredArgsConstructor
public class PlatformAccess {
    private final UserPlatformMapper teams;
    private final RoleAccessMapper roles;
    private final ExecutionNotices notices;
    private final PlatformDelegationMapper delegations;
    private final PolicyTimes policyTimes;

    public boolean isOperations(String tenant, long id) {
        return roles.userRoles(tenant, id, false).contains("OPERATIONS");
    }

    /** 已具备运营岗位的账号可凭平台查看权限担任共同成员。 */
    public boolean canRead(String tenant, long id) {
        return roles.hasPermission(tenant, id, "policy.read.platform_submitted") > 0
                || roles.hasPermission(tenant, id, "subsidy.read.platform") > 0;
    }

    /** 团队锁内登记结束人。已自然到期的安排按原定时间结案。 */
    public void finishDelegation(
            String tenant,
            ChannelPlatform scope,
            PlatformDelegationMapper.Row row,
            LocalDateTime at,
            String reason,
            UserInfo actor) {
        boolean expired = at.isAfter(row.endAt());
        if (delegations.finish(
                        tenant,
                        scope,
                        row.id(),
                        expired ? row.endAt().plusSeconds(1) : at,
                        expired ? "EXPIRED" : reason,
                        expired ? null : actor.getId(),
                        expired ? null : actor.getName())
                != 1)
            throw new ApiException(HttpStatus.CONFLICT, "USER_PLATFORMS_CONFLICT", "替班已变更，请重新核对。");
    }

    public void reconcile(String tenant, long id, UserInfo actor) {
        boolean operations = isOperations(tenant, id);
        if (operations && roles.hasPermission(tenant, id, "policy.apply") > 0) return;
        boolean read = operations && canRead(tenant, id);
        for (ChannelPlatform scope : teams.memberships(tenant, id)) {
            String kind = teams.kind(tenant, scope, id);
            if (read && "MEMBER".equals(kind)) continue;
            teams.lockTeam(tenant, scope);
            var shift = delegations.open(tenant, scope);
            if (shift != null && (shift.primaryUserId() == id || shift.backupUserId() == id))
                finishDelegation(
                        tenant, scope, shift, policyTimes.now(), "QUALIFICATION_CHANGED", actor);
            if (read) teams.demote(tenant, scope, id);
            else teams.remove(tenant, scope, id);
            if ("SUBMITTER".equals(kind)) notices.platformChanged(tenant, scope, id, null);
            teams.advance(tenant, scope, actor.getId());
        }
    }
}
