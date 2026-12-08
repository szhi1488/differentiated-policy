<script setup>
import { catalogConfigLabel } from '../../../utils/catalog-dictionary'
import { CATALOG_SALES_STATES } from '../../../constants/catalog'

defineProps({
  rows: { type: Array, required: true },
  checked: { type: Function, required: true },
  disabled: Boolean,
  loading: Boolean,
  error: Object,
  onlySelected: Boolean,
})
const emit = defineEmits(['toggle', 'retry'])
</script>

<template>
  <div class="status-grid-scroll" :aria-busy="loading">
    <table class="status-grid" aria-label="批量状态商品明细">
      <thead>
        <tr>
          <th scope="col" class="status-grid-check">勾选</th>
          <th scope="col">商品 / SKU</th>
          <th scope="col" class="status-grid-directory">品牌 / 系列</th>
          <th scope="col" class="status-grid-model">机型</th>
          <th scope="col" class="status-grid-spec">配置 / 颜色</th>
          <th scope="col" class="status-grid-state">当前状态</th>
        </tr>
      </thead>
      <tbody>
        <tr v-if="error || loading || !rows.length">
          <td colspan="6" class="status-grid-empty">
            <span v-if="error" role="alert">
              {{ error.message }}
              <el-button link type="primary" @click="emit('retry')">重试</el-button>
            </span>
            <span v-else-if="loading">正在读取商品…</span>
            <span v-else>{{ onlySelected ? '尚未勾选商品' : '没有符合筛选条件的商品' }}</span>
          </td>
        </tr>
        <tr
          v-for="row in !error && !loading ? rows : []"
          :key="row.id"
          class="status-picker-row"
          :class="{ 'is-checked': checked(row.id) }"
        >
          <td class="status-grid-check">
            <input
              type="checkbox"
              :aria-label="'选择商品 ' + (row.sku || row.productNo || row.id)"
              :disabled="disabled"
              :checked="checked(row.id)"
              @change="emit('toggle', row, $event.target.checked)"
            />
          </td>
          <td class="status-grid-product">
            <strong>{{ row.name || row.productNo || row.id }}</strong>
            <small v-if="row.sku">SKU {{ row.sku }}</small>
            <small v-if="row.productNo">货号 {{ row.productNo }}</small>
            <small v-if="!row.sku && !row.productNo">商品 ID {{ row.id }}</small>
            <small class="status-grid-mobile-detail">
              {{
                [row.model, row.config && catalogConfigLabel(row.config), row.color]
                  .filter(Boolean)
                  .join(' · ')
              }}
            </small>
          </td>
          <td class="status-grid-directory">
            {{ row.brand }}
            <small>{{ row.series }}</small>
          </td>
          <td class="status-grid-model">{{ row.model }}</td>
          <td class="status-grid-spec">
            {{ row.config && catalogConfigLabel(row.config) }}
            <small>{{ row.color }}</small>
          </td>
          <td class="status-grid-state">
            <el-tag size="small" :type="CATALOG_SALES_STATES[row.status]?.type || 'info'">
              {{ CATALOG_SALES_STATES[row.status]?.label || '未知' }}
            </el-tag>
          </td>
        </tr>
      </tbody>
    </table>
  </div>
</template>
<style scoped>
.status-grid-scroll {
  overflow: auto;
  max-height: clamp(180px, 39dvh, 460px);
  border-block: 1px solid var(--el-border-color-light);
}
.status-grid {
  width: 100%;
  table-layout: fixed;
  border-spacing: 0;
  font-size: 13px;
  text-align: left;
  color: var(--el-text-color-regular);
}
.status-grid th {
  position: sticky;
  top: 0;
  z-index: 1;
  background: var(--el-fill-color-light);
  font-weight: 600;
  color: var(--el-text-color-primary);
}
.status-grid td,
.status-grid th {
  padding: 9px 10px;
  overflow-wrap: anywhere;
}
.status-grid td {
  border-top: 1px solid var(--el-border-color-lighter);
}
.status-grid tbody tr:first-child td {
  border-top: 0;
}
.status-grid td strong {
  font-weight: 600;
  color: var(--el-text-color-primary);
}
.status-grid small {
  display: block;
  font-size: 12px;
  color: var(--el-text-color-secondary);
  margin-top: 2px;
}
.status-grid .status-grid-mobile-detail {
  display: none;
}
.status-grid-check {
  width: 50px;
  text-align: center;
}
.status-grid-check input {
  width: 16px;
  height: 16px;
  vertical-align: middle;
  accent-color: var(--el-color-primary);
  cursor: pointer;
}
.status-grid-directory {
  width: 15%;
}
.status-grid-model {
  width: 16%;
}
.status-grid-spec {
  width: 15%;
}
.status-grid-state {
  width: 84px;
}
.status-grid .status-grid-empty {
  text-align: center;
  padding: 28px 12px;
  color: var(--el-text-color-secondary);
}
.status-picker-row.is-checked {
  background: var(--el-color-primary-light-9);
}
@media (max-width: 750px) {
  .status-grid-model {
    display: none;
  }
  .status-grid-directory {
    width: 17%;
  }
  .status-grid-spec {
    width: 19%;
  }
}
@media (max-width: 600px) {
  .status-grid-directory,
  .status-grid-spec {
    display: none;
  }
  .status-grid .status-grid-mobile-detail {
    display: block;
  }
  .status-grid-check {
    width: 37px;
  }
  .status-grid-state {
    width: 70px;
  }
  .status-grid td,
  .status-grid th {
    padding: 7px 4px;
  }
}
</style>
