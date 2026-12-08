<script setup>
import { ElMessageBox } from 'element-plus'
import 'element-plus/es/components/message-box/style/css'
import { computed, reactive, ref, watch } from 'vue'
import AppIcon from '../../../components/AppIcon.vue'
import WorkspacePageHeading from '../../../components/WorkspacePageHeading.vue'
import { restartScope, useSourceGoods } from '../../../composables/useSourceGoods'
import { useCatalogSourceBrands } from '../../../composables/useCatalogSourceBrands'
import { authSession } from '../../../composables/useAuthSession'
import { canOpen } from '../../../constants/navigation'
import CatalogBrandScopeNotice from './CatalogBrandScopeNotice.vue'
import {
  GOODS_SYNC_ERRORS,
  GOODS_SYNC_MODES,
  GOODS_SYNC_PHASES,
  GOODS_SYNC_STATUS,
  RAW_GOODS_FIELDS,
  SOURCE_GOODS_FIELDS,
} from '../../../constants/catalog'

const props = defineProps({ showImport: Boolean })
const {
  names: brands,
  unassigned,
  error: brandError,
  reload: loadBrands,
} = useCatalogSourceBrands()
const {
  brand,
  input,
  keyword,
  createdDateInput,
  createdDate,
  page,
  size,
  goods,
  latest,
  activeJob: runningJob,
  importOpen,
  jobsReady,
  configured,
  jobsError,
  actionError,
  actionErrorBrand,
  actionErrorJobId,
  action,
  loadGoods,
  search,
  reset,
  selectBrand,
  viewCreatedDate,
  resize,
  refreshJobs,
  start,
  prepareRestart,
  resume,
  cancel,
} = useSourceGoods()
const { data, loading, error } = goods
const emptyText = computed(() => {
  if (loading.value) {
    return '正在读取商品…'
  }
  if (keyword.value) {
    return '未找到匹配的商品'
  }
  return createdDate.value ? '暂无符合条件的建档日导入记录' : '暂无已入库商品'
})
const fields = [
  ...RAW_GOODS_FIELDS.slice(0, 2),
  ...SOURCE_GOODS_FIELDS,
  ...RAW_GOODS_FIELDS.slice(2),
]
const importForm = reactive({ brandName: '', mode: 'FULL', date: null })
const confirming = ref(false)
const progressId = ref(null)
const canClean = computed(() => canOpen(authSession.user.value, 'catalog-cleaning'))
const activeJob = computed(() =>
  brands.value.includes(runningJob.value?.brandName) ? runningJob.value : null,
)
const pageJob = computed(() =>
  brand.value === 'all' || activeJob.value?.brandName === brand.value ? activeJob.value : null,
)
const dialogActive = computed(() => {
  const job = activeJob.value
  return !importForm.brandName || job?.brandName === importForm.brandName ? job : null
})
const displayedJob = computed(
  () =>
    dialogActive.value ??
    (brands.value.includes(importForm.brandName) ? latest.value[importForm.brandName] : null),
)
const showingProgress = computed(
  () => dialogActive.value || (progressId.value && displayedJob.value?.id === progressId.value),
)
const hasImportedGoods = computed(
  () => displayedJob.value?.status === 'SUCCEEDED' && displayedJob.value.contentCount > 0,
)
const formError = computed(() =>
  actionErrorBrand.value === importForm.brandName &&
  (!actionErrorJobId.value || actionErrorJobId.value === displayedJob.value?.id)
    ? actionError.value
    : '',
)
const canStart = computed(
  () =>
    configured.value &&
    !runningJob.value &&
    !action.value &&
    jobsReady.value &&
    brands.value.includes(importForm.brandName) &&
    (importForm.mode === 'FULL' || Boolean(importForm.date)),
)
const businessTime = new Intl.DateTimeFormat('zh-CN', {
  timeZone: 'Asia/Shanghai',
  dateStyle: 'short',
  timeStyle: 'medium',
  hourCycle: 'h23',
})

