package com.company.policy.service.impl;

import static com.company.policy.support.catalog.CatalogText.normalize;

import com.company.policy.common.api.Pagination;
import com.company.policy.common.config.JackyunProperties;
import com.company.policy.common.exception.ApiException;
import com.company.policy.dto.CatalogCleaningRequest.Decision;
import com.company.policy.dto.CatalogCleaningRequest.Review;
import com.company.policy.dto.CatalogCleaningRequest.Start;
import com.company.policy.dto.CatalogCleaningRequest.Target;
import com.company.policy.dto.JackyunGoodsQuery;
import com.company.policy.entity.CatalogCleaningJob;
import com.company.policy.entity.SourceGoodsItem;
import com.company.policy.entity.UserInfo;
import com.company.policy.mapper.CatalogCleaningMapper;
import com.company.policy.service.CatalogAccess;
import com.company.policy.service.CatalogCleaningResultWriter;
import com.company.policy.service.CatalogCleaningService;
import com.company.policy.support.catalog.CatalogCleaningRule;
import com.company.policy.vo.CatalogCleaningResponse.Candidate;
import com.company.policy.vo.CatalogCleaningResponse.Detail;
import com.company.policy.vo.CatalogCleaningResponse.Job;
import com.company.policy.vo.CatalogCleaningResponse.Preview;
import com.company.policy.vo.CatalogCleaningResponse.Result;
import com.company.policy.vo.CatalogCleaningResponse.Results;
import com.company.policy.vo.CatalogCleaningResponse.Status;
import com.company.policy.vo.CurrentUserResponse;
import com.company.policy.vo.PageResponse;
import java.time.LocalDate;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

@Service
public class CatalogCleaningServiceImpl implements CatalogCleaningService {
    private static final Set<String> TABS =
            Set.of("PENDING", "PASSED", "REVIEW_REQUIRED", "ERROR", "EXCLUDED");
    private final CatalogCleaningMapper mapper;
    private final CatalogAccess access;
    private final CatalogCleaningResultWriter writer;
    private final JackyunProperties config;
    private final TransactionTemplate tx;

    CatalogCleaningServiceImpl(
            CatalogCleaningMapper mapper,
            CatalogAccess access,
            CatalogCleaningResultWriter writer,
            JackyunProperties config,
            PlatformTransactionManager manager) {
        this.mapper = mapper;
        this.access = access;
        this.writer = writer;
        this.config = config;
        this.tx = new TransactionTemplate(manager);
        this.tx.setTimeout(20);
    }

    @Override
    public PageResponse<Job> jobs(CurrentUserResponse session, int page, int size) {
        var user = access.requirePermission(session, "catalog.clean");
        long offset = offset(page, size);
        return tx.execute(
                ignored -> {
                    String account = config.getSourceKey();
                    var brands = access.sourceBrandNames(user, null);
                    var jobs = mapper.jobs(account, brands, size, offset);
                    Map<Long, Map<String, Long>> counts = new HashMap<>();
                    if (!jobs.isEmpty()) {
                        mapper.jobCounts(jobs.stream().map(CatalogCleaningJob::getId).toList())
                                .forEach(
                                        row ->
                                                counts.computeIfAbsent(
                                                                row.jobId(), key -> new HashMap<>())
                                                        .put(row.status(), row.total()));
                    }
                    return new PageResponse<>(
                            jobs.stream()
                                    .map(
                                            job ->
                                                    snapshot(
                                                            job,
                                                            counts.getOrDefault(
                                                                    job.getId(), Map.of())))
                                    .toList(),
                            mapper.countJobs(account, brands));
                });
    }

    @Override
    public Job job(CurrentUserResponse session, long id) {
        var user = access.requirePermission(session, "catalog.clean");
        return tx.execute(ignored -> snapshot(requireJob(id, access.sourceBrandNames(user, null))));
    }

