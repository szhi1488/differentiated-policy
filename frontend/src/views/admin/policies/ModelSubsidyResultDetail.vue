<script setup>
import { computed } from 'vue'
import AppIcon from '../../../components/AppIcon.vue'
import ModelSubsidyGoodsScope from './ModelSubsidyGoodsScope.vue'
import { CHANNEL_LABELS, PLATFORM_LABELS } from '../../../constants/policy'
import { timelineDetailGroups, timelineGoodsWithIds } from '../../../utils/policy-timeline-detail'
import {
  timelineContainsAt,
  timelinePartStatus,
  timelinePlanCaption,
  timelineTimeText,
  timelineEndText,
} from '../../../utils/subsidy-timeline'

const props = defineProps({
  segment: { type: Object, default: null },
  upcoming: { type: Array, default: () => [] },
  asOf: { type: String, required: true },
  includesFuture: Boolean,
  planKey: { type: String, default: '' },
  at: { type: String, required: true },
  scopeLabel: { type: String, default: '' },
  configurationLabel: { type: String, required: true },
  configurationGoods: { type: Array, required: true },
  rows: { type: Array, required: true },
})
const configurationItems = computed(() => {
  const colors = new Set()
  const repeated = new Set()
  for (const { colorName } of props.configurationGoods) {
    if (colors.has(colorName)) {
      repeated.add(colorName)
    }
    colors.add(colorName)
  }
  return props.configurationGoods.map(({ goodsId, colorName, goodsName }) => ({
    id: goodsId,
    name: (repeated.has(colorName) && goodsName) || colorName || goodsName || '名称未填写',
    fullName: goodsName,
  }))
})
const groups = computed(() => timelineDetailGroups(props.segment, props.at))
const otherSpecified = computed(() => {
  const shown = groups.value
    .flatMap((group) => group.plans)
    .filter((plan) => plan.cardType === 'SPECIFIED')
  if (!shown.length) {
    return []
  }
  const rounds = new Set(shown.map((plan) => plan.auditLogId))
  const displayed = new Set(shown.map((plan) => plan.rowKey))
  return props.rows
    .filter(
      ({ plan, key, segment }) =>
        plan.cardType === 'SPECIFIED' &&
        rounds.has(plan.auditLogId) &&
        !displayed.has(key) &&
        segment.channel === props.segment.channel &&
        segment.platformCode === props.segment.platformCode,
    )
    .map(({ plan, parts }) => {
      const part = parts.find((period) => timelineContainsAt(period, props.at))
      return { plan, decision: part ? timelinePartStatus(part) : '该时点无记录' }
    })
})
const platformLabel = computed(
  () => PLATFORM_LABELS[props.segment?.platformCode] ?? props.segment?.platformCode,
)
const policyCodes = (plans) => [...new Set(plans.map((plan) => plan.policyCode))].join('、')
const upcomingScopes = computed(() => new Set(props.upcoming.map((s) => s.trackId)).size)
const showUpcoming = computed(() => props.at <= props.asOf && props.upcoming.length > 0)
function policyStatus(plan) {
  if (props.asOf < plan.policyFrom) {
    return '待生效'
  }
  return props.asOf > plan.effectiveThrough ? '已结束' : '生效中'
}
</script>

