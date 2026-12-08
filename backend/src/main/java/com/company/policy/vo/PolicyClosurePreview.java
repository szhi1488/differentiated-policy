package com.company.policy.vo;

import io.swagger.v3.oas.annotations.media.Schema;
import java.util.List;

public record PolicyClosurePreview(
        @Schema(description = "独立办理整轮撤销", allowableValues = "CANCEL") String action,
        int recordVersion,
        int submissionVersion,
        @Schema(description = "本轮撤销追溯到的申报开始秒，北京时间") String effectiveAt,
        List<Impact> impacts) {
    @Schema(description = "原单实际涉及的平台、商品或配置及闭区间，名单为空表示该段没有采用政策")
    public record Impact(
            String platformCode,
            String scopeLabel,
            String from,
            String through,
            List<String> beforePolicyCodes,
            List<String> afterPolicyCodes) {}
}
