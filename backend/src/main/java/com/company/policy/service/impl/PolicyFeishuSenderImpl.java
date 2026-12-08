package com.company.policy.service.impl;

import com.company.policy.common.config.FeishuProperties;
import com.company.policy.mapper.PolicyDeliveryAudienceMapper;
import com.company.policy.service.ExecutionNotices;
import com.company.policy.service.FeishuWorkflowClient;
import com.company.policy.service.PolicyDeliveryAttemptGuard;
import com.company.policy.service.PolicyFeishuSender;
import com.company.policy.support.policy.PolicyNumber;
import com.company.policy.support.policy.PolicyTimes;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.util.StringUtils;

@Service
@RequiredArgsConstructor
class PolicyFeishuSenderImpl implements PolicyFeishuSender {
    private final FeishuWorkflowClient client;
    private final FeishuProperties feishu;
    private final PolicyProductCardBuilder cards;
    private final PolicyDeliveryAudienceMapper audience;
    private final PolicyDeliveryAttemptGuard attempts;
    private final ObjectMapper json;
    private final ExecutionNotices notices;
    private final PolicyApprovalMessage approvals;
    private final PolicyTimes policyTimes;

    @Override
    public String send(Delivery item) {
        requireOwnTenant(item);
        return switch (PolicyFeishuSender.deliveryAction(
                item.policyId(), item.action(), item.payload())) {
            case "SEND_CARD" ->
                    item.policyId() == 0
                            ? sendPrivateNotice(item)
                            : sendCard(
                                    item,
                                    "PRODUCT".equals(item.group())
                                            ? card(item)
                                            : personalNotice(item));
            case "UPDATE_CARD" ->
                    client.updateCard(
                            item.priorReceipt(),
                            "WITHDRAWN".equals(item.event()) ? withdrawnCard(item) : card(item));
            case "GROUP_MESSAGE" -> sendGroup(item);
            case "CREATE_TASK" -> {
                String title =
                        switch (item.payload().path("stage").asText("")) {
                            case "REVISION" -> "退回修改";
                            case "PURCHASE_REVIEW" -> "采购终审";
                            default -> throw failed("无法识别个人待办的业务节点。");
                        };
                String summary = PolicyNumber.format(item.policyId()) + " " + title;
                yield client.createTask(
                        item.openId(),
                        summary,
                        item.idempotencyKey(),
                        () -> prepare(item, item.openId(), summary));
            }
            case "CLOSE_TASK" ->
                    client.closeTask(
                            item.priorReceipt(),
                            item.payload().path("reason").asText("ERP 已结办"),
                            item.createdAt().atZone(PolicyTimes.BEIJING).toInstant());
            default -> throw failed("无法识别飞书投递动作。");
        };
    }

    private void requireOwnTenant(Delivery item) {
        if (!feishu.hasCompanyTenant() || !feishu.getTenantKey().equals(item.tenant()))
            throw failed("投递企业与本应用配置不符。");
    }

    private String sendCard(Delivery item, JsonNode body) {
        return client.sendCard(
                item.openId(),
                body,
                item.idempotencyKey(),
                () -> prepare(item, item.openId(), body));
    }

    private JsonNode card(Delivery item) {
        return json.valueToTree(
                cards.build(item.tenant(), item.policyId(), item.version(), item.memberId()));
    }

    private JsonNode withdrawnCard(Delivery item) {
        return readOnlyCard(
                item,
                item.openId(),
                "申请已撤回 · " + PolicyNumber.format(item.policyId()) + " · 第 " + item.version() + " 轮",
                "申请人已撤回本轮政策，本轮审核已结束。",
                "grey");
    }

    private JsonNode personalNotice(Delivery item) {
        boolean revision = "REVISION".equals(item.group());
        boolean productDecided = "PRODUCT_DECIDED".equals(item.event());
        String policyCode = PolicyNumber.format(item.policyId());
        String title;
        String text;
        if (revision) {
            title = (productDecided ? "产品运营初审" : "采购终审") + "退回";
            text =
                    "办理人："
                            + signer(item)
                            + "\n退回原因："
                            + item.payload().path("reason").asText("审核人未填写驳回原因");
        } else {
            title = "待你采购终审";
            text = "请打开飞书工作台里的「差异化政策管理系统」，进入「政策管理」→「差异化政策」，找到 " + policyCode + "，点击「审核」，及时完成终审。";
            if (productDecided) {
                text += "\n" + signer(item) + " 已完成产品运营初审。";
            }
        }
        return readOnlyCard(
                item,
                item.openId(),
                title + " · " + policyCode + " · 第 " + item.version() + " 轮",
                text,
                revision ? "orange" : "blue");
    }

