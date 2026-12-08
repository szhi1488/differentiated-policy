<script setup>
import { computed, onScopeDispose, ref } from 'vue'
import { closePolicyExecution } from '../api/admin-policies'
import { readPolicyReviewRound } from '../api/policy-reviews'
import { EXECUTION_STATUS_LABELS, executionStatusOf, roundClosureAction } from '../constants/policy'
import { createRequestId } from '../utils/request-id'
import AppIcon from './AppIcon.vue'

const props = defineProps({ target: { type: Object, required: true } })
const emit = defineEmits(['close', 'completed', 'refresh'])
const recordVersion = ref(props.target.recordVersion)
const reason = ref('')
const message = ref('')
const state = ref('ready')
const reasonLength = computed(() => Array.from(reason.value.trim()).length)
const saving = computed(() => state.value === 'saving')
const canSubmit = computed(
  () =>
    state.value === 'ready' &&
    props.target.action === 'CANCEL' &&
    Number.isInteger(recordVersion.value) &&
    reasonLength.value > 0 &&
    reasonLength.value <= 512,
)
const controller = new AbortController()
let attempt
onScopeDispose(() => controller.abort())

function handleError(cause, nextState) {
  if (controller.signal.aborted) {
    return
  }
  message.value = cause.message
  if ([401, 403, 404].includes(cause.status)) {
    state.value = 'unavailable'
    emit('refresh')
  } else {
    state.value = nextState
  }
}

async function reloadRound() {
  if (state.value !== 'reload') {
    return
  }
  state.value = 'reading'
  const { id, submissionVersion } = props.target
  try {
    const round = await readPolicyReviewRound(id, submissionVersion, controller.signal)
    if (controller.signal.aborted) {
      return
    }
    if (roundClosureAction(round) !== 'CANCEL') {
      const status = executionStatusOf(round)
      message.value = ['CANCELLED', 'TERMINATED'].includes(status)
        ? `本轮政策${EXECUTION_STATUS_LABELS[status]}。`
        : '本轮的状态或办理资格已变化，请关闭窗口查看最新记录。'
      state.value = 'unavailable'
      emit('refresh')
      return
    }
    recordVersion.value = round.recordVersion
    state.value = 'ready'
    message.value = '已读取本轮最新状态，请再次确认撤销。'
  } catch (cause) {
    handleError(cause, 'reload')
  }
}

async function submit() {
  if (!canSubmit.value) {
    return
  }
  state.value = 'saving'
  message.value = ''
  const { id, submissionVersion } = props.target
  const body = {
    recordVersion: recordVersion.value,
    submissionVersion,
    reason: reason.value.trim(),
  }
  const signature = JSON.stringify(body)
  if (attempt?.signature !== signature) {
    attempt = { signature, key: createRequestId() }
  }
  try {
    await closePolicyExecution(id, body, attempt.key, controller.signal)
    if (!controller.signal.aborted) {
      emit('completed', 'CANCEL')
    }
  } catch (cause) {
    if (cause.status === 409) {
      attempt = undefined
      handleError(cause, 'reload')
    } else {
      handleError(cause, 'ready')
    }
  }
}
</script>

<template>
  <el-dialog
    :model-value="true"
    class="policy-execution-dialog"
    title="撤销政策"
    width="min(480px, calc(100% - 24px))"
    align-center
    :close-on-click-modal="false"
    :close-on-press-escape="!saving"
    :show-close="!saving"
    @close="!saving && $emit('close')"
  >
    <template #header="{ titleId, titleClass }">
      <div class="execution-heading">
        <AppIcon name="document" :size="19" />
        <h2 :id="titleId" :class="titleClass">撤销政策</h2>
      </div>
    </template>
    <section aria-label="办理政策">
      <p class="execution-target">
        <strong>{{ target.policyCode }}</strong>
        <span>第 {{ target.submissionVersion }} 轮</span>
      </p>
      <p class="execution-effect">本轮已执行和计划采用的时段将全部撤销。</p>
    </section>
    <el-form class="execution-form" label-position="top" @submit.prevent>
      <el-form-item
        label="撤销原因"
        required
        :error="reasonLength > 512 ? '撤销原因最多填写 512 字' : ''"
      >
        <template #label>
          撤销原因
          <span class="reason-length" aria-hidden="true">{{ reasonLength }} / 512</span>
        </template>
        <el-input
          v-model="reason"
          type="textarea"
          aria-label="撤销原因"
          aria-required="true"
          :rows="3"
          placeholder="请填写撤销原因"
          :disabled="saving || state === 'unavailable'"
        />
      </el-form-item>
    </el-form>
    <el-alert v-if="message" :title="message" type="warning" :closable="false" show-icon />
    <template #footer>
      <el-button :disabled="saving" @click="$emit('close')">
        {{ state === 'unavailable' ? '关闭' : '取消' }}
      </el-button>
      <el-button
        v-if="state === 'reload' || state === 'reading'"
        type="primary"
        :loading="state === 'reading'"
        @click="reloadRound"
      >
        重新读取本轮
      </el-button>
      <el-button
        v-else-if="state !== 'unavailable'"
        type="danger"
        :loading="saving"
        :disabled="!canSubmit"
        @click="submit"
      >
        确认撤销
      </el-button>
    </template>
  </el-dialog>
</template>

<style>
.policy-execution-dialog {
  display: flex;
  flex-direction: column;
  max-height: calc(100dvh - 24px);
  --el-dialog-border-radius: var(--erp-panel-radius);
  --el-dialog-padding-primary: 0px;
}
.policy-execution-dialog .el-dialog__header {
  margin: 0;
  padding: 15px 46px 15px 18px;
  border-bottom: 1px solid var(--erp-border);
}
.policy-execution-dialog .el-dialog__title {
  font-size: 17px;
  font-weight: 600;
}
.policy-execution-dialog .el-dialog__footer {
  padding: 12px 18px;
  border-top: 1px solid var(--erp-border);
}
.policy-execution-dialog .el-dialog__body {
  display: grid;
  align-content: start;
  gap: 16px;
  min-height: 0;
  padding: 16px 18px;
  overflow-y: auto;
  overflow-wrap: anywhere;
}
</style>
<style scoped>
.execution-heading,
.execution-target {
  display: flex;
  align-items: baseline;
  flex-wrap: wrap;
}
.execution-heading {
  align-items: center;
  gap: 8px;
}
.execution-heading svg {
  color: var(--erp-primary);
}
.execution-target {
  margin: 0;
  gap: 4px 10px;
  color: var(--el-text-color-primary);
  font-variant-numeric: tabular-nums;
}
.execution-target span {
  font-size: 12px;
  color: var(--erp-muted);
}
.execution-target strong {
  font-size: 16px;
  font-weight: 600;
}
.execution-effect {
  margin: 5px 0 0;
  font-size: 13px;
  line-height: 1.6;
}
.execution-form :deep(.el-form-item) {
  margin-bottom: 0;
}
.execution-form :deep(.el-form-item.is-error) {
  margin-bottom: 16px;
}
.execution-form :deep(.el-form-item__label) {
  display: flex;
  align-items: baseline;
  width: 100%;
  margin-bottom: 6px;
  font-weight: 600;
}
.reason-length {
  margin-inline-start: auto;
  color: var(--erp-muted);
  font-size: 12px;
  font-weight: 400;
  font-variant-numeric: tabular-nums;
}
</style>
