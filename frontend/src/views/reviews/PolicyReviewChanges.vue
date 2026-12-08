<script setup>
import { computed, ref, watch } from 'vue'
import { CHANNEL_LABELS, PLATFORM_LABELS, VERIFY_LABELS } from '../../constants/policy'
import { policySceneLabel, policyTime } from '../../utils/policy-adapter'
import { subsidySignature, subsidyText } from '../../utils/policy-coverage'
import ScopeProductList from '../apply/components/ScopeProductList.vue'

const props = defineProps({
  changes: { type: Array, required: true },
  approvedRound: { type: Object, default: null },
})
const page = ref(1)
const expanded = ref([])
const pageSize = 8
const kinds = {
  STACK: '新增叠加',
  REPLACEMENT: '替换政策',
  REMOVE_STACK: '取消叠加',
  ORDINARY_ADDITION: '新增普通政策',
  UNCHANGED: '执行名单沿用',
  REMOVAL: '结束执行',
}
const time = (value) => policyTime(value).replace('T', ' ')
const roundKey = (policy) => policy.policyId + '/' + policy.submissionVersion

function policyEntries(change) {
  if (props.approvedRound) {
    return change.after.map((policy) => ({
      key: roundKey(policy),
      policy,
      labels: [],
      selections: policy.selections,
    }))
  }
  const selected = new Set(change.after.map(roundKey))
  const lists = [
    { label: '原执行名单', type: 'info', policies: change.before },
    {
      label: change.candidates.length ? '拟执行名单（申请人已选）' : '拟执行名单',
      type: 'primary',
      policies: change.after,
    },
    {
      label: '申请人未选的候选政策',
      type: 'warning',
      policies: change.candidates.filter((policy) => !selected.has(roundKey(policy))),
    },
  ]
  const entries = new Map()
  for (const { label, type, policies } of lists) {
    for (const policy of policies) {
      const key = JSON.stringify([
        roundKey(policy),
        policy.verifyType,
        policy.sceneTypes,
        policy.selections,
      ])
      if (!entries.has(key)) {
        entries.set(key, { key, policy, labels: [], selections: policy.selections })
      }
      entries.get(key).labels.push({ label, type })
    }
  }
  return [...entries.values()]
}

function configuration(product) {
  return [product?.spuId, product?.ram, product?.rom]
}

// 仅合并同一时段内各政策轮次、名单归属及补贴均相同的普通选品，逐单保留商品范围。
function groupKey(change, product, entries) {
  const { scope, from, through, kind } = change
  const config = configuration(product)
  if (!scope.goodsId || !config.every(Boolean)) {
    return null
  }
  const terms = []
  for (const { policy, labels, selections } of entries) {
    const [row] = selections
    const item = row?.products[0]
    const subsidy = subsidySignature(row?.subsidy)
    if (
      selections.length !== 1 ||
      row.cardType !== 'COMMON' ||
      row.products.length !== 1 ||
      item.goodsId !== scope.goodsId ||
      configuration(item).some((value, index) => value !== config[index]) ||
      !subsidy
    ) {
      return null
    }
    terms.push([roundKey(policy), policy.verifyType, policy.sceneTypes, labels, subsidy])
  }
  return JSON.stringify([
    scope.perspective,
    scope.platformCode,
    from,
    through,
    kind,
    config,
    product.modelName,
    terms,
  ])
}

