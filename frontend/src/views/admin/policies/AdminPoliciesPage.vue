<script setup>
import { computed, inject, onMounted, onScopeDispose, ref, shallowRef, watch } from 'vue'
import { routerKey } from 'vue-router'
import { ElMessage } from 'element-plus'
import 'element-plus/es/components/message/style/css'
import AppIcon from '../../../components/AppIcon.vue'
import PolicyRecordTabs from '../../../components/PolicyRecordTabs.vue'
import PolicyExecutionClosureDialog from '../../../components/PolicyExecutionClosureDialog.vue'
import PolicyExecutionImpacts from '../../../components/PolicyExecutionImpacts.vue'
import WorkspacePageHeading from '../../../components/WorkspacePageHeading.vue'
import {
  confirmPolicyAmendmentRange,
  previewPolicyAmendment,
  readAdminPolicy,
  savePolicyAmendment,
} from '../../../api/admin-policies'
import { useAdminPolicies } from '../../../composables/useAdminPolicies'
import { useAdminPolicyReview } from '../../../composables/useAdminPolicyReview'
import { useSubsidyUpdates } from '../../../composables/useSubsidyUpdates'
import {
  EXECUTION_ACTION_LABELS,
  PLATFORM_LABELS,
  roundClosureAction,
} from '../../../constants/policy'
import { policyTime } from '../../../utils/policy-adapter'
import AdminPolicyRegister from './AdminPolicyRegister.vue'
import AdminPolicyDetail from './AdminPolicyDetail.vue'
import AdminPolicyHistory from './AdminPolicyHistory.vue'
import PolicyAmendmentEditor from './PolicyAmendmentEditor.vue'
import PolicyAmendmentRecords from './PolicyAmendmentRecords.vue'
import PolicyReviewRoundContent from '../../reviews/PolicyReviewRoundContent.vue'
import '../../reviews/policy-reviews.css'
import './admin-policies.css'

const props = defineProps({ linkedReview: { type: Object, default: null } })
const time = (value) => policyTime(value).replace('T', ' ')
const router = inject(routerKey, null)
const {
  filters,
  status,
  tabs,
  page,
  pageSize,
  total,
  visibleRows,
  search,
  reset,
  reload,
  listBusy,
  listError,
} = useAdminPolicies()
const {
  detailOpen,
  selectedId,
  selectedPolicy,
  detail,
  detailBusy,
  detailError,
  round,
  roundBusy,
  roundError,
  loadRound,
  showDetail: openDetail,
  loadDetail,
  closeLinkedReview,
  reviewTarget,
  reviewDraft,
  roundChanged,
  canReview,
  confirmationOpen,
  reviewConfirmation,
  isRejection,
  blockedApproval,
  rejectionInstruction,
  rejectionLength,
  rejectionError,
  reviewBusy,
  reviewMessage,
  reviewNeedsReload,
  approvalPreview,
  previewError,
  previewBusy,
  previewRequired,
  previewBlocked,
  openReviewConfirmation,
  readApprovalPreview,
  submitReview,
  reloadReview,
} = useAdminPolicyReview({
  reloadList: reload,
  onReviewed: (decision) => ElMessage.success(decision === 'APPROVE' ? '政策已通过' : '政策已驳回'),
})
const detailTab = ref('current')
const dialogTarget = computed(() => `${selectedId.value}/${reviewTarget.value?.version ?? ''}`)
const amendmentTarget = shallowRef(null)
const approved = computed(() => selectedPolicy.value?.status === 'APPROVED')
const canManageApprovedRound = computed(() => approved.value && detail.value?.canAmend === true)
const canAmend = computed(
  () =>
    canManageApprovedRound.value &&
    Number.isInteger(selectedPolicy.value.recordVersion) &&
    !roundChanged.value,
)
const closureTarget = ref(null)
const closureRound = computed(() => detail.value?.linkedRound ?? round.value)
const closureAction = computed(() =>
  roundChanged.value ? null : roundClosureAction(closureRound.value),
)
const rejectionInput = ref(null)
const returnDetailButton = ref(null)
watch(
  [blockedApproval, isRejection, reviewBusy],
  ([notice, rejecting, busy]) => {
    if (!confirmationOpen.value || busy) {
      return
    }
    if (notice) {
      returnDetailButton.value?.ref?.focus()
    } else if (rejecting) {
      rejectionInput.value?.focus()
    }
  },
  { flush: 'post' },
)
useSubsidyUpdates(refreshOnReturn)
onMounted(() => window.addEventListener('focus', refreshOnReturn))
onScopeDispose(() => {
  window.removeEventListener('focus', refreshOnReturn)
})

