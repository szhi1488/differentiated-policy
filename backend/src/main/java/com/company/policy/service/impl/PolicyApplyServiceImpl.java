package com.company.policy.service.impl;

import static com.company.policy.support.policy.PolicyFormValidation.entries;
import static com.company.policy.support.policy.PolicyFormValidation.invalid;
import static com.company.policy.support.policy.PolicyTimes.formatTime;

import com.company.policy.common.exception.ApiException;
import com.company.policy.dto.CatalogGoodsQuery.Configuration;
import com.company.policy.dto.ChannelPlatform;
import com.company.policy.dto.PolicyDraftRequest;
import com.company.policy.dto.PolicyDraftRequest.Target;
import com.company.policy.dto.PolicyTimelineQuery;
import com.company.policy.entity.PolicyApply;
import com.company.policy.entity.PolicyConsent;
import com.company.policy.entity.PolicyConsent.EndAdjustment;
import com.company.policy.entity.PolicyLateSubmission;
import com.company.policy.entity.UserInfo;
import com.company.policy.mapper.CatalogGoodsMapper;
import com.company.policy.mapper.PlatformPolicyMapper;
import com.company.policy.mapper.PolicyApplyMapper;
import com.company.policy.mapper.PolicyApplyMapper.DetailLine;
import com.company.policy.mapper.PolicyPurchaseReviewMapper;
import com.company.policy.mapper.UserPlatformMapper;
import com.company.policy.service.AttachmentService;
import com.company.policy.service.CatalogAccess;
import com.company.policy.service.PolicyApplyService;
import com.company.policy.service.PolicyCoverageService;
import com.company.policy.service.PolicyReviewNotifications;
import com.company.policy.service.PolicyReviewSettingsService;
import com.company.policy.service.PolicyReviewWorkflow;
import com.company.policy.support.policy.PolicyConfirmation;
import com.company.policy.support.policy.PolicyFormValidation;
import com.company.policy.support.policy.PolicyNumber;
import com.company.policy.support.policy.PolicySnapshotCodec;
import com.company.policy.support.policy.PolicyTimes;
import com.company.policy.vo.ApplicantCatalogResponse;
import com.company.policy.vo.CurrentUserResponse;
import com.company.policy.vo.PolicyApplicability;
import com.company.policy.vo.PolicyResponse;
import com.company.policy.vo.PolicyResponse.Snapshot;
import com.company.policy.vo.PolicyResponse.SubmissionPreview;
import com.company.policy.vo.PolicySubsidyTimeline;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.nio.charset.StandardCharsets;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;

@Service
class PolicyApplyServiceImpl implements PolicyApplyService {
    private final PolicyCoverageService coverage;
    private final PolicyReviewWorkflow workflow;
    private final CatalogAccess access;
    private final UserPlatformMapper platforms;
    private final PolicyApplyMapper policies;
    private final PlatformPolicyMapper sharedPolicies;
    private final CatalogGoodsMapper catalog;
    private final ObjectMapper json;
    private final PolicySnapshotCodec snapshots;
    private final AttachmentService attachments;
    private final PolicyDraftReader drafts;
    private final PolicyReviewSettingsService reviewSettings;
    private final PolicyPurchaseReviewMapper reviews;
    private final PolicyReviewNotifications notifications;
    private final PolicyTimes policyTimes;

    PolicyApplyServiceImpl(
            PolicyCoverageService coverage,
            CatalogAccess access,
            UserPlatformMapper platforms,
            PolicyApplyMapper policies,
            CatalogGoodsMapper catalog,
            ObjectMapper json,
            PolicySnapshotCodec snapshots,
            AttachmentService attachments,
            PolicyReviewWorkflow workflow,
            PolicyDraftReader drafts,
            PlatformPolicyMapper sharedPolicies,
            PolicyReviewSettingsService reviewSettings,
            PolicyPurchaseReviewMapper reviews,
            PolicyReviewNotifications notifications,
            PolicyTimes policyTimes) {
        this.policyTimes = policyTimes;
        this.reviews = reviews;
        this.notifications = notifications;
        this.reviewSettings = reviewSettings;
        this.sharedPolicies = sharedPolicies;
        this.drafts = drafts;
        this.coverage = coverage;
        this.workflow = workflow;
        this.access = access;
        this.platforms = platforms;
        this.policies = policies;
        this.catalog = catalog;
        this.json = json;
        this.snapshots = snapshots;
        this.attachments = attachments;
    }

