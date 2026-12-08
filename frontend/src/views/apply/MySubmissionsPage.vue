<script setup>
import WorkspacePageHeading from '../../components/WorkspacePageHeading.vue'
import { inject, onScopeDispose, ref, watch } from 'vue'
import { ElMessage, ElMessageBox } from 'element-plus'
import 'element-plus/es/components/message/style/css'
import 'element-plus/es/components/message-box/style/css'
import { onBeforeRouteLeave, useRouter } from 'vue-router'
import PolicyEndAdjustmentEditor from './components/PolicyEndAdjustmentEditor.vue'
import { isWriteOutcomeUnknown } from '../../utils/request-outcome'
import { usePolicyTimeAdjustments } from '../../composables/usePolicyTimeAdjustments'
import { usePolicySubmissions } from '../../composables/usePolicySubmissions'
import {
  CHANNEL_LABELS,
  PLATFORM_LABELS,
  POLICY_STATUS_LABELS,
  POLICY_STATUS_TYPES,
  EXECUTION_STATUS_LABELS,
  policyCanWithdraw,
  policyStatusLabel,
  policyIsEditable,
} from '../../constants/policy'
import { policyTime } from '../../utils/policy-adapter'
import PolicySubmissionCoverage from './components/PolicySubmissionCoverage.vue'
import PolicySubmissionDrawer from './components/PolicySubmissionDrawer.vue'
import PolicyWithdrawalDialog from './components/PolicyWithdrawalDialog.vue'

const router = useRouter()
const { busy, confirming, writing, preparePolicyEdit, deleteDraft } = inject('policyForm')
const { filters, data, error, loading, refresh, setFilter } = usePolicySubmissions()
const selected = ref(null)
const detailOpen = ref(false)
const detailRevision = ref(0)
const withdrawal = ref(null)
const withdrawWriting = ref(false)
const deleteTarget = ref(null)
const {
  adjustmentOptions,
  loadingOptions,
  applying,
  optionsError,
  scopePreview,
  openAdjustment,
  reviewAdjustments,
  closeScope,
  applyAdjustments,
} = usePolicyTimeAdjustments((count) => {
  ElMessage.success(`已通过 ${count} 张政策的时间调整`)
  void refresh()
})
let active = true
onBeforeRouteLeave(() => !applying.value && !withdrawWriting.value)
onScopeDispose(() => {
  active = false
})
watch(writing, (value, previous) => {
  if (previous === 'delete' && value !== 'delete') {
    void refresh()
  }
})
const filterOptions = [
  { key: 'status', label: '状态', options: POLICY_STATUS_LABELS },
  { key: 'perspective', label: '渠道', options: CHANNEL_LABELS },
  { key: 'platformCode', label: '整单平台', options: PLATFORM_LABELS },
]

function openDetail(row) {
  selected.value = row
  detailOpen.value = true
}

function refreshWithdrawal() {
  if (selected.value?.id === withdrawal.value?.id) {
    detailRevision.value++
  }
  void refresh()
}
function finishWithdrawal() {
  refreshWithdrawal()
  withdrawal.value = null
  ElMessage.success('本轮申请已撤回')
}

async function edit(row) {
  if (await preparePolicyEdit(row.id, row.recordVersion)) {
    await router.push({ name: 'apply', query: { policyId: row.id } })
  }
}

async function removeDraft(row) {
  if (busy.value || confirming.value || deleteTarget.value) {
    return
  }
  deleteTarget.value = row.id
  try {
    const deleted = await deleteDraft(row, () =>
      ElMessageBox.confirm(
        `确定永久删除草稿「${row.policyCode}」吗？删除后无法恢复。`,
        '删除草稿',
        {
          type: 'warning',
          confirmButtonText: '删除草稿',
          cancelButtonText: '取消',
        },
      ).then(
        () => active,
        () => false,
      ),
    )
    if (active && deleted) {
      if (selected.value?.id === row.id) {
        detailOpen.value = false
        selected.value = null
      }
      ElMessage.success('草稿已删除')
    }
  } catch (cause) {
    if (active) {
      const unknown = isWriteOutcomeUnknown(cause)
      ElMessage.error(unknown ? '删除结果待核对，请刷新列表确认。' : cause.message)
    }
  } finally {
    deleteTarget.value = null
  }
}
</script>

