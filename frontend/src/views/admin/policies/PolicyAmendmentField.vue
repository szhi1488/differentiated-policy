<script setup>
import { computed, ref, useId } from 'vue'
import { PRICE_BASES } from '../../../constants/policy'
import { amendmentValue, sameFieldValue } from './policy-amendment-draft'

const props = defineProps({
  input: { type: Object, required: true },
  original: { type: String, required: true },
  modelValue: { type: String, required: true },
  disabled: Boolean,
  error: { type: String, default: '' },
})
const emit = defineEmits(['update:modelValue'])
const id = useId()
const control = ref(null)
const changed = computed(() => !sameFieldValue(props.input, props.original, props.modelValue))
const hintId = id + '-original'
const errorId = id + '-error'
const describedBy = computed(
  () => [changed.value && hintId, props.error && errorId].filter(Boolean).join(' ') || undefined,
)
function restore() {
  emit('update:modelValue', props.original)
  control.value?.focus()
}
</script>

<template>
  <div class="amend-field" :class="{ 'has-change': changed, 'has-error': error }">
    <label :for="id">{{ input.label }}</label>
    <select
      v-if="input.field === 'priceBase'"
      :id="id"
      ref="control"
      :aria-label="input.label"
      :aria-describedby="describedBy"
      :aria-invalid="!!error"
      :disabled="disabled"
      :value="modelValue"
      @change="emit('update:modelValue', $event.target.value)"
    >
      <option v-for="[value, label] in PRICE_BASES" :key="value" :value="value">{{ label }}</option>
    </select>
    <el-input
      v-else
      :id="id"
      ref="control"
      :model-value="modelValue"
      :type="input.cardKey ? 'text' : 'datetime-local'"
      :inputmode="input.cardKey ? 'decimal' : undefined"
      :step="input.cardKey ? undefined : '1'"
      :min="input.cardKey ? undefined : '1000-01-01T00:00:00'"
      :max="input.cardKey ? undefined : '9999-12-31T23:59:59'"
      :aria-label="input.label"
      :aria-describedby="describedBy"
      :aria-invalid="!!error"
      :disabled="disabled"
      @update:model-value="emit('update:modelValue', $event)"
    >
      <template v-if="input.unit" #suffix>{{ input.unit }}</template>
    </el-input>
    <div v-if="changed" class="field-original">
      <span :id="hintId">原值 {{ amendmentValue(input, original) }}</span>
      <button v-if="!disabled" type="button" :aria-label="'还原' + input.label" @click="restore">
        还原
      </button>
    </div>
    <p v-if="error" :id="errorId" class="field-error" role="alert">{{ error }}</p>
  </div>
</template>

<style scoped>
.amend-field {
  display: grid;
  min-width: 0;
  align-content: start;
  gap: 5px;
  font-size: 13px;
}
.amend-field label {
  color: #46566b;
  line-height: 1.4;
}
.amend-field select,
.amend-field :deep(.el-input__wrapper) {
  width: 100%;
  min-height: 36px;
  border-radius: var(--el-border-radius-base);
  font-variant-numeric: tabular-nums;
}
.amend-field select {
  border: 1px solid var(--el-border-color);
  padding-inline: 9px;
  background: var(--el-bg-color);
  color: var(--el-text-color-primary);
}
.amend-field :deep(.el-input__inner) {
  color: var(--el-text-color-primary);
  min-width: 0;
  font-variant-numeric: tabular-nums;
}
.amend-field :deep(.el-input__suffix) {
  color: var(--erp-muted);
}
.amend-field.has-change {
  --el-input-border-color: var(--el-color-primary-light-5);
}
.amend-field.has-change select {
  border-color: var(--el-color-primary-light-5);
}
.amend-field.has-error {
  --el-input-border-color: var(--el-color-danger);
  --el-input-focus-border-color: var(--el-color-danger);
}
.amend-field.has-error select {
  border-color: var(--el-color-danger);
}
.amend-field select:focus-visible {
  outline: 2px solid var(--erp-primary);
  outline-offset: 1px;
}
.field-original {
  display: flex;
  flex-wrap: wrap;
  align-items: baseline;
  gap: 2px 8px;
  color: var(--erp-muted);
  font-size: 12px;
  line-height: 1.5;
}
.field-original button {
  border: 0;
  padding: 0 2px;
  background: transparent;
  color: var(--erp-primary);
}
.field-original button:hover {
  text-decoration: underline;
}
.field-error {
  color: var(--el-color-danger-dark-2);
  font-size: 12px;
}
</style>
