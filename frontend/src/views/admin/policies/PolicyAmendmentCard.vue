<script setup>
import { computed, ref, useId } from 'vue'
import AppIcon from '../../../components/AppIcon.vue'
import PolicyAmendmentField from './PolicyAmendmentField.vue'

const props = defineProps({
  card: { type: Object, required: true },
  position: { type: Number, required: true },
  values: { type: Object, required: true },
  draft: { type: Object, required: true },
  disabled: Boolean,
  errorField: { type: String, default: '' },
  error: { type: String, default: '' },
})
const emit = defineEmits(['edit'])
const configurationsId = useId()
const expanded = ref(false)
const previewSize = 4
const visibleGroups = computed(() =>
  expanded.value ? props.card.configurations : props.card.configurations.slice(0, previewSize),
)
</script>

<template>
  <article class="amend-card" aria-label="商品卡">
    <header class="card-heading">
      <h4>
        商品卡 {{ position }}
        <span>{{ card.title }}</span>
      </h4>
      <small v-if="card.configurations.length">{{ card.configurations.length }} 组配置</small>
      <small v-else>{{ card.products.length }} 件商品</small>
    </header>
    <div class="card-detail">
      <div class="card-products">
        <template v-if="card.configurations.length">
          <h5 class="configurations-title">适用配置</h5>
          <div :id="configurationsId">
            <details v-for="group in visibleGroups" :key="group.key" class="configuration">
              <summary>
                <span class="configuration-name">
                  <strong>{{ group.model }}</strong>
                  {{ group.config }}
                </span>
                <span class="configuration-range">
                  {{ card.wholeConfiguration ? '整组配置' : '已选商品' }} ·
                  {{ group.products.length }} 件商品
                </span>
                <AppIcon name="chevron" :size="15" />
              </summary>
              <table
                class="group-members"
                :aria-label="group.model + ' ' + group.config + ' 的商品明细'"
              >
                <thead>
                  <tr>
                    <th scope="col">颜色</th>
                    <th scope="col">商品编号</th>
                  </tr>
                </thead>
                <tbody>
                  <tr v-for="product in group.products" :key="product.id">
                    <td>{{ product.color }}</td>
                    <td>{{ product.id }}</td>
                  </tr>
                </tbody>
              </table>
            </details>
          </div>
          <button
            v-if="card.configurations.length > previewSize"
            type="button"
            class="products-toggle"
            :aria-controls="configurationsId"
            :aria-expanded="expanded"
            @click="expanded = !expanded"
          >
            {{
              expanded
                ? '收起配置'
                : '展开其余 ' + (card.configurations.length - previewSize) + ' 组配置'
            }}
          </button>
        </template>
        <table v-else class="specified-products" aria-label="适用商品">
          <thead>
            <tr>
              <th scope="col">机型 / 商品编号</th>
              <th scope="col">配置</th>
              <th scope="col">颜色</th>
            </tr>
          </thead>
          <tbody>
            <tr v-for="product in card.products" :key="product.id">
              <td>
                <strong>{{ product.model }}</strong>
                <small>{{ product.id }}</small>
              </td>
              <td>{{ product.config || '—' }}</td>
              <td>{{ product.color }}</td>
            </tr>
          </tbody>
        </table>
      </div>
      <div class="card-plans">
        <section
          v-for="plan in card.plans"
          :key="plan.key"
          class="card-plan"
          :aria-label="plan.title + ' · ' + plan.platforms.join('、')"
        >
          <h5>{{ plan.title }}</h5>
          <div class="plan-platforms">
            <span>适用平台</span>
            <ul aria-label="适用平台">
              <li v-for="platform in plan.platforms" :key="platform">{{ platform }}</li>
            </ul>
          </div>
          <div class="plan-inputs" :class="{ single: plan.inputs.length === 1 }">
            <PolicyAmendmentField
              v-for="input in plan.inputs"
              :key="input.id"
              :input="input"
              :original="values[input.id]"
              :model-value="draft[input.id]"
              :disabled="disabled"
              :error="errorField === input.id ? error : ''"
              @update:model-value="emit('edit', input, $event)"
            />
          </div>
        </section>
      </div>
    </div>
  </article>
</template>