<template>
  <section
    class="model-subsidy-surface model-subsidy-detail-card"
    aria-label="所选补贴明细"
    tabindex="-1"
  >
    <section
      v-if="configurationItems.length"
      class="model-subsidy-configuration"
      aria-label="整组配置商品"
    >
      <h3 class="model-subsidy-source-heading">
        整组配置商品
        <small>{{ configurationItems.length }} 件</small>
      </h3>
      <ul>
        <li v-for="item in configurationItems" :key="item.id" :title="item.fullName">
          {{ item.name }}
        </li>
      </ul>
    </section>
    <section v-if="showUpcoming" class="model-subsidy-upcoming" aria-label="后续采用安排">
      <h3>后续采用安排</h3>
      <p>
        {{ CHANNEL_LABELS[upcoming[0].channel] }} · {{ PLATFORM_LABELS[upcoming[0].platformCode] }}
        <template v-if="upcomingScopes === 1">· {{ upcoming[0].label }}</template>
      </p>
      <ol>
        <li v-for="period in upcoming" :key="period.trackId + '/' + period.startAt">
          <span v-if="upcomingScopes > 1">{{ period.label }}</span>
          <span>{{ timelineTimeText(period.startAt) }} 至 {{ timelineEndText(period.endAt) }}</span>
          <strong>{{ policyCodes(period.policies) || '本段无采用政策' }}</strong>
        </li>
      </ol>
    </section>
    <template v-if="segment">
      <details
        v-if="segment.byGoods"
        :key="
          [
            configurationLabel,
            segment.channel,
            segment.platformCode,
            segment.startAt,
            segment.endAt,
          ].join('/')
        "
        class="model-subsidy-decisions"
        aria-label="逐商品审核结果"
        open
      >
        <summary class="model-subsidy-source-heading">
          逐商品审核结果
          <AppIcon name="chevron" :size="15" />
        </summary>
        <ol class="model-subsidy-goods-results">
          <li v-for="scope in segment.byGoods" :key="scope.trackId">
            <strong>{{ timelineGoodsWithIds(scope.goods) }}</strong>
            <span>
              {{ segment.planned ? '计划采用' : '采用' }} ·
              {{ policyCodes(scope.policies) || '无' }}
            </span>
            <span v-if="scope.excluded.length">
              {{ segment.planned ? '计划未采用' : '未采用' }} · {{ policyCodes(scope.excluded) }}
            </span>
          </li>
        </ol>
      </details>
      <div v-for="group in groups" :key="group.title">
        <h3 class="model-subsidy-source-heading">
          {{ group.title }}
          <small>{{ group.count }} 单</small>
        </h3>
        <article
          v-for="plan in group.plans"
          :key="plan.key"
          class="model-subsidy-source"
          :class="{
            muted: !group.used,
            inspected: plan.rowKey === planKey,
          }"
        >
          <header>
            <strong>{{ plan.policyCode }}</strong>
            <small>{{ policyStatus(plan) }}</small>
            <span v-if="plan.estimated" class="model-subsidy-estimate">预估</span>
            <span v-if="plan.contentScene" class="model-subsidy-content-scene">内容场</span>
            <span :class="plan.subsidyMode.toLowerCase()">{{ timelinePlanCaption(plan) }}</span>
          </header>
          <p v-if="plan.sceneLabel || plan.verify">
            {{ [plan.sceneLabel, plan.verify].filter(Boolean).join(' · ') }}
          </p>
          <ModelSubsidyGoodsScope
            v-if="plan.cardType === 'SPECIFIED'"
            :goods="plan.declaredGoods ?? plan.goods"
            :platform="platformLabel"
            :quantity="plan.quantity"
          />
          <details v-if="plan.otherUsePeriods.length" class="model-subsidy-source-periods">
            <summary>该范围其他实际采用时段（{{ plan.otherUsePeriods.length }} 段）</summary>
            <p v-for="period in plan.otherUsePeriods" :key="period.startAt">
              {{ timelineTimeText(period.startAt) }} 至
              {{ timelineEndText(period.endAt, period.open) }}
            </p>
          </details>
        </article>
      </div>
      <section v-if="otherSpecified.length" aria-label="同单其他指定商品">
        <h3 class="model-subsidy-source-heading">同单其他指定商品</h3>
        <ul class="model-subsidy-goods-results">
          <li v-for="{ plan, decision } in otherSpecified" :key="plan.key">
            <ModelSubsidyGoodsScope
              :goods="plan.goods"
              :platform="platformLabel"
              :quantity="plan.quantity"
            />
            <span>{{ plan.policyCode }} · {{ decision }}</span>
            <span>{{ timelinePlanCaption(plan) }}</span>
          </li>
        </ul>
      </section>
    </template>
    <el-empty
      v-else-if="!showUpcoming"
      :image-size="50"
      :description="
        at > asOf
          ? includesFuture
            ? '该时点没有匹配的已通过计划'
            : '该时点超出已知历史，截至 ' + timelineTimeText(asOf)
          : scopeLabel
            ? scopeLabel + '在该时点暂无记录'
            : '暂无可展示的补贴明细'
      "
    />
  </section>
</template>

<style scoped>
.model-subsidy-goods-results {
  list-style: none;
  padding: 0;
  margin: 6px 0;
  max-height: 16em;
  overflow: auto;
}
.model-subsidy-goods-results li {
  display: grid;
  gap: 3px;
  padding: 6px 0;
  color: var(--el-text-color-regular);
  font-size: 12px;
  overflow-wrap: anywhere;
}
</style>
