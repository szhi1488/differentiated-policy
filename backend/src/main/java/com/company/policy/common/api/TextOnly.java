package com.company.policy.common.api;

import com.fasterxml.jackson.core.JsonParser;
import com.fasterxml.jackson.core.JsonToken;
import com.fasterxml.jackson.databind.DeserializationContext;
import com.fasterxml.jackson.databind.deser.std.StdScalarDeserializer;
import java.io.IOException;

/** 按字符串原值读取，禁止 Jackson 把 JSON 数字和布尔值转成文本。 */
public final class TextOnly extends StdScalarDeserializer<String> {
    public TextOnly() {
        super(String.class);
    }

    @Override
    public String deserialize(JsonParser parser, DeserializationContext context)
            throws IOException {
        if (parser.hasToken(JsonToken.VALUE_STRING)) {
            return parser.getText();
        }
        return context.reportInputMismatch(String.class, "此字段必须为 JSON 字符串");
    }
}
