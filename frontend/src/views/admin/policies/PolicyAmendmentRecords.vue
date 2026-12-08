<script setup>
import { computed, ref, watch } from 'vue'
import { listPolicyAmendments } from '../../../api/admin-policies'
import AppIcon from '../../../components/AppIcon.vue'
import { useLatestQuery } from '../../../composables/useLatestQuery'
import { PLATFORM_LABELS } from '../../../constants/policy'
import { policyTime } from '../../../utils/policy-adapter'
import { amendmentFields, amendmentValue } from './policy-amendment-draft'
import { groupSnapshotProducts, snapshotProduct } from './policy-snapshot-products'
import PolicyAmendmentScope from './PolicyAmendmentScope.vue'

const props = defineProps({
  snapshot: { type: Object, required: true },
})
const policyId = computed(() => props.snapshot.id)
const submissionVersion = computed(() => props.snapshot.submissionVersion)
const page = ref(1)
const pageSize = 10
const expanded = ref('')
const { data, loading, error, run } = useLatestQuery()
const time = (value) => policyTime(value).replace('T', ' ')

const configurationsByCard = computed(() => {
  const groups = new Map()
  const { snapshot } = props
  if (snapshot.wholeConfigurationSelection !== true) {
    return groups
  }
  const goods = new Map(snapshot.goods.map((item) => [item.goodsId, item]))
  for (const card of snapshot.form.goodsForm.cards) {
    if (card.cardType === 'COMMON') {
      const products = card.targets.map((target) => snapshotProduct(target, goods))
      groups.set(card.key, groupSnapshotProducts(products))
    }
  }
  return groups
})

const expandedChanges = computed(() => {
  const record = data.value?.items.find((item) => item.id === expanded.value)
  return (record?.changes ?? []).map((change) => {
    const goods = new Map(change.goodsIds.map((id, index) => [id, change.goodsNames[index]]))
    const configurations = []
    // 只有本笔差异包含该组全部冻结商品，才可按整组展示。
    for (const group of configurationsByCard.value.get(change.cardKey) ?? []) {
      if (group.products.every(({ id }) => goods.has(id))) {
        configurations.push(group)
        for (const { id } of group.products) {
          goods.delete(id)
        }
      }
    }
    return { ...change, configurations, goods }
  })
})

function load() {
  return run((signal) =>
    listPolicyAmendments(policyId.value, submissionVersion.value, page.value, pageSize, signal),
  )
}
watch(
  [policyId, submissionVersion],
  () => {
    page.value = 1
  },
  { flush: 'sync' },
)
watch([policyId, submissionVersion, page], load, { immediate: true })
watch(data, (records) => {
  expanded.value = records?.items[0]?.id ?? ''
})
function hasPeriod(record) {
  return record.changes.some(({ field }) => field === 'startTime' || field === 'endTime')
}
</script>

