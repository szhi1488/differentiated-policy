<script setup>
import { computed, onScopeDispose, ref, reactive, watch } from 'vue'
import {
  previewCatalogGoodsStatus,
  updateCatalogGoodsStatus,
  readCatalogGoods,
} from '../../../api/catalog'
import { toProduct } from '../../../composables/useCatalogCenter'
import { useLatestQuery } from '../../../composables/useLatestQuery'
import { CATALOG_SALES_STATES as statuses } from '../../../constants/catalog'
import CatalogStatusGoodsPicker from './CatalogStatusGoodsPicker.vue'

const props = defineProps({
  initialSelection: { type: Array, default: () => [] },
  brands: { type: Array, required: true },
  summary: { type: Object, required: true },
  initialFilters: { type: Object, required: true },
  checkingScope: Boolean,
  scopeError: { type: String, default: '' },
})
const emit = defineEmits(['close', 'saved', 'refresh-scope'])
const filtersOpen = ref(true)
const chosen = ref(props.initialSelection.filter((row) => props.brands.includes(row.brand)))
const excluded = ref(new Set())
const initialSeries = props.summary.series?.find(
  (s) => props.brands.includes(s.brandName) && s.seriesId === props.initialFilters.series,
)
const initialModel = props.summary.models?.find(
  (m) => m.seriesId === initialSeries?.seriesId && m.spuId === props.initialFilters.model,
)
const form = reactive({
  brandName:
    initialSeries?.brandName ||
    (props.brands.includes(props.initialFilters.brand) ? props.initialFilters.brand : '') ||
    (props.brands.length === 1 ? props.brands[0] : ''),
  seriesId: initialSeries?.seriesId || '',
  modelName: initialModel?.modelName || '',
  fromStatus:
    statuses[props.initialFilters.status]?.code ??
    (chosen.value.length ? '' : statuses.pending.code),
  toStatus: statuses.active.code,
})
const keyword = ref(props.initialFilters.keyword || '')
const input = ref(keyword.value)
const whole = ref(Boolean(initialSeries) && !keyword.value && !props.initialSelection.length)
const onlySelected = ref(false),
  page = ref(1)
const pageSize = 10
const submitting = ref(false),
  saveError = ref('')
const write = new AbortController()
onScopeDispose(() => write.abort())
const { data: preview, loading, error: previewError, run, clear } = useLatestQuery()
const {
  data: list,
  loading: listLoading,
  error: listError,
  run: readPage,
  clear: clearPage,
} = useLatestQuery()
const {
  data: allRows,
  loading: gathering,
  error: gatherError,
  run: readAll,
  clear: cancelGather,
} = useLatestQuery()
const seriesOptions = computed(
  () => props.summary.series?.filter((s) => s.brandName === form.brandName) ?? [],
)
const modelOptions = computed(
  () => props.summary.models?.filter((m) => m.seriesId === form.seriesId) ?? [],
)
const model = computed(() => modelOptions.value.find((m) => m.modelName === form.modelName))
const canGroup = computed(
  () =>
    !keyword.value &&
    props.brands.includes(form.brandName) &&
    seriesOptions.value.some((s) => s.seriesId === form.seriesId) &&
    (!form.modelName || Boolean(model.value)),
)
const filters = computed(() => ({
  brandName: form.brandName,
  seriesId: form.seriesId,
  spuId: model.value?.spuId,
  status: form.fromStatus,
  keyword: keyword.value,
}))
const chosenIds = computed(() => new Set(chosen.value.map((row) => row.id)))
const ready = computed(() => !props.checkingScope && !props.scopeError && props.brands.length > 0)
const locked = computed(() => submitting.value || !ready.value || gathering.value)
const total = computed(() => (onlySelected.value ? chosen.value.length : (list.value?.total ?? 0)))
const pages = computed(() => Math.max(1, Math.ceil(total.value / pageSize)))
const rows = computed(() =>
  onlySelected.value
    ? chosen.value.slice((page.value - 1) * pageSize, page.value * pageSize)
    : (list.value?.items ?? []),
)
const selectedCount = computed(() =>
  whole.value
    ? Math.max(0, preview.value?.matchedCount ?? (list.value?.total ?? 0) - excluded.value.size)
    : chosen.value.length,
)
const isChecked = (id) => (whole.value ? !excluded.value.has(id) : chosenIds.value.has(id))
const pageChecked = computed(
  () => rows.value.length > 0 && rows.value.every((row) => isChecked(row.id)),
)
const scope = computed(() =>
  whole.value
    ? {
        scopeType: form.modelName ? 'MODEL' : 'SERIES',
        brandName: form.brandName,
        seriesId: form.seriesId,
        ...(form.modelName ? { modelName: form.modelName } : {}),
        fromStatus: form.fromStatus || null,
        toStatus: form.toStatus,
        ...(excluded.value.size ? { excludedGoodsIds: [...excluded.value] } : {}),
      }
    : { scopeType: 'GOODS', goodsIds: chosen.value.map((row) => row.id), toStatus: form.toStatus },
)
const canRequestConfirmation = computed(
  () =>
    !locked.value &&
    !loading.value &&
    !listLoading.value &&
    !listError.value &&
    input.value.trim() === keyword.value &&
    (whole.value
      ? canGroup.value
      : chosen.value.length > 0 && chosen.value.every((row) => props.brands.includes(row.brand))),
)
const confirmationOpen = computed(
  () => preview.value?.changeCount > 0 && Boolean(preview.value.scopeVersion),
)
const targetLabel = computed(
  () => Object.values(statuses).find((s) => s.code === form.toStatus)?.label,
)

