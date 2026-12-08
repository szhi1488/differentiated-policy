package com.company.policy.service;

import com.company.policy.dto.ChannelPlatform;
import com.company.policy.entity.GoodsSyncJob;
import com.company.policy.entity.PolicyApply;
import com.company.policy.entity.PolicyTimeChange;
import com.company.policy.vo.PolicyResponse.Snapshot;
import com.fasterxml.jackson.databind.JsonNode;
import java.time.LocalDateTime;
import java.util.List;

/** 登记执行期、平台交接及商品导入暂停提醒，发送前重新核对范围与人员。 */
public interface ExecutionNotices {
    String EXPIRY_REMINDER = "EXPIRY_REMINDER";
    String LATE_SUBMISSION = "LATE_SUBMISSION";

    /** 启用调度时登记仍有效及未来的已批政策。 */
    void initialize(LocalDateTime at);

    /** 在采购终审通过的事务内登记执行提醒，补提轮次还登记给运营统筹人的私聊。 */
    void approved(PolicyApply entry, Snapshot snapshot, LocalDateTime at);

    /** 在办理事务内重算或取消执行期提醒。延期、普通缩期和撤销另发群公告。 */
    void timeAdjusted(PolicyTimeChange change);

    /** 在已批政策改期的事务内重排执行提醒。 */
    void policyAmended(String tenant, long id, LocalDateTime at);

    /** 在分工事务内登记指定渠道平台的交接。 */
    void platformChanged(
            String tenant, ChannelPlatform scope, Long previousSubmitter, Long nextSubmitter);

    /** 在异常暂停的事务内登记续跑提醒。 */
    void paused(GoodsSyncJob job, String code);

    /** 投递前读取当前生效状态、截止及账号。 */
    Message message(String tenant, JsonNode payload, LocalDateTime at);

    /** 返回批准当秒实际采用的平台及其负责人。 */
    Message atApproval(String tenant, long policy);

    record Message(String text, List<Long> users) {}
}