<template>
  <section class="amendment-records" aria-label="已批政策修改记录">
    <p v-if="loading" role="status">正在读取修改记录…</p>
    <el-alert v-else-if="error" :title="error.message" type="error" :closable="false">
      <el-button link type="primary" @click="load">重试读取修改记录</el-button>
    </el-alert>
    <template v-else-if="data">
      <el-empty v-if="!data.total" description="本轮暂无修改记录" :image-size="60" />
      <template v-else>
        <p class="amendment-record-count">
          第 {{ submissionVersion }} 轮 · 共 {{ data.total }} 笔修改
        </p>
        <article v-for="record in data.items" :key="record.id" class="amendment-record">
          <button
            type="button"
            class="record-toggle"
            :aria-expanded="expanded === record.id"
            @click="expanded = expanded === record.id ? '' : record.id"
          >
            <time :datetime="record.changedAt">{{ time(record.changedAt) }}</time>
            <span>办理人 {{ record.actorName }}</span>
            <span>{{ record.changes.length }} 项修改</span>
            <AppIcon name="chevron" :size="14" />
          </button>
          <div v-if="expanded === record.id" class="record-body">
            <section
              v-for="change in expandedChanges"
              :key="[change.cardKey, change.planKey, change.field].join('/')"
              class="record-change"
            >
              <h4>{{ amendmentFields[change.field].label }}</h4>
              <dl>
                <div>
                  <dt>修改前</dt>
                  <dd>{{ amendmentValue(change, change.before) }}</dd>
                </div>
                <div>
                  <dt>修改后</dt>
                  <dd>{{ amendmentValue(change, change.after) }}</dd>
                </div>
                <div v-if="change.platformCodes.length" class="record-scope">
                  <dt>适用平台</dt>
                  <dd>
                    {{
                      change.platformCodes.map((code) => PLATFORM_LABELS[code] ?? code).join('、')
                    }}
                  </dd>
                </div>
                <div v-if="change.configurations.length" class="record-scope">
                  <dt>适用配置</dt>
                  <dd>
                    <details
                      v-for="group in change.configurations"
                      :key="group.key"
                      class="record-configuration"
                    >
                      <summary>
                        {{ group.model }} {{ group.config }}
                        <small>整组配置 · {{ group.products.length }} 件商品</small>
                      </summary>
                      <ul :aria-label="group.model + ' ' + group.config + ' 的商品明细'">
                        <li v-for="product in group.products" :key="product.id">
                          {{ product.color }}
                          <small>商品 {{ product.id }}</small>
                        </li>
                      </ul>
                    </details>
                  </dd>
                </div>
                <div v-if="change.goods.size" class="record-scope">
                  <dt>适用商品</dt>
                  <dd>
                    <ul>
                      <li v-for="[id, name] in change.goods" :key="id">
                        {{ name || '商品' }}
                        <small>商品 {{ id }}</small>
                      </li>
                    </ul>
                  </dd>
                </div>
              </dl>
            </section>
            <PolicyAmendmentScope
              v-if="hasPeriod(record)"
              :scope="{ segments: record.segments }"
              confirmed
            />
          </div>
        </article>
        <el-pagination
          v-if="data.total > pageSize"
          v-model:current-page="page"
          :page-size="pageSize"
          :total="data.total"
          layout="prev, pager, next"
          size="small"
          :pager-count="5"
          aria-label="修改记录分页"
        />
      </template>
    </template>
  </section>
</template>

<style scoped>
.amendment-records {
  min-width: 0;
  padding: 12px clamp(12px, 3vw, 24px);
  overflow-wrap: anywhere;
}
.amendment-record-count {
  margin: 0 0 10px;
  color: var(--erp-muted);
  font-size: 13px;
}
.amendment-record {
  border: 1px solid var(--erp-border);
  border-radius: var(--erp-panel-radius);
  overflow: hidden;
}
.amendment-record + .amendment-record {
  margin-top: 8px;
}
.record-toggle {
  display: flex;
  align-items: center;
  flex-wrap: wrap;
  gap: 4px 16px;
  width: 100%;
  padding: 10px 12px;
  border: 0;
  background: var(--erp-subtle);
  color: var(--el-text-color-regular);
  text-align: left;
  font: inherit;
  cursor: pointer;
}
.record-toggle time {
  font-weight: 600;
}
.record-toggle svg {
  margin-inline-start: auto;
}
.record-toggle[aria-expanded='true'] svg {
  transform: rotate(180deg);
}
.record-toggle:focus-visible {
  outline: 2px solid var(--erp-primary);
  outline-offset: -2px;
}
.record-body {
  padding: 12px;
  border-top: 1px solid var(--erp-border);
}
.record-change + .record-change {
  border-top: 1px dashed var(--erp-border);
  margin-top: 10px;
  padding-top: 10px;
}
.record-change h4 {
  margin: 0 0 6px;
  font-size: 14px;
}
.record-change dl {
  display: grid;
  grid-template-columns: repeat(2, minmax(0, 1fr));
  gap: 5px 12px;
  margin: 0;
}
.record-change dl > div {
  display: flex;
  align-items: baseline;
  flex-wrap: wrap;
  gap: 2px 8px;
}
.record-change dt,
.record-change small {
  color: var(--erp-muted);
  font-size: 12px;
}
.record-change dd,
.record-change ul {
  min-width: 0;
  margin: 0;
  padding: 0;
  list-style: none;
}
.record-scope {
  grid-column: 1 / -1;
}
.record-configuration summary {
  cursor: pointer;
}
.record-configuration summary:focus-visible {
  outline: 2px solid var(--erp-primary);
  outline-offset: 2px;
}
.record-configuration + .record-configuration {
  margin-top: 4px;
}
.record-configuration ul {
  margin: 4px 0 4px 1em;
}
.amendment-records .el-pagination {
  justify-content: flex-end;
  margin-top: 10px;
}
@media (max-width: 600px) {
  .record-change dl {
    grid-template-columns: minmax(0, 1fr);
  }
  .record-toggle {
    gap: 4px 8px;
  }
}
</style>
