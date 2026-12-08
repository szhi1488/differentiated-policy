package com.company.policy.service.impl;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.util.List;
import java.util.StringJoiner;
import java.util.regex.Pattern;
import java.util.stream.Collectors;

/** 将 ERP 已生成的政策公告排成飞书卡片。业务正文与真实点名分别写入。 */
enum PolicyGroupCard {
    APPROVED("blue"),
    START("green"),
    EXTENDED("orange"),
    SHORTENED("orange"),
    CANCELLED("red"),
    END("grey");

    private static final String GOODS = "【商品及补贴信息】";
    private static final String STACKS = "【叠加政策】";
    private static final String STACK = "叠加执行 · ";
    private static final Pattern SECTIONS =
            Pattern.compile("\n\n(?=【(?:基础信息|政策时间与详情|商品及补贴信息|叠加政策)】(?:\n|$))");
    private static final String DATE = "\\d{4}-\\d{2}-\\d{2} \\d{2}:\\d{2}:\\d{2}";
    private static final Pattern TIME = Pattern.compile("(" + DATE + ")");
    private static final Pattern NEW_END = Pattern.compile("→ (" + DATE + ")");
    private static final Pattern ADOPTED = Pattern.compile("实际采用本单的平台：([^。]+)");
    private static final Pattern CANCELLATION = Pattern.compile("(" + DATE + "|本轮全部时段均已撤销)");
    private static final Pattern ENDING = Pattern.compile("(政策自然结束|政策已按获批调整提前结束|" + DATE + ")");
    private static final String NUMBER = "\\d+(?:\\.\\d+)?";
    private static final String AMOUNT_CAP = "，每台补贴上限 " + NUMBER + " 元";
    private static final String PERCENT = NUMBER + "%";
    private static final String FIXED_TERMS = "(?:固定补贴 " + NUMBER + " 元|固定金额 " + NUMBER + " 元/台)";
    private static final String FORM_RATIO = "补贴比例 " + PERCENT + "（计算基数：[^）\\n]+）" + AMOUNT_CAP;
    private static final String STACK_RATIO = "比例补贴 [^，\\n×]+ × " + PERCENT + AMOUNT_CAP;
    private static final Pattern SUBSIDY =
            Pattern.compile("(" + String.join("|", FIXED_TERMS, FORM_RATIO, STACK_RATIO) + ")");
    private final String color;

    PolicyGroupCard(String color) {
        this.color = color;
    }

    static PolicyGroupCard forNotice(String kind) {
        return switch (kind) {
            case "START", "EXTENDED", "SHORTENED", "CANCELLED", "END" -> valueOf(kind);
            default -> null;
        };
    }

    boolean fits(ObjectMapper json, String chat, String text, List<String> mentions, String key) {
        return FeishuGroupPost.cardFits(json, chat, render(json, text, mentions), key);
    }

    ObjectNode render(ObjectMapper json, String text, List<String> mentions) {
        var card = json.createObjectNode().put("schema", "2.0");
        // 标题及四个业务分区。多段叠加或备注中的额外换行继续排在正文内。
        var groups = SECTIONS.split(text, 5);
        var heading = groups[0].split("\n", -1);
        card.putObject("config")
                .put("width_mode", "default")
                .putObject("summary")
                .put("content", heading[0]);
        var elements =
                card.putObject("body")
                        .put("direction", "vertical")
                        .put("vertical_spacing", "0px")
                        .put("padding", "0px")
                        .putArray("elements");
        var banner = column(elements, "12px 16px 12px 16px", color + "-50");
        markdown(banner, headline(heading[0]), this == END ? "normal" : "heading-4");
        int first = 1;
        if (heading.length > 1
                && (heading[1].startsWith("申请人：") || heading[1].startsWith("操作人："))) {
            markdown(banner, muted(heading[1]), "notation");
            first++;
        }
        lines(banner, "", heading, first);
        for (int i = 1; i < groups.length; i++) {
            String[] rows = groups[i].split("\n", -1);
            var block = column(elements, "12px 16px 0px 16px", null);
            markdown(block, emphasis(rows[0], null), "normal");
            lines(block, rows[0], rows, 1);
        }
        if (!mentions.isEmpty()) {
            var footer = column(elements, "12px 16px 12px 16px", null);
            String people =
                    mentions.stream()
                            .distinct()
                            .map(id -> "<at id=" + id + "></at>")
                            .collect(Collectors.joining("　"));
            markdown(footer, people, "notation");
        }
        return card;
    }

