package com.company.policy.service.impl;

import com.company.policy.common.api.Pagination;
import com.company.policy.common.exception.ApiException;
import com.company.policy.dto.CatalogDictionaryRequest.Type;
import com.company.policy.dto.CatalogGoodsQuery;
import com.company.policy.dto.CatalogGoodsStatusBatch;
import com.company.policy.dto.CatalogGoodsUpdate;
import com.company.policy.dto.CatalogGoodsWrite;
import com.company.policy.dto.CatalogOptionQuery;
import com.company.policy.entity.CatalogGoods;
import com.company.policy.entity.CatalogGoodsInsert;
import com.company.policy.entity.Spu;
import com.company.policy.mapper.CatalogDictionaryMapper;
import com.company.policy.mapper.CatalogGoodsMapper;
import com.company.policy.service.CatalogAccess;
import com.company.policy.service.CatalogGoodsService;
import com.company.policy.support.catalog.CatalogText;
import com.company.policy.vo.ApplicantCatalogResponse;
import com.company.policy.vo.ApplicantCatalogResponse.Options;
import com.company.policy.vo.CatalogGoodsResponse;
import com.company.policy.vo.CatalogGoodsResponse.Memory;
import com.company.policy.vo.CatalogGoodsResponse.ModelCount;
import com.company.policy.vo.CatalogGoodsResponse.SeriesCount;
import com.company.policy.vo.CatalogGoodsResponse.StatusBatchPreview;
import com.company.policy.vo.CatalogGoodsResponse.StatusBatchResult;
import com.company.policy.vo.CatalogGoodsResponse.Summary;
import com.company.policy.vo.CurrentUserResponse;
import com.company.policy.vo.PageResponse;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HexFormat;
import java.util.List;
import java.util.Locale;
import java.util.Objects;
import java.util.regex.Pattern;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;

@Service
public class CatalogGoodsServiceImpl implements CatalogGoodsService {
    private static final Pattern MEMORY = Pattern.compile("[1-9][0-9]{0,7}GB");
    private static final Pattern CAPACITY =
            Pattern.compile("([1-9][0-9]{0,7})\\s*(GB?|TB?)?", Pattern.CASE_INSENSITIVE);
    private final CatalogAccess access;
    private final CatalogGoodsMapper mapper;
    private final CatalogDictionaryMapper dictionary;

    CatalogGoodsServiceImpl(
            CatalogAccess access, CatalogGoodsMapper mapper, CatalogDictionaryMapper dictionary) {
        this.access = access;
        this.mapper = mapper;
        this.dictionary = dictionary;
    }

    @Override
    @Transactional(isolation = Isolation.READ_COMMITTED)
    public CatalogGoodsResponse create(CurrentUserResponse session, CatalogGoodsWrite request) {
        access.requirePermission(session, "catalog.manage");
        if (request.status() == null) {
            throw invalidGoods("请选择商品状态。");
        }
        try {
            var target = resolveTarget(request);
            checkDuplicate(target, null);
            var entry =
                    new CatalogGoodsInsert(
                            null,
                            null,
                            target.brand(),
                            target.series(),
                            target.spu(),
                            request.name().strip(),
                            manualPolicyName(request.policyName()),
                            target.ram(),
                            target.rom(),
                            target.color(),
                            request.status());
            checkWrite(mapper.insertGoods(entry));
            return CatalogGoodsResponse.from(mapper.find(entry.getId(), null));
        } catch (DuplicateKeyException error) {
            throw duplicate();
        }
    }

