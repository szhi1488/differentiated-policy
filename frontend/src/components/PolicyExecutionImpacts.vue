<script setup>
import { computed, ref, watch } from 'vue'
import { EXECUTION_ACTION_LABELS, PLATFORM_LABELS } from '../constants/policy'
import { policyTime } from '../utils/policy-adapter'

const props = defineProps({
  impacts: { type: Array, required: true },
  action: { type: String, required: true },
})
const page = ref(1)
const pageSize = 8
const onlyGaps = ref(false)
const outcomeLabels = { gap: '新增空档', changed: '政策变更', same: '执行不变' }
const actionLabel = computed(() => EXECUTION_ACTION_LABELS[props.action])
const time = (date) => policyTime(date).replace('T', ' ')

// 同一平台、商品或配置可以覆盖多个时段。统计按服务端的每条明细计算。
function outcomeOf(impact) {
  const before = new Set(impact.beforePolicyCodes)
  const after = new Set(impact.afterPolicyCodes)
  if (before.size && !after.size) {
    return 'gap'
  }
  if (before.size === after.size && [...before].every((code) => after.has(code))) {
    return 'same'
  }
  return 'changed'
}
const rows = computed(() =>
  props.impacts.map((impact) => ({ ...impact, outcome: outcomeOf(impact) })),
)
const summary = computed(() => {
  const counts = { gap: 0, changed: 0, same: 0 }
  const platforms = new Set()
  for (const row of rows.value) {
    counts[row.outcome]++
    platforms.add(row.platformCode)
  }
  return { ...counts, platforms: platforms.size }
})
const canFilter = computed(
  () =>
    rows.value.length > pageSize && summary.value.gap > 0 && summary.value.gap < rows.value.length,
)
const filtered = computed(() =>
  canFilter.value && onlyGaps.value
    ? rows.value.filter((row) => row.outcome === 'gap')
    : rows.value,
)
const visible = computed(() =>
  filtered.value.slice((page.value - 1) * pageSize, page.value * pageSize),
)
watch(onlyGaps, () => {
  page.value = 1
})
watch(
  () => props.impacts,
  () => {
    onlyGaps.value = false
    page.value = 1
  },
)
</script>

<template>
  <section aria-label="执行影响范围" class="execution-impacts">
    <header class="impact-heading">
      <h3>{{ actionLabel }}影响</h3>
      <span v-if="rows.length">{{ summary.platforms }} 个平台 · 共 {{ rows.length }} 项明细</span>
      <span class="impact-zone">北京时间</span>
    </header>
    <p v-if="!rows.length" class="impact-empty">本次操作未涉及有政策执行的时段。</p>
    <template v-else>
      <dl aria-label="执行影响汇总" class="impact-summary">
        <div :class="{ 'has-gaps': summary.gap > 0 }">
          <dt>新增空档</dt>
          <dd>
            <strong>{{ summary.gap }}</strong>
            项
          </dd>
        </div>
        <div>
          <dt>政策变更</dt>
          <dd>
            <strong>{{ summary.changed }}</strong>
            项
          </dd>
        </div>
        <div>
          <dt>执行不变</dt>
          <dd>
            <strong>{{ summary.same }}</strong>
            项
          </dd>
        </div>
      </dl>
      <div class="impact-ledger">
        <div v-if="canFilter" class="impact-filter">
          <el-checkbox v-model="onlyGaps" size="small">只看新增空档</el-checkbox>
        </div>
        <table aria-label="执行政策变更明细">
          <colgroup>
            <col class="platform-col" />
            <col />
            <col class="period-col" />
            <col class="before-col" />
            <col class="after-col" />
          </colgroup>
          <thead>
            <tr>
              <th scope="col">平台</th>
              <th scope="col">商品 / 配置</th>
              <th scope="col">影响时段</th>
              <th scope="col">{{ actionLabel }}前执行政策</th>
              <th scope="col">{{ actionLabel }}后执行政策</th>
            </tr>
          </thead>
          <tbody>
            <tr v-for="(impact, index) in visible" :key="index">
              <td class="impact-platform">
                {{ PLATFORM_LABELS[impact.platformCode] ?? impact.platformCode }}
              </td>
              <th scope="row" class="impact-scope" :aria-label="impact.scopeLabel">
                <span v-for="(part, i) in impact.scopeLabel.split(' · ')" :key="i">{{ part }}</span>
              </th>
              <td class="impact-period">
                <div>
                  <span>起</span>
                  <time :datetime="impact.from">{{ time(impact.from) }}</time>
                </div>
                <div>
                  <span>止</span>
                  <time :datetime="impact.through">{{ time(impact.through) }}</time>
                </div>
              </td>
              <td class="impact-before">
                <span class="mobile-label" aria-hidden="true">{{ actionLabel }}前执行政策</span>
                <ul v-if="impact.beforePolicyCodes.length" class="policy-codes">
                  <li v-for="code in impact.beforePolicyCodes" :key="code">{{ code }}</li>
                </ul>
                <span v-else>无政策执行</span>
              </td>
              <td class="impact-after">
                <span class="mobile-label" aria-hidden="true">{{ actionLabel }}后执行政策</span>
                <span class="impact-outcome" :class="impact.outcome">
                  {{
                    impact.outcome === 'same' && !impact.afterPolicyCodes.length
                      ? '原有空档'
                      : outcomeLabels[impact.outcome]
                  }}
                </span>
                <ul v-if="impact.afterPolicyCodes.length" class="policy-codes">
                  <li v-for="code in impact.afterPolicyCodes" :key="code">{{ code }}</li>
                </ul>
                <span v-else class="no-policy">无政策执行</span>
              </td>
            </tr>
          </tbody>
        </table>
        <el-pagination
          v-if="filtered.length > pageSize"
          v-model:current-page="page"
          :page-size="pageSize"
          :total="filtered.length"
          layout="prev, pager, next"
          :pager-count="5"
          aria-label="影响明细分页"
        />
      </div>
    </template>
  </section>