    private JsonNode readOnlyCard(
            Delivery item, String openId, String title, String text, String template) {
        var heading = Map.of("tag", "plain_text", "content", title);
        String marker = noticeMarker(item, openId);
        var paragraph =
                Map.of(
                        "tag",
                        "div",
                        "element_id",
                        marker,
                        "text",
                        Map.of("tag", "plain_text", "content", text));
        return json.valueToTree(
                Map.of(
                        "schema",
                        "2.0",
                        "config",
                        Map.of("enable_forward", false),
                        "header",
                        Map.of("template", template, "title", heading),
                        "body",
                        Map.of("elements", List.of(paragraph))));
    }

    private String signer(Delivery item) {
        String name =
                audience.signer(
                        item.tenant(),
                        item.policyId(),
                        item.version(),
                        "PRODUCT_DECIDED".equals(item.event()) ? "PRODUCT" : "PURCHASE",
                        item.payload().path("actorId").asLong());
        if (!StringUtils.hasText(name)) throw failed("未能核对此轮实际办理人。");
        return name;
    }

    private static String noticeMarker(Delivery item, String openId) {
        return PolicyFeishuSender.noticeElementId(
                openId, item.idempotencyKey(), item.memberId(), item.policyId(), item.version());
    }

    private String sendGroup(Delivery item) {
        if (item.policyId() == 0 && "CLEAN".equals(item.payload().path("kind").asText()))
            throw new Failure(Kind.OBSOLETE, "商品清洗结果仅在清洗记录中查看。");
        if (!StringUtils.hasText(feishu.getPolicyChatId()))
            throw failed("未配置 FEISHU_POLICY_CHAT_ID，无法发送业务群消息。");
        if (item.policyId() == 0)
            return sendToGroup(
                    item,
                    PolicyGroupCard.forNotice(item.payload().path("kind").asText()),
                    noticeContent(item));
        if (!"PURCHASE_DECIDED".equals(item.event())
                || !"APPROVE".equals(item.payload().path("decision").asText()))
            throw new Failure(Kind.OBSOLETE, "此审核节点仅通过机器人私聊通知。");
        var execution = notices.atApproval(item.tenant(), item.policyId());
        var userIds = new LinkedHashSet<Long>();
        addIds(userIds, item.payload().path("informedUserIds"));
        var recipients =
                userIds.isEmpty()
                        ? List.<PolicyDeliveryAudienceMapper.Recipient>of()
                        : audience.recipients(item.tenant(), List.copyOf(userIds), null);
        if (recipients.size() != userIds.size()
                || recipients.stream().anyMatch(u -> !StringUtils.hasText(u.openId())))
            throw failed("终审群提醒收件人的飞书身份发生变化，请核对。");
        var mentions =
                recipients.stream()
                        .map(PolicyDeliveryAudienceMapper.Recipient::openId)
                        .distinct()
                        .toList();
        String chatId = feishu.getPolicyChatId();
        String summary =
                approvals.build(
                        item.tenant(),
                        item.policyId(),
                        item.version(),
                        signer(item),
                        execution.text(),
                        text ->
                                PolicyGroupCard.APPROVED.fits(
                                        json, chatId, text, mentions, item.idempotencyKey()));
        return sendToGroup(item, PolicyGroupCard.APPROVED, new NoticeContent(summary, mentions));
    }

    private String sendToGroup(Delivery item, PolicyGroupCard style, NoticeContent content) {
        String chat = feishu.getPolicyChatId();
        var card = style == null ? null : style.render(json, content.summary(), content.openIds());
        Runnable beforePost =
                () -> {
                    if (item.policyId() == 0 && !content.equals(noticeContent(item)))
                        throw new Failure(Kind.RETRYABLE, "业务情况或收件人已变化，重新核对。");
                    prepare(
                            item,
                            chat,
                            card != null
                                    ? card
                                    : List.of(content.summary(), content.openIds(), ""));
                };
        if (card != null)
            return client.sendGroupCard(
                    chat, card, content.openIds(), item.idempotencyKey(), beforePost);
        return client.sendGroup(
                chat, content.summary(), content.openIds(), item.idempotencyKey(), beforePost);
    }