    private String headline(String text) {
        if (this == END) return highlight(text, ENDING, color);
        int divider = text.indexOf(" · ");
        if (divider < 0) return emphasis(text, color);
        return emphasis(text.substring(0, divider), color) + muted(text.substring(divider));
    }

    private void lines(ArrayNode block, String section, String[] rows, int from) {
        if (from >= rows.length) return;
        var content = new StringJoiner("<br>");
        for (int i = from; i < rows.length; i++) content.add(line(section, rows[i], rows[i - 1]));
        markdown(block, content.toString(), "normal");
    }

    private String line(String section, String text, String previous) {
        if (text.contains("实际采用本单的平台：")) return highlight(text, ADOPTED, color);
        if (text.startsWith("截止变更（") || text.startsWith("调整 ZC-"))
            return highlight(text, NEW_END, color);
        if (text.startsWith("实际截止（")) return highlight(text, TIME, this == START ? null : color);
        if (text.startsWith("接续起点（")) return highlight(text, TIME, null);
        if (text.startsWith("撤销追溯起点（")) return highlight(text, CANCELLATION, color);
        if (STACKS.equals(section)) {
            if (text.startsWith(STACK))
                return STACK + emphasis(text.substring(STACK.length()), null);
            if (previous.startsWith(STACK)) return emphasis(text, null);
            if (text.equals("本次申请未在本段采用")) return emphasis(text, color);
        }
        if (GOODS.equals(section) || STACKS.equals(section)) {
            if (SUBSIDY.matcher(text).find()) return highlight(text, SUBSIDY, null);
            if (text.equals("本轮获批的申报范围")) return muted(text);
            if (GOODS.equals(section)
                    && !text.isBlank()
                    && !text.startsWith("手机型号（")
                    && !text.startsWith("指定适用机型（")
                    && !text.startsWith("另有 ")) return emphasis(text, null);
        }
        return escape(text);
    }

    private static String highlight(String text, Pattern pattern, String color) {
        var result = new StringBuilder();
        var match = pattern.matcher(text);
        int previous = 0;
        while (match.find()) {
            result.append(escape(text.substring(previous, match.start(1))));
            result.append(emphasis(match.group(1), color));
            previous = match.end(1);
        }
        return result.append(escape(text.substring(previous))).toString();
    }

    private static String emphasis(String text, String color) {
        String literal = escape(text);
        return color == null
                ? "**" + literal + "**"
                : "**<font color='" + color + "'>" + literal + "</font>**";
    }

    private static String muted(String text) {
        return "<font color='grey'>" + escape(text) + "</font>";
    }

    private static String escape(String text) {
        var literal = new StringBuilder(text.length());
        for (int i = 0; i < text.length(); i++) {
            char ch = text.charAt(i);
            switch (ch) {
                case '&' -> literal.append("&amp;");
                case '<' -> literal.append("&lt;");
                case '>' -> literal.append("&gt;");
                case '\\', '*', '_', '~', '[', ']', '`', '#', '|' ->
                        literal.append("&#").append((int) ch).append(';');
                default -> literal.append(ch);
            }
        }
        return literal.toString();
    }

    private static ArrayNode column(ArrayNode elements, String padding, String background) {
        var set = elements.addObject().put("tag", "column_set").put("flex_mode", "none");
        if (background != null) set.put("background_style", background);
        return set.putArray("columns")
                .addObject()
                .put("tag", "column")
                .put("width", "weighted")
                .put("weight", 1)
                .put("direction", "vertical")
                .put("vertical_spacing", "4px")
                .put("padding", padding)
                .putArray("elements");
    }

    private static void markdown(ArrayNode elements, String text, String size) {
        elements.addObject()
                .put("tag", "markdown")
                .put("content", text)
                .put("text_size", size)
                .put("text_align", "left");
    }
}