    @Override
    public Job active(CurrentUserResponse session) {
        var user = access.requirePermission(session, "catalog.clean");
        return tx.execute(
                ignored -> {
                    var job = mapper.active(config.getSourceKey());
                    return job == null
                                    || !access.sourceBrandNames(user, null)
                                            .contains(job.getBrandName())
                            ? null
                            : snapshot(job);
                });
    }

    @Override
    public Job start(CurrentUserResponse session, Start request) {
        var admin = access.requirePermission(session, "catalog.clean");
        validateBrand(request.brandName());
        var desired = newJob(admin, request.brandName(), request.requestKey());
        desired.setCreatedDate(request.createdDate());
        desired.setIncludeReviews(request.includeReviews());
        return create(
                admin,
                desired,
                () -> {
                    long count =
                            mapper.insertMembers(
                                    desired.getId(),
                                    desired.getSourceKey(),
                                    desired.getBrandName(),
                                    desired.getCreatedDate(),
                                    false,
                                    desired.isIncludeReviews(),
                                    null);
                    if (count != request.expectedTotal()) {
                        throw conflict("CATALOG_CLEAN_SCOPE_CHANGED", "符合条件的商品数量已变化，请刷新预览后重新确认。");
                    }
                });
    }

    private Job create(UserInfo user, CatalogCleaningJob desired, Runnable selectMembers) {
        try {
            return tx.execute(
                    ignored -> {
                        var brands = access.sourceBrandNames(user, desired.getBrandName());
                        Job existing = existingJob(desired);
                        if (existing != null) {
                            return existing;
                        }
                        checked(mapper.insertJob(desired));
                        selectMembers.run();
                        return snapshot(requireJob(desired.getId(), brands));
                    });
        } catch (DuplicateKeyException concurrent) {
            // 唯一键保证同一请求只创建一次，同账套只运行一个清洗任务。
            Job existing =
                    tx.execute(
                            ignored -> {
                                access.sourceBrandNames(user, desired.getBrandName());
                                return existingJob(desired);
                            });
            if (existing != null) {
                return existing;
            }
            throw conflict("CATALOG_CLEAN_ACTIVE", "清洗任务已变化，请查看清洗记录后再试。");
        }
    }

    private Job existingJob(CatalogCleaningJob desired) {
        String account = desired.getSourceKey();
        var requested = mapper.requested(account, desired.getRequestKey());
        if (requested != null) {
            if (!sameScope(requested, desired)) {
                throw conflict("CATALOG_CLEAN_REQUEST_CONFLICT", "该请求标识已用于其他清洗范围。");
            }
            return snapshot(requested);
        }
        var active = mapper.active(account);
        if (active == null) {
            return null;
        }
        if (sameScope(active, desired)) {
            return snapshot(active);
        }
        throw conflict("CATALOG_CLEAN_ACTIVE", "当前账套已有清洗任务在运行，请稍后再试。");
    }

    private static boolean sameScope(CatalogCleaningJob a, CatalogCleaningJob b) {
        return a.getBrandName().equals(b.getBrandName())
                && Objects.equals(a.getCreatedDate(), b.getCreatedDate())
                && Objects.equals(a.getTargetSourceId(), b.getTargetSourceId())
                && a.isIncludeReviews() == b.isIncludeReviews();
    }

    private CatalogCleaningJob newJob(UserInfo admin, String brand, String requestKey) {
        var job = new CatalogCleaningJob();
        job.setSourceKey(config.getSourceKey());
        job.setBrandName(brand);
        job.setRequesterId(admin.getId());
        job.setRequesterName(admin.getName());
        job.setRequestKey(requestKey);
        return job;
    }