function formatSourceCell(_row, { property }, value) {
  if (value === null || value === undefined || value === '') {
    return '—'
  }
  if (property === 'gmtModified' || property === 'goodsGmtModified') {
    const time = businessTime.format(value)
    const milliseconds = value % 1000
    return milliseconds === 0 ? time : `${time}.${String(milliseconds).padStart(3, '0')}`
  }
  if (property === 'isBlockup') {
    return value ? '已停用' : '启用'
  }
  if (property === 'isPackageGood') {
    return value ? '是' : '否'
  }
  return value
}

watch(brands, (names, previous) => {
  if (names.length === 1) {
    selectBrand(names[0])
  } else if (!names.includes(brand.value)) {
    selectBrand('all')
  }
  if (!names.includes(importForm.brandName)) {
    importForm.brandName = names.length === 1 ? names[0] : ''
  }
  if (previous.length && names.join() !== previous.join()) {
    refresh()
  }
})

// 从全部品牌进入时跟随运行任务，完成后仍展示该品牌的入库结果。
watch([dialogActive, importOpen], ([job, open]) => {
  if (job && open) {
    progressId.value = job.id
    if (!importForm.brandName) {
      importForm.brandName = job.brandName
    }
  }
})

function openImport() {
  progressId.value = null
  importForm.brandName =
    brand.value === 'all' ? (activeJob.value?.brandName ?? importForm.brandName) : brand.value
  importOpen.value = true
}

watch(
  () => props.showImport,
  (open) => {
    if (open) {
      openImport()
    }
  },
  { immediate: true },
)

function startImport() {
  if (canStart.value) {
    const { brandName, mode, date } = importForm
    void start(brandName, { mode, date: mode === 'FULL' ? null : date })
  }
}

function reopenImportForm() {
  const scope = prepareRestart(displayedJob.value)
  if (scope) {
    Object.assign(importForm, scope)
    progressId.value = null
  }
}

function showCreatedGoods(job) {
  importOpen.value = false
  void viewCreatedDate(job)
}

function cleaningLocation(job) {
  const query = { brandName: job.brandName }
  if (job.syncMode === 'CREATED' && job.syncDate) {
    query.createdDate = job.syncDate
  }
  return { name: 'catalog-cleaning', query }
}

function refresh() {
  void loadGoods()
  void refreshJobs()
}

async function confirmCancel(job) {
  if (confirming.value || !jobsReady.value || action.value) {
    return
  }
  confirming.value = true
  try {
    await ElMessageBox.confirm(
      '取消后将丢弃本次全部暂存商品。源商品库中原有的记录保留，此任务无法继续。',
      `取消${job.brandName}的导入？`,
      {
        type: 'warning',
        confirmButtonText: '取消导入',
        cancelButtonText: '返回',
      },
    )
    if (
      importOpen.value &&
      brands.value.includes(job.brandName) &&
      importForm.brandName === job.brandName
    ) {
      await cancel(job)
    }
  } catch {
    return
  } finally {
    confirming.value = false
  }
}
</script>