    @Override
    @Transactional(isolation = Isolation.READ_COMMITTED)
    public CatalogGoodsResponse update(
            CurrentUserResponse session, long id, CatalogGoodsUpdate request) {
        access.requirePermission(session, "catalog.manage");
        if (id < 1) {
            throw invalidGoods("商品 ID 无效。");
        }
        var product = request.product();
        try {
            // 与新增、清洗保持相同的字典及机型加锁顺序，再锁定商品。
            var target = resolveTarget(product);
            if (mapper.lockById(id) == null) {
                throw notFound();
            }
            var current = mapper.find(id, null);
            var response = CatalogGoodsResponse.from(current);
            if (!response.editVersion().equals(request.expectedVersion())) {
                throw conflict("CATALOG_GOODS_CHANGED", "该商品已被修改，请保留当前输入并重新打开商品核对。");
            }
            if (product.status() == null && current.status() != null) {
                throw invalidGoods("请选择商品状态。");
            }
            checkReferences(current, target);
            if (!target.matches(current) && current.sourceSkuId() == null) {
                checkDuplicate(target, id);
            }
            // 编辑其他字段时保留清洗落库的原名，包括首尾空格。
            String name =
                    product.name().equals(current.goodsName())
                            ? current.goodsName()
                            : product.name().strip();
            String policyName =
                    product.policyName() == null
                            ? current.policyName()
                            : manualPolicyName(product.policyName());
            if (current.sourceSkuId() != null && !Objects.equals(policyName, current.policyName()))
                throw invalidGoods("来源商品的政策名取自吉客云，请在来源资料中修正。");
            if (target.matches(current)
                    && name.equals(current.goodsName())
                    && Objects.equals(policyName, current.policyName())
                    && Objects.equals(product.status(), current.status())) {
                return response;
            }
            checkWrite(
                    mapper.updateGoods(
                            id,
                            name,
                            target.brand(),
                            target.series(),
                            target.spu(),
                            target.ram(),
                            target.rom(),
                            target.color(),
                            product.status(),
                            policyName));
            return CatalogGoodsResponse.from(mapper.find(id, null));
        } catch (DuplicateKeyException error) {
            throw duplicate();
        }
    }

    private static String manualPolicyName(String value) {
        return value == null || value.isBlank() ? null : value;
    }

    @Override
    @Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
    public StatusBatchPreview previewStatusBatch(
            CurrentUserResponse session, CatalogGoodsStatusBatch request) {
        var brands = access.requireGoodsStatusBrands(session, request.brandName(), false);
        return statusBatchPlan(request, brands, false).preview();
    }

    @Override
    @Transactional(isolation = Isolation.READ_COMMITTED)
    public StatusBatchResult updateStatusBatch(
            CurrentUserResponse session, CatalogGoodsStatusBatch request) {
        var brands = access.requireGoodsStatusBrands(session, request.brandName(), true);
        if (request.expectedVersion() == null) {
            throw invalidGoods("请先预览本次销售状态调整。");
        }
        var plan = statusBatchPlan(request, brands, true);
        if (!plan.preview().scopeVersion().equals(request.expectedVersion())) {
            throw statusBatchChanged();
        }
        // 仅写入锁定且已通过版本校验的商品。分段限制 SQL 参数量，所有更新仍在同一事务内。
        var ids = plan.changedIds();
        for (int start = 0; start < ids.size(); start += 500) {
            var chunk = ids.subList(start, Math.min(start + 500, ids.size()));
            if (mapper.updateBatchStatus(chunk, request.toStatus()) != chunk.size()) {
                throw statusBatchChanged();
            }
        }
        return new StatusBatchResult(ids.size());
    }

