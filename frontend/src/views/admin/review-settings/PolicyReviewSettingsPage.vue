<script setup>
import { computed, nextTick, ref, shallowRef, toRaw, watch } from 'vue'
import { ElMessage, ElMessageBox } from 'element-plus'
import 'element-plus/es/components/message/style/css'
import 'element-plus/es/components/message-box/style/css'
import WorkspacePageHeading from '../../../components/WorkspacePageHeading.vue'
import {
  readReviewSettings,
  saveReviewSettings,
  saveLateRecipient,
} from '../../../api/policy-review-settings'
import { useLatestQuery } from '../../../composables/useLatestQuery'
import { useReviewerSelectionWrite } from '../../../composables/useReviewerSelectionWrite'
import BrandReviewAssignments from './BrandReviewAssignments.vue'
import ReviewerPicker from './ReviewerPicker.vue'

const { data: settings, loading, error, run } = useLatestQuery()
const { saving, error: saveError, needsReload, reset, run: write } = useReviewerSelectionWrite()
// 互换两个品牌的采购等操作需要先补齐关联分工，再按同一版本一起写入。
const incomplete = ref(null)
const brands = computed(() => incomplete.value?.brands ?? settings.value?.brands ?? [])
const activeBrandId = ref('')
const editing = shallowRef(null)
const locked = computed(() => saving.value || loading.value || needsReload.value)
// null 表示未指定审核人，undefined 表示重读后该审核范围已不存在。
const currentReviewer = computed(() => {
  const target = editing.value
  if (!target) {
    return null
  }
  if (target.group === 'ADMIN') {
    return settings.value?.lateRecipient ?? null
  }
  const brand = brands.value.find((item) => item.brandId === target.brandId)
  if (!brand) {
    return undefined
  }
  if (target.group === 'PURCHASE') {
    return brand.purchaseReviewer ?? null
  }
  if (brand.productMode === 'BY_BRAND') {
    return target.seriesId ? undefined : (brand.brandProductReviewer ?? null)
  }
  const series = brand.series.find((item) => item.seriesId === target.seriesId)
  return series ? (series.productReviewer ?? null) : undefined
})
watch(brands, (list) => {
  if (!list.some((brand) => brand.brandId === activeBrandId.value)) {
    activeBrandId.value = list[0]?.brandId ?? ''
  }
})

async function load() {
  await run(readReviewSettings, { keepData: true })
  if (!settings.value) {
    return
  }
  incomplete.value = null
  reset()
  if (currentReviewer.value === undefined) {
    closePicker()
    ElMessage.warning('审核范围已变化，请在最新名单中重新选择。')
  } else if (editing.value?.brandId) {
    activeBrandId.value = editing.value.brandId
  }
}
void load()

function openPicker(target) {
  if (locked.value) {
    return
  }
  reset()
  editing.value = target
}

function closePicker() {
  const trigger = editing.value?.trigger
  editing.value = null
  if (!needsReload.value) {
    reset()
  }
  nextTick(() => trigger?.focus({ preventScroll: true }))
}

// 未分配任何人的品牌无需提交，按系列分工允许逐步补齐初审人。
function assignmentsFor(list) {
  return list
    .map((brand) => {
      const bySeries = brand.productMode === 'BY_SERIES'
      return {
        brandId: brand.brandId,
        productMode: brand.productMode,
        purchaseUserId: brand.purchaseReviewer?.id ?? null,
        brandProductUserId: bySeries ? null : (brand.brandProductReviewer?.id ?? null),
        series: bySeries
          ? brand.series
              .filter((item) => item.productReviewer)
              .map((item) => ({ seriesId: item.seriesId, productUserId: item.productReviewer.id }))
          : [],
      }
    })
    .filter((brand) => brand.purchaseUserId || brand.brandProductUserId || brand.series.length)
}
function assignmentError(list, assignments) {
  const purchaseBrands = new Map()
  for (const { brandId, purchaseUserId, productMode, brandProductUserId } of assignments) {
    const { brandName, purchaseReviewer } = list.find((brand) => brand.brandId === brandId)
    if (!purchaseUserId) {
      return `请为${brandName}选择品牌终审采购。`
    }
    const otherBrand = purchaseBrands.get(purchaseUserId)
    if (otherBrand) {
      return `${purchaseReviewer.name}只能负责一个品牌，请为「${otherBrand}」和「${brandName}」选择不同的采购。`
    }
    purchaseBrands.set(purchaseUserId, brandName)
    if (productMode === 'BY_BRAND' && !brandProductUserId) {
      return `请为${brandName}选择品牌初审人。`
    }
  }
  return ''
}