    @Override
    @Transactional(isolation = Isolation.READ_COMMITTED)
    public PolicyResponse create(
            CurrentUserResponse session, PolicyDraftRequest request, String requestKey) {
        var owner = access.requireApplicant(session);
        if (request.recordVersion() != null) {
            throw invalid("首次保存草稿时请省略记录版本。");
        }
        var form = PolicyFormValidation.validate(request, false);
        lockAndCheckPlatforms(owner, form);
        var entry = newDraft(owner, requestKey, form, session);
        try {
            checkUpdated(policies.insert(entry, policyTimes.now()));
            requireSubmissionScope(owner, form, policyTimes.now());
            return response(entry);
        } catch (DuplicateKeyException error) {
            var saved =
                    policies.findByCode(entry.getPolicyNo(), owner.getTenantKey(), owner.getId());
            if (requestKey != null
                    && saved != null
                    && "DRAFT".equals(saved.getStatus())
                    && saved.getRecordVersion() == 1
                    && drafts.readForm(entry).equals(drafts.readForm(saved))) {
                return response(saved);
            }
            throw conflict("POLICY_CREATE_CONFLICT", "创建标识已使用，请核对原申请后继续。");
        }
    }

    private PolicyApply newDraft(
            UserInfo owner,
            String requestKey,
            PolicyDraftRequest form,
            CurrentUserResponse session) {
        var entry = new PolicyApply();
        entry.setPolicyNo(creationCode(owner, requestKey));
        entry.setTenantKey(owner.getTenantKey());
        entry.setApplicantId(owner.getId());
        entry.setApplicantName(owner.getName());
        entry.setStatus("DRAFT");
        entry.setRecordVersion(1);
        writeForm(entry, form);
        entry.setAttachmentUrls(encode(attachments.bind(form.attachmentInfo(), session)));
        return entry;
    }

    @Override
    @Transactional(isolation = Isolation.READ_COMMITTED)
    public PolicyResponse save(CurrentUserResponse session, long id, PolicyDraftRequest request) {
        var owner = access.requireApplicant(session);
        var entry = drafts.owned(owner, id);
        checkEditable(entry, request.recordVersion());
        var form = PolicyFormValidation.validate(request, false);
        lockAndCheckPlatforms(owner, form);
        writeForm(entry, form);
        entry.setAttachmentUrls(encode(attachments.bind(form.attachmentInfo(), session)));
        checkUpdated(policies.updateDraft(entry, policyTimes.now()));
        requireSubmissionScope(owner, form, policyTimes.now());
        entry.setRecordVersion(entry.getRecordVersion() + 1);
        return response(entry);
    }

    @Override
    @Transactional(isolation = Isolation.READ_COMMITTED)
    public void deleteDraft(CurrentUserResponse session, long id, Integer recordVersion) {
        var entry = drafts.owned(access.requireApplicant(session), id);
        if (!"DRAFT".equals(entry.getStatus()) || entry.getCurrentVersion() != 0) {
            throw conflict("POLICY_STATE_CONFLICT", "只能删除本人尚未提交的草稿。");
        }
        checkEditable(entry, recordVersion);
        if (policies.deleteDraft(entry) != 1) {
            throw conflict("POLICY_VERSION_CONFLICT", "草稿已变更或已提交，请刷新列表后重试。");
        }
    }

    @Override
    @Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
    public SubmissionPreview preview(CurrentUserResponse session, long id, Integer recordVersion) {
        return previewAdjusted(
                session, id, new PolicyDraftRequest.AdjustmentPreview(recordVersion, List.of()));
    }