function refreshOnReturn() {
  if (amendmentTarget.value) {
    amendmentTarget.value.refreshOnClose = true
    return
  }
  if (reviewBusy.value || closureTarget.value) {
    return
  }
  void reload()
  if (detailOpen.value) {
    void loadDetail()
  }
}

function showDetail(row, mode = 'view') {
  if (reviewBusy.value && mode !== 'link') {
    return
  }
  amendmentTarget.value = null
  detailTab.value = 'current'
  openDetail(row, mode)
}

function openClosure(policy, action) {
  closureTarget.value = {
    id: policy.id,
    policyCode: policy.policyCode,
    recordVersion: policy.recordVersion,
    submissionVersion: policy.submissionVersion,
    action,
  }
}

function openAmendment() {
  if (
    !detailOpen.value ||
    detailTab.value !== 'current' ||
    !canAmend.value ||
    amendmentTarget.value
  ) {
    return
  }
  const id = detail.value.policy.id
  const target = {
    detail: detail.value,
    refreshOnClose: false,
    callbacks: {
      previewChange: previewPolicyAmendment.bind(null, id),
      confirmScope: confirmPolicyAmendmentRange.bind(null, id),
      saveChange: savePolicyAmendment.bind(null, id),
      reloadDetail(signal) {
        target.refreshOnClose = true
        return readAdminPolicy(id, signal)
      },
    },
  }
  amendmentTarget.value = target
}

function closeAmendment() {
  const refresh = amendmentTarget.value?.refreshOnClose
  amendmentTarget.value = null
  if (refresh) {
    refreshExecution()
  }
}

function finishAmendment() {
  amendmentTarget.value = null
  ElMessage.success('已保存政策修改')
  refreshExecution()
}

function refreshExecution() {
  void reload()
  if (detailOpen.value) {
    void loadDetail()
  }
}

function finishClosure(action) {
  closureTarget.value = null
  ElMessage.success('政策已' + EXECUTION_ACTION_LABELS[action])
  refreshExecution()
}

watch(
  [() => props.linkedReview?.id, () => props.linkedReview?.round],
  ([id, version]) => {
    closureTarget.value = null
    amendmentTarget.value = null
    if (id && version) {
      showDetail({ id, submissionVersion: Number(version) }, 'link')
    } else {
      closeLinkedReview()
    }
  },
  { immediate: true },
)

function returnToList() {
  detailOpen.value = false
  void reload()
}

watch(detail, (loaded) => {
  if (loaded && detailTab.value === 'amendments' && !canManageApprovedRound.value) {
    detailTab.value = 'current'
  }
})

watch(detailOpen, (open) => {
  if (!open) {
    amendmentTarget.value = null
  }
  if (!open && props.linkedReview && reviewTarget.value?.linked) {
    void router?.replace({ name: 'admin-policies' })
  }
})
</script>

