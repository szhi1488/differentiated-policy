<script setup>
import { watch } from 'vue'
import { ElMessage } from 'element-plus'
import 'element-plus/es/components/message/style/css'
import { usePolicyGoodsPicker } from '../../../composables/usePolicyGoodsPicker'
import { catalogConfigLabel } from '../../../utils/catalog-dictionary'

const props = defineProps({
  lockedScope: Object,
  optionsCache: Map,
  editing: { type: Boolean, default: false },
  initialGoods: { type: Array, default: () => [] },
  existingGoods: { type: Array, default: () => [] },
  addedKeys: { type: Array, default: () => [] },
  specifiedIds: { type: Array, default: () => [] },
  blockedConfigurations: { type: Set, default: () => new Set() },
})
const emit = defineEmits(['close', 'confirm'])
const {
  mode,
  special,
  changeMode,
  brandId,
  seriesId,
  spuId,
  config,
  keyword,
  page,
  total,
  rows,
  brands,
  series,
  models,
  configOptions,
  optionsLoading,
  listBusy,
  selecting,
  optionsError,
  listError,
  selectionError,
  added,
  isBlocked,
  selected,
  removed,
  changeBrand,
  changeSeries,
  changeModel,
  changeConfig,
  toggle,
  applySearch,
  openOptions,
  loadOptions,
  loadPage,
  selectConfigurations,
  reselectGroups,
  pageSize,
} = usePolicyGoodsPicker(props)

watch([optionsError, listError, selectionError], (errors, previous) => {
  errors.forEach((message, index) => {
    if (message && message !== previous[index]) {
      ElMessage({ message, type: 'error', showClose: true })
    }
  })
})

function checked(item) {
  return (
    selected.value.has(item.id) ||
    (props.editing && added.value.has(item.id) && !removed.value.has(item.id))
  )
}
</script>

