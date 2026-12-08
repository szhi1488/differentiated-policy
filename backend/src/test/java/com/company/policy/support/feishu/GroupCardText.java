package com.company.policy.support.feishu;

import com.fasterxml.jackson.databind.JsonNode;
import java.util.StringJoiner;
import org.springframework.web.util.HtmlUtils;

/** 读取群卡的可见业务正文，末尾的飞书原生点名单独核对。 */
public final class GroupCardText {
    private GroupCardText() {}

    public static String body(JsonNode card) {
        var sections = new StringJoiner("\n\n");
        for (var section : card.at("/body/elements")) {
            var rows = section.findValuesAsText("content");
            if (rows.size() == 1 && rows.get(0).startsWith("<at id=")) continue;
            String visible =
                    String.join("\n", rows)
                            .replaceAll("</?font\\b[^>]*>|\\*\\*", "")
                            .replace("<br>", "\n");
            sections.add(HtmlUtils.htmlUnescape(visible));
        }
        return sections.toString();
    }
}