watch(
  scope,
  () => {
    clear()
    saveError.value = ''
  },
  { flush: 'sync' },
)
watch(
  [filters, onlySelected],
  () => {
    page.value = 1
    cancelGather()
    clear()
  },
  { flush: 'sync' },
)
watch(
  () => form.fromStatus,
  () => {
    excluded.value = new Set()
    onlySelected.value = false
  },
)
watch([filters, page, onlySelected, () => JSON.stringify(props.brands)], load, { immediate: true })
watch(
  () => props.brands,
  (names) => {
    if (props.scopeError || props.checkingScope) {
      return
    }
    chosen.value = chosen.value.filter((row) => names.includes(row.brand))
    if (!names.includes(form.brandName)) {
      changeBrand(names.length === 1 ? names[0] : '')
    }
  },
)
async function load() {
  if (!props.brands.length || onlySelected.value) {
    clearPage()
    return
  }
  await readPage(async (signal) => {
    const result = await readCatalogGoods(
      { ...filters.value, page: page.value, size: pageSize },
      signal,
    )
    return { total: result.total, items: result.items.map(toProduct) }
  })
  if (listError.value?.status === 403) {
    emit('refresh-scope')
  }
}
function resetGroup() {
  whole.value = false
  excluded.value = new Set()
  onlySelected.value = false
}
function changeBrand(name) {
  form.brandName = name || ''
  changeSeries('')
}
function changeSeries(id) {
  resetGroup()
  form.seriesId = id || ''
  form.modelName = ''
}
function changeModel(name) {
  resetGroup()
  form.modelName = name || ''
}
function search() {
  if (input.value.trim() !== keyword.value) {
    resetGroup()
    keyword.value = input.value.trim()
  }
  onlySelected.value = false
  page.value = 1
}
function toggleRows(items, on) {
  if (whole.value) {
    const next = new Set(excluded.value)
    for (const row of items) {
      if (on) {
        next.delete(row.id)
      } else {
        next.add(row.id)
      }
    }
    excluded.value = next
  } else {
    const next = new Map(chosen.value.map((row) => [row.id, row]))
    for (const row of items) {
      if (on) {
        next.set(row.id, row)
      } else {
        next.delete(row.id)
      }
    }
    chosen.value = [...next.values()]
    if (onlySelected.value && page.value > pages.value) {
      page.value = pages.value
    }
  }
}
function clearSelection() {
  resetGroup()
  chosen.value = []
  saveError.value = ''
}
async function selectMatches() {
  if (canGroup.value) {
    clearSelection()
    whole.value = true
    return
  }
  const query = { ...filters.value }
  await readAll(async (signal) => {
    const found = new Map()
    let expected
    for (let number = 1; ; number++) {
      const part = await readCatalogGoods({ ...query, page: number, size: 100 }, signal)
      expected ??= part.total
      if (part.total !== expected || (!part.items.length && found.size < expected)) {
        throw new Error('商品列表已变化，请重新筛选。')
      }
      for (const item of part.items) {
        found.set(item.id, toProduct(item))
      }
      if (number * 100 >= expected) {
        break
      }
    }
    if (found.size !== expected) {
      throw new Error('商品列表已变化，请重新筛选。')
    }
    return [...found.values()]
  })
  if (allRows.value) {
    toggleRows(allRows.value, true)
  }
  if (gatherError.value?.status === 403) {
    emit('refresh-scope')
  }
}
function statusErrorMessage(error) {
  return error?.code === 'CATALOG_GOODS_BATCH_CHANGED'
    ? '所选商品范围或销售状态已变化，请核对选择后再次点击「确认修改」。'
    : error?.message
}
async function requestConfirmation() {
  if (!canRequestConfirmation.value || confirmationOpen.value) {
    return
  }
  saveError.value = ''
  await run((signal) => previewCatalogGoodsStatus(scope.value, signal))
  if (previewError.value?.status === 403) {
    emit('refresh-scope')
  }
}
async function submit() {
  if (!canRequestConfirmation.value || !confirmationOpen.value) {
    return
  }
  submitting.value = true
  saveError.value = ''
  try {
    const result = await updateCatalogGoodsStatus(
      scope.value,
      preview.value.scopeVersion,
      write.signal,
    )
    if (!write.signal.aborted) {
      emit('saved', result.changedCount)
    }
  } catch (error) {
    if (write.signal.aborted) {
      return
    }
    clear()
    if (['network', 'timeout', 'parse'].includes(error.kind)) {
      saveError.value = '暂时无法确认修改结果，请重新核对商品状态。'
    } else {
      saveError.value = statusErrorMessage(error)
      if (error.status === 403 || (error.code === 'CATALOG_GOODS_BATCH_CHANGED' && !whole.value)) {
        emit('refresh-scope')
      }
    }
  } finally {
    submitting.value = false
  }
}
</script>