<template>
  <el-drawer
    :model-value="true"
    append-to-body
    size="min(790px, 100%)"
    class="policy-goods-picker"
    :title="editing ? '编辑适用配置' : '选择适用商品'"
    @close="$emit('close')"
  >
    <el-radio-group
      v-if="!editing"
      :model-value="mode"
      class="policy-picker-mode"
      aria-label="选品方式"
      :disabled="selecting"
      @update:model-value="changeMode"
    >
      <el-radio-button value="COMMON">选择手机型号</el-radio-button>
      <el-radio-button value="SPECIFIED">指定适用机型</el-radio-button>
    </el-radio-group>
    <p class="policy-picker-instruction">
      {{
        special
          ? '选择一件具体商品，可按平台填写数量和补贴。'
          : '选择配置后整组加入，包含该机型配置下的全部在售商品。'
      }}
    </p>
    <p class="policy-picker-instruction">
      每张政策限同一品牌、同一系列。普通和指定商品共用此范围。
    </p>
    <div class="policy-picker-filters">
      <el-select
        :model-value="brandId"
        :disabled="!!lockedScope || selecting"
        placeholder="全部品牌"
        aria-label="商品品牌"
        clearable
        :loading="optionsLoading.brands"
        @update:model-value="changeBrand"
        @visible-change="openOptions('brands', $event)"
      >
        <el-option v-for="item in brands" :key="item.id" :label="item.name" :value="item.id" />
      </el-select>
      <el-select
        :model-value="seriesId"
        :disabled="!!lockedScope || selecting"
        placeholder="全部系列"
        aria-label="商品系列"
        clearable
        :loading="optionsLoading.series"
        @update:model-value="changeSeries"
        @visible-change="openOptions('series', $event)"
      >
        <el-option v-for="item in series" :key="item.id" :label="item.name" :value="item.id" />
      </el-select>
      <el-select
        :model-value="spuId"
        placeholder="全部机型"
        aria-label="商品机型"
        clearable
        :disabled="selecting"
        :loading="optionsLoading.models"
        @update:model-value="changeModel"
        @visible-change="openOptions('models', $event)"
      >
        <el-option v-for="item in models" :key="item.id" :label="item.name" :value="item.id" />
      </el-select>
      <el-select
        :model-value="config"
        :placeholder="special ? '全部配置' : '请选择整组配置'"
        aria-label="商品配置"
        multiple
        collapse-tags
        collapse-tags-tooltip
        clearable
        :disabled="selecting"
        :loading="optionsLoading.configurations"
        @update:model-value="changeConfig"
        @visible-change="openOptions('configurations', $event)"
      >
        <el-option
          v-for="item in configOptions"
          :key="item.key"
          :label="item.label"
          :value="item.key"
          :disabled="item.disabled"
        />
      </el-select>
    </div>

    <div v-if="optionsError" class="policy-picker-retry">
      <el-button link type="primary" @click="loadOptions">重试筛选项</el-button>
    </div>
    <div class="policy-picker-summary">
      <span>{{ listBusy ? '正在查询商品…' : `${total} 件符合条件` }}</span>
      <el-input
        v-model="keyword"
        class="policy-picker-search"
        aria-label="商品关键词"
        placeholder="商品名称或颜色"
        maxlength="128"
        clearable
        @clear="applySearch"
        @keydown.enter.stop.prevent="applySearch"
      >
        <template #append>
          <el-button @click="applySearch">查询</el-button>
        </template>
      </el-input>
    </div>

    <div v-if="listError" class="policy-picker-retry">
      <el-button link type="primary" @click="loadPage">重试查询</el-button>
    </div>
    <div v-else-if="rows.length" class="policy-picker-list" role="group" aria-label="在售商品列表">
      <div
        v-for="item in rows"
        :key="item.id"
        class="policy-picker-row"
        :class="{ 'is-selected': checked(item) }"
      >
        <el-radio
          v-if="special"
          :model-value="[...selected.keys()][0]"
          :value="item.id"
          :disabled="added.has(item.id)"
          @update:model-value="toggle(item, true)"
        >
          <strong>{{ item.brand }} / {{ item.series }} / {{ item.model }}</strong>
        </el-radio>
        <strong v-else>{{ item.brand }} / {{ item.series }} / {{ item.model }}</strong>
        <span class="policy-picker-spec">
          {{ [catalogConfigLabel(item.config), item.color].filter(Boolean).join(' · ') }}
        </span>
        <el-tag v-if="added.has(item.id)" size="small" type="info">
          {{ removed.has(item.id) ? '待移除' : '已加入' }}
        </el-tag>
        <el-tag v-else-if="isBlocked(item)" size="small" type="info">已在其他卡片</el-tag>
        <el-tag v-else-if="checked(item)" size="small">已选</el-tag>
      </div>
    </div>
    <el-empty v-else-if="!listBusy" :image-size="60" description="没有符合条件的在售商品" />
    <el-pagination
      v-if="total > pageSize"
      v-model:current-page="page"
      class="policy-picker-pagination"
      aria-label="商品分页"
      layout="prev, pager, next"
      :pager-count="5"
      :page-size="pageSize"
      :total="total"
      :disabled="listBusy"
    />

    <template #footer>
      <div v-if="selectionError" class="policy-picker-retry">
        <el-button link type="primary" @click="selectConfigurations">重试勾选配置</el-button>
      </div>
      <div class="policy-picker-footer">
        <span aria-live="polite">
          {{
            selecting
              ? '正在勾选配置内的在售商品…'
              : editing
                ? `新增 ${selected.size} 件，移除 ${removed.size} 件`
                : `已选 ${selected.size} 件`
          }}
        </span>
        <el-button
          v-if="editing && config.length"
          link
          type="primary"
          :disabled="selecting || optionsLoading.configurations"
          @click="reselectGroups"
        >
          按在售商品重选整组
        </el-button>
        <el-button @click="$emit('close')">取消</el-button>
        <el-button
          type="primary"
          :disabled="selecting || !!selectionError || (!selected.size && !removed.size)"
          @click="emit('confirm', [...selected.values()], [...removed], mode)"
        >
          {{ editing ? '保存配置' : '加入政策' }}
        </el-button>
      </div>
    </template>
  </el-drawer>
</template>
