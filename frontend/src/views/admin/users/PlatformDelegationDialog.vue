<script setup>
import { computed, ref, shallowRef, watch } from 'vue'
import { ElMessage } from 'element-plus'
import AppIcon from '../../../components/AppIcon.vue'
import DelegationCutoffField from './DelegationCutoffField.vue'
import { endDelegation, readDelegations, startDelegation } from '../../../api/admin-users'
import { useLatestQuery } from '../../../composables/useLatestQuery'
import { useReviewerSelectionWrite } from '../../../composables/useReviewerSelectionWrite'

const props = defineProps({
  team: { type: Object, required: true },
  label: { type: String, required: true },
  refresh: { type: Function, required: true },
})
const emit = defineEmits(['close', 'saved'])
const backup = ref('')
const endAt = ref('')
const calendarOpen = ref(false)
// 固定管理员正在办理的版本、动作及目标。列表自动刷新只提供对照。
const reviewedTeam = shallowRef(props.team)
const readAfterFailure = ref(false)
const refreshing = ref(false)
const candidates = computed(() =>
  reviewedTeam.value.members.filter((m) => m.memberKind === 'BACKUP' && m.canSubmit && m.eligible),
)
const primary = computed(() =>
  reviewedTeam.value.members.find((m) => m.memberKind === 'SUBMITTER' && m.eligible && m.canSubmit),
)
const active = computed(() => reviewedTeam.value.activeDelegation)
const history = useLatestQuery()
const { data: entries, error: historyError, loading: historyLoading } = history
const { saving, needsReload, error, reset, run } = useReviewerSelectionWrite()
const needsReview = computed(
  () =>
    needsReload.value ||
    reviewedTeam.value.version !== props.team.version ||
    active.value?.id !== props.team.activeDelegation?.id,
)
const latestName = computed(
  () =>
    props.team.members.find((m) => m.userId === props.team.currentSubmitterId)?.name ?? '待分配',
)
const busy = computed(() => saving.value || refreshing.value)
const cutoffExpired = ref(false)
function checkCutoff() {
  cutoffExpired.value = !!endAt.value && Date.parse(endAt.value + '+08:00') <= Date.now()
}
watch(endAt, checkCutoff, { flush: 'sync' })
const canStart = computed(
  () =>
    primary.value &&
    candidates.value.some((m) => m.userId === backup.value) &&
    endAt.value &&
    !calendarOpen.value &&
    !cutoffExpired.value,
)
const reasons = { EXPIRED: '自然到期', MANUAL: '提前结束', QUALIFICATION_CHANGED: '分工资格变化' }
const displayTime = (value) => value?.replace('T', ' ') ?? '—'
function loadHistory() {
  return history.run((signal) => readDelegations(props.team, signal))
}
watch(() => [props.team.version, props.team.activeDelegation?.id], loadHistory, { immediate: true })

async function reviewCurrent() {
  if (refreshing.value) {
    return
  }
  refreshing.value = true
  try {
    readAfterFailure.value = await props.refresh()
  } finally {
    refreshing.value = false
  }
}
function acceptLatest() {
  if (busy.value || (needsReload.value && !readAfterFailure.value)) {
    return
  }
  reviewedTeam.value = props.team
  readAfterFailure.value = false
  reset()
}
async function save() {
  checkCutoff()
  if (busy.value || needsReview.value || (!active.value && !canStart.value)) {
    return
  }
  readAfterFailure.value = false
  const id = active.value?.id
  await run(
    (signal) =>
      id
        ? endDelegation(reviewedTeam.value, id, signal)
        : startDelegation(reviewedTeam.value, backup.value, endAt.value, signal),
    () => {
      ElMessage.success(id ? '替班已结束' : '替班已启用')
      emit('saved')
    },
  )
  if (needsReload.value) {
    await reviewCurrent()
  }
}
</script>