<template>
  <section class="submissions-panel" aria-labelledby="submissions-title">
    <header class="submissions-header workspace-page-banner">
      <WorkspacePageHeading title="我的提交" heading-id="submissions-title" icon="list" />
      <div class="submissions-actions">
        <el-button @click="refresh">刷新</el-button>
        <el-button
          class="submissions-adjust"
          type="primary"
          :loading="loadingOptions"
          :disabled="busy || confirming"
          @click="openAdjustment"
        >
          调整政策时间
        </el-button>
      </div>
    </header>

    <div class="submissions-list">
      <div class="submissions-filters">
        <el-select
          v-for="{ key, label, options } in filterOptions"
          :key="key"
          :model-value="filters[key]"
          :aria-label="label"
          :placeholder="`全部${label}`"
          clearable
          @update:model-value="setFilter(key, $event)"
        >
          <el-option v-for="(name, value) in options" :key="value" :label="name" :value="value" />
        </el-select>
      </div>
      <el-alert
        v-if="optionsError"
        :title="optionsError"
        type="error"
        :closable="false"
        show-icon
      />

      <p v-if="loading" class="submissions-message" role="status">正在读取申请…</p>
      <el-alert v-else-if="error" type="error" :closable="false" show-icon :title="error.message" />
      <el-empty v-else-if="!data?.items.length" description="没有符合条件的申请" :image-size="90" />
      <template v-else>
        <el-table :data="data.items" row-key="id">
          <el-table-column prop="policyCode" label="申请单号" min-width="196" />
          <el-table-column label="申请状态" width="120">
            <template #default="{ row }">
              <el-tag :type="POLICY_STATUS_TYPES[row.status]">
                {{ policyStatusLabel(row) }}
              </el-tag>
            </template>
          </el-table-column>
          <el-table-column label="执行状态" width="90">
            <template #default="{ row }">
              {{ EXECUTION_STATUS_LABELS[row.executionStatus] ?? '—' }}
            </template>
          </el-table-column>
          <el-table-column label="渠道" width="110">
            <template #default="{ row }">{{ CHANNEL_LABELS[row.perspective] }}</template>
          </el-table-column>
          <el-table-column label="整单平台" min-width="135">
            <template #default="{ row }">
              {{
                row.selectedPlatforms.map((code) => PLATFORM_LABELS[code] ?? code).join('、') || '—'
              }}
            </template>
          </el-table-column>
          <el-table-column label="更新时间" width="174">
            <template #default="{ row }">
              {{ policyTime(row.updatedAt).replace('T', ' ') }}
            </template>
          </el-table-column>
          <el-table-column label="操作" fixed="right" width="195">
            <template #default="{ row }">
              <el-button link type="primary" @click="openDetail(row)">详情</el-button>
              <el-button
                v-if="policyCanWithdraw(row)"
                link
                type="danger"
                :disabled="busy || confirming"
                @click="withdrawal = row"
              >
                撤回申请
              </el-button>
              <el-button
                v-if="policyIsEditable(row.status)"
                link
                type="primary"
                :disabled="busy || confirming"
                @click="edit(row)"
              >
                继续编辑
              </el-button>
              <el-button
                v-if="row.status === 'DRAFT' && row.submissionVersion === 0"
                link
                type="danger"
                :disabled="busy || confirming"
                :loading="writing === 'delete' && deleteTarget === row.id"
                :aria-label="`删除草稿 ${row.policyCode}`"
                @click="removeDraft(row)"
              >
                删除
              </el-button>
            </template>
          </el-table-column>
        </el-table>

        <footer class="submissions-footer">
          <span>共 {{ data.total }} 条</span>
          <el-pagination
            v-if="data.total > data.pageSize"
            v-model:current-page="filters.page"
            :page-size="data.pageSize"
            :total="data.total"
            :pager-count="5"
            layout="prev, pager, next"
          />
        </footer>
      </template>
    </div>

    <PolicyEndAdjustmentEditor
      v-if="adjustmentOptions"
      :prepare-direct-approval="reviewAdjustments"
      :options="adjustmentOptions"
      :changes="[]"
      :apply="applyAdjustments"
      @close="adjustmentOptions = null"
    />
    <PolicySubmissionCoverage
      v-if="scopePreview"
      choosing-adjustment-scope
      :preview="scopePreview"
      @confirm="closeScope"
      @edit="closeScope(null)"
    />
    <el-drawer
      v-if="selected"
      v-model="detailOpen"
      title="申请详情"
      class="policy-submission-drawer"
      size="min(720px, 100%)"
      destroy-on-close
    >
      <PolicySubmissionDrawer
        :key="`${selected.id}/${detailRevision}`"
        :id="selected.id"
        :edit-disabled="busy || confirming"
        @edit="edit"
        @withdraw="withdrawal = $event"
      />
    </el-drawer>
    <PolicyWithdrawalDialog
      v-if="withdrawal"
      :policy="withdrawal"
      @close="withdrawal = null"
      @withdrawn="finishWithdrawal"
      @refresh="refreshWithdrawal"
      @writing="withdrawWriting = $event"
    />
  </section>
</template>

<style scoped>
.submissions-panel {
  display: grid;
  gap: 12px;
  min-width: 0;
}
.submissions-list {
  min-width: 0;
  padding: 14px 16px;
  border: 1px solid var(--erp-border);
  border-radius: var(--erp-panel-radius);
  background: #fff;
}
.submissions-header,
.submissions-footer {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 12px;
  flex-wrap: wrap;
}
.submissions-actions {
  display: flex;
  align-items: center;
  gap: 8px;
}
.submissions-filters {
  display: flex;
  align-items: center;
  flex-wrap: wrap;
  gap: 8px;
  margin-bottom: 14px;
}
.submissions-filters .el-select {
  flex: 0 1 156px;
  max-width: 100%;
}
.submissions-actions .el-button {
  margin: 0;
}
@media (max-width: 660px) {
  .submissions-filters .el-select {
    flex: 1 1 120px;
  }
}
.submissions-footer,
.submissions-message {
  margin-top: 14px;
  color: var(--el-text-color-secondary);
  font-size: 13px;
}
</style>