    @Override
    @Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
    public SubmissionPreview previewAdjusted(
            CurrentUserResponse session, long id, PolicyDraftRequest.AdjustmentPreview request) {
        var recordVersion = request.recordVersion();
        var owner = access.requireApplicant(session);
        var entry = drafts.owned(owner, id);
        checkEditable(entry, recordVersion);
        var asOf = policyTimes.now();
        var form = submissionForm(entry);
        requireSubmissionScope(owner, form, asOf);
        var prepared = prepare(entry, form, PolicyDraftReader.targetIds(form));
        var preview = withAdjustments(prepared.snapshot(), request.endAdjustments(), session);
        var result = coverage.applicability(entry, preview, asOf);
        var late =
                lateAt(entry, asOf)
                        ? new PolicyResponse.LatePreview(
                                true,
                                reviewSettings.lateRecipient(entry.getTenantKey()) != null,
                                asOf.isAfter(entry.getEndTime()))
                        : null;
        var restored =
                entry.getCurrentVersion() > 0 && !result.scopes().isEmpty()
                        ? PolicyConfirmation.restore(
                                snapshots.read(
                                        policies.findSnapshot(
                                                id,
                                                entry.getTenantKey(),
                                                entry.getCurrentVersion())),
                                preview,
                                result)
                        : List.<PolicyDraftRequest.Choice>of();
        return new SubmissionPreview(
                prepared.snapshot(),
                confirmationToken(entry, preview, result),
                result,
                late,
                restored);
    }

    @Override
    @Transactional(isolation = Isolation.READ_COMMITTED)
    public PolicyResponse submit(
            CurrentUserResponse session, long id, PolicyDraftRequest.Submission request) {
        var recordVersion = request.recordVersion();
        var owner = access.requireApplicant(session);
        var entry = drafts.owned(owner, id);
        checkEditable(entry, recordVersion);
        workflow.lockForSubmission(entry);
        var prepared = prepareSubmissionForWrite(owner, entry, request.endAdjustments());
        if (policies.lockEditableForSubmission(entry) == null) throw versionConflict();
        var now = policyTimes.now();
        // 等待商品、机型或申请行锁期间可能已过替班截止秒。
        requireSubmissionScope(owner, prepared.snapshot().form(), now);
        var proposal = withAdjustments(prepared.snapshot(), request.endAdjustments(), session);
        var result = coverage.applicability(entry, proposal, now);
        // 此处已锁定审核设置；预览后跨过开始时刻或变更知会人均在本次正式提交重新核对。
        if (lateAt(entry, now)) {
            proposal =
                    proposal.withLateSubmission(lateSubmission(entry, request.lateReason(), now));
        }
        var token = request.confirmationToken();
        if (token != null && !confirmationToken(entry, proposal, result).equals(token)) {
            throw conflict("POLICY_COVERAGE_CHANGED", "适用范围已变化，请重新预览并核对本次组合。");
        }
        if ((result.status() == PolicyApplicability.Status.NEEDS_CONFIRMATION
                        || !proposal.consent().endAdjustments().isEmpty())
                && token == null) {
            throw conflict("POLICY_CONFIRMATION_REQUIRED", "请先预览并确认本次适用范围和政策时间调整。");
        }
        var confirmed = PolicyConfirmation.confirm(result, request.decisions());
        var snapshot =
                proposal.withConsent(
                        proposal.consent().endAdjustments().isEmpty()
                                ? confirmed
                                : new PolicyConsent(
                                        proposal.consent().endAdjustments().stream()
                                                        .anyMatch(
                                                                com.company.policy.support.policy
                                                                                .PolicyEndTimes
                                                                        ::isExtension)
                                                ? 4
                                                : 3,
                                        confirmed.comparedRounds(),
                                        confirmed.decisions(),
                                        proposal.consent().endAdjustments()));
        var lines = prepared.lines();
        int version = snapshot.submissionVersion();
        checkUpdated(policies.markSubmitted(entry, now));
        checkUpdated(policies.insertAudit(entry, version, snapshots.write(snapshot), now));
        var selectedPlatforms = snapshot.form().selectedPlatforms();
        if (policies.insertPlatforms(entry, version, selectedPlatforms)
                != selectedPlatforms.size()) {
            throw new IllegalStateException("正式轮次平台写入数量不一致");
        }
        // 分批写入同一事务，避免单条 SQL 的参数数随商品数和平台数相乘。
        for (int offset = 0; offset < lines.size(); offset += 500) {
            var batch = lines.subList(offset, Math.min(offset + 500, lines.size()));
            if (policies.insertDetails(entry, version, batch, now) != batch.size()) {
                throw new IllegalStateException("政策商品明细写入数量不一致");
            }
        }
        var stage = workflow.submitted(entry, snapshot, now);
        // 重提关闭上一轮的修改待办也可能等待行锁，超时则连同新轮和通知一起回滚。
        requireSubmissionScope(owner, snapshot.form(), policyTimes.now());
        entry.setStatus("PENDING");
        entry.setRecordVersion(entry.getRecordVersion() + 1);
        entry.setCurrentVersion(version);
        return response(entry, stage);
    }