    private StatusBatchPlan statusBatchPlan(
            CatalogGoodsStatusBatch request, List<String> brands, boolean lockRows) {
        if (request.scopeType() == CatalogGoodsStatusBatch.ScopeType.GOODS) {
            return selectedGoodsPlan(request, brands, lockRows);
        }
        if (request.goodsIds() != null
                || request.brandName() == null
                || request.brandName().isBlank()) {
            throw invalidGoods("按范围修改时须指定品牌、系列并省略商品 ID。");
        }
        boolean byModel = request.scopeType() == CatalogGoodsStatusBatch.ScopeType.MODEL;
        if (byModel
                ? request.modelName() == null || request.modelName().isBlank()
                : request.modelName() != null) {
            throw invalidGoods("机型范围须指定完整机型名，系列范围须省略机型。");
        }
        long series;
        try {
            series = Long.parseLong(request.seriesId());
        } catch (NumberFormatException ex) {
            throw invalidGoods("系列 ID 无效。");
        }
        Long brand = statusBatchBrand(request.brandName(), series, lockRows);
        if (brand == null) {
            if (lockRows) throw statusBatchChanged();
            throw invalidGoods("所选系列不属于该品牌或已不存在。");
        }
        List<Long> models = null;
        if (byModel) {
            models = mapper.statusBatchModels(brand, series, request.modelName());
            if (models.isEmpty()) {
                if (lockRows) throw statusBatchChanged();
                throw invalidGoods("所选系列中不存在该机型。");
            }
        }
        var members =
                mapper.statusBatchMembers(brand, series, models, request.fromStatus(), lockRows);
        var excluded = statusGoodsIds(request.excludedGoodsIds());
        if (!excluded.isEmpty()) {
            var excludedSet = new java.util.HashSet<>(excluded);
            var selected = members.stream().filter(row -> !excludedSet.contains(row.id())).toList();
            if (selected.size() + excluded.size() != members.size()) {
                throw statusBatchChanged();
            }
            members = selected;
        }
        return statusBatchSnapshot(request, brand.toString(), members, excluded);
    }

    private StatusBatchPlan selectedGoodsPlan(
            CatalogGoodsStatusBatch request, List<String> brands, boolean lockRows) {
        if (request.brandName() != null
                || request.seriesId() != null
                || request.modelName() != null
                || request.fromStatus() != null
                || request.excludedGoodsIds() != null
                || request.goodsIds() == null
                || request.goodsIds().isEmpty()) {
            throw invalidGoods("指定商品时请选择商品，只提交商品 ID 和目标状态。");
        }
        var ids = statusGoodsIds(request.goodsIds());
        var members = new ArrayList<CatalogGoodsMapper.StatusBatchMember>();
        for (int start = 0; start < ids.size(); start += 500) {
            var part = ids.subList(start, Math.min(start + 500, ids.size()));
            var rows = mapper.selectedStatusMembers(part, brands, lockRows);
            if (rows.size() != part.size()) {
                throw conflict("CATALOG_GOODS_BATCH_CHANGED", "部分所选商品已不存在或超出可操作范围，请重新选择。");
            }
            members.addAll(rows);
        }
        return statusBatchSnapshot(request, "", members, List.of());
    }

    private static List<Long> statusGoodsIds(List<String> ids) {
        if (ids == null) return List.of();
        try {
            return ids.stream().map(Long::parseLong).distinct().sorted().toList();
        } catch (NumberFormatException ex) {
            throw invalidGoods("商品 ID 无效。");
        }
    }

