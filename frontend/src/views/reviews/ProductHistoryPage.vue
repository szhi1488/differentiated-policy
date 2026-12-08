<script setup>
import { computed, ref, watch } from 'vue'
import { useRoute, useRouter } from 'vue-router'
import { readProductDecisionGroups } from '../../api/policy-reviews'
import { useLatestQuery } from '../../composables/useLatestQuery'
import WorkspacePageHeading from '../../components/WorkspacePageHeading.vue'
import { PRODUCT_REVIEW_DECISIONS } from '../../constants/review-workflow'
import { policyTime } from '../../utils/policy-adapter'

const route = useRoute()
const router = useRouter()
const pageSize = 20
const page = computed(() => {
  const value = Number(route.query.page)
  return Number.isInteger(value) && value > 0 && value <= 2147483647 ? value : 1
})
const opened = ref('')
const { data, loading, error, run } = useLatestQuery()
const load = () => run((signal) => readProductDecisionGroups(page.value, pageSize, signal))
watch(page, load, { immediate: true })
watch(
  () => route.query.policyId,
  (id) => {
    opened.value = typeof id === 'string' ? id : ''
  },
  { immediate: true },
)

function changePage(next) {
  opened.value = ''
  router.replace({ name: 'product-history', query: next > 1 ? { page: next } : {} })
}
</script>
<template>
  <section class="policy-reviews-page">
    <header class="workspace-page-banner">
      <WorkspacePageHeading title="我的初审记录" icon="document" />
    </header>
    <div class="review-panel history-panel" v-loading="loading">
      <el-alert v-if="error" type="error" :closable="false" :title="error.message">
        <el-button link @click="load">重试</el-button>
      </el-alert>
      <el-collapse v-else-if="data?.items.length" v-model="opened" accordion class="history-groups">
        <el-collapse-item v-for="group in data.items" :key="group.policyId" :name="group.policyId">
          <template #title>
            <span class="history-group-title">
              <strong>{{ group.policyCode }}</strong>
              <span>{{ group.decisions.length }} 条审核记录</span>
            </span>
          </template>
          <ul v-if="opened === group.policyId" class="history-decisions">
            <li v-for="row in group.decisions" :key="row.submissionVersion">
              <div class="history-decision">
                <div class="history-decision-meta">
                  <strong>第 {{ row.submissionVersion }} 轮</strong>
                  <el-tag
                    v-if="PRODUCT_REVIEW_DECISIONS[row.decision]"
                    class="product-decision"
                    :type="PRODUCT_REVIEW_DECISIONS[row.decision].type"
                    effect="light"
                    size="small"
                  >
                    {{ PRODUCT_REVIEW_DECISIONS[row.decision].label }}
                  </el-tag>
                  <time v-if="row.decidedAt" :datetime="row.decidedAt">
                    {{ policyTime(row.decidedAt).replace('T', ' ') }}
                  </time>
                </div>
                <p v-if="row.reason" class="history-reason">
                  {{ row.decision === 'REJECT' ? '拒绝原因' : '审核意见' }} · {{ row.reason }}
                </p>
              </div>
              <router-link
                :to="{
                  name: 'review-round',
                  params: { id: group.policyId },
                  query: { round: row.submissionVersion },
                  state: { productHistoryPage: page },
                }"
                :aria-label="`查看 ${group.policyCode} 第 ${row.submissionVersion} 轮`"
              >
                查看
              </router-link>
            </li>
          </ul>
        </el-collapse-item>
      </el-collapse>
      <el-empty v-else-if="!loading" description="暂无本人已签署的初审记录" :image-size="64" />
      <el-pagination
        v-if="data?.total > pageSize"
        class="history-pagination"
        :current-page="page"
        layout="prev,pager,next"
        :total="data.total"
        :page-size="pageSize"
        :pager-count="5"
        @update:current-page="changePage"
      />
    </div>
  </section>
</template>
<style src="./policy-reviews.css"></style>
<style scoped>
.history-panel {
  min-height: 96px;
}
.history-groups {
  border: 0;
}
.history-groups :deep(.el-collapse-item) {
  margin-bottom: 8px;
  border: 1px solid var(--el-border-color-lighter);
  border-radius: 8px;
}
.history-groups :deep(.el-collapse-item:last-child) {
  margin-bottom: 0;
}
.history-groups :deep(.el-collapse-item__header) {
  min-height: 46px;
  height: auto;
  padding: 8px 12px;
  border: 0;
  border-radius: 8px;
  background: #f6f9fe;
  line-height: 1.5;
}
.history-groups :deep(.el-collapse-item__header.is-active) {
  border-radius: 8px 8px 0 0;
  background: var(--el-color-primary-light-9);
}
.history-groups :deep(.el-collapse-item__wrap) {
  border: 0;
  border-radius: 0 0 8px 8px;
}
.history-groups :deep(.el-collapse-item__content) {
  padding: 0 12px;
}
.history-group-title,
.history-decision-meta {
  display: flex;
  flex-wrap: wrap;
  align-items: center;
  gap: 4px 12px;
}
.history-group-title {
  width: 100%;
  justify-content: space-between;
  padding-inline-end: 10px;
}
.history-group-title strong {
  color: #203651;
  font-size: 14px;
}
.history-group-title span,
.history-decision-meta time,
.history-reason {
  color: var(--el-text-color-secondary);
  font-size: 13px;
}
.history-decisions {
  margin: 0;
  padding: 0;
  list-style: none;
}
.history-decisions > li {
  display: grid;
  grid-template-columns: minmax(0, 1fr) auto;
  align-items: start;
  gap: 8px 12px;
  padding: 10px 0;
}
.history-decisions > li + li {
  border-top: 1px solid var(--el-border-color-lighter);
}
.history-decisions a {
  color: var(--el-color-primary);
}
.history-reason {
  display: -webkit-box;
  overflow: hidden;
  margin: 4px 0 0;
  -webkit-box-orient: vertical;
  -webkit-line-clamp: 2;
}
.history-pagination {
  justify-content: flex-end;
  margin-top: 12px;
}
</style>