    @Override
    public Preview preview(
            CurrentUserResponse session,
            String brand,
            LocalDate createdDate,
            boolean includeReviews,
            String keyword,
            int page,
            int size) {
        var user = access.requirePermission(session, "catalog.clean");
        validateBrand(brand);
        String search = keyword(keyword);
        long offset = offset(page, size);
        return tx.execute(
                ignored -> {
                    String account = config.getSourceKey();
                    var brands = access.sourceBrandNames(user, brand);
                    var items =
                            mapper
                                    .results(
                                            account,
                                            brands,
                                            createdDate,
                                            false,
                                            search,
                                            null,
                                            size,
                                            offset)
                                    .stream()
                                    .map(this::sourceResult)
                                    .toList();
                    long count =
                            mapper.counts(account, brands, createdDate, false, search).stream()
                                    .mapToLong(CatalogCleaningMapper.Count::total)
                                    .sum();
                    long eligible =
                            mapper.eligibleCount(
                                    account, brand, createdDate, false, includeReviews, null);
                    return new Preview(items, count, eligible);
                });
    }

    @Override
    public Results results(
            CurrentUserResponse session,
            String brand,
            LocalDate createdDate,
            boolean unknownDate,
            String status,
            String keyword,
            int page,
            int size) {
        var user = access.requirePermission(session, "catalog.clean");
        if (brand != null) {
            validateBrand(brand);
        }
        if ((unknownDate && createdDate != null) || (status != null && !TABS.contains(status))) {
            throw invalid("建档日期或处理状态无效。");
        }
        long offset = offset(page, size);
        String search = keyword(keyword);
        return tx.execute(
                ignored -> {
                    String account = config.getSourceKey();
                    var brands = access.sourceBrandNames(user, brand);
                    var items =
                            mapper
                                    .results(
                                            account,
                                            brands,
                                            createdDate,
                                            unknownDate,
                                            search,
                                            status,
                                            size,
                                            offset)
                                    .stream()
                                    .map(this::sourceResult)
                                    .toList();
                    var counts = emptyCounts();
                    mapper.counts(account, brands, createdDate, unknownDate, search)
                            .forEach(row -> counts.put(row.status(), row.total()));
                    long all = counts.values().stream().mapToLong(Long::longValue).sum();
                    counts.put("PENDING", counts.get("PENDING") + counts.get("PROCESSING"));
                    counts.put("PASSED", counts.get("AUTO_PASSED") + counts.get("MANUAL_PASSED"));
                    counts.put("ALL", all);
                    return new Results(items, counts.get(status == null ? "ALL" : status), counts);
                });
    }

    private static void validateBrand(String brand) {
        if (brand == null || !JackyunGoodsQuery.SUPPORTED_BRANDS.contains(brand)) {
            throw invalid("请选择有效的商品品牌。");
        }
    }

    private static String keyword(String value) {
        if (value != null && value.length() > 128) {
            throw invalid("关键词最多 128 个字符。");
        }
        return value == null || value.isBlank() ? null : value.strip();
    }

    @Override
    public Detail detail(CurrentUserResponse session, long id) {
        var user = access.requirePermission(session, "catalog.clean");
        return toDetail(requireSource(id, false, access.sourceBrandNames(user, null)));
    }

    @Override
    public Detail review(CurrentUserResponse session, long id, Review request) {
        UserInfo admin = access.requirePermission(session, "catalog.clean");
        if ((request.decision() == Decision.APPROVE) != (request.target() != null)) {
            throw invalid("审核通过须提供完整的系列、型号、配置和颜色，审核不通过时无需提交规格。");
        }
        return tx.execute(
                ignored -> {
                    var brands = access.sourceBrandNames(admin, null);
                    var source = requireSource(id, true, brands);
                    checkSource(source, request.recordVersion(), Status.REVIEW_REQUIRED);
                    if (source.getCleanJobId() == null) {
                        throw conflict("CATALOG_SOURCE_CHANGED", "该商品尚无可审核的结果。");
                    }
                    var job = requireJob(source.getCleanJobId(), brands);
                    var candidate = currentCandidate(source);
                    if (candidate == null)
                        throw conflict("CATALOG_SOURCE_CHANGED", "本次清洗候选缺失，请重新清洗后审核。");
                    var reason = request.decision() == Decision.APPROVE ? "审核通过" : "审核不通过";
                    if (request.decision() == Decision.EXCLUDE) {
                        writer.persist(
                                job,
                                source,
                                candidate,
                                Status.EXCLUDED,
                                CatalogCleaningResultWriter.Mapping.EXCLUDED,
                                admin,
                                reason);
                    } else {
                        if (CatalogCleaningRule.EXCLUSION.equals(candidate.code())
                                || CatalogCleaningRule.DIRECT_EXCLUSION.equals(candidate.code())) {
                            throw conflict("CATALOG_CLEAN_RULE_EXCLUSION", "该商品命中政策排除规则。");
                        }
                        candidate = confirmTarget(request.target(), candidate);
                        var mapping = writer.resolve(source, candidate, "MANUAL");
                        writer.persist(
                                job,
                                source,
                                candidate,
                                Status.MANUAL_PASSED,
                                mapping,
                                admin,
                                reason);
                    }
                    return toDetail(requireSource(id, false, brands));
                });
    }

