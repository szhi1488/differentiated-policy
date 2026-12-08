<script setup>
import { computed, onScopeDispose, ref, shallowRef } from 'vue'
import { readPolicy, withdrawPolicy } from '../../../api/policies'
import { policyCanWithdraw, policyStatusLabel } from '../../../constants/policy'

const props = defineProps({ policy: { type: Object, required: true } })
const emit = defineEmits(['close', 'withdrawn', 'refresh', 'writing'])
const current = shallowRef(props.policy)
const reason = ref('')
const busy = ref(false)
const needsCheck = ref(false)
const message = ref('')
const checked = ref(false)
const reasonLength = computed(() => Array.from(reason.value.trim()).length)
const ready = computed(
  () =>
    policyCanWithdraw(current.value) &&
    !busy.value &&
    !needsCheck.value &&
    reasonLength.value <= 512,
)
const controller = new AbortController()
onScopeDispose(() => controller.abort())

async function recheck() {
  if (busy.value) {
    return
  }
  busy.value = true
  checked.value = false
  try {
    const fresh = await readPolicy(props.policy.id, controller.signal)
    if (controller.signal.aborted) {
      return
    }
    if (
      fresh.id !== props.policy.id ||
      fresh.submissionVersion !== props.policy.submissionVersion
    ) {
      throw new Error('申请已进入其他轮次，请关闭此窗口查看最新记录。')
    }
    if (fresh.status === 'WITHDRAWN') {
      emit('withdrawn')
      return
    }
    current.value = fresh
    needsCheck.value = false
    checked.value = policyCanWithdraw(fresh)
    message.value = checked.value
      ? '已核对本轮状态，请再次确认撤回。'
      : `本轮${policyStatusLabel(fresh) ?? '状态已变化'}，当前不能撤回。`
    emit('refresh')
  } catch (error) {
    message.value = error.message
  } finally {
    busy.value = false
  }
}

async function withdraw() {
  if (!ready.value) {
    return
  }
  busy.value = true
  checked.value = false
  emit('writing', true)
  try {
    const { id, recordVersion, submissionVersion } = current.value
    const note = reason.value.trim()
    const result = await withdrawPolicy(
      id,
      { recordVersion, submissionVersion, ...(note ? { reason: note } : {}) },
      controller.signal,
    )
    if (controller.signal.aborted) {
      return
    }
    if (
      result?.id !== id ||
      result.submissionVersion !== submissionVersion ||
      result.status !== 'WITHDRAWN'
    ) {
      throw new Error('未收到本轮撤回结果，请重新核对本轮。')
    }
    emit('withdrawn')
  } catch (error) {
    if (!controller.signal.aborted) {
      needsCheck.value = true
      message.value = error.message
      emit('refresh')
    }
  } finally {
    busy.value = false
    emit('writing', false)
  }
}
</script>

<template>
  <el-dialog
    :model-value="true"
    title="撤回本轮申请"
    width="min(460px, calc(100% - 24px))"
    align-center
    :close-on-click-modal="false"
    :close-on-press-escape="!busy"
    :show-close="!busy"
    @close="$emit('close')"
  >
    <p class="withdraw-summary">{{ policy.policyCode }} · 第 {{ policy.submissionVersion }} 轮</p>
    <p>撤回后，本轮审核结束。可在「我的提交」继续编辑并用原单号重新提交。</p>
    <el-form label-position="top" @submit.prevent>
      <el-form-item
        label="撤回原因（选填）"
        :error="reasonLength > 512 ? '撤回原因最多填写 512 字' : ''"
      >
        <el-input
          v-model="reason"
          type="textarea"
          aria-label="撤回原因"
          :rows="3"
          placeholder="最多 512 字"
          :disabled="busy"
        />
      </el-form-item>
    </el-form>
    <el-alert
      v-if="message"
      :title="message"
      :type="checked ? 'info' : 'warning'"
      :closable="false"
      show-icon
    />
    <template #footer>
      <el-button :disabled="busy" @click="$emit('close')">取消</el-button>
      <el-button v-if="needsCheck" type="primary" :loading="busy" @click="recheck">
        重新核对本轮
      </el-button>
      <el-button v-else type="danger" :loading="busy" :disabled="!ready" @click="withdraw">
        确认撤回
      </el-button>
    </template>
  </el-dialog>
</template>

<style scoped>
.withdraw-summary {
  margin-top: 0;
  font-weight: 600;
  overflow-wrap: anywhere;
}
</style>
