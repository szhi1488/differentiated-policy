package com.company.policy.support.catalog;

import java.text.Normalizer;
import java.text.Normalizer.Form;
import java.util.regex.Pattern;

public final class CatalogText {
    private static final Pattern SPACE = Pattern.compile("\\s+", Pattern.UNICODE_CHARACTER_CLASS);
    private static final Pattern EDGE_WHITESPACE = Pattern.compile("(?U)^\\s+|\\s+$");
    private static final String MODEL_A_SUFFIX = "（A）";

    private CatalogText() {}

    public static String normalize(String value) {
        return value == null
                ? ""
                : SPACE.matcher(Normalizer.normalize(value, Form.NFKC)).replaceAll(" ").strip();
    }

    static String stripWhitespace(String value) {
        return value == null ? "" : EDGE_WHITESPACE.matcher(value).replaceAll("");
    }

    /** 商品编辑回传目录机型时，保留清洗生成的全角标记。 */
    public static String normalizeModelName(String value) {
        String raw = stripWhitespace(value);
        String model = normalize(raw);
        return raw.endsWith(MODEL_A_SUFFIX) ? withAMarker(model) : model;
    }

    static String withAMarker(String model) {
        if (model.endsWith("(A)")) {
            model = model.substring(0, model.length() - "(A)".length());
        }
        return model + MODEL_A_SUFFIX;
    }
}