    private static Candidate confirmTarget(Target target, Candidate candidate) {
        if (CatalogCleaningRule.CORRECT_SOURCE.equals(candidate.suggestedAction())) {
            throw invalid(candidate.explanation());
        }
        var memory = CatalogCleaningRule.memory(normalize(target.spec()));
        if (!target.seriesName().equals(candidate.seriesName())
                || !normalize(target.modelName()).equals(normalize(candidate.modelName()))
                || memory == null
                || candidate.spec() == null
                || !memory.equals(CatalogCleaningRule.memory(candidate.spec()))) {
            throw invalid("审核的系列、机型和配置须与当前来源归类一致，请重新核对。");
        }
        String color = normalize(target.colorName());
        if (color.isBlank() || color.length() > 64 || color.matches(".*[/、|].*")) {
            throw invalid("请确认一个有效的颜色。");
        }
        return CatalogCleaningRule.confirmColor(color, candidate);
    }

    @Override
    public Job retrySource(CurrentUserResponse session, long id, int version, String requestKey) {
        var admin = access.requirePermission(session, "catalog.clean");
        var initial = requireSource(id, false, access.sourceBrandNames(admin, null));
        var desired = newJob(admin, initial.getBrandName(), requestKey);
        desired.setTargetSourceId(id);
        return create(
                admin,
                desired,
                () -> {
                    var source = requireSource(id, true, List.of(desired.getBrandName()));
                    checkSource(source, version, Status.ERROR);
                    String importStatus = mapper.importStatus(source.getLastSeenJobId());
                    if (!"SUCCEEDED".equals(importStatus)) {
                        throw conflict("CATALOG_SOURCE_CHANGED", "该商品最近一次导入尚未成功，请核对后重试。");
                    }
                    checked(mapper.insertMember(desired.getId(), source));
                });
    }

    private Job snapshot(CatalogCleaningJob job) {
        var counts = new HashMap<String, Long>();
        mapper.jobCounts(List.of(job.getId()))
                .forEach(row -> counts.put(row.status(), row.total()));
        return snapshot(job, counts);
    }

    private static Job snapshot(CatalogCleaningJob job, Map<String, Long> counts) {
        long total = counts.values().stream().mapToLong(Long::longValue).sum();
        long processed = total - counts.getOrDefault("PENDING", 0L);
        int progress = total == 0 ? 0 : (int) (processed * 100 / total);
        return new Job(
                id(job.getId()),
                job.getBrandName(),
                job.getCreatedDate(),
                job.isIncludeReviews(),
                id(job.getTargetSourceId()),
                job.getStatus(),
                job.getRequesterName(),
                job.getCreatedAt(),
                total,
                processed,
                progress,
                counts);
    }

    private static Map<String, Long> emptyCounts() {
        Map<String, Long> counts = new LinkedHashMap<>();
        for (Status status : Status.values()) {
            counts.put(status.name(), 0L);
        }
        return counts;
    }

    private CatalogCleaningJob requireJob(long id, List<String> brands) {
        var job = mapper.job(config.getSourceKey(), id);
        if (job == null || !brands.contains(job.getBrandName())) {
            throw new ApiException(
                    HttpStatus.NOT_FOUND, "CATALOG_CLEAN_JOB_NOT_FOUND", "未找到该清洗任务。");
        }
        return job;
    }