    @Override
    @Transactional(isolation = Isolation.READ_COMMITTED)
    public PolicyResponse withdraw(
            CurrentUserResponse session, long id, PolicyDraftRequest.Withdrawal request) {
        var owner = access.requireApplicant(session);
        var tenant = owner.getTenantKey();
        // 与两级审核共用账号、申请、当前轮次的加锁顺序。锁后重新核验运营资格和实际签署。
        if (platforms.lockActiveAccount(tenant, owner.getId()) == null) throw withdrawalForbidden();
        var actorName = policies.withdrawalActor(tenant, owner.getId());
        if (actorName == null) throw withdrawalForbidden();
        var entry = drafts.owned(owner, id);
        checkVersion(entry, request.recordVersion());
        var version = request.submissionVersion();
        if (version == null || version < 1) throw invalid("请提供有效的提交轮次。");
        if (entry.getCurrentVersion() != version) throw versionConflict();
        if (!"PENDING".equals(entry.getStatus()))
            throw conflict("POLICY_STATE_CONFLICT", "仅待审核的申请可以撤回。");
        var reason = PolicyFormValidation.trimReviewText(request.reason());
        if (reason.codePointCount(0, reason.length()) > 512) throw invalid("撤回原因最多 512 字。");
        if (reviews.lockPending(tenant, id, version, entry.getRecordVersion()) == null)
            throw versionConflict();
        var stage = reviews.lockStage(tenant, id, version);
        var at = policyTimes.now();
        if (!("PRODUCT_REVIEW".equals(stage) || "PURCHASE_REVIEW".equals(stage))
                || policies.withdrawAudit(entry, actorName, reason.isEmpty() ? null : reason, at)
                        != 1) throw conflict("POLICY_WITHDRAW_UNAVAILABLE", "本轮已办理，无法撤回。");
        checkUpdated(policies.markWithdrawn(entry, at));
        checkUpdated(reviews.advance(tenant, id, version, stage, "FINISHED"));
        notifications.withdrawn(tenant, id, version, at);
        policies.removeOpenAssignments(tenant, id, version);
        entry.setStatus("WITHDRAWN");
        entry.setRecordVersion(entry.getRecordVersion() + 1);
        return response(entry);
    }

    private static ApiException withdrawalForbidden() {
        return new ApiException(HttpStatus.FORBIDDEN, "POLICY_ACCESS_DENIED", "只有在岗运营可撤回本人申请。");
    }

    @Override
    public List<ChannelPlatform> assignedPlatforms(CurrentUserResponse session, String usage) {
        if ("SHARED".equals(usage)) {
            var reader = access.requirePermission(session, "policy.read.platform_submitted");
            return sharedPolicies.readablePlatforms(reader.getTenantKey(), reader.getId());
        }
        if ("READ".equals(usage)) {
            var member = access.requireActive(session);
            if (!access.hasPermission(member, "subsidy.read.platform")) {
                access.requirePermission(session, "policy.read.platform_submitted");
            }
            return platforms.memberships(member.getTenantKey(), member.getId());
        }
        if (!"SUBMIT".equals(usage)) throw invalid("平台用途须为 SUBMIT、READ 或 SHARED。");
        var owner = access.requireApplicant(session);
        return platforms.effectiveAssigned(owner.getTenantKey(), owner.getId(), policyTimes.now());
    }

