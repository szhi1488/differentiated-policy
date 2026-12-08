package com.company.policy.service.impl;

import com.company.policy.support.policy.PolicyChangeDescription;
import com.company.policy.support.policy.PolicyFormValidation;
import com.company.policy.vo.PolicyResponse.Snapshot;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.time.Duration;
import java.time.format.DateTimeFormatter;
import java.util.List;
import java.util.Map;
import java.util.StringJoiner;
import java.util.stream.Collectors;

/** 终审通过时按本轮提交快照生成统筹人私聊，晚交时长取实际提交时刻。 */
final class PolicyLateSubmissionCard {
    private static final DateTimeFormatter TIME =
            DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss");

    private PolicyLateSubmissionCard() {}

    static ObjectNode content(ObjectMapper json, Snapshot snapshot, boolean afterWithdrawal) {
        var late = snapshot.lateSubmission();
        var form = snapshot.form();
        var start = PolicyFormValidation.time(late.startTime());
        var end = PolicyFormValidation.time(form.endTime());
        var submitted = PolicyFormValidation.time(late.submittedAt());
        var duration = Duration.between(start, submitted);
        String platforms =
                form.selectedPlatforms().stream()
                        .map(PolicyChangeDescription::platformLabel)
                        .collect(Collectors.joining("、"));
        int version = snapshot.submissionVersion();
        return json.createObjectNode()
                .put("title", "政策补提提醒｜晚提交 " + delayText(duration))
                .put(
                        "subtitle",
                        snapshot.policyCode()
                                + " · 第 "
                                + version
                                + " 轮 · "
                                + (version == 1 ? "首次提交" : afterWithdrawal ? "撤回重提" : "退回重提"))
                .put("reason", late.reason())
                .put(
                        "text",
                        String.join(
                                "\n",
                                "提交人　" + snapshot.applicantName(),
                                "渠道 / 平台　"
                                        + ("RETAIL".equals(form.perspective()) ? "零售渠道" : "百亿渠道")
                                        + " / "
                                        + platforms,
                                "政策时段（北京时间）　" + TIME.format(start) + " 至 " + TIME.format(end),
                                "实际提交（北京时间）　" + TIME.format(submitted)))
                .put("goods", PolicyApprovalMessage.goodsAndSubsidies(snapshot));
    }

    private static String delayText(Duration delay) {
        if (delay.toMinutes() == 0) return delay.toSeconds() + " 秒";
        var parts = new StringJoiner(" ");
        if (delay.toDays() > 0) parts.add(delay.toDays() + " 天");
        if (delay.toHoursPart() > 0) parts.add(delay.toHoursPart() + " 小时");
        if (delay.toMinutesPart() > 0) parts.add(delay.toMinutesPart() + " 分钟");
        return parts.toString();
    }

    static JsonNode render(ObjectMapper json, JsonNode content, String marker) {
        var heading =
                Map.of(
                        "tag",
                        "div",
                        "element_id",
                        marker,
                        "text",
                        Map.of("tag", "plain_text", "text_size", "heading", "content", "补提原因"));
        var elements =
                List.of(
                        heading,
                        paragraph(content.required("reason").asText()),
                        paragraph(content.required("text").asText()),
                        Map.of("tag", "hr"),
                        Map.of(
                                "tag",
                                "div",
                                "text",
                                Map.of(
                                        "tag",
                                        "plain_text",
                                        "text_size",
                                        "heading",
                                        "content",
                                        "商品与补贴")),
                        paragraph(content.required("goods").asText()),
                        paragraph("审核结果　采购终审已通过"));
        return json.valueToTree(
                Map.of(
                        "schema",
                        "2.0",
                        "config",
                        Map.of("enable_forward", false),
                        "header",
                        Map.of(
                                "template",
                                "orange",
                                "title",
                                plain(content.required("title").asText()),
                                "subtitle",
                                plain(content.required("subtitle").asText())),
                        "body",
                        Map.of("vertical_spacing", "8px", "elements", elements)));
    }

    private static Map<String, String> plain(String text) {
        return Map.of("tag", "plain_text", "content", text);
    }

    private static Map<String, Object> paragraph(String text) {
        return Map.of("tag", "div", "text", plain(text));
    }
}