    private SourceGoodsItem requireSource(long id, boolean lock, List<String> brands) {
        var source =
                lock
                        ? mapper.lockSource(config.getSourceKey(), id)
                        : mapper.source(config.getSourceKey(), id, null);
        if (source == null || !brands.contains(source.getBrandName())) {
            throw new ApiException(HttpStatus.NOT_FOUND, "CATALOG_SOURCE_NOT_FOUND", "未找到该来源商品。");
        }
        return source;
    }

    private static void checkSource(SourceGoodsItem source, int version, Status expected) {
        if (version != source.getRecordVersion()
                || !expected.name().equals(source.getCleanStatus())) {
            throw conflict("CATALOG_SOURCE_CHANGED", "商品处理结果已变化，请刷新后操作。");
        }
    }

    private Detail toDetail(SourceGoodsItem source) {
        var candidate = currentCandidate(source);
        return new Detail(
                result(source, candidate),
                source.original(),
                candidate,
                source.getMappingStatus(),
                id(source.getCatalogBrandId()),
                id(source.getGoodsId()),
                id(source.getReviewedBy()),
                source.getReviewedAt(),
                source.getReviewReason());
    }

    private Result sourceResult(SourceGoodsItem source) {
        return result(source, currentCandidate(source));
    }

    private Candidate currentCandidate(SourceGoodsItem source) {
        var stored = writer.readCandidate(source);
        if (stored == null || !Status.REVIEW_REQUIRED.name().equals(source.getCleanStatus())) {
            return stored;
        }
        // 历史待审也按现行规则复核；建档时发现的目录冲突仍须展示给审核人。
        var parsed = CatalogCleaningRule.parse(source);
        if (CatalogCleaningResultWriter.SERIES_CONFLICT.equals(stored.code())
                && (parsed.code() == null || "REVIEW".equals(parsed.suggestedAction()))) {
            return CatalogCleaningRule.issue(
                    parsed,
                    stored.code(),
                    stored.explanation(),
                    CatalogCleaningRule.CORRECT_SOURCE);
        }
        if (parsed.code() == null
                && stored.code() != null
                && stored.code().startsWith("CATALOG_")) {
            return CatalogCleaningRule.issue(parsed, stored.code(), stored.explanation(), "REVIEW");
        }
        return parsed;
    }

    private static Result result(SourceGoodsItem source, Candidate candidate) {
        return new Result(
                id(source.getId()),
                source.getBrandName(),
                source.getGoodsName(),
                source.getGoodsNo(),
                source.getSkuName(),
                source.getCreatedDate(),
                source.getCleanStatus(),
                source.getRecordVersion(),
                candidate == null ? null : candidate.seriesName(),
                candidate == null ? null : candidate.modelName(),
                candidate == null ? null : candidate.spec(),
                candidate == null ? null : candidate.colorName(),
                candidate == null ? List.of() : candidate.colorCandidates(),
                candidate == null ? null : candidate.explanation(),
                candidate == null ? null : candidate.code(),
                candidate == null ? null : candidate.suggestedAction(),
                source.getCleanedAt());
    }

    private static long offset(int page, int size) {
        return Pagination.offset(page, size, () -> invalid("分页页码从 1 开始，每页支持 1 至 100 条。"));
    }

    private static String id(Long id) {
        return id == null ? null : id.toString();
    }

    private static void checked(int count) {
        if (count != 1) {
            throw conflict("CATALOG_SOURCE_CHANGED", "清洗记录已变化，请刷新后重试。");
        }
    }

    private static ApiException conflict(String code, String reason) {
        return new ApiException(HttpStatus.CONFLICT, code, reason);
    }

    private static ApiException invalid(String reason) {
        return new ApiException(HttpStatus.BAD_REQUEST, "CATALOG_CLEAN_INVALID_REQUEST", reason);
    }
}