    @Override
    @Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
    public PolicySubsidyTimeline subsidyTimeline(
            CurrentUserResponse session, PolicyTimelineQuery query) {
        var owner = access.requirePermission(session, "subsidy.read.platform");
        query.validate();
        var scopes =
                platforms.memberships(owner.getTenantKey(), owner.getId()).stream()
                        .filter(query::matches)
                        .toList();
        if (query.platformCode() != null && scopes.isEmpty()) {
            throw new ApiException(
                    HttpStatus.FORBIDDEN, "POLICY_PLATFORM_FORBIDDEN", "当前所选平台未分配给本人。");
        }
        return coverage.subsidyTimeline(
                owner.getTenantKey(), query, scopes, access.subsidyBrandNames(owner));
    }

    private void lockAndCheckPlatforms(UserInfo owner, PolicyDraftRequest form) {
        String tenant = owner.getTenantKey();
        long id = owner.getId();
        if (platforms.lockApplicant(tenant, id) == null) {
            throw new ApiException(HttpStatus.FORBIDDEN, "POLICY_ACCESS_DENIED", "当前账号已无政策填报权限。");
        }
        // 和分工管理及采购终审同序，先账号、再按平台编码锁定团队。
        var selected = entries(form.selectedPlatforms());
        if (!selected.isEmpty())
            platforms.lockSubmissionTeams(tenant, form.perspective(), selected);
        requireSubmissionScope(owner, form, policyTimes.now());
    }

    private void requireSubmissionScope(UserInfo owner, PolicyDraftRequest form, LocalDateTime at) {
        var selected = entries(form.selectedPlatforms());
        if (selected.isEmpty()) return;
        var allowed = platforms.effectiveAssigned(owner.getTenantKey(), owner.getId(), at);
        if (!allowed.containsAll(
                selected.stream()
                        .map(code -> new ChannelPlatform(form.perspective(), code))
                        .toList())) {
            throw new ApiException(
                    HttpStatus.FORBIDDEN, "POLICY_PLATFORM_FORBIDDEN", "平台分工或替班时段已变化，请核对本次填报的平台。");
        }
    }

    private record PreparedSubmission(Snapshot snapshot, List<DetailLine> lines) {}

    private PolicyDraftRequest submissionForm(PolicyApply entry) {
        return PolicyFormValidation.validate(drafts.readForm(entry), true);
    }

    private PreparedSubmission prepareSubmissionForWrite(
            UserInfo owner, PolicyApply entry, List<EndAdjustment> changes) {
        var form = submissionForm(entry);
        lockAndCheckPlatforms(owner, form);
        var ids = PolicyDraftReader.targetIds(form);
        coverage.lockScope(entry, form, changes);
        for (int offset = 0; offset < ids.size(); offset += 500) {
            var batch = ids.subList(offset, Math.min(offset + 500, ids.size()));
            if (catalog.lockSelected(batch).size() != batch.size()) throw goodsChanged();
        }
        return prepare(entry, form, ids);
    }

    private PreparedSubmission prepare(PolicyApply entry, PolicyDraftRequest form, List<Long> ids) {
        var goods = drafts.readGoods(ids);
        var category = selectedCategory(ids, goods);
        if (category == null
                || !Long.valueOf(category.brandId()).equals(entry.getBrandId())
                || !Long.valueOf(category.seriesId()).equals(entry.getSeriesId()))
            throw goodsChanged();
        var lines = new ArrayList<DetailLine>();
        for (var card : form.goodsForm().cards()) {
            for (var target : card.targets()) {
                long goodsId = PolicyFormValidation.id(target.goodsId());
                var item = goods.get(goodsId);
                if (item == null || !item.onSale() || !sameConfiguration(item, target)) {
                    throw goodsChanged();
                }
                for (var assignment : card.platformAssignments()) {
                    lines.add(
                            new DetailLine(
                                    assignment.platformCode(),
                                    goodsId,
                                    PolicyFormValidation.id(target.spuId()),
                                    target.ram(),
                                    target.rom()));
                }
            }
        }

        requireCompleteCommonConfigurations(form);

        int version = entry.getCurrentVersion() + 1;
        var snapshot =
                new Snapshot(
                        entry.getId().toString(),
                        PolicyNumber.format(entry.getId()),
                        entry.getApplicantId().toString(),
                        entry.getApplicantName(),
                        version,
                        form,
                        ids.stream().map(goods::get).toList(),
                        null,
                        null,
                        true);
        return new PreparedSubmission(snapshot, lines);
    }