<template>
  <el-dialog
    model-value
    title="替班管理"
    class="delegation-dialog"
    width="min(660px, calc(100% - 24px))"
    align-center
    append-to-body
    :show-close="!busy"
    :close-on-press-escape="!busy"
    :close-on-click-modal="false"
    @update:model-value="!$event && !busy && emit('close')"
  >
    <template #header="{ titleId, titleClass }">
      <div class="delegation-heading">
        <span class="heading-icon"><AppIcon name="users" :size="19" /></span>
        <h2 :id="titleId" :class="titleClass">替班管理</h2>
      </div>
    </template>
    <dl class="assignment-context">
      <div>
        <dt>渠道平台</dt>
        <dd>{{ label }}</dd>
      </div>
      <div>
        <dt>日常主办</dt>
        <dd>{{ primary?.name ?? '待分配' }}</dd>
      </div>
    </dl>
    <section v-if="active" class="active-delegation" aria-label="当前替班">
      <header class="record-heading">
        <h3>
          {{ needsReview ? '原替班人' : '当前提交人' }}
          <strong>{{ active.backupUserName }}</strong>
        </h3>
        <span class="shift-status" :class="{ current: !needsReview }">
          {{ needsReview ? '待核对' : '替班中' }}
        </span>
      </header>
      <p>
        替班至
        <time>{{ displayTime(active.endAt) }}</time>
        （北京时间）
      </p>
    </section>
    <el-form
      v-else-if="primary && candidates.length"
      class="delegation-form"
      label-position="top"
      :disabled="busy"
      @submit.prevent
    >
      <el-form-item label="替班运营" for="delegation-backup">
        <el-select
          id="delegation-backup"
          v-model="backup"
          aria-label="替班运营"
          popper-class="delegation-backup-options"
          placeholder="选择一位备班候选"
        >
          <el-option v-for="m in candidates" :key="m.userId" :value="m.userId" :label="m.name">
            <span class="backup-option">
              {{ m.name }}
              <small>账号 ID {{ m.userId }}</small>
            </span>
          </el-option>
          <template #label="{ label: name, value }">
            {{ name }}
            <small class="selected-id">ID {{ value }}</small>
          </template>
        </el-select>
      </el-form-item>
      <el-form-item label="截止时间" for="delegation-cutoff">
        <template #label>
          截止时间
          <span class="time-zone">北京时间</span>
        </template>
        <DelegationCutoffField
          v-model="endAt"
          :disabled="busy"
          @calendar-open-change="calendarOpen = $event"
        />
        <p v-if="cutoffExpired" class="cutoff-error" role="alert">截止时间须晚于当前北京时间。</p>
      </el-form-item>
    </el-form>
    <el-alert
      v-else
      title="请先在「分配」中设置日常主办和具备填报资格的备班候选。"
      type="info"
      :closable="false"
      show-icon
    />
    <el-alert
      v-if="error || needsReview"
      class="delegation-warning"
      :title="error || '平台分工已变化，请核对最新安排。'"
      type="warning"
      :closable="false"
      show-icon
    >
      <el-button
        v-if="needsReload && !readAfterFailure"
        link
        :loading="refreshing"
        @click="reviewCurrent"
      >
        重新读取分工
      </el-button>
      <template v-else-if="needsReview">
        <p>
          最新提交人 {{ latestName }}
          <template v-if="team.activeDelegation">
            ，替班从 {{ displayTime(team.activeDelegation.startedAt) }} 至
            {{ displayTime(team.activeDelegation.endAt) }}
          </template>
          <template v-else>，当前没有生效的替班</template>
          。
        </p>
        <el-button link type="primary" :disabled="busy" @click="acceptLatest">
          已核对最新分工
        </el-button>
      </template>
    </el-alert>
    <section class="delegation-history" aria-label="替班记录">
      <div class="history-heading">
        <h3>
          <AppIcon name="history" :size="16" />
          替班记录
        </h3>
        <span v-if="entries?.length">{{ entries.length }} 条</span>
      </div>
      <el-alert v-if="historyError" :title="historyError.message" type="error" :closable="false">
        <el-button link @click="loadHistory">重新读取记录</el-button>
      </el-alert>
      <p v-else-if="historyLoading" class="history-message" role="status">正在读取记录…</p>
      <p v-else-if="!entries?.length" class="history-message">暂无替班记录</p>
      <ol v-else>
        <li v-for="record in entries" :key="record.id">
          <div class="record-heading">
            <strong>
              {{ record.primaryUserName }}
              <span class="handover">→</span>
              {{ record.backupUserName }}
            </strong>
            <span class="shift-status" :class="{ current: !record.endReason }">
              {{ record.endReason ? reasons[record.endReason] : '替班中' }}
            </span>
          </div>
          <dl class="record-details">
            <div>
              <dt>启用时间</dt>
              <dd>{{ displayTime(record.startedAt) }}</dd>
            </div>
            <div>
              <dt>启用人</dt>
              <dd>{{ record.startedByName }}</dd>
            </div>
            <div>
              <dt>计划截止</dt>
              <dd>{{ displayTime(record.endAt) }}</dd>
            </div>
            <div v-if="record.endedAt">
              <dt>实际结束</dt>
              <dd>{{ displayTime(record.endedAt) }}</dd>
            </div>
            <div v-if="record.endedByName">
              <dt>结束办理人</dt>
              <dd>{{ record.endedByName }}</dd>
            </div>
          </dl>
        </li>
      </ol>
    </section>
    <template #footer>
      <p v-if="primary && (active || candidates.length) && !needsReview" class="shift-effect">
        <AppIcon name="history" :size="14" />
        {{ active ? '提前结束后，日常主办恢复提交权限。' : '启用后立即交接，到期自动恢复主办。' }}
      </p>
      <div class="dialog-actions">
        <el-button :disabled="busy" @click="emit('close')">关闭</el-button>
        <el-button
          v-if="active || (primary && candidates.length)"
          type="primary"
          :loading="saving"
          :disabled="busy || needsReview || (!active && !canStart)"
          @click="save"
        >
          {{ active ? '提前结束' : '启用替班' }}
        </el-button>
      </div>
    </template>
  </el-dialog>