<template>
  <el-dialog
    :model-value="true"
    title="批量改状态"
    width="min(1120px, calc(100vw - 24px))"
    class="catalog-batch-status"
    :show-close="!submitting"
    :close-on-click-modal="false"
    :close-on-press-escape="!submitting"
    @update:model-value="(open) => !open && !submitting && emit('close')"
  >
    <section class="batch-filter-panel">
      <button
        type="button"
        class="batch-filter-toggle"
        aria-controls="catalog-batch-filters"
        :aria-expanded="filtersOpen"
        @click="filtersOpen = !filtersOpen"
      >
        <strong>筛选与目标状态</strong>
        <span v-if="!filtersOpen" class="batch-target-summary">目标状态 · {{ targetLabel }}</span>
        <span class="batch-filter-toggle-action">{{ filtersOpen ? '收起' : '展开' }}</span>
      </button>
      <el-form
        v-show="filtersOpen"
        id="catalog-batch-filters"
        label-position="top"
        class="batch-filters"
        :disabled="submitting"
        @submit.prevent="search"
      >
        <el-form-item label="品牌">
          <el-select
            :model-value="form.brandName"
            aria-label="批量品牌"
            placeholder="全部品牌"
            filterable
            :clearable="brands.length > 1"
            :disabled="brands.length === 1"
            @update:model-value="changeBrand"
          >
            <el-option v-for="name in brands" :key="name" :label="name" :value="name" />
          </el-select>
        </el-form-item>
        <el-form-item label="系列">
          <el-select
            :model-value="form.seriesId"
            aria-label="批量系列"
            placeholder="全部系列"
            filterable
            clearable
            :disabled="!form.brandName"
            @update:model-value="changeSeries"
          >
            <el-option
              v-for="s in seriesOptions"
              :key="s.seriesId"
              :label="s.seriesName"
              :value="s.seriesId"
            />
          </el-select>
        </el-form-item>
        <el-form-item label="机型" class="batch-model-field">
          <el-select
            :model-value="form.modelName"
            aria-label="批量机型"
            placeholder="全部机型"
            filterable
            clearable
            :disabled="!form.seriesId"
            @update:model-value="changeModel"
          >
            <el-option
              v-for="m in modelOptions"
              :key="m.spuId"
              :label="m.modelName"
              :value="m.modelName"
            />
          </el-select>
        </el-form-item>
        <el-form-item label="当前状态">
          <el-select
            v-model="form.fromStatus"
            aria-label="批量当前状态"
            :empty-values="[null, undefined]"
          >
            <el-option label="全部状态" value="" />
            <el-option v-for="s in statuses" :key="s.code" :label="s.label" :value="s.code" />
          </el-select>
        </el-form-item>
        <el-form-item label="目标状态">
          <el-select v-model="form.toStatus" aria-label="批量目标状态">
            <el-option v-for="s in statuses" :key="s.code" :label="s.label" :value="s.code" />
          </el-select>
        </el-form-item>
        <div class="batch-search">
          <el-input
            v-model="input"
            clearable
            maxlength="128"
            placeholder="搜索商品名、机型、货号或 SKU"
            aria-label="搜索指定商品"
            @keyup.enter.prevent="search"
            @clear="search"
          />
          <el-button @click="search">搜索</el-button>
        </div>
      </el-form>
    </section>
    <section class="batch-results" aria-label="筛选与选择商品">
      <div class="batch-table-actions">
        <div class="batch-selection-label" aria-live="polite">
          <strong>已选 {{ selectedCount }} 件</strong>
          <span v-if="whole">
            {{ form.modelName ? '整个机型' : '整个系列'
            }}{{ excluded.size ? ' · 已剔除 ' + excluded.size + ' 件' : '' }}
          </span>
        </div>
        <div class="batch-actions">
          <el-button
            v-if="!onlySelected"
            link
            type="primary"
            :disabled="locked || listLoading || !rows.length"
            @click="toggleRows(rows, !pageChecked)"
          >
            {{ pageChecked ? '取消本页全选' : '全选本页' }}
          </el-button>
          <el-button
            v-if="!onlySelected"
            link
            type="primary"
            :disabled="
              locked || whole || input.trim() !== keyword || (!canGroup && !total) || listLoading
            "
            :loading="gathering"
            @click="selectMatches"
          >
            {{ canGroup ? (form.modelName ? '选整个机型' : '选整个系列') : '加入全部匹配' }}
          </el-button>
          <el-button
            v-if="!whole"
            link
            type="primary"
            :disabled="locked || (!chosen.length && !onlySelected)"
            @click="onlySelected = !onlySelected"
          >
            {{ onlySelected ? '返回商品列表' : '查看已选' }}
          </el-button>
          <el-button link :disabled="locked || (!chosen.length && !whole)" @click="clearSelection">
            清除选择
          </el-button>
        </div>
      </div>
      <CatalogStatusGoodsPicker
        :rows="rows"
        :checked="isChecked"
        :disabled="locked"
        :loading="!onlySelected && listLoading"
        :error="onlySelected ? null : listError"
        :only-selected="onlySelected"
        @toggle="(row, on) => toggleRows([row], on)"
        @retry="load"
      />
      <div class="batch-table-footer">
        <span>{{ onlySelected ? '已选商品' : '筛选结果' }} {{ total }} 件</span>
        <div>
          <el-button size="small" :disabled="locked || page <= 1" @click="page--">上一页</el-button>
          <span>{{ page }} / {{ pages }}</span>
          <el-button size="small" :disabled="locked || page >= pages" @click="page++">
            下一页
          </el-button>
        </div>
      </div>
    </section>
    <el-alert v-if="scopeError" type="error" :title="scopeError" :closable="false">
      <el-button link @click="emit('refresh-scope')">重新读取品牌范围</el-button>
    </el-alert>
    <el-alert
      v-else-if="saveError || previewError || gatherError"
      type="error"
      :title="saveError || statusErrorMessage(previewError) || gatherError?.message"
      :closable="false"
    />
    <el-alert
      v-else-if="preview?.changeCount === 0"
      type="info"
      :title="
        preview.matchedCount
          ? '所选商品均已处于目标状态，无需修改。'
          : '当前范围内没有可修改的商品。'
      "
      :closable="false"
    />
    <template #footer>
      <el-button :disabled="submitting" @click="emit('close')">取消</el-button>
      <el-button
        type="primary"
        :disabled="!canRequestConfirmation || confirmationOpen"
        :loading="loading"
        @click="requestConfirmation"
      >
        确认修改
      </el-button>
    </template>
  </el-dialog>
  <el-dialog
    v-if="confirmationOpen"
    :model-value="true"
    append-to-body
    title="确认修改商品状态"
    width="min(420px, calc(100vw - 32px))"
    class="catalog-status-confirmation"
    :show-close="!submitting"
    :close-on-click-modal="false"
    :close-on-press-escape="!submitting"
    @update:model-value="(open) => !open && !submitting && clear()"
  >
    确定将
    <strong>{{ preview.changeCount }} 件商品</strong>
    的销售状态改为「{{ targetLabel }}」吗？
    <template #footer>
      <el-button :disabled="submitting" @click="clear">返回调整</el-button>
      <el-button
        type="primary"
        :disabled="!canRequestConfirmation"
        :loading="submitting"
        @click="submit"
      >
        确定修改
      </el-button>
    </template>
  </el-dialog>
