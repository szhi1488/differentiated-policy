<script setup>
import { computed, nextTick, ref, watch } from 'vue'
import { PLATFORM_LABELS, VERIFY_LABELS } from '../../../constants/policy'
import { policySceneLabel, policyTime } from '../../../utils/policy-adapter'

const props = defineProps({
  scope: { type: Object, required: true },
  choices: { type: Map, default: () => new Map() },
  confirmed: Boolean,
  disabled: Boolean,
})
defineEmits(['select'])
const rangeNames = { RETAINED: '保留时段', ADDED: '新增时段', REMOVED: '移出时段' }
const time = (value) => policyTime(value).replace('T', ' ')
const codes = (items) => (items.length ? items.join('、') : '无政策执行')

const page = ref(1)
const pageSize = 8
const container = ref(null)
const visible = computed(() =>
  props.scope.segments.slice((page.value - 1) * pageSize, page.value * pageSize),
)
const pending = computed(() =>
  props.confirmed
    ? -1
    : props.scope.segments.findIndex(
        (segment) => segment.selectable && !props.choices.get(segment.key)?.length,
      ),
)
watch([() => props.scope.segments, () => props.confirmed], () => {
  page.value = 1
})
async function locatePending() {
  const index = pending.value
  if (index < 0) {
    return
  }
  page.value = Math.floor(index / pageSize) + 1
  await nextTick()
  container.value?.querySelectorAll('article')[index % pageSize]?.querySelector('input')?.focus()
}
const rows = computed(() =>
  visible.value.map((segment) => {
    const selected = new Set(props.choices.get(segment.key))
    const choosing = !props.confirmed && segment.selectable
    const candidates = segment.candidates ?? []
    const groups = (segment.groups ?? []).map((group, index) => ({
      label:
        (group.verifyType
          ? `${policySceneLabel(group)} · ${VERIFY_LABELS[group.verifyType] ?? group.verifyType}`
          : `第 ${index + 1} 组`) + '（最多选一张）',
      candidates: candidates.filter(({ id }) => group.policyIds.includes(id)),
    }))
    const grouped = new Set(groups.flatMap((group) => group.candidates.map(({ id }) => id)))
    const others = candidates.filter(({ id }) => !grouped.has(id))
    if (others.length) {
      groups.push({ label: groups.length ? '其他候选政策' : '本段候选政策', candidates: others })
    }
    const after = choosing
      ? candidates.filter(({ id }) => selected.has(id)).map(({ policyCode }) => policyCode)
      : segment.afterPolicyCodes
    return { segment, choosing, groups, selected, after }
  }),
)
</script>

<template>
  <section ref="container" class="amendment-scope" aria-label="执行范围">
    <header class="scope-heading">
      <h3>{{ confirmed ? '已确认的叠加范围' : '核对叠加范围' }}</h3>
      <small v-if="scope.asOf">核对时间 {{ time(scope.asOf) }}（北京时间）</small>
      <span v-if="scope.segments.length > pageSize">共 {{ scope.segments.length }} 个时段</span>
      <el-button
        v-if="scope.segments.length > pageSize && pending >= 0"
        link
        type="primary"
        :disabled="disabled"
        @click="locatePending"
      >
        定位待选时段
      </el-button>
    </header>
    <p v-if="scope.executionNotice" class="scope-empty">{{ scope.executionNotice }}</p>
    <p v-else-if="!rows.length" class="scope-empty">本次调整未涉及执行时段。</p>
    <article
      v-for="{ segment, choosing, groups, selected, after } in rows"
      :key="segment.key"
      class="scope-row"
    >
      <header>
        <h4>
          {{ PLATFORM_LABELS[segment.platformCode] ?? segment.platformCode }} ·
          {{ segment.scopeLabel }}
        </h4>
        <span class="range-kind" :class="segment.rangeKind">
          {{ rangeNames[segment.rangeKind] }}
        </span>
      </header>
      <p class="scope-period">
        <time :datetime="segment.from">{{ time(segment.from) }}</time>
        至
        <time :datetime="segment.through">{{ time(segment.through) }}</time>
        （含）
      </p>
      <dl>
        <div>
          <dt>原采用政策</dt>
          <dd>{{ codes(segment.beforePolicyCodes) }}</dd>
        </div>
        <div>
          <dt>{{ confirmed ? '确认后采用政策' : '拟采用政策' }}</dt>
          <dd :aria-label="confirmed ? '确认后采用政策' : '拟采用政策'">
            {{ choosing && !after.length ? '待选择' : codes(after) }}
          </dd>
        </div>
      </dl>
      <div v-if="choosing" class="scope-choices">
        <p>请选择本段采用的政策，至少一张。</p>
        <fieldset v-for="group in groups" :key="group.label" :disabled="disabled">
          <legend>{{ group.label }}</legend>
          <el-checkbox
            v-for="candidate in group.candidates"
            :key="candidate.id"
            :model-value="selected.has(candidate.id)"
            :disabled="disabled"
            @change="$emit('select', segment, candidate.id, $event)"
          >
            {{ candidate.policyCode }}
          </el-checkbox>
        </fieldset>
      </div>
    </article>
    <el-pagination
      v-if="scope.segments.length > pageSize"
      v-model:current-page="page"
      :page-size="pageSize"
      :total="scope.segments.length"
      layout="prev, pager, next"
      :pager-count="5"
      size="small"
      aria-label="执行范围分页"
    />
  </section>