const groups = computed(() => {
  const items = []
  const matching = new Map()
  for (const change of props.changes) {
    // 与终审公告一致，逐段看确认后的名单，沿用原有组合也属于获批叠加。
    if (props.approvedRound && (!change.candidates.length || change.after.length < 2)) {
      continue
    }
    const { scope } = change
    const entries = policyEntries(change)
    const product = entries
      .flatMap(({ selections }) => selections)
      .flatMap((row) => row.products)
      .find((item) => item.goodsId === scope.goodsId)
    const signature = groupKey(change, product, entries)
    const existing = matching.get(signature)
    if (existing) {
      existing.products.push(product)
      entries.forEach(({ selections }, index) => {
        existing.entries[index].selections[0].products.push(...selections[0].products)
      })
      continue
    }
    const item = {
      key: JSON.stringify([scope, change.from, change.through]),
      change,
      model: [
        product?.modelName || product?.goodsName,
        [product?.ram, product?.rom].filter(Boolean).join('+'),
      ]
        .filter(Boolean)
        .join(' · '),
      products: product ? [product] : [],
      entries: signature
        ? entries.map((entry) => ({
            ...entry,
            selections: entry.selections.map((row) => ({ ...row, products: [...row.products] })),
          }))
        : entries,
    }
    items.push(item)
    if (signature) {
      matching.set(signature, item)
    }
  }
  return items
})
const visible = computed(() =>
  groups.value.slice((page.value - 1) * pageSize, page.value * pageSize),
)
watch(
  () => groups.value.length,
  (length) => {
    page.value = Math.min(page.value, Math.max(1, Math.ceil(length / pageSize)))
  },
)

function coverage({ change, products }) {
  const colors = [...new Set(products.map((item) => item.colorName || '商品 ' + item.goodsId))]
  if (products.length < 2) {
    return colors[0] || '商品 ' + change.scope.goodsId
  }
  return (
    colors.slice(0, 3).join('、') +
    (colors.length > 3 ? '等' : '') +
    '（' +
    products.length +
    ' 件）'
  )
}

function includesApprovedRound(change) {
  return change.after.some(
    (policy) =>
      policy.policyId === props.approvedRound.id &&
      policy.submissionVersion === props.approvedRound.submissionVersion,
  )
}
</script>

<template>
  <section class="review-changes" :aria-label="approvedRound ? '获批叠加时段' : '逐段执行依据'">
    <p v-if="approvedRound && !groups.length" class="change-empty">本轮无获批叠加</p>
    <el-collapse v-else v-model="expanded" class="review-execution">
      <el-collapse-item v-for="item in visible" :key="item.key" :name="item.key">
        <template #title>
          <span class="change-heading">
            <span class="change-context">
              <span class="change-title">
                <strong>
                  {{
                    PLATFORM_LABELS[item.change.scope.platformCode] ??
                    item.change.scope.platformCode
                  }}
                  · {{ CHANNEL_LABELS[item.change.scope.perspective] }}
                </strong>
                <span>{{ [item.model, coverage(item)].filter(Boolean).join(' · ') }}</span>
              </span>
              <span class="change-time">
                <time>{{ time(item.change.from) }}</time>
                至
                <time>{{ time(item.change.through) }}</time>
              </span>
              <span v-if="approvedRound" class="approved-policy-list">
                {{ item.change.after.map((policy) => policy.policyCode).join(' ＋ ') }}
              </span>
            </span>
            <el-tag
              v-if="!approvedRound"
              size="small"
              effect="plain"
              :type="item.change.kind === 'UNCHANGED' ? 'info' : 'primary'"
            >
              {{ kinds[item.change.kind] }}
            </el-tag>
          </span>
        </template>
        <div v-if="expanded.includes(item.key)" class="change-policies">
          <p v-if="approvedRound && !includesApprovedRound(item.change)" class="change-empty">
            本次申请未在本段采用
          </p>
          <p
            v-if="!approvedRound && (!item.change.before.length || !item.change.after.length)"
            class="change-empty"
          >
            {{ item.change.before.length ? '拟执行名单无政策' : '原执行名单无政策' }}
          </p>
          <article
            v-for="{ key, policy, labels, selections } in item.entries"
            :key="key"
            class="change-policy"
          >
            <header class="change-policy-heading">
              <h3>
                {{ policy.policyCode }}
                <span>第 {{ policy.submissionVersion }} 轮</span>
              </h3>
              <div v-if="labels.length" class="change-policy-labels">
                <el-tag
                  v-for="{ label, type } in labels"
                  :key="label"
                  :type="type"
                  size="small"
                  effect="light"
                >
                  {{ label }}
                </el-tag>
              </div>
            </header>
            <p v-if="item.change.scope.perspective === 'RETAIL'" class="change-policy-meta">
              {{ policySceneLabel(policy) }} ·
              {{ VERIFY_LABELS[policy.verifyType] ?? '核销类型未记录' }}
            </p>
            <div
              v-for="row in selections"
              :key="JSON.stringify([row.cardType, row.products.map((p) => p.goodsId)])"
              class="change-selection"
            >
              <strong>{{ subsidyText(row.subsidy) }}</strong>
              <span v-if="row.cardType === 'SPECIFIED'">
                · 指定数量 {{ row.quantity ?? '未填写' }}
              </span>
              <ScopeProductList :products="row.products" label="适用商品" />
            </div>
          </article>
        </div>
      </el-collapse-item>
    </el-collapse>
    <el-pagination
      v-if="groups.length > pageSize"
      v-model:current-page="page"
      class="change-pagination"
      :page-size="pageSize"
      :total="groups.length"
      :pager-count="5"
      layout="prev, pager, next"
    />
  </section>