</template>
<style>
.catalog-batch-status {
  display: flex;
  flex-direction: column;
  max-height: calc(100dvh - 32px);
  margin: min(5vh, 26px) auto;
}
.catalog-batch-status .el-dialog__body {
  min-height: 0;
  overflow: auto;
}
.catalog-batch-status .el-dialog__header {
  padding-bottom: 16px;
}
.catalog-batch-status .el-dialog__footer {
  padding-top: 14px;
}
.batch-filter-panel {
  background: var(--el-fill-color-lighter);
  border-radius: 8px;
  border: 1px solid var(--el-border-color-lighter);
  margin-bottom: 14px;
}
.batch-filter-toggle {
  display: flex;
  align-items: center;
  gap: 12px;
  width: 100%;
  padding: 8px 14px;
  border: 0;
  border-radius: inherit;
  background: transparent;
  color: var(--el-text-color-primary);
  font: inherit;
  cursor: pointer;
}
.batch-filter-toggle-action {
  margin-left: auto;
  color: var(--el-color-primary);
}
.batch-target-summary {
  color: var(--el-text-color-regular);
  font-size: 12px;
}
.batch-filters {
  display: grid;
  grid-template-columns: repeat(5, minmax(0, 1fr));
  gap: 10px 14px;
  padding: 0 14px 12px;
}
.batch-filters .el-form-item {
  margin: 0;
}
.batch-filters .el-form-item .el-form-item__label {
  height: auto;
  line-height: 18px;
  margin-bottom: 4px;
  font-size: 12px;
}
.batch-search {
  grid-column: 1/-1;
  display: flex;
  gap: 8px;
}
.batch-results {
  border: 1px solid var(--el-border-color-light);
  border-radius: 8px;
  overflow: hidden;
}
.batch-table-actions,
.batch-table-footer,
.batch-table-footer > div,
.batch-actions,
.batch-selection-label {
  display: flex;
  align-items: center;
  gap: 10px;
}
.batch-table-actions,
.batch-table-footer {
  padding: 8px 12px;
  justify-content: space-between;
  flex-wrap: wrap;
}
.batch-selection-label strong {
  color: var(--el-color-primary);
}
.batch-selection-label span,
.batch-table-footer {
  color: var(--el-text-color-secondary);
  font-size: 12px;
}
.batch-actions {
  flex-wrap: wrap;
}
.batch-actions .el-button {
  margin: 0;
}
.catalog-batch-status .el-alert {
  margin-top: 8px;
}
@media (max-width: 650px) {
  .batch-filters {
    grid-template-columns: repeat(2, minmax(0, 1fr));
    gap: 6px 10px;
    padding: 0 8px 8px;
  }
  .batch-model-field {
    grid-column: 1/-1;
  }
  .batch-table-actions,
  .batch-table-footer {
    padding: 6px 8px;
    gap: 5px;
  }
  .batch-actions {
    gap: 6px;
  }
  .batch-actions .el-button {
    font-size: 12px;
  }
  .catalog-batch-status {
    margin: 10px auto;
    max-height: calc(100dvh - 20px);
  }
  .catalog-batch-status .el-dialog__header {
    padding-bottom: 10px;
  }
}
</style>