<style scoped>
.amend-card {
  min-width: 0;
  border: 1px solid var(--erp-border);
  border-radius: var(--erp-panel-radius);
  overflow: clip;
}
.amend-card + .amend-card {
  margin-top: 12px;
}
.card-heading {
  display: flex;
  justify-content: space-between;
  align-items: baseline;
  gap: 6px 12px;
  padding: 9px 14px;
  background: #f3f6fa;
  border-bottom: 1px solid var(--erp-border);
}
.card-heading h4,
.configurations-title,
.card-plan h5 {
  margin: 0;
  color: #25334b;
  font-size: 14px;
  font-weight: 600;
}
.card-heading h4 span {
  margin-left: 9px;
  padding-left: 10px;
  border-left: 1px solid #c7d0dd;
  color: #4f6076;
  font-size: 13px;
  font-weight: 400;
}
.card-heading small,
.card-products td small {
  color: var(--erp-muted);
  font-size: 12px;
}
.card-detail {
  display: grid;
  grid-template-columns: minmax(0, 1.05fr) minmax(0, 1fr);
}
.card-products,
.card-plans {
  min-width: 0;
  padding: 14px;
}
.configurations-title {
  margin-bottom: 6px;
}
.configuration + .configuration {
  border-top: 1px solid var(--erp-border);
}
.configuration summary {
  display: grid;
  grid-template-columns: minmax(0, 1fr) auto;
  align-items: center;
  gap: 3px 10px;
  padding: 7px 4px;
  border-radius: var(--el-border-radius-base);
  color: #34455d;
  line-height: 1.5;
  list-style: none;
  cursor: pointer;
}
.configuration summary::-webkit-details-marker {
  display: none;
}
.configuration summary:hover {
  background: var(--erp-subtle);
}
.configuration summary:focus-visible {
  outline: 2px solid var(--erp-primary);
}
.configuration-name strong {
  margin-right: 5px;
  font-weight: 600;
}
.configuration-range {
  grid-column: 1;
  color: var(--erp-muted);
  font-size: 12px;
}
.configuration summary svg {
  grid-column: 2;
  grid-row: 1 / 3;
  color: var(--erp-primary);
}
.configuration[open] summary svg {
  transform: rotate(180deg);
}
.group-members {
  margin: 4px 0 8px;
}
.group-members td:last-child {
  font-variant-numeric: tabular-nums;
}
.card-products table {
  width: 100%;
  border-collapse: collapse;
  table-layout: fixed;
  text-align: left;
  line-height: 1.5;
}
.card-products :is(th, td) {
  padding: 7px 7px 7px 0;
  overflow-wrap: anywhere;
  vertical-align: top;
}
.card-products th {
  color: var(--erp-muted);
  font-size: 12px;
  font-weight: 500;
  padding-top: 0;
  border-bottom: 1px solid var(--erp-border);
}
.specified-products th:first-child {
  width: 43%;
}
.specified-products th:nth-child(2) {
  width: 34%;
}
.card-products tr + tr td {
  border-top: 1px solid #edf0f4;
}
.card-products td {
  font-size: 13px;
  color: #3c4c61;
}
.card-products td strong,
.card-products td small {
  display: block;
}
.card-products td strong {
  font-weight: 500;
  color: #25334b;
}
.card-products td small {
  font-variant-numeric: tabular-nums;
}
.products-toggle {
  color: var(--erp-primary);
  border: 0;
  background: transparent;
  padding: 6px 0;
}
.products-toggle:hover {
  text-decoration: underline;
}
.card-plans {
  border-left: 1px solid var(--erp-border);
}
.card-plan + .card-plan {
  margin-top: 14px;
  padding-top: 14px;
  border-top: 1px solid var(--erp-border);
}
.plan-platforms,
.plan-platforms ul {
  display: flex;
  flex-wrap: wrap;
  align-items: baseline;
  gap: 4px 6px;
}
.plan-platforms {
  margin: 6px 0 12px;
  color: var(--erp-muted);
  font-size: 12px;
}
.plan-platforms ul {
  list-style: none;
  margin: 0;
  padding: 0;
}
.plan-platforms li {
  padding: 1px 6px;
  border-radius: 3px;
  background: var(--el-color-primary-light-9);
  color: #31598a;
}
.plan-inputs {
  display: grid;
  grid-template-columns: repeat(auto-fit, minmax(min(145px, 100%), 1fr));
  gap: 10px 12px;
}
.plan-inputs.single {
  max-width: 232px;
}
@media (max-width: 740px) {
  .card-detail {
    grid-template-columns: minmax(0, 1fr);
  }
  .card-plans {
    border-left: 0;
    border-top: 1px solid var(--erp-border);
  }
  .card-products,
  .card-plans {
    padding: 12px;
  }
  .plan-inputs.single {
    max-width: none;
  }
}
</style>
