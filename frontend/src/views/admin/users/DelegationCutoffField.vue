<script setup>
import { computed, onBeforeUnmount, ref, watch } from 'vue'
import { queryDate } from '../../../utils/query'
import { timelineTimeFromValue } from '../../../utils/subsidy-timeline'

const props = defineProps({ modelValue: { type: String, required: true }, disabled: Boolean })
const emit = defineEmits(['update:modelValue', 'calendar-open-change'])
const field = ref(null)
const calendarButton = ref(null)
const calendarOpen = ref(false)
const calendarDate = ref('')
const calendarTime = ref([])
const calendarToday = ref('')
const timeUnits = [
  { label: '时', name: '小时', count: 24 },
  { label: '分', name: '分钟', count: 60 },
  { label: '秒', name: '秒钟', count: 60 },
]
const completeTime = computed(() => calendarTime.value.every((part) => part !== ''))
const date = ref('')
const time = ref('')
const dateTouched = ref(false)
const timeTouched = ref(false)
const validTime = computed(() => /^(?:[01]\d|2[0-3]):[0-5]\d:[0-5]\d$/.test(time.value))
const value = computed(() =>
  queryDate(date.value) && validTime.value ? date.value + 'T' + time.value : '',
)
const dateError = computed(() => dateTouched.value && !!date.value && !queryDate(date.value))
const timeError = computed(() => timeTouched.value && !!time.value && !validTime.value)

watch(
  () => props.modelValue,
  (next) => {
    // 草稿未填全时，父表单收到空值。回显这个空值时保留正在输入的两栏。
    if (next !== value.value) {
      date.value = next.slice(0, 10)
      time.value = next.slice(11)
      dateTouched.value = false
      timeTouched.value = false
      calendarOpen.value = false
    }
  },
  { immediate: true },
)
function setDraft(nextDate, nextTime) {
  if (props.disabled) {
    return
  }
  date.value = nextDate
  time.value = nextTime
  calendarOpen.value = false
  emit('update:modelValue', value.value)
}
const beijingDate = (days = 0) => timelineTimeFromValue(Date.now() + days * 86400000).slice(0, 10)
function isBeijingToday(cell) {
  return (
    !cell.renderText && cell.text <= 31 && cell.dayjs?.format('YYYY-MM-DD') === calendarToday.value
  )
}
function useDayEnd(days) {
  setDraft(beijingDate(days), '23:59:59')
}
function toggleCalendar() {
  if (!calendarOpen.value) {
    calendarToday.value = beijingDate()
    calendarDate.value = queryDate(date.value) || calendarToday.value
    const parts = (time.value || '23:59:59').split(':')
    calendarTime.value = timeUnits.map(({ count }, index) => {
      const part = parts[index]
      return /^\d{1,2}$/.test(part) && Number(part) < count ? part.padStart(2, '0') : ''
    })
  }
  calendarOpen.value = !calendarOpen.value
}
function closeCalendar() {
  calendarOpen.value = false
  calendarButton.value?.focus()
}
function confirmTime() {
  if (!completeTime.value) {
    return
  }
  setDraft(calendarDate.value, calendarTime.value.join(':'))
  closeCalendar()
}
function cancelOnEscape(event) {
  if (event.key === 'Escape') {
    event.preventDefault()
    event.stopPropagation()
    closeCalendar()
  }
}
watch(calendarOpen, (open, _, onCleanup) => {
  emit('calendar-open-change', open)
  if (open) {
    const scope = field.value.closest('[role="dialog"]') ?? field.value
    scope.addEventListener('keydown', cancelOnEscape, true)
    let timer
    function updateToday() {
      calendarToday.value = beijingDate()
      const midnight = Date.parse(calendarToday.value + 'T00:00:00+08:00') + 86400000
      timer = setTimeout(updateToday, midnight - Date.now())
    }
    updateToday()
    onCleanup(() => {
      scope.removeEventListener('keydown', cancelOnEscape, true)
      clearTimeout(timer)
    })
  }
})
watch(
  () => props.disabled,
  (disabled) => {
    if (disabled) {
      calendarOpen.value = false
    }
  },
)
onBeforeUnmount(() => {
  if (calendarOpen.value) {
    emit('calendar-open-change', false)
  }
})
</script>