function updateBrand(brandId, change) {
  if (locked.value || !settings.value) {
    return
  }
  const list = structuredClone(toRaw(brands.value))
  const brand = list.find((item) => item.brandId === brandId)
  change(brand)
  const assignments = assignmentsFor(list)
  const reason = assignmentError(list, assignments)
  if (reason) {
    incomplete.value = { brands: list, reason }
    closePicker()
    return
  }
  if (JSON.stringify(assignments) === JSON.stringify(assignmentsFor(settings.value.brands))) {
    // 空品牌的初审方式在指定负责人时一并保存。
    incomplete.value =
      !brand.purchaseReviewer && brand.productMode === 'BY_BRAND'
        ? { brands: list, reason: `请为${brand.brandName}选择品牌初审人和终审采购。` }
        : null
    closePicker()
    return
  }
  const expectedVersion = settings.value.version
  return write(
    (signal) => saveReviewSettings({ expectedVersion, brands: assignments }, signal),
    (result) => {
      if (result?.version !== expectedVersion + 1 || !Array.isArray(result.brands)) {
        throw new Error('请重新读取品牌与系列审核分工。')
      }
      incomplete.value = null
      settings.value = result
      closePicker()
      ElMessage.success('审核分工已更新')
    },
  )
}

function selectReviewer(person) {
  const { group, seriesId, brandId } = editing.value
  if (group === 'ADMIN') {
    return setRecipient(person)
  }
  return updateBrand(brandId, (brand) => {
    const reviewer = toRaw(person)
    if (group === 'PURCHASE') {
      brand.purchaseReviewer = reviewer
    } else if (seriesId) {
      brand.series.find((item) => item.seriesId === seriesId).productReviewer = reviewer
    } else {
      brand.brandProductReviewer = reviewer
    }
  })
}

async function changeMode(brand, mode) {
  if (locked.value || brand.productMode === mode) {
    return
  }
  const message =
    mode === 'BY_BRAND'
      ? `将「${brand.brandName}」改为按品牌初审？指定品牌初审人后，该人员将接替各系列初审人。`
      : `将「${brand.brandName}」改为按系列初审？各系列需要分别指定初审人。`
  try {
    await ElMessageBox.confirm(message, '切换初审分工', {
      confirmButtonText: '确认切换',
      cancelButtonText: '取消',
    })
  } catch {
    return
  }
  return updateBrand(brand.brandId, (item) => {
    item.productMode = mode
  })
}

function setRecipient(person) {
  const userId = person?.id ?? null
  const expectedVersion = settings.value.version
  return write(
    (signal) => saveLateRecipient({ expectedVersion, userId }, signal),
    (result) => {
      if (
        result?.version !== expectedVersion + 1 ||
        (result.lateRecipient?.id ?? null) !== userId
      ) {
        throw new Error('请重新读取补提通知收件人。')
      }
      settings.value.version = result.version
      settings.value.lateRecipient = result.lateRecipient
      closePicker()
      ElMessage.success('补提通知收件人已保存')
    },
  )
}
</script>