<template>
  <section class="admin-policies" aria-label="差异化政策管理">
    <header class="workspace-page-banner admin-policy-header">
      <WorkspacePageHeading title="差异化政策" />
      <el-button aria-label="刷新政策列表" :loading="listBusy" @click="reload">
        <AppIcon name="sync" :size="15" />
        刷新
      </el-button>
    </header>

    <section class="admin-policy-surface" aria-label="政策列表">
      <el-tabs v-model="status" class="admin-policy-tabs" aria-label="审核状态">
        <el-tab-pane v-for="tab in tabs" :key="tab.value" :name="tab.value">
          <template #label>
            {{ tab.label }}
            <span class="policy-tab-count">{{ tab.count }}</span>
          </template>
        </el-tab-pane>
      </el-tabs>
      <div class="admin-policy-list">
        <form class="admin-policy-filters" aria-label="筛选政策" @submit.prevent="search">
          <label class="admin-policy-filter">
            <span>关键词</span>
            <el-input
              v-model="filters.keyword"
              clearable
              aria-label="政策关键词"
              placeholder="政策编号、机型或提交人"
              maxlength="128"
            >
              <template #prefix><AppIcon name="search" :size="15" /></template>
            </el-input>
          </label>
          <div class="admin-policy-filter">
            <span>平台</span>
            <el-select
              v-model="filters.platformCode"
              aria-label="平台"
              placeholder="全部平台"
              clearable
            >
              <el-option
                v-for="(label, value) in PLATFORM_LABELS"
                :key="value"
                :label="label"
                :value="value"
              />
            </el-select>
          </div>
          <div class="admin-policy-filter admin-policy-date-filter">
            <span>提交日期</span>
            <el-date-picker
              v-model="filters.submittedDates"
              class="admin-policy-dates"
              type="daterange"
              :editable="false"
              start-label="提交开始日期"
              end-label="提交结束日期"
              start-placeholder="开始日期"
              end-placeholder="结束日期"
              value-format="YYYY-MM-DD"
              range-separator="至"
              popper-class="admin-policy-date-popper"
            />
          </div>
          <div class="admin-policy-filter-actions">
            <el-button type="primary" native-type="submit">查询</el-button>
            <el-button @click="reset">重置</el-button>
          </div>
        </form>

        <el-alert
          v-if="listError"
          :title="listError.message"
          type="error"
          :closable="false"
          show-icon
        >
          <el-button link type="primary" @click="reload">重试查询</el-button>
        </el-alert>
        <AdminPolicyRegister
          v-else
          :rows="visibleRows"
          :busy="listBusy"
          @open="showDetail"
          @close-policy="openClosure"
        />

        <footer class="admin-policy-footer">
          <span v-if="!listError" aria-live="polite">共 {{ total }} 条政策</span>
          <el-pagination
            v-if="total && !listError"
            v-model:current-page="page"
            v-model:page-size="pageSize"
            :total="total"
            :page-sizes="[5, 10, 20]"
            :pager-count="5"
            layout="prev, pager, next, sizes"
            size="small"
            background
          />
        </footer>
      </div>
    </section>

    <el-dialog
      :key="`policy-detail-${dialogTarget}`"
      v-model="detailOpen"
      class="admin-policy-dialog"
      width="min(1280px, calc(100% - 24px))"
      align-center
      destroy-on-close
      :close-on-click-modal="!reviewBusy && !amendmentTarget"
      :close-on-press-escape="!reviewBusy && !amendmentTarget"
      :show-close="!reviewBusy && !amendmentTarget"
    >
      <template #header="{ titleId, titleClass }">
        <div class="admin-policy-detail-header">
          <AppIcon name="document" :size="20" />
          <h2 :id="titleId" :class="titleClass">
            {{ reviewTarget?.active ? '政策审核' : '政策详情' }}
          </h2>
          <span class="admin-policy-detail-code">
            {{ selectedPolicy?.policyCode || detail?.linkedRound?.policyCode }}
          </span>
        </div>
      </template>
      <div
        v-if="detailBusy || detailError || (reviewMessage && !confirmationOpen)"
        class="admin-policy-detail-section"
      >
        <p v-if="detailBusy" role="status">正在读取政策…</p>
        <el-alert
          v-if="detailError || reviewMessage"
          :title="detailError?.message ?? reviewMessage"
          type="error"
          :closable="false"
          show-icon
        >
          <el-button
            v-if="detailError || reviewNeedsReload"
            link
            type="primary"
            @click="reloadReview"
          >
            重新读取政策
          </el-button>
        </el-alert>
      </div>
      <el-alert
        v-if="canReview && reviewDraft.resubmission && !confirmationOpen && !reviewMessage"
        :title="reviewDraft.resubmission.title"
        :description="reviewDraft.resubmission.description"
        type="warning"
        :closable="false"
        show-icon
      />
      <p
        v-if="
          !confirmationOpen && reviewDraft.reason.trim() && (reviewMessage || !reviewTarget?.active)
        "
        class="admin-policy-note"
      >
        本次填写的意见：{{ reviewDraft.reason }}
      </p>
      <el-alert
        v-if="roundChanged"
        title="所选提交轮次已变化，请从最新列表重新打开政策。"
        type="warning"
        :closable="false"
        show-icon
      >
        <el-button link type="primary" @click="returnToList">返回列表并刷新</el-button>
      </el-alert>
      <div v-else-if="detail?.linkedRound" class="policy-reviews-page">
        <PolicyReviewRoundContent :round="detail.linkedRound" node="PURCHASE_REVIEW" />
      </div>
      <div v-else-if="detail">
        <PolicyRecordTabs
          v-model="detailTab"
          class="admin-policy-detail-tabs"
          aria-label="政策详情内容"
          :current-label="approved ? '当前执行内容' : '当前申请'"
          :policy-id="detail.policy.id"
          :submission-version="detail.audit.submissionVersion"
          :time-history="detail.timeHistory"
          :execution-closure="detail.executionClosure"
        >
          <AdminPolicyDetail
            :key="selectedId"
            :detail="detail"
            :round="round"
            :round-busy="roundBusy"
            :round-error="roundError"
            :show-stack-records="canManageApprovedRound"
            @retry-round="roundError?.code === 'ROUND_RELOAD_REQUIRED' ? loadDetail() : loadRound()"
          />
          <template #after>
            <el-tab-pane v-if="canManageApprovedRound" label="修改记录" name="amendments">
              <PolicyAmendmentRecords
                v-if="detailOpen && detailTab === 'amendments'"
                :key="`amendments-${selectedId}/${detail.audit.submissionVersion}`"
                :snapshot="detail.snapshot"
              />
            </el-tab-pane>
            <el-tab-pane label="审核记录" name="history">
              <AdminPolicyHistory
                v-if="detailOpen && detailTab === 'history'"
                :key="selectedId"
                :policy-id="selectedId"
                :show-stack-records="canManageApprovedRound"
              />
            </el-tab-pane>
          </template>
        </PolicyRecordTabs>
      </div>
      <template v-if="detailTab === 'current' && canReview" #footer>
        <el-button
          type="danger"
          plain
          :disabled="reviewBusy || reviewNeedsReload"
          @click="openReviewConfirmation('REJECT')"
        >
          {{ reviewDraft.resubmission ? '去驳回' : '驳回' }}
        </el-button>
        <el-button
          v-if="!reviewDraft.resubmission"
          type="primary"
          :loading="reviewBusy"
          :disabled="reviewNeedsReload"
          @click="openReviewConfirmation('APPROVE')"
        >
          通过
        </el-button>
      </template>
      <template v-else-if="detailTab === 'current' && (closureAction || canAmend)" #footer>
        <el-button
          v-if="closureAction"
          type="danger"
          plain
          @click="openClosure(closureRound, closureAction)"
        >
          {{ EXECUTION_ACTION_LABELS[closureAction] }}政策
        </el-button>
        <el-button v-if="canAmend" type="primary" @click="openAmendment">修改已批政策</el-button>
      </template>
    </el-dialog>

    <el-dialog
      :key="`policy-confirmation-${dialogTarget}`"
      v-model="confirmationOpen"
      :class="[
        isRejection ? 'admin-policy-rejection' : 'admin-policy-approval',
        { 'admin-policy-resubmission': blockedApproval },
      ]"
      :title="isRejection ? '驳回政策' : (blockedApproval?.title ?? '确认通过政策')"
      :width="
        previewRequired && !blockedApproval
          ? 'min(680px, calc(100% - 24px))'
          : 'min(440px, calc(100% - 24px))'
      "
      align-center
      destroy-on-close
      :close-on-click-modal="false"
      :close-on-press-escape="!reviewBusy"
      :show-close="!reviewBusy"
      :lock-scroll="false"
      @opened="rejectionInput?.focus()"
    >
      <template v-if="blockedApproval" #header="{ titleId, titleClass }">
        <div class="review-resubmission-heading">
          <span class="review-resubmission-icon"><AppIcon name="alert" :size="22" /></span>
          <div>
            <h2 :id="titleId" :class="titleClass">{{ blockedApproval.title }}</h2>
            <p>
              {{ reviewConfirmation.policy.policyCode }} · 第
              {{ reviewConfirmation.policy.submissionVersion }} 轮
            </p>
          </div>
        </div>
      </template>
      <el-form v-if="isRejection" label-position="top" @submit.prevent>
        <section v-if="rejectionInstruction" class="review-rejection-instruction">
          <h3>发给运营的驳回说明</h3>
          <p>{{ rejectionInstruction }}</p>
        </section>
        <el-form-item
          :label="rejectionInstruction ? '补充说明（选填）' : '驳回原因'"
          :error="rejectionError"
        >
          <el-input
            ref="rejectionInput"
            v-model="reviewDraft.reason"
            :disabled="reviewBusy"
            type="textarea"
            :rows="4"
            :maxlength="rejectionInstruction ? undefined : 512"
            :show-word-limit="!rejectionInstruction"
            :placeholder="
              rejectionInstruction ? '可补充需要核对的时段或政策单号' : '请输入驳回原因'
            "
          />
          <span v-if="rejectionInstruction" class="review-rejection-count">
            合计 {{ rejectionLength }} / 512 字
          </span>
        </el-form-item>
      </el-form>
      <p v-else-if="blockedApproval" class="review-resubmission-message" role="status">
        {{ blockedApproval.description }}
      </p>
      <p v-else-if="reviewConfirmation">
        确定通过 {{ reviewConfirmation.policy.policyCode }} 第
        {{ reviewConfirmation.policy.submissionVersion }} 轮的采购终审吗？
      </p>
      <template v-if="previewRequired && !blockedApproval">
        <p v-if="previewBusy" role="status">正在核对随单缩期的执行影响…</p>
        <el-alert
          v-else-if="previewError"
          :title="previewError.message"
          type="warning"
          :closable="false"
          show-icon
        >
          <el-button v-if="previewError.status === 409" link type="primary" @click="reloadReview">
            重新读取政策
          </el-button>
          <el-button v-else link type="primary" @click="readApprovalPreview">重新预览</el-button>
        </el-alert>
        <article
          v-for="item in approvalPreview?.executionClosures ?? []"
          :key="item.policyId"
          class="review-closure"
        >
          <h3>{{ EXECUTION_ACTION_LABELS[item.action] }}原单 {{ item.policyCode }}</h3>
          <p v-if="item.action === 'CANCEL'">撤销追溯起点 {{ time(item.effectiveAt) }}</p>
          <p v-else>
            通过后原单截止（含）{{ time(item.requestedEnd) }}，停止执行首秒
            {{ time(item.effectiveAt) }}
          </p>
          <p class="admin-policy-note">申请人填写的原因：{{ item.reason }}</p>
          <PolicyExecutionImpacts :action="item.action" :impacts="item.impacts" />
        </article>
      </template>
      <el-alert
        v-if="reviewMessage"
        :title="reviewMessage"
        type="error"
        :closable="false"
        show-icon
      >
        <el-button v-if="reviewNeedsReload" link type="primary" @click="reloadReview">
          重新读取政策
        </el-button>
      </el-alert>
      <template v-if="blockedApproval" #footer>
        <el-button ref="returnDetailButton" @click="confirmationOpen = false">返回详情</el-button>
        <el-button
          type="primary"
          :disabled="reviewBusy || reviewNeedsReload || !canReview"
          @click="openReviewConfirmation('REJECT')"
        >
          去驳回
        </el-button>
      </template>
      <template v-else #footer>
        <el-button :disabled="reviewBusy" @click="confirmationOpen = false">取消</el-button>
        <el-button
          :type="isRejection ? 'danger' : 'primary'"
          :loading="reviewBusy"
          :disabled="reviewNeedsReload || previewBlocked || Boolean(rejectionError) || !canReview"
          @click="submitReview"
        >
          {{ isRejection ? '确认驳回' : '确认通过' }}
        </el-button>
      </template>
    </el-dialog>
    <PolicyExecutionClosureDialog
      v-if="closureTarget"
      :target="closureTarget"
      @close="closureTarget = null"
      @completed="finishClosure"
      @refresh="refreshExecution"
    />
    <PolicyAmendmentEditor
      v-if="amendmentTarget"
      :detail="amendmentTarget.detail"
      v-bind="amendmentTarget.callbacks"
      @close="closeAmendment"
      @saved="finishAmendment"
    />
  </section>
</template>

<style scoped>
.review-rejection-instruction {
  margin-bottom: 16px;
  padding: 12px 14px;
  border-radius: var(--erp-panel-radius);
  background: var(--erp-subtle);
  line-height: 1.65;
}
.review-rejection-instruction h3 {
  margin: 0 0 4px;
  font-size: 14px;
  color: var(--el-text-color-primary);
}
.review-rejection-count {
  width: 100%;
  margin-top: 4px;
  color: var(--erp-muted);
  font-size: 12px;
  line-height: 1.5;
  text-align: right;
}
.review-closure {
  border-top: 1px solid var(--el-border-color-light);
  padding-top: 8px;
}
.review-closure h3 {
  font-size: 16px;
  margin: 4px 0;
}
.review-closure p {
  margin: 5px 0;
}
</style>