<template>
  <section class="source-goods" aria-labelledby="source-goods-title">
    <header class="source-banner workspace-page-banner">
      <WorkspacePageHeading
        title="源商品库（吉客云）"
        icon="document"
        heading-id="source-goods-title"
      />
      <div class="source-banner-actions">
        <template v-if="pageJob">
          <div class="source-progress-summary">
            <strong>{{ pageJob.brandName }}</strong>
            <el-tag :type="GOODS_SYNC_STATUS[pageJob.status]?.[1]" size="small">
              {{ GOODS_SYNC_STATUS[pageJob.status]?.[0] }}
            </el-tag>
            <span>已暂存 {{ pageJob.contentCount ?? 0 }} 个 SKU</span>
          </div>
          <el-button type="primary" @click="openImport">查看进度</el-button>
        </template>
        <el-button v-else type="primary" :disabled="!brands.length" @click="openImport">
          <AppIcon name="upload" :size="15" />
          <span>导入商品</span>
        </el-button>
      </div>
    </header>

    <CatalogBrandScopeNotice
      :error="brandError"
      :unassigned="unassigned"
      empty-message="当前没有可导入的品牌，请联系管理员核对品牌分工。"
      @retry="loadBrands"
    />
    <div class="source-panel">
      <div class="source-panel-top">
        <el-tabs :model-value="brand" aria-label="商品品牌" @update:model-value="selectBrand">
          <el-tab-pane v-if="brands.length !== 1" name="all" label="全部" />
          <el-tab-pane v-for="name in brands" :key="name" :name="name" :label="name" />
        </el-tabs>
        <el-button text type="primary" :disabled="Boolean(action)" @click="refresh">刷新</el-button>
      </div>

      <el-form class="source-filters" size="small" @submit.prevent="search">
        <el-form-item label="建档日" class="source-created-filter">
          <el-date-picker
            v-model="createdDateInput"
            type="date"
            value-format="YYYY-MM-DD"
            placeholder="全部日期"
            aria-label="建档日筛选"
          />
        </el-form-item>
        <el-form-item class="source-search">
          <el-input
            v-model="input"
            placeholder="搜索货品名称或货号"
            aria-label="搜索货品名称或货号"
            maxlength="128"
            clearable
          >
            <template #prefix>
              <AppIcon name="search" :size="14" />
            </template>
          </el-input>
        </el-form-item>
        <div class="source-filter-actions">
          <el-button @click="reset(brands.length === 1 ? brands[0] : 'all')">重置</el-button>
          <el-button native-type="submit" type="primary">查询</el-button>
        </div>
      </el-form>

      <el-alert v-if="error" :title="error.message" type="error" :closable="false" show-icon />
      <el-table
        v-else
        :data="brands.length ? (data?.items ?? []) : []"
        :empty-text="emptyText"
        row-key="id"
        class="source-table"
        aria-label="商品原文"
      >
        <el-table-column prop="brandName" label="品牌" width="105" />
        <el-table-column
          v-for="[field, label, width] in fields"
          :key="field"
          :prop="field"
          :label="label"
          :min-width="width"
          :formatter="formatSourceCell"
          :class-name="field === 'goodsNo' || field === 'skuId' ? 'source-goods-no' : undefined"
          show-overflow-tooltip
        >
          <template #header>
            <span class="source-field-title">
              {{ label }}
              <small v-if="field === 'createdDate'">按建档日导入确认</small>
              <small v-else>{{ field }}</small>
            </span>
          </template>
        </el-table-column>
      </el-table>

      <footer v-if="data" class="source-pagination">
        <span>共 {{ data.total }} 条</span>
        <el-pagination
          v-model:current-page="page"
          :total="data.total"
          :page-size="size"
          :page-sizes="[10, 20, 50]"
          :pager-count="5"
          layout="prev, pager, next, sizes, jumper"
          background
          size="small"
          @update:page-size="resize"
        />
      </footer>
    </div>

    <el-dialog
      v-model="importOpen"
      :title="showingProgress ? '导入进度' : '导入商品'"
      width="min(520px, calc(100vw - 24px))"
      destroy-on-close
    >
      <CatalogBrandScopeNotice
        :error="brandError"
        :unassigned="unassigned"
        empty-message="当前没有可导入的品牌，请联系管理员核对品牌分工。"
        @retry="loadBrands"
      />
      <el-alert v-if="jobsError" :title="jobsError" type="error" :closable="false" show-icon>
        <el-button link type="primary" @click="refreshJobs()">重新获取任务状态</el-button>
      </el-alert>
      <el-alert
        v-else-if="jobsReady && !configured"
        title="请完成吉客云凭证和导入配置后再发起导入。"
        type="info"
        :closable="false"
        show-icon
      />
      <el-alert v-if="formError" :title="formError" type="error" :closable="false" show-icon />
      <el-form
        v-if="!showingProgress"
        :model="importForm"
        :disabled="Boolean(action)"
        label-position="top"
        class="source-import-form"
        @submit.prevent
      >
        <el-form-item label="品牌" required>
          <el-select
            v-model="importForm.brandName"
            aria-label="导入品牌"
            placeholder="选择商品品牌"
            :disabled="brands.length < 2"
          >
            <el-option v-for="name in brands" :key="name" :label="name" :value="name" />
          </el-select>
        </el-form-item>
        <fieldset class="source-import-scope">
          <legend>导入范围</legend>
          <label :class="{ selected: importForm.mode === 'CREATED' }">
            <input
              v-model="importForm.mode"
              type="radio"
              name="source-import-mode"
              value="CREATED"
              :disabled="Boolean(action)"
            />
            <span>
              <strong>按建档日导入</strong>
              <small>只读取该品牌在所选北京时间日期建档的商品。</small>
            </span>
          </label>
          <label :class="{ selected: importForm.mode === 'FULL' }">
            <input
              v-model="importForm.mode"
              type="radio"
              name="source-import-mode"
              value="FULL"
              :disabled="Boolean(action)"
            />
            <span>
              <strong>全量导入</strong>
              <small>读取该品牌全部商品原文，包含已停用商品。</small>
            </span>
          </label>
        </fieldset>
        <p class="source-job-note">商品先暂存，整批导入成功后写入源商品库。</p>
        <el-form-item v-if="importForm.mode === 'CREATED'" label="建档日" required>
          <el-date-picker
            v-model="importForm.date"
            type="date"
            value-format="YYYY-MM-DD"
            placeholder="选择北京时间日期"
          />
        </el-form-item>
      </el-form>

      <p v-if="activeJob && !dialogActive" class="source-job-note">
        当前有其他品牌的导入任务，请在任务结束后发起导入。
      </p>
      <div v-if="displayedJob" class="source-job" aria-live="polite">
        <div class="source-job-heading">
          <strong>
            {{ displayedJob.brandName }}
            <small v-if="!showingProgress">最近一次导入</small>
          </strong>
          <el-tag :type="GOODS_SYNC_STATUS[displayedJob.status]?.[1]" size="small">
            {{ GOODS_SYNC_STATUS[displayedJob.status]?.[0] }}
          </el-tag>
        </div>
        <p>
          {{ GOODS_SYNC_MODES[displayedJob.syncMode] }}
          <template v-if="displayedJob.syncDate">· {{ displayedJob.syncDate }}</template>
          <template v-if="GOODS_SYNC_PHASES[displayedJob.syncPhase]">
            · {{ GOODS_SYNC_PHASES[displayedJob.syncPhase] }}
          </template>
        </p>
        <dl class="source-job-counts">
          <div>
            <dt>{{ dialogActive ? '已暂存（去重 SKU）' : '本次入库（去重 SKU）' }}</dt>
            <dd>{{ displayedJob.contentCount ?? 0 }}</dd>
          </div>
          <div>
            <dt>已读取原文（条）</dt>
            <dd>{{ displayedJob.readCount ?? 0 }}</dd>
          </div>
        </dl>
        <p v-if="dialogActive" class="source-job-note">
          {{
            dialogActive.status === 'PAUSED'
              ? '关闭后保留导入进度，可稍后继续或取消。'
              : '关闭后会在后台继续导入，可返回此页查看进度。'
          }}
        </p>
        <p v-else-if="displayedJob.status === 'CANCELLED'">
          本次暂存已全部丢弃，原有商品记录保留。
          {{
            displayedJob.syncMode === 'MODIFIED'
              ? '按修改日的任务可通过导入接口重新发起。'
              : '可重新发起导入。'
          }}
        </p>
        <p
          v-if="displayedJob.errorCode && displayedJob.status === 'PAUSED'"
          class="source-job-error"
        >
          {{ GOODS_SYNC_ERRORS[displayedJob.errorCode] ?? '导入暂时中断，请核对后继续。' }}
        </p>
        <el-button
          v-if="hasImportedGoods && displayedJob.syncMode === 'CREATED' && displayedJob.syncDate"
          type="primary"
          link
          @click="showCreatedGoods(displayedJob)"
        >
          查看该日商品
        </el-button>
        <el-button
          v-if="canClean && hasImportedGoods"
          type="primary"
          link
          @click="$router.push(cleaningLocation(displayedJob))"
        >
          去清洗
        </el-button>
      </div>
      <template #footer>
        <div class="source-import-actions">
          <el-button @click="importOpen = false">
            {{ showingProgress || action ? '关闭' : '取消' }}
          </el-button>
          <template v-if="dialogActive">
            <el-button
              type="danger"
              plain
              :disabled="confirming || Boolean(action) || !jobsReady"
              @click="confirmCancel(dialogActive)"
            >
              取消导入
            </el-button>
            <el-button
              v-if="dialogActive.status === 'PAUSED'"
              type="primary"
              :disabled="
                !configured ||
                !dialogActive.canResume ||
                confirming ||
                Boolean(action) ||
                !jobsReady
              "
              @click="resume(dialogActive)"
            >
              {{ dialogActive.canResume ? '继续导入' : '等待冷却' }}
            </el-button>
          </template>
          <el-button
            v-else-if="showingProgress && restartScope(displayedJob)"
            type="primary"
            :disabled="Boolean(action) || !jobsReady"
            @click="reopenImportForm"
          >
            重新导入
          </el-button>
          <el-button
            v-else-if="!showingProgress"
            type="primary"
            :loading="Boolean(action)"
            :disabled="!canStart"
            @click="startImport"
          >
            开始导入
          </el-button>
        </div>
      </template>
    </el-dialog>
  </section>
