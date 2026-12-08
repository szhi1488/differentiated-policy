package com.company.policy.service.impl;

import static org.assertj.core.api.Assertions.assertThat;

import com.company.policy.support.feishu.GroupCardText;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;

class PolicyGroupCardTest {
    private final ObjectMapper json = new ObjectMapper();

    @ParameterizedTest
    @CsvSource({
        "APPROVED,blue,采购终审通过,调整 ZC-000008：2026-12-10 23:59:59 → 2026-12-05 23:59:59（北京时间）,2026-12-05 23:59:59",
        "START,green,政策开始执行,2026-12-01 08:00:00 实际采用本单的平台：京东、拼多多。,京东、拼多多",
        "EXTENDED,orange,政策已延期,截止变更（北京时间）：2026-12-05 23:59:59 → 2026-12-10 23:59:59,2026-12-10 23:59:59",
        "SHORTENED,orange,政策截止已提前,截止变更（北京时间）：2026-12-10 23:59:59 → 2026-12-05 23:59:59,2026-12-05 23:59:59",
        "CANCELLED,red,政策已撤销,撤销追溯起点（北京时间）：2026-12-01 00:00:00，本轮全部时段均已撤销。,2026-12-01 00:00:00"
    })
    void carriesForwardTheEntireBusinessTextAndEmphasizesTheDecision(
            String event, String color, String title, String line, String value) {
        var style =
                event.equals("APPROVED")
                        ? PolicyGroupCard.APPROVED
                        : PolicyGroupCard.forNotice(event);
        String original =
                title
                        + " · ZC-000007\n操作人：小周\n\n【政策时间与详情】\n"
                        + line
                        + "\n原因：保留 **原文**、[附件](地址)、&lt; 和 <at id=all></at>。";
        var card = style.render(json, original, List.of("ou_a", "ou_b", "ou_a"));
        assertThat(GroupCardText.body(card)).isEqualTo(original);
        assertThat(card.at("/config/summary/content").asText()).isEqualTo(title + " · ZC-000007");
        var blocks = card.at("/body/elements");
        assertThat(blocks.get(0).path("background_style").asText()).isEqualTo(color + "-50");
        assertThat(blocks.get(1).findValuesAsText("content").get(1))
                .contains("**<font color='" + color + "'>" + value + "</font>**")
                .doesNotContain("<at ", "**原文**", "[附件](地址)");
        assertThat(blocks.get(blocks.size() - 1).findValuesAsText("content"))
                .containsExactly("<at id=ou_a></at>　<at id=ou_b></at>");
    }

    @ParameterizedTest
    @ValueSource(strings = {"政策自然结束。", "政策已按获批调整提前结束。延期仍待审核，原单按当前截止执行。"})
    void expiryKeepsItsOneLineFormatAndItsActualDeadline(String outcome) {
        String original = "ZC-000007 " + outcome + " 实际截止 2026-12-05 23:59:59。";
        var card = PolicyGroupCard.forNotice("END").render(json, original, List.of());
        assertThat(GroupCardText.body(card)).isEqualTo(original);
        assertThat(card.at("/body/elements")).hasSize(1);
        assertThat(card.at("/body/elements/0/background_style").asText()).isEqualTo("grey-50");
        assertThat(card.at("/body/elements/0").findValuesAsText("content").get(0))
                .contains(
                        "**<font color='grey'>"
                                + outcome.substring(0, outcome.indexOf('。'))
                                + "</font>**",
                        "**<font color='grey'>2026-12-05 23:59:59</font>**");
    }

    @Test
    void highlightsModelAndSubsidyTermsAcrossSuccessiveStackedGroupsWithoutMovingText() {
        String original =
                "采购终审通过 · ZC-000007\n申请人：甲　终审人：乙\n\n"
                        + "【商品及补贴信息】\n手机型号（2 件商品）\nReno17 Pro 12GB+256GB 整组配置\n"
                        + "京东：固定补贴 35.00 元，数量 80 台\n"
                        + "拼多多：补贴比例 4.50%（计算基数：到手价），每台补贴上限 50.00 元，数量 60 台\n\n"
                        + "【叠加政策】\n叠加执行 · ZC-000001 ＋ ZC-000002\nReno17 Pro 12GB+256GB 初雪白\n"
                        + "本次申请未在本段采用\n国补 · 固定金额 12 元/台，数量 80 台\n\n"
                        + "叠加执行 · ZC-000007 ＋ ZC-000002\nReno17 Pro 12GB+512GB 星夜黑\n"
                        + "地补 · 比例补贴 政策价 × 5%，每台补贴上限 0 元，数量 60 台";
        var card = PolicyGroupCard.APPROVED.render(json, original, List.of());
        assertThat(GroupCardText.body(card)).isEqualTo(original);
        var rendered = String.join("\n", card.path("body").findValuesAsText("content"));
        assertThat(rendered)
                .contains(
                        "**Reno17 Pro 12GB+256GB 整组配置**",
                        "**固定补贴 35.00 元**，数量 80 台",
                        "**补贴比例 4.50%（计算基数：到手价），每台补贴上限 50.00 元**，数量 60 台",
                        "**ZC-000001 ＋ ZC-000002**",
                        "**Reno17 Pro 12GB+256GB 初雪白**",
                        "**Reno17 Pro 12GB+512GB 星夜黑**",
                        "**固定金额 12 元/台**",
                        "**比例补贴 政策价 × 5%，每台补贴上限 0 元**",
                        "**<font color='blue'>本次申请未在本段采用</font>**");
    }
}