</template>

<style scoped>
.execution-impacts {
  container-type: inline-size;
  min-width: 0;
  color: var(--el-text-color-primary);
  font-size: 13px;
  line-height: 1.5;
  font-variant-numeric: tabular-nums;
}
.impact-heading {
  display: flex;
  align-items: baseline;
  flex-wrap: wrap;
  gap: 4px 10px;
  margin-bottom: 8px;
  color: var(--erp-muted);
  font-size: 12px;
}
.impact-heading h3 {
  margin: 0;
  color: var(--el-text-color-primary);
  font-size: 15px;
}
.impact-zone {
  margin-inline-start: auto;
}
.impact-summary {
  display: grid;
  grid-template-columns: repeat(3, minmax(0, 1fr));
  margin: 0 0 10px;
  overflow: hidden;
  border: 1px solid var(--erp-border);
  border-radius: var(--erp-panel-radius);
}
.impact-summary > div {
  display: flex;
  align-items: baseline;
  justify-content: space-between;
  flex-wrap: wrap;
  gap: 2px 8px;
  padding: 8px 14px;
  color: var(--erp-muted);
}
.impact-summary > div + div {
  border-inline-start: 1px solid var(--erp-border);
}
.impact-summary dd {
  margin: 0;
  font-size: 12px;
  white-space: nowrap;
}
.impact-summary strong {
  font-size: 18px;
  font-weight: 600;
}
.impact-summary .has-gaps,
.impact-outcome.gap {
  background: #fff4e5;
  color: #864609;
}
.impact-empty,
.impact-ledger {
  border: 1px solid var(--erp-border);
  border-radius: var(--erp-panel-radius);
}
.impact-empty {
  padding: 14px;
  color: var(--erp-muted);
}
.impact-ledger {
  overflow: hidden;
}
.impact-filter {
  padding: 4px 12px;
  border-bottom: 1px solid var(--erp-border);
}
.impact-ledger table {
  width: 100%;
  border-collapse: collapse;
  table-layout: fixed;
  text-align: start;
}
.platform-col {
  width: 64px;
}
.period-col {
  width: 174px;
}
.before-col {
  width: 16%;
}
.after-col {
  width: 20%;
}
.impact-ledger :is(th, td) {
  padding: 9px 12px;
  vertical-align: top;
  text-align: start;
  overflow-wrap: anywhere;
}
.impact-ledger thead th {
  background: var(--erp-subtle);
  color: var(--erp-muted);
  font-size: 12px;
  font-weight: 600;
}
.impact-ledger tbody tr {
  border-top: 1px solid var(--erp-border);
}
.impact-scope {
  font-weight: 500;
}
.impact-scope span,
.no-policy {
  display: block;
}
.impact-scope span + span,
.impact-period span,
.mobile-label {
  color: var(--erp-muted);
  font-size: 12px;
}
.impact-scope span + span {
  margin-top: 2px;
  font-weight: 400;
}
.impact-period div {
  display: flex;
  align-items: baseline;
  gap: 6px;
}
.impact-period time {
  white-space: nowrap;
}
.policy-codes {
  list-style: none;
  padding: 0;
  margin: 0;
}
.policy-codes li + li {
  margin-top: 2px;
}
.impact-outcome {
  display: inline-block;
  margin-bottom: 3px;
  padding: 1px 6px;
  border-radius: 3px;
  color: var(--erp-muted);
  background: var(--erp-subtle);
  font-size: 12px;
  font-weight: 600;
}
.impact-outcome.changed {
  color: var(--erp-primary);
  background: var(--el-color-primary-light-9);
}
.mobile-label {
  display: none;
}
.impact-ledger .el-pagination {
  justify-content: flex-end;
  padding: 6px 10px;
  border-top: 1px solid var(--erp-border);
}
@container (max-width: 700px) {
  .impact-ledger table,
  .impact-ledger tbody {
    display: block;
  }
  .impact-ledger colgroup {
    display: none;
  }
  .impact-ledger thead {
    position: absolute;
    width: 1px;
    height: 1px;
    overflow: hidden;
    clip-path: inset(50%);
  }
  .impact-ledger tbody tr {
    display: grid;
    grid-template-columns: repeat(12, minmax(0, 1fr));
    gap: 7px 6px;
    padding: 12px;
  }
  .impact-ledger tbody tr:first-child {
    border-top: 0;
  }
  .impact-ledger tbody :is(th, td) {
    min-width: 0;
    padding: 0;
  }
  .impact-platform {
    grid-column: span 2;
    color: var(--erp-muted);
  }
  .impact-scope {
    grid-column: span 10;
  }
  .impact-period {
    grid-column: 1 / -1;
    display: flex;
    flex-wrap: wrap;
    gap: 3px 16px;
  }
  .impact-ledger :is(.impact-before, .impact-after) {
    grid-column: span 6;
    padding-top: 6px;
    border-top: 1px dashed var(--erp-border);
  }
  .mobile-label {
    display: block;
    margin-bottom: 3px;
  }
}
@container (max-width: 410px) {
  .impact-summary > div {
    display: block;
    padding: 6px 9px;
  }
  .impact-summary dt {
    font-size: 12px;
  }
  .impact-summary strong {
    font-size: 17px;
  }
}
</style>