</template>

<style scoped>
.source-goods {
  min-width: 0;
}
.source-banner {
  display: flex;
  align-items: center;
  justify-content: space-between;
  flex-wrap: wrap;
}
.source-banner-actions {
  display: flex;
  align-items: center;
  flex-wrap: wrap;
  gap: 10px;
}
.source-progress-summary {
  display: flex;
  flex-wrap: wrap;
  align-items: center;
  gap: 6px;
  font-size: 13px;
  color: #465b77;
}
.source-banner-actions svg {
  margin-right: 6px;
}
.source-import-form {
  margin-top: 12px;
}
.source-import-form :deep(.el-select),
.source-import-form :deep(.el-date-editor.el-input) {
  width: 100%;
}
.source-import-scope {
  display: grid;
  grid-template-columns: 1fr 1fr;
  gap: 8px;
  min-width: 0;
  margin: 0 0 16px;
  padding: 0;
  border: 0;
}
.source-import-scope legend {
  margin-bottom: 6px;
  padding: 0;
}
.source-import-scope label {
  display: flex;
  align-items: flex-start;
  gap: 6px;
  padding: 10px;
  border: 1px solid var(--el-border-color);
  border-radius: 6px;
  cursor: pointer;
}
.source-import-scope label.selected {
  border-color: var(--el-color-primary);
  background: var(--el-color-primary-light-9);
}
.source-import-scope input {
  margin: 3px 0 0;
  accent-color: var(--el-color-primary);
}
.source-import-scope small,
.source-job-heading small {
  display: block;
  color: #52657f;
  font-weight: 400;
  font-size: 12px;
  line-height: 1.5;
}
.source-job {
  margin-top: 12px;
  padding: 10px 12px;
  border-radius: 6px;
  background: #f5f8fd;
}
.source-job-heading {
  display: flex;
  align-items: center;
  flex-wrap: wrap;
  gap: 8px;
  justify-content: space-between;
}
.source-job-heading strong {
  color: #10213a;
}
.source-job p {
  margin-top: 4px;
  font-size: 13px;
  color: #465b77;
}
.source-job p.source-job-error {
  color: #975b13;
}
.source-job-counts {
  display: grid;
  grid-template-columns: 1fr 1fr;
  gap: 12px;
  margin: 10px 0;
  padding-block: 10px;
  border-block: 1px solid #dfe7f2;
}
.source-job-counts dt,
.source-job-note {
  color: #52657f;
  font-size: 13px;
}
.source-job-counts dd {
  margin: 2px 0 0;
  color: #213e62;
  font-size: 20px;
  font-weight: 600;
  font-variant-numeric: tabular-nums;
}
.source-job .el-button {
  margin-top: 6px;
}
.source-import-actions {
  display: flex;
  justify-content: flex-end;
  flex-wrap: wrap;
  gap: 8px;
}
.source-import-actions :deep(.el-button + .el-button) {
  margin-left: 0;
}
.source-panel {
  min-width: 0;
  margin-top: 16px;
  padding: 0 16px 4px;
  border: 1px solid var(--erp-border);
  border-radius: var(--erp-panel-radius);
  background: #fff;
}
.source-panel-top {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 10px;
  border-bottom: 1px solid #ebf0f7;
}
.source-panel-top :deep(.el-tabs__header) {
  margin: 0;
}
.source-panel-top :deep(.el-tabs__nav-wrap::after) {
  display: none;
}
.source-panel-top :deep(.el-tabs__item) {
  height: 49px;
  font-weight: 600;
  font-size: 13px;
}
.source-filters {
  display: flex;
  flex-wrap: wrap;
  gap: 10px 18px;
  align-items: center;
  padding-block: 15px;
}
.source-filters :deep(.el-form-item) {
  margin-bottom: 0;
}
.source-created-filter :deep(.el-date-editor.el-input) {
  width: 144px;
}
.source-search {
  flex: 1 1 160px;
  min-width: 0;
  max-width: 318px;
}
.source-filter-actions {
  display: flex;
  justify-content: flex-end;
  margin-left: auto;
}
.source-table {
  width: 100%;
  --el-table-header-bg-color: var(--erp-subtle);
  --el-table-header-text-color: #233550;
  --el-table-text-color: #2d3e58;
  --el-table-border-color: #edf1f7;
  border: 1px solid var(--el-table-border-color);
  border-radius: 8px;
}
.source-table :deep(.el-table__cell) {
  padding-block: 12px;
}
.source-field-title small {
  display: block;
  color: #5f718b;
  font-size: 11px;
  font-weight: 500;
  line-height: 1.35;
}
.source-table :deep(td.source-goods-no .cell) {
  color: #284f86;
  font-variant-numeric: tabular-nums;
}
.source-pagination {
  display: flex;
  align-items: center;
  justify-content: space-between;
  flex-wrap: wrap;
  gap: 10px;
  padding: 15px 0;
  color: #465b77;
}
.source-pagination :deep(.el-pagination) {
  min-width: 0;
  flex-wrap: wrap;
  row-gap: 6px;
}
@media (max-width: 600px) {
  .source-banner-actions {
    justify-content: flex-start;
    gap: 8px;
  }
  .source-banner {
    gap: 8px;
  }
  .source-import-scope {
    grid-template-columns: 1fr;
  }
  .source-panel {
    padding-inline: 10px;
  }
  .source-panel-top :deep(.el-tabs__item) {
    padding-inline: 8px;
    font-size: 12px;
  }
  .source-filters {
    gap: 8px 12px;
    padding-block: 12px;
  }
  .source-search {
    max-width: none;
  }
  .source-pagination :deep(.el-pagination__sizes) {
    display: none;
  }
}
</style>