    private Snapshot withAdjustments(
            Snapshot snapshot, List<EndAdjustment> changes, CurrentUserResponse session) {
        var checked = new ArrayList<EndAdjustment>();
        for (var change : entries(changes)) {
            if (change == null || change.target() == null) throw invalid("请选择要调整时间的原政策。");
            var files = attachments.resolveChangeFiles(change.attachmentInfo(), session);
            checked.add(
                    new EndAdjustment(change.target(), change.endTime(), change.reason(), files));
        }
        return snapshot.withConsent(new PolicyConsent(3, List.of(), List.of(), checked));
    }

    private String confirmationToken(
            PolicyApply entry, Snapshot snapshot, PolicyApplicability result) {
        return PolicyConfirmation.fingerprint(
                json,
                List.of(
                        snapshot.id(),
                        entry.getRecordVersion(),
                        snapshot.form().goodsForm(),
                        snapshot.goods(),
                        snapshot.consent().endAdjustments(),
                        result.status(),
                        PolicyConfirmation.comparedRounds(result),
                        PolicyConfirmation.tokenRanges(result)));
    }

    private static boolean lateAt(PolicyApply entry, LocalDateTime at) {
        return PolicyLateSubmission.requiredAt(at, entry.getStartTime());
    }

    private PolicyLateSubmission lateSubmission(PolicyApply entry, String input, LocalDateTime at) {
        var reason = PolicyFormValidation.trimReviewText(input);
        if (reason.isEmpty()) {
            throw new ApiException(
                    HttpStatus.BAD_REQUEST, "POLICY_LATE_REASON_REQUIRED", "已过政策开始时间，请填写本轮补提原因。");
        }
        if (reason.codePointCount(0, reason.length()) > 512) {
            throw new ApiException(
                    HttpStatus.BAD_REQUEST, "POLICY_LATE_REASON_INVALID", "补提原因最多填写 512 字。");
        }
        var recipient = reviewSettings.lateRecipient(entry.getTenantKey());
        if (recipient == null) {
            throw conflict("POLICY_LATE_RECIPIENT_UNAVAILABLE", "公司运营统筹人未配置或账号不可用，请联系管理员。");
        }
        return new PolicyLateSubmission(
                reason,
                formatTime(at),
                formatTime(entry.getStartTime()),
                recipient.getId().toString(),
                recipient.getName());
    }

    private void requireCompleteCommonConfigurations(PolicyDraftRequest form) {
        var configurations = new LinkedHashSet<Configuration>();
        var selected = new HashSet<Long>();
        for (var card : form.goodsForm().cards()) {
            if (!"COMMON".equals(card.cardType())) continue;
            for (var target : card.targets()) {
                configurations.add(
                        new Configuration(
                                Long.parseLong(target.spuId()), target.ram(), target.rom()));
                selected.add(Long.parseLong(target.goodsId()));
            }
        }
        // 商品已逐件核验在售和配置归属，每个配置也已限定只归一张普通卡。
        var groups = List.copyOf(configurations);
        for (int i = 0; i < groups.size(); i += 500) {
            var batch = groups.subList(i, Math.min(i + 500, groups.size()));
            if (!selected.containsAll(catalog.onSaleConfigurationGoods(batch))) {
                throw conflict(
                        "POLICY_COMMON_SCOPE_CHANGED",
                        "普通商品卡须包含所选配置的全部在售商品。请编辑卡片重新确认整组，或改用「指定适用机型」选择部分商品。");
            }
        }
    }

    private static boolean sameConfiguration(ApplicantCatalogResponse item, Target target) {
        return item.spuId().equals(target.spuId())
                && item.ram().equals(target.ram())
                && item.rom().equals(target.rom());
    }

