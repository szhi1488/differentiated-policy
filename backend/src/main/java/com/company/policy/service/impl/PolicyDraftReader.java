package com.company.policy.service.impl;

import static com.company.policy.support.policy.PolicyFormValidation.entries;
import static com.company.policy.support.policy.PolicyTimes.formatTime;

import com.company.policy.common.exception.ApiException;
import com.company.policy.dto.PolicyDraftRequest;
import com.company.policy.dto.PolicyDraftRequest.GoodsForm;
import com.company.policy.dto.PolicyDraftRequest.Link;
import com.company.policy.entity.PolicyApply;
import com.company.policy.entity.UserInfo;
import com.company.policy.mapper.CatalogGoodsMapper;
import com.company.policy.mapper.PolicyApplyMapper;
import com.company.policy.support.policy.PolicyFormValidation;
import com.company.policy.support.policy.PolicyScenes;
import com.company.policy.vo.ApplicantCatalogResponse;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Component;

/** 在调用方事务中读取本人申请、保存的表单和当前商品，供编辑、提交与详情共同使用。 */
@Component
@RequiredArgsConstructor
class PolicyDraftReader {
    private final PolicyApplyMapper policies;
    private final CatalogGoodsMapper catalog;
    private final ObjectMapper json;

    PolicyApply owned(UserInfo owner, long id) {
        var entry = policies.find(id, owner.getTenantKey(), owner.getId());
        if (entry == null) {
            throw new ApiException(HttpStatus.NOT_FOUND, "POLICY_NOT_FOUND", "未找到此申请。");
        }
        return entry;
    }

    static boolean editable(PolicyApply entry) {
        return "DRAFT".equals(entry.getStatus())
                || "REJECTED".equals(entry.getStatus())
                || "WITHDRAWN".equals(entry.getStatus());
    }

    PolicyDraftRequest readForm(PolicyApply entry) {
        var scenes = PolicyScenes.read(json, entry.getSceneTypes());
        var goods = decode(entry.getGoodsFormJson(), new TypeReference<GoodsForm>() {});
        return new PolicyDraftRequest(
                null,
                entry.getChannelType(),
                entries(platforms(entry.getPlatforms())),
                entry.getWriteOffType(),
                scenes,
                entry.getIsEstimated(),
                entry.getIsContentScene(),
                formatTime(entry.getStartTime()),
                formatTime(entry.getEndTime()),
                entry.getRemark(),
                entries(decode(entry.getAttachmentUrls(), new TypeReference<List<Link>>() {})),
                goods == null ? new GoodsForm(List.of()) : goods);
    }

    List<String> platforms(String value) {
        return decode(value, new TypeReference<List<String>>() {});
    }

    static List<Long> targetIds(PolicyDraftRequest form) {
        return entries(form.goodsForm().cards()).stream()
                .flatMap(card -> entries(card.targets()).stream())
                .map(target -> PolicyFormValidation.id(target.goodsId()))
                .distinct()
                .sorted()
                .toList();
    }

    Map<Long, ApplicantCatalogResponse> readGoods(List<Long> ids) {
        var result = new HashMap<Long, ApplicantCatalogResponse>();
        for (int offset = 0; offset < ids.size(); offset += 500) {
            var batch = ids.subList(offset, Math.min(offset + 500, ids.size()));
            for (var item : catalog.findForPolicy(batch)) {
                result.put(item.id(), ApplicantCatalogResponse.from(item));
            }
        }
        return result;
    }

    private <T> T decode(String value, TypeReference<T> type) {
        if (value == null) {
            return null;
        }
        try {
            return json.readValue(value, type);
        } catch (JsonProcessingException error) {
            throw new IllegalStateException("无法读取已保存的政策内容", error);
        }
    }
}