</template>
<style>
.delegation-dialog.el-dialog {
  --el-dialog-padding-primary: 0px;
  display: flex;
  flex-direction: column;
  max-height: calc(100vh - 24px);
  max-height: calc(100dvh - 24px);
  border-radius: 10px;
  overflow: hidden;
}
.delegation-dialog .el-dialog__header,
.delegation-dialog .el-dialog__footer {
  flex: none;
  margin: 0;
  padding: 14px 22px;
}
.delegation-dialog .el-dialog__header {
  padding-right: 48px;
  border-bottom: 1px solid var(--erp-border);
}
.delegation-dialog .el-dialog__headerbtn {
  top: 8px;
  right: 8px;
}
.delegation-dialog .el-dialog__body {
  min-height: 0;
  padding: 18px 22px;
  overflow-y: auto;
  overscroll-behavior: contain;
}
.delegation-dialog .el-dialog__footer {
  display: flex;
  align-items: center;
  justify-content: flex-end;
  gap: 8px 16px;
  flex-wrap: wrap;
  border-top: 1px solid var(--erp-border);
  background: #fafbfd;
}
@media (max-width: 560px) {
  .delegation-dialog .el-dialog__body,
  .delegation-dialog .el-dialog__footer {
    padding: 12px 14px;
  }
  .delegation-dialog .el-dialog__header {
    padding: 12px 46px 12px 14px;
  }
}
</style>
<style scoped>
.delegation-heading,
.history-heading,
.history-heading h3,
.record-heading,
.shift-effect,
.backup-option {
  display: flex;
  align-items: center;
  gap: 8px;
}
.heading-icon {
  display: grid;
  place-items: center;
  width: 32px;
  height: 32px;
  color: var(--erp-primary);
  border-radius: 6px;
  background: #edf3fd;
}
.delegation-heading h2 {
  margin: 0;
  color: #203651;
  font-size: 18px;
  font-weight: 650;
}
.assignment-context {
  display: grid;
  grid-template-columns: minmax(0, 1.2fr) minmax(0, 1fr);
  margin: 0 0 18px;
  padding: 12px 16px;
  border: 1px solid #dce5ef;
  border-radius: var(--erp-panel-radius);
  background: #f5f8fc;
}
.assignment-context > div + div {
  padding-left: 16px;
  border-left: 1px solid #dce5ef;
}
.assignment-context dt,
.record-details dt,
.time-zone,
.selected-id,
.backup-option small,
.history-heading > span,
.shift-effect {
  color: var(--erp-muted);
  font-size: 12px;
  font-weight: 400;
}
.assignment-context dd {
  margin: 4px 12px 0 0;
  color: #233955;
  font-size: 15px;
  font-weight: 600;
  overflow-wrap: anywhere;
}
.delegation-form {
  display: grid;
  gap: 14px;
}
.delegation-form :deep(.el-form-item) {
  margin: 0;
}
.delegation-form :deep(.el-form-item__label) {
  margin-bottom: 6px;
  font-weight: 600;
  color: #2f4159;
}
.time-zone,
.selected-id {
  margin-left: 6px;
}
.backup-option,
.record-heading,
.history-heading {
  justify-content: space-between;
}
.cutoff-error {
  margin: 5px 0 0;
  color: #b5312c;
  font-size: 12px;
  line-height: 1.45;
}
.active-delegation {
  padding: 12px 14px;
  border-left: 3px solid #35866b;
  background: #f1f8f5;
}
.active-delegation p {
  margin: 6px 0 0;
  color: var(--erp-muted);
  font-variant-numeric: tabular-nums;
}
.record-heading h3,
.history-heading h3 {
  margin: 0;
  color: #263b54;
  font-size: 14px;
  font-weight: 600;
}
.record-heading strong {
  overflow-wrap: anywhere;
}
.active-delegation strong {
  margin-left: 6px;
}
.delegation-history,
.delegation-warning {
  margin-top: 16px;
}
.history-heading {
  padding-top: 14px;
  border-top: 1px solid var(--erp-border);
  margin-bottom: 10px;
}
.history-heading svg,
.handover {
  color: var(--erp-muted);
}
.history-message,
.delegation-history ol {
  margin: 0;
  border: 1px solid var(--erp-border);
  border-radius: var(--erp-panel-radius);
}
.history-message {
  padding: 12px;
  color: var(--erp-muted);
  text-align: center;
  font-size: 13px;
}
.delegation-history ol {
  list-style: none;
  padding: 0;
}
.delegation-history li {
  padding: 10px 14px;
}
.delegation-history li + li {
  border-top: 1px solid var(--erp-border);
}
.shift-status {
  flex: none;
  padding: 2px 7px;
  border-radius: 4px;
  color: #526477;
  background: #eef2f6;
  font-size: 12px;
}
.shift-status.current {
  color: #17654c;
  background: #dff2e9;
}
.record-details {
  display: grid;
  grid-template-columns: repeat(2, minmax(0, 1fr));
  gap: 4px 16px;
  margin: 8px 0 0;
  font-size: 12px;
}
.record-details > div {
  display: flex;
  gap: 8px;
}
.record-details dt {
  flex: none;
}
.record-details dd {
  margin: 0;
  font-variant-numeric: tabular-nums;
  overflow-wrap: anywhere;
}
.dialog-actions {
  display: flex;
  margin-left: auto;
}
.shift-effect {
  margin: 0 auto 0 0;
  gap: 5px;
  text-align: left;
  line-height: 1.45;
}
.shift-effect svg {
  flex: none;
}
@media (max-width: 560px) {
  .assignment-context {
    padding: 10px 12px;
  }
  .record-details {
    grid-template-columns: minmax(0, 1fr);
  }
  .shift-effect {
    flex-basis: 100%;
  }
}
</style>
