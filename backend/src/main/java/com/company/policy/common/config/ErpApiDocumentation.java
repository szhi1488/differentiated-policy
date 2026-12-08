package com.company.policy.common.config;

import static org.springframework.http.MediaType.APPLICATION_JSON_VALUE;

import com.company.policy.common.api.ApiError;
import io.swagger.v3.oas.models.Operation;
import io.swagger.v3.oas.models.media.Content;
import io.swagger.v3.oas.models.media.MediaType;
import io.swagger.v3.oas.models.media.StringSchema;
import org.springdoc.core.customizers.OpenApiCustomizer;
import org.springdoc.core.utils.SpringDocAnnotationsUtils;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

@Configuration(proxyBeanMethods = false)
public class ErpApiDocumentation {
    @Bean
    OpenApiCustomizer erpApiContracts() {
        return api -> {
            var errorSchema =
                    SpringDocAnnotationsUtils.extractSchema(
                            api.getComponents(), ApiError.class, null, null, api.getSpecVersion());
            var errorContent =
                    new Content()
                            .addMediaType(
                                    APPLICATION_JSON_VALUE, new MediaType().schema(errorSchema));
            for (var path : api.getPaths().entrySet()) {
                if (!path.getKey().startsWith("/api/")) continue;
                for (var operation : path.getValue().readOperations()) {
                    documentUrlIds(operation);
                    for (var entry : operation.getResponses().entrySet()) {
                        String status = entry.getKey();
                        if (status.startsWith("4") || status.startsWith("5")) {
                            entry.getValue().setContent(errorContent);
                        }
                    }
                }
            }
        };
    }

    /** 路径和查询中的业务 ID 按文本传输，服务端可继续绑定为 Long。 */
    private static void documentUrlIds(Operation operation) {
        if (operation.getParameters() == null) return;
        for (var parameter : operation.getParameters()) {
            var name = parameter.getName();
            if (("path".equals(parameter.getIn()) || "query".equals(parameter.getIn()))
                    && name != null
                    && ("id".equals(name) || name.endsWith("Id"))
                    && parameter.getSchema() != null
                    && "int64".equals(parameter.getSchema().getFormat())) {
                parameter.setSchema(new StringSchema());
            }
        }
    }
}