    private static void checkEditable(PolicyApply entry, Integer version) {
        if (!PolicyDraftReader.editable(entry)) {
            throw conflict("POLICY_STATE_CONFLICT", "当前申请状态不允许保存或提交。");
        }
        checkVersion(entry, version);
    }

    private static void checkVersion(PolicyApply entry, Integer version) {
        if (version == null || version < 1) {
            throw invalid("请提供有效的记录版本。");
        }
        if (entry.getRecordVersion() != version) {
            throw versionConflict();
        }
    }

    private void writeForm(PolicyApply entry, PolicyDraftRequest form) {
        var ids = PolicyDraftReader.targetIds(form);
        var category = selectedCategory(ids, drafts.readGoods(ids));
        entry.setBrandId(category == null ? null : Long.valueOf(category.brandId()));
        entry.setSeriesId(category == null ? null : Long.valueOf(category.seriesId()));
        entry.setChannelType(form.perspective());
        entry.setPlatforms(encode(form.selectedPlatforms()));
        entry.setWriteOffType(form.verifyType());
        entry.setSceneTypes(form.sceneTypes() == null ? null : encode(form.sceneTypes()));
        entry.setIsEstimated(form.estimated());
        entry.setIsContentScene(form.contentScene());
        entry.setStartTime(PolicyFormValidation.time(form.startTime()));
        entry.setEndTime(PolicyFormValidation.time(form.endTime()));
        entry.setRemark(form.specialRemark());
        entry.setAttachmentUrls(encode(form.attachmentInfo()));
        entry.setGoodsFormJson(encode(form.goodsForm()));
    }

    private static ApplicantCatalogResponse selectedCategory(
            List<Long> ids, Map<Long, ApplicantCatalogResponse> goods) {
        if (ids.isEmpty()) return null;
        if (ids.size() != goods.size()) throw goodsChanged();
        var first = goods.get(ids.get(0));
        for (var item : goods.values()) {
            if (!first.brandId().equals(item.brandId())
                    || !first.seriesId().equals(item.seriesId())) {
                throw invalid("同一张政策只能申报同一品牌下的一个系列，请将其他系列分单提交。");
            }
        }
        return first;
    }

    private String encode(Object value) {
        try {
            return json.writeValueAsString(value);
        } catch (JsonProcessingException error) {
            throw new IllegalStateException("无法序列化政策内容", error);
        }
    }

    private static String creationCode(UserInfo owner, String key) {
        UUID token = UUID.randomUUID();
        if (key != null) {
            try {
                if (!UUID.fromString(key).toString().equals(key)) {
                    throw new IllegalArgumentException();
                }
            } catch (IllegalArgumentException error) {
                throw invalid("创建请求标识须为标准 UUID。");
            }
            // 本地用户 ID 全局唯一，重放标识只影响同一用户的建单。
            token =
                    UUID.nameUUIDFromBytes(
                            (owner.getId() + ":" + key).getBytes(StandardCharsets.UTF_8));
        }
        return token.toString().replace("-", "").toUpperCase(Locale.ROOT);
    }

    static PolicyResponse response(PolicyApply entry) {
        return response(entry, null);
    }

    private static PolicyResponse response(PolicyApply entry, String reviewStage) {
        return new PolicyResponse(
                entry.getId().toString(),
                PolicyNumber.format(entry.getId()),
                entry.getStatus(),
                entry.getRecordVersion(),
                entry.getCurrentVersion(),
                reviewStage);
    }

    private static void checkUpdated(int rows) {
        if (rows != 1) {
            throw versionConflict();
        }
    }

    private static ApiException versionConflict() {
        return conflict("POLICY_VERSION_CONFLICT", "申请已被修改，请保留输入并核对最新版本。");
    }

    private static ApiException goodsChanged() {
        return conflict("POLICY_GOODS_CHANGED", "所选商品已下架、删除或配置已变更，请重新核对选品。");
    }

    private static ApiException conflict(String code, String message) {
        return new ApiException(HttpStatus.CONFLICT, code, message);
    }
}