    private String sendPrivateNotice(Delivery item) {
        var content = noticeContent(item);
        String recipient = content.openIds().get(0);
        boolean late =
                ExecutionNotices.LATE_SUBMISSION.equals(item.payload().path("kind").asText());
        // 已入队的旧私聊沿用已冻结的文本，结果未知时重试仍使用原请求指纹。
        var card =
                late && item.payload().has("subtitle")
                        ? PolicyLateSubmissionCard.render(
                                json, item.payload(), noticeMarker(item, recipient))
                        : readOnlyCard(
                                item,
                                recipient,
                                late ? "政策补提提醒" : "政策临期提醒",
                                content.summary(),
                                "orange");
        return client.sendCard(
                recipient,
                card,
                item.idempotencyKey(),
                () -> {
                    if (!content.equals(noticeContent(item)))
                        throw new Failure(Kind.RETRYABLE, "提醒内容或收件人身份已变化，重新核对。");
                    prepare(item, recipient, card);
                });
    }

    private record NoticeContent(String summary, List<String> openIds) {}

    private NoticeContent noticeContent(Delivery item) {
        var notice = notices.message(item.tenant(), item.payload(), policyTimes.now());
        if (ExecutionNotices.LATE_SUBMISSION.equals(item.payload().path("kind").asText())) {
            var recipient = audience.lateRecipient(item.tenant(), notice.users().get(0));
            if (recipient == null || !StringUtils.hasText(recipient.openId()))
                throw failed("本轮统筹人已停用、已失去管理员资格或缺少飞书身份，无法私发补提通知。");
            return new NoticeContent(notice.text(), List.of(recipient.openId()));
        }
        String permission =
                "IMPORT".equals(item.payload().path("kind").asText()) ? "catalog.import" : null;
        var people =
                notice.users().isEmpty()
                        ? List.<PolicyDeliveryAudienceMapper.Recipient>of()
                        : audience.recipients(item.tenant(), notice.users(), permission);
        var valid = people.stream().filter(u -> StringUtils.hasText(u.openId())).toList();
        if (ExecutionNotices.EXPIRY_REMINDER.equals(item.payload().path("kind").asText())
                && (notice.users().size() != 1 || valid.size() != 1))
            throw failed("原申请人缺少有效飞书身份，无法私发临期提醒。");
        if (valid.isEmpty())
            throw failed("本项缺少有效的" + (permission != null ? "商品批次负责人" : "执行负责人或申请人") + "，请核对身份和分工。");
        var missing = new LinkedHashSet<>(notice.users());
        valid.forEach(u -> missing.remove(u.id()));
        String missingText = missing.isEmpty() ? "" : " 未能点名的账号：" + missing + "。";
        var body = (ObjectNode) item.payload();
        body.remove("unreachableUserIds");
        if (!missing.isEmpty()) body.set("unreachableUserIds", json.valueToTree(missing));
        var mentions =
                valid.stream()
                        .map(PolicyDeliveryAudienceMapper.Recipient::openId)
                        .distinct()
                        .toList();
        String summary = notice.text();
        if ("START".equals(body.path("kind").asText())) {
            summary =
                    approvals.started(
                            item.tenant(),
                            body.path("policy").asLong(),
                            body.path("version").asInt(),
                            notice.text(),
                            text ->
                                    PolicyGroupCard.START.fits(
                                            json,
                                            feishu.getPolicyChatId(),
                                            text + missingText,
                                            mentions,
                                            item.idempotencyKey()));
        }
        return new NoticeContent(summary + missingText, mentions);
    }

    private void prepare(Delivery item, String recipient, Object content) {
        attempts.prepare(
                item,
                recipient,
                PolicyDeliveryFingerprint.compute(
                        json,
                        feishu.getAppId(),
                        PolicyFeishuSender.deliveryAction(
                                item.policyId(), item.action(), item.payload()),
                        recipient,
                        content));
    }

    private static void addIds(LinkedHashSet<Long> target, JsonNode ids) {
        ids.forEach(id -> target.add(id.longValue()));
    }

    private static Failure failed(String message) {
        return new Failure(Kind.PERMANENT, message);
    }
}