<template>
  <section class="review-settings" aria-labelledby="review-settings-title">
    <header class="workspace-page-banner">
      <WorkspacePageHeading
        heading-id="review-settings-title"
        title="政策审核设置"
        icon="settings"
      />
    </header>

    <section class="settings-card" aria-labelledby="assignments-title">
      <div class="settings-heading">
        <h2 id="assignments-title">审核分工</h2>
        <el-button
          v-if="settings"
          :title="`运营统筹人：${settings.lateRecipient?.name || '未指定'}`"
          aria-haspopup="dialog"
          :disabled="locked"
          @click="
            openPicker({
              group: 'ADMIN',
              title:
                '运营统筹人须由本企业已启用的管理员担任。各平台补提政策经采购终审通过后，统筹人会收到飞书私聊通知。',
              trigger: $event.currentTarget,
            })
          "
        >
          补提通知
        </el-button>
      </div>

      <p v-if="loading && !settings" class="loading-hint" role="status">正在读取审核分工…</p>
      <el-alert v-else-if="error" type="error" :closable="false" :title="error.message" show-icon>
        <el-button link @click="load">重新读取名单</el-button>
      </el-alert>
      <template v-else-if="settings">
        <el-alert
          v-if="!settings.policyChatConfigured"
          title="飞书业务群尚未配置，请部署人员核对服务端环境变量 FEISHU_POLICY_CHAT_ID。"
          type="warning"
          :closable="false"
          show-icon
        />
        <el-alert
          v-if="incomplete"
          type="warning"
          :closable="false"
          :title="`分工尚未保存。${incomplete.reason}补齐后一起保存。`"
          show-icon
        >
          <el-button link :disabled="locked" @click="incomplete = null">放弃待补齐的修改</el-button>
        </el-alert>
        <el-alert
          v-if="saveError && !editing"
          type="error"
          :closable="false"
          :title="saveError"
          show-icon
        >
          <el-button v-if="needsReload" link @click="load">
            {{ incomplete ? '放弃待补齐的修改并重新读取' : '重新读取名单' }}
          </el-button>
        </el-alert>
        <el-empty v-if="!brands.length" description="请先在商品中心的数据字典中添加品牌" />
        <el-tabs v-else v-model="activeBrandId" class="brand-tabs">
          <el-tab-pane
            v-for="brand in brands"
            :key="brand.brandId"
            :name="brand.brandId"
            :label="brand.brandName"
          >
            <BrandReviewAssignments
              v-if="activeBrandId === brand.brandId"
              :brand="brand"
              :disabled="locked"
              @edit="openPicker({ ...$event, brandId: brand.brandId })"
              @update-mode="changeMode(brand, $event)"
            />
          </el-tab-pane>
        </el-tabs>
      </template>
    </section>
    <ReviewerPicker
      v-if="editing"
      :group="editing.group"
      :title="editing.title"
      :model-value="currentReviewer"
      :saving="saving"
      :needs-reload="needsReload || loading || !settings"
      @close="closePicker"
      @select="selectReviewer"
    >
      <el-alert
        v-if="saveError || error"
        :title="error?.message || saveError"
        type="error"
        :closable="false"
        show-icon
      >
        <el-button v-if="needsReload || error" :loading="loading" link @click="load">
          {{ incomplete ? '放弃待补齐的修改并重新读取' : '重新读取名单' }}
        </el-button>
      </el-alert>
    </ReviewerPicker>
  </section>
</template>

<style scoped>
.review-settings {
  display: grid;
  gap: 16px;
  min-width: 0;
}
.workspace-page-banner {
  display: flex;
  align-items: center;
}
.settings-card {
  min-width: 0;
  padding: 16px 18px;
  background: #fff;
  border: 1px solid var(--erp-border);
  border-radius: var(--erp-panel-radius);
}
.settings-heading {
  display: flex;
  align-items: center;
  gap: 12px;
  justify-content: space-between;
  flex-wrap: wrap;
  margin-bottom: 14px;
}
.settings-heading h2 {
  font-size: 18px;
  color: #203651;
  line-height: 1.5;
}
.loading-hint {
  margin-top: 4px;
  color: #596b80;
  line-height: 1.65;
}
.settings-card > .el-alert {
  margin: 12px 0;
  overflow-wrap: anywhere;
}
.brand-tabs {
  --el-tabs-header-height: 44px;
}
.brand-tabs :deep(.el-tabs__header) {
  margin-bottom: 16px;
}
.brand-tabs :deep(.el-tabs__nav-wrap::after) {
  height: 1px;
  background: #e4eaf2;
}
.brand-tabs :deep(.el-tabs__item) {
  font-weight: 600;
}
@media (max-width: 600px) {
  .settings-card {
    padding: 16px 14px;
  }
}
</style>