</template>

<style scoped>
.review-changes {
  min-width: 0;
  overflow-wrap: anywhere;
}
.review-execution {
  --el-collapse-border-color: var(--el-border-color-lighter);
  border: 0;
}
.review-execution :deep(.el-collapse-item) {
  margin-bottom: 10px;
  border: 1px solid var(--el-border-color-lighter);
  border-radius: 8px;
}
.review-execution :deep(.el-collapse-item:last-child) {
  margin-bottom: 0;
}
.review-execution :deep(.el-collapse-item__header) {
  height: auto;
  min-height: 62px;
  padding: 10px 12px;
  border: 0;
  border-radius: 8px;
  background: #f6f9fe;
  line-height: 1.5;
  text-align: left;
}
.review-execution :deep(.el-collapse-item__header.is-active) {
  border-radius: 8px 8px 0 0;
  background: var(--el-color-primary-light-9);
}
.review-execution :deep(.el-collapse-item__title) {
  min-width: 0;
}
.review-execution :deep(.el-collapse-item__wrap) {
  border: 0;
  border-radius: 0 0 8px 8px;
}
.review-execution :deep(.el-collapse-item__content) {
  padding: 12px;
}
.change-heading,
.change-title,
.change-policy-heading,
.change-policy-labels {
  display: flex;
  align-items: baseline;
  flex-wrap: wrap;
  gap: 4px 10px;
}
.change-heading,
.change-policy-heading {
  justify-content: space-between;
}
.change-context {
  flex: 1 1 220px;
  min-width: 0;
}
.change-title {
  color: #203651;
  font-size: 13px;
}
.change-title strong {
  font-size: 14px;
}
.change-title span,
.change-time,
.change-policy-meta,
.change-policy-heading h3 span {
  color: var(--el-text-color-secondary);
}
.change-time {
  font-size: 12px;
  font-variant-numeric: tabular-nums;
}
.change-time time {
  display: inline-block;
}
.approved-policy-list {
  display: block;
  color: var(--policy-blue);
  font-size: 13px;
}
.change-policy {
  padding: 10px 12px;
  border: 1px solid var(--el-border-color-lighter);
  border-radius: 6px;
}
.change-policy + .change-policy {
  margin-top: 8px;
}
.change-policy-heading h3 {
  margin: 0;
  color: #203651;
  font-size: 14px;
}
.change-policy-heading h3 span {
  margin-left: 4px;
  font-size: 12px;
  font-weight: 400;
}
.change-policy-meta,
.change-empty {
  margin: 3px 0 0;
}
.change-empty {
  margin-bottom: 8px;
  color: var(--el-text-color-secondary);
}
.change-selection {
  margin-top: 5px;
}
.change-pagination {
  justify-content: flex-end;
  margin-top: 12px;
}
</style>