</template>

<style scoped>
.amendment-scope {
  margin-top: 18px;
}
.scope-heading,
.scope-row header {
  display: flex;
  align-items: baseline;
  flex-wrap: wrap;
  gap: 4px 12px;
}
.scope-heading {
  margin-bottom: 10px;
}
.scope-heading h3,
.scope-row h4 {
  margin: 0;
  font-size: 15px;
}
.scope-heading small,
.scope-period,
.scope-row dt,
.scope-choices p,
.scope-empty {
  color: var(--erp-muted);
}
.scope-heading small,
.scope-row dt {
  font-size: 12px;
}
.scope-row,
.scope-empty {
  padding: 12px;
  border: 1px solid var(--erp-border);
  border-radius: var(--erp-panel-radius);
}
.scope-row + .scope-row {
  margin-top: 8px;
}
.amendment-scope .el-pagination {
  justify-content: flex-end;
  margin-top: 10px;
}
.scope-row h4 {
  font-size: 14px;
}
.range-kind {
  padding: 2px 6px;
  border-radius: 4px;
  color: var(--erp-muted);
  background: var(--erp-subtle);
  font-size: 12px;
}
.range-kind.ADDED {
  background: var(--el-color-primary-light-9);
  color: var(--erp-primary);
}
.range-kind.REMOVED {
  background: var(--el-color-warning-light-9);
  color: var(--el-color-warning-dark-2);
}
.scope-period {
  margin: 6px 0;
  font-variant-numeric: tabular-nums;
}
.scope-period time {
  display: inline-block;
}
.scope-row dl {
  display: grid;
  grid-template-columns: repeat(2, minmax(0, 1fr));
  gap: 4px 12px;
  margin: 8px 0 0;
}
.scope-row dd {
  margin: 2px 0 0;
}
.scope-choices {
  margin-top: 10px;
  padding-top: 6px;
  border-top: 1px dashed var(--erp-border);
}
.scope-choices p {
  margin: 2px 0 6px;
  font-size: 13px;
}
.scope-choices fieldset {
  min-width: 0;
  margin: 4px 0 0;
  padding: 0;
  border: 0;
}
.scope-choices legend {
  padding: 0;
  font-size: 12px;
}
.scope-choices :deep(.el-checkbox) {
  height: auto;
  min-height: 32px;
  margin: 0 14px 0 0;
  max-width: 100%;
  white-space: normal;
}
@media (max-width: 500px) {
  .scope-row dl {
    grid-template-columns: minmax(0, 1fr);
  }
  .scope-choices :deep(.el-checkbox) {
    min-height: 40px;
  }
}
</style>