    private StatusBatchPlan statusBatchSnapshot(
            CatalogGoodsStatusBatch request,
            String brandId,
            List<CatalogGoodsMapper.StatusBatchMember> members,
            List<Long> excluded) {
        var snapshot = new StringBuilder();
        for (var id : excluded) snapshot.append('-').append(id).append('|');
        for (var field :
                List.of(
                        request.scopeType().name(),
                        brandId,
                        Objects.toString(request.brandName(), ""),
                        Objects.toString(request.seriesId(), ""),
                        Objects.toString(request.modelName(), ""),
                        Objects.toString(request.fromStatus(), ""),
                        request.toStatus().toString())) {
            snapshot.append(field.length()).append(':').append(field);
        }
        var changedIds = new ArrayList<Long>();
        for (var member : members) {
            snapshot.append('|').append(member.id()).append(':').append(member.status());
            if (!request.toStatus().equals(member.status())) {
                changedIds.add(member.id());
            }
        }
        String version;
        try {
            var digest = MessageDigest.getInstance("SHA-256");
            version =
                    HexFormat.of()
                            .formatHex(
                                    digest.digest(
                                            snapshot.toString().getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException ex) {
            throw new IllegalStateException(ex);
        }
        return new StatusBatchPlan(
                new StatusBatchPreview(members.size(), changedIds.size(), version), changedIds);
    }

    private Long statusBatchBrand(String name, long series, boolean lockRows) {
        if (lockRows) {
            // 建档和跨范围编辑先锁目标品牌。政策提交锁商品后还要引用系列，此处无需再独占系列。
            var brand = mapper.lockBrand(name);
            if (brand == null || !name.equals(brand.name())) return null;
        }
        return mapper.statusBatchBrand(name, series);
    }

    private record StatusBatchPlan(StatusBatchPreview preview, List<Long> changedIds) {}

    private static ApiException statusBatchChanged() {
        return conflict("CATALOG_GOODS_BATCH_CHANGED", "商品范围或销售状态已变化，请重新预览。");
    }

    private Target resolveTarget(CatalogGoodsWrite request) {
        String modelName = CatalogText.normalizeModelName(request.modelName());
        if (modelName.isEmpty() || modelName.length() > 100) {
            throw invalidGoods("请核对完整机型名称。");
        }
        String ram = capacity(request.ram(), false);
        String rom = capacity(request.rom(), true);
        long brand = request.brandId();
        long series = request.seriesId();
        long color = request.colorId();
        if (dictionary.lockName(Type.brand, brand) == null) {
            throw invalidGoods("所选品牌已不存在，请重新选择。");
        }
        var model = mapper.lockModel(brand, modelName);
        if (mapper.lockSeriesBinding(brand, series) == null) {
            throw invalidGoods("所选系列不属于当前品牌或已不存在。");
        }
        if (model != null && model.seriesId() != series) {
            throw conflict("CATALOG_SERIES_CONFLICT", "同一机型已归属其他系列，请核对系列。");
        }
        if (dictionary.lockName(Type.color, color) == null) {
            throw invalidGoods("所选颜色已不存在，请重新选择。");
        }
        if (model == null) {
            checkWrite(mapper.insertModel(new Spu(brand, series, modelName)));
            model = mapper.lockModel(brand, modelName);
        }
        return new Target(brand, series, model.id(), ram, rom, color);
    }

    private void checkDuplicate(Target target, Long currentId) {
        var existing =
                mapper.lockDuplicateGoods(
                        target.spu(), target.ram(), target.rom(), target.color(), currentId);
        if (existing == null) {
            return;
        }
        throw duplicate();
    }

    private void checkReferences(CatalogGoods current, Target target) {
        if (target.brand() != current.brandId() && mapper.hasSourceMapping(current.id())) {
            throw conflict("CATALOG_GOODS_SOURCE_BOUND", "该商品已关联源商品，不能修改品牌。");
        }
        if (!target.matches(current) && mapper.hasPolicyGoodsReference(current.id())) {
            throw conflict("CATALOG_GOODS_POLICY_BOUND", "该商品已被政策引用，不能修改已引用的规格或颜色。");
        }
    }

    private record Target(long brand, long series, long spu, String ram, String rom, long color) {
        boolean matchesConfiguration(CatalogGoods current) {
            return spu == current.spuId() && ram.equals(current.ram()) && rom.equals(current.rom());
        }

        boolean matches(CatalogGoods current) {
            return matchesConfiguration(current) && color == current.colorId();
        }
    }

    @Override
    @Transactional(isolation = Isolation.READ_COMMITTED)
    public void delete(CurrentUserResponse session, long id) {
        access.requirePermission(session, "catalog.manage");
        if (id < 1) {
            throw invalidGoods("商品 ID 无效。");
        }
        if (mapper.lockById(id) == null) {
            return;
        }
        if (mapper.hasSourceMapping(id)) {
            throw conflict("CATALOG_GOODS_SOURCE_BOUND", "该商品已关联吉客云来源，无法删除。");
        }
        if (mapper.hasPolicyGoodsReference(id)) {
            throw conflict("CATALOG_GOODS_POLICY_BOUND", "该商品已被政策引用，无法删除。");
        }
        try {
            checkWrite(mapper.delete(id));
        } catch (DataIntegrityViolationException error) {
            throw conflict("CATALOG_GOODS_REFERENCED", "该商品已有其他记录引用，无法删除。");
        }
    }

    private static String capacity(String value, boolean storage) {
        var match = CAPACITY.matcher(CatalogText.normalize(value));
        String message = storage ? "请填写有效的 ROM，例如 256GB 或 1T。" : "请填写有效的 RAM，例如 12GB。";
        if (!match.matches()) {
            throw invalidGoods(message);
        }
        long gb = Long.parseLong(match.group(1));
        String unit = match.group(2);
        if (unit != null && Character.toUpperCase(unit.charAt(0)) == 'T') {
            if (!storage || gb * 1024 > 99_999_999) {
                throw invalidGoods(message);
            }
            gb *= 1024;
        }
        return gb + "GB";
    }

    private static void checkWrite(int rows) {
        if (rows != 1) {
            throw conflict("CATALOG_GOODS_CHANGED", "商品目录正在更新，请稍后重新保存。");
        }
    }

    private static ApiException duplicate() {
        return conflict("CATALOG_GOODS_DUPLICATE", "该机型的相同配置和颜色已存在。");
    }

    private static ApiException conflict(String code, String message) {
        return new ApiException(HttpStatus.CONFLICT, code, message);
    }

    private static ApiException invalidGoods(String message) {
        return new ApiException(HttpStatus.BAD_REQUEST, "CATALOG_GOODS_INVALID", message);
    }

    @Override
    @Transactional(readOnly = true)
    public PageResponse<CatalogGoodsResponse> list(
            CurrentUserResponse session, CatalogGoodsQuery query) {
        var brands = access.readableGoodsBrands(session);
        long offset = offset(query);
        var filters = filters(query);
        var keywords = keywords(filters.keyword());
        return new PageResponse<>(
                mapper.page(filters, keywords, filters.size(), offset, false, brands).stream()
                        .map(CatalogGoodsResponse::from)
                        .toList(),
                mapper.count(filters, keywords, false, brands));
    }

    @Override
    @Transactional(readOnly = true)
    public PageResponse<ApplicantCatalogResponse> onSale(
            CurrentUserResponse session, CatalogGoodsQuery query) {
        access.requireApplicant(session);
        long offset = offset(query);
        var filters =
                filters(
                        new CatalogGoodsQuery(
                                null,
                                null,
                                null,
                                query.keyword(),
                                1,
                                true,
                                query.page(),
                                query.size(),
                                query.seriesId(),
                                query.spuId(),
                                query.ram(),
                                query.rom(),
                                query.brandId(),
                                query.configurations()));
        var keywords = keywords(filters.keyword());
        return new PageResponse<>(
                mapper.page(filters, keywords, filters.size(), offset, true, null).stream()
                        .map(ApplicantCatalogResponse::from)
                        .toList(),
                mapper.count(filters, keywords, true, null));
    }

    @Override
    @Transactional(readOnly = true)
    public Options onSaleOptions(CurrentUserResponse session, CatalogOptionQuery query) {
        access.requireApplicant(session);
        if (invalidId(query.brandId()) || invalidId(query.seriesId()) || invalidId(query.spuId())) {
            throw invalid();
        }
        return switch (query.requestedLevel()) {
            case BRANDS -> new Options(mapper.onSaleBrands(query), List.of(), List.of(), List.of());
            case SERIES -> new Options(List.of(), mapper.onSaleSeries(query), List.of(), List.of());
            case MODELS -> new Options(List.of(), List.of(), mapper.onSaleModels(query), List.of());
            case CONFIGURATIONS ->
                    new Options(
                            List.of(), List.of(), List.of(), mapper.onSaleConfigurations(query));
        };
    }

    @Override
    @Transactional(readOnly = true)
    public Options subsidyOptions(CurrentUserResponse session) {
        var reader = access.requireActive(session);
        if (!access.hasPermission(reader, "subsidy.read.company"))
            access.requirePermission(session, "subsidy.read.platform");
        return Options.from(mapper.subsidyConfigurations(access.subsidyBrandNames(reader)));
    }

    private static boolean invalidId(Long id) {
        return id != null && id < 1;
    }

    private static long offset(CatalogGoodsQuery query) {
        return Pagination.offset(query.page(), query.size(), CatalogGoodsServiceImpl::invalid);
    }

    private static CatalogGoodsQuery filters(CatalogGoodsQuery query) {
        if (invalidId(query.brandId())
                || invalidId(query.seriesId())
                || invalidId(query.spuId())
                || (!query.configurations().isEmpty() && query.ram() != null)
                || query.configurations().stream()
                        .anyMatch(
                                config ->
                                        config.spuId() < 1
                                                || !MEMORY.matcher(config.ram()).matches()
                                                || !MEMORY.matcher(config.rom()).matches())
                || (query.ram() == null) != (query.rom() == null)
                || (query.ram() != null
                        && (!MEMORY.matcher(query.ram()).matches()
                                || !MEMORY.matcher(query.rom()).matches()))
                || (query.status() != null && (query.status() < 1 || query.status() > 4))) {
            throw invalid();
        }
        return new CatalogGoodsQuery(
                search(query.brandName(), 50),
                search(query.seriesName(), 64),
                search(query.modelName(), 100),
                query.keyword(),
                query.status(),
                query.ascending(),
                query.page(),
                query.size(),
                query.seriesId(),
                query.spuId(),
                query.ram(),
                query.rom(),
                query.brandId(),
                query.configurations());
    }

    private static List<String> keywords(String value) {
        var keyword = CatalogText.normalize(search(value, 128));
        return Arrays.stream(keyword.toLowerCase(Locale.ROOT).split(" "))
                .filter(term -> !term.isEmpty())
                .distinct()
                .toList();
    }

    @Override
    @Transactional(readOnly = true)
    public Summary summary(CurrentUserResponse session, boolean includeModelConfigurations) {
        var brands = access.readableGoodsBrands(session);
        var counts = mapper.seriesCounts(brands);
        return new Summary(
                counts.stream().mapToLong(CatalogGoodsMapper.SeriesCount::total).sum(),
                counts.stream().mapToLong(CatalogGoodsMapper.SeriesCount::active).sum(),
                counts.stream().mapToLong(CatalogGoodsMapper.SeriesCount::stopped).sum(),
                brands,
                counts.stream()
                        .map(
                                row ->
                                        new SeriesCount(
                                                row.brandName(),
                                                Long.toString(row.seriesId()),
                                                row.seriesName(),
                                                row.total(),
                                                row.active()))
                        .toList(),
                mapper.configurations(brands).stream()
                        .map(row -> new Memory(row.ram(), row.rom()))
                        .toList(),
                mapper.modelCounts(brands).stream()
                        .map(
                                row ->
                                        new ModelCount(
                                                Long.toString(row.seriesId()),
                                                Long.toString(row.spuId()),
                                                row.modelName(),
                                                row.total(),
                                                row.active()))
                        .toList(),
                includeModelConfigurations
                        ? mapper.modelConfigurations(brands).stream()
                                .map(
                                        c ->
                                                new CatalogGoodsResponse.ModelConfiguration(
                                                        Long.toString(c.spuId()), c.ram(), c.rom()))
                                .toList()
                        : null);
    }

    @Override
    @Transactional(readOnly = true)
    public CatalogGoodsResponse detail(CurrentUserResponse session, long id) {
        var item = mapper.find(id, access.readableGoodsBrands(session));
        if (item == null) {
            throw notFound();
        }
        return CatalogGoodsResponse.from(item);
    }

    private static ApiException notFound() {
        return new ApiException(HttpStatus.NOT_FOUND, "CATALOG_GOODS_NOT_FOUND", "未找到该标准商品。");
    }

    private static String search(String value, int limit) {
        if (value != null && value.length() > limit) {
            throw invalid();
        }
        return value == null || value.isBlank() ? null : value.strip();
    }

    private static ApiException invalid() {
        return new ApiException(HttpStatus.BAD_REQUEST, "CATALOG_INVALID_FILTER", "商品查询参数无效。");
    }
}