<template>
  <div ref="field" class="cutoff-field">
    <div class="cutoff-inputs">
      <el-input
        id="delegation-cutoff"
        :model-value="date"
        aria-label="截止日期"
        placeholder="年-月-日"
        maxlength="10"
        :aria-describedby="dateError ? 'cutoff-date-error' : undefined"
        :aria-invalid="dateError"
        :disabled="disabled"
        @blur="dateTouched = true"
        @update:model-value="setDraft($event, time)"
      />
      <el-input
        :model-value="time"
        aria-label="截止时刻"
        placeholder="时:分:秒"
        maxlength="8"
        :aria-describedby="timeError ? 'cutoff-time-error' : undefined"
        :aria-invalid="timeError"
        :disabled="disabled"
        @blur="timeTouched = true"
        @update:model-value="setDraft(date, $event)"
      />
    </div>
    <p v-if="dateError" id="cutoff-date-error" class="cutoff-error">
      请输入有效日期，格式为 YYYY-MM-DD。
    </p>
    <p v-if="timeError" id="cutoff-time-error" class="cutoff-error">
      请按 24 小时制输入时、分、秒，例如 18:30:00。
    </p>
    <div class="cutoff-shortcuts">
      <button
        ref="calendarButton"
        type="button"
        aria-label="选择截止日期和时间"
        :aria-expanded="calendarOpen"
        :aria-controls="calendarOpen ? 'cutoff-calendar' : undefined"
        :disabled="disabled"
        class="calendar-toggle"
        @click="toggleCalendar"
      >
        选择截止日期和时间
      </button>
      <el-button size="small" plain :disabled="disabled" @click="useDayEnd(0)">今天结束</el-button>
      <el-button size="small" plain :disabled="disabled" @click="useDayEnd(1)">明天结束</el-button>
    </div>
    <div v-if="calendarOpen" id="cutoff-calendar" class="cutoff-calendar">
      <div class="calendar-editors">
        <el-date-picker-panel
          v-model="calendarDate"
          type="date"
          value-format="YYYY-MM-DD"
          :border="false"
        >
          <template #default="cell">
            <div class="el-date-table-cell">
              <span
                class="el-date-table-cell__text"
                :title="isBeijingToday(cell) ? '北京时间今天' : undefined"
              >
                {{ cell.renderText ?? cell.text }}
              </span>
            </div>
          </template>
        </el-date-picker-panel>
        <div class="calendar-clock">
          <label v-for="(unit, index) in timeUnits" :key="unit.name">
            <span>{{ unit.label }}</span>
            <select v-model="calendarTime[index]" :aria-label="'选择' + unit.name" size="5">
              <option v-if="calendarTime[index] === ''" value="" disabled>—</option>
              <option v-for="n in unit.count" :key="n" :value="String(n - 1).padStart(2, '0')">
                {{ String(n - 1).padStart(2, '0') }}
              </option>
            </select>
          </label>
        </div>
      </div>
      <div class="calendar-actions">
        <span aria-live="polite">
          已选 {{ calendarDate }} {{ calendarTime.map((part) => part || '—').join(':') }}
        </span>
        <el-button size="small" type="primary" plain :disabled="!completeTime" @click="confirmTime">
          使用所选时间
        </el-button>
      </div>
    </div>
  </div>
</template>

<style scoped>
.cutoff-field {
  container-type: inline-size;
  width: 100%;
  min-width: 0;
  display: grid;
  gap: 8px;
  line-height: 1.5;
}
.cutoff-inputs {
  display: grid;
  grid-template-columns: minmax(0, 3fr) minmax(0, 2fr);
  gap: 8px;
}
.cutoff-inputs :deep(.el-input__inner),
.calendar-actions span {
  font-variant-numeric: tabular-nums;
}
.calendar-toggle {
  border: 1px solid var(--el-color-primary-light-7);
  border-radius: 4px;
  padding: 2px 8px;
  background: var(--el-color-primary-light-9);
  color: var(--erp-primary);
  font-size: 12px;
  white-space: nowrap;
}
.calendar-toggle:disabled {
  color: var(--el-disabled-text-color);
  cursor: not-allowed;
}
.cutoff-error {
  color: var(--el-color-danger-dark-2);
  font-size: 12px;
}
.cutoff-shortcuts {
  display: flex;
  flex-wrap: wrap;
  gap: 6px;
}
.cutoff-shortcuts .el-button + .el-button {
  margin-left: 0;
}
.cutoff-calendar {
  min-width: 0;
  border: 1px solid var(--erp-border);
  border-radius: 6px;
  background: var(--el-bg-color);
}
.calendar-editors {
  display: grid;
  grid-template-columns: minmax(0, 3fr) minmax(0, 2fr);
}
.cutoff-calendar :deep(.el-date-picker) {
  width: 100%;
  box-shadow: none;
}
.cutoff-calendar :deep(.el-picker-panel__content) {
  width: auto;
  margin: 6px 10px;
}
.cutoff-calendar :deep(.el-date-table td) {
  padding: 1px 0;
}
.cutoff-calendar :deep(td.today:not(.current) .el-date-table-cell__text) {
  color: inherit;
}
.cutoff-calendar :deep(td.today .el-date-table-cell__text) {
  font-weight: inherit;
}
.cutoff-calendar :deep(.el-date-table-cell__text[title]) {
  text-decoration: underline;
  text-underline-offset: 3px;
}
.calendar-clock {
  display: grid;
  grid-template-columns: repeat(3, minmax(0, 1fr));
  gap: 4px;
  padding: 12px 8px;
  border-left: 1px solid var(--erp-border);
}
.calendar-clock label {
  min-width: 0;
  display: flex;
  flex-direction: column;
  gap: 8px;
  text-align: center;
  color: var(--erp-muted);
}
.calendar-clock select {
  flex: 1;
  width: 100%;
  min-height: 0;
  border: 1px solid var(--el-border-color);
  border-radius: 4px;
  scrollbar-width: thin;
  color: var(--el-text-color-regular);
  background: var(--el-bg-color);
  font-variant-numeric: tabular-nums;
}
.calendar-clock option {
  padding: 3px 0;
  text-align: center;
}
@media (forced-colors: none) {
  .calendar-clock option:checked {
    background: var(--erp-primary) linear-gradient(var(--erp-primary), var(--erp-primary));
    color: white;
    font-weight: 600;
  }
}
.calendar-clock select:focus-visible {
  outline: 2px solid var(--erp-primary);
  outline-offset: 1px;
}
.calendar-actions {
  display: flex;
  flex-wrap: wrap;
  align-items: center;
  justify-content: space-between;
  gap: 6px;
  padding: 8px 12px;
  border-top: 1px solid var(--erp-border);
  color: var(--erp-muted);
}
@media (max-width: 370px) {
  .cutoff-inputs {
    grid-template-columns: minmax(0, 1fr);
  }
}
@container (max-width: 440px) {
  .calendar-editors {
    grid-template-columns: minmax(0, 1fr);
  }
  .calendar-clock {
    border-left: 0;
    border-top: 1px solid var(--erp-border);
    padding-block: 6px;
  }
  .calendar-clock label {
    gap: 2px;
  }
  .calendar-clock select {
    height: 72px;
    flex: auto;
  }
}
</style>
