<script setup>
import { computed, nextTick, ref, watch } from 'vue'
import { useRouter } from 'vue-router'
import { ElMessage } from 'element-plus'
import 'element-plus/es/components/message/style/css'
import PolicyExecutionClosureDialog from '../../components/PolicyExecutionClosureDialog.vue'
import { EXECUTION_ACTION_LABELS, roundClosureAction } from '../../constants/policy'
import WorkspacePageHeading from '../../components/WorkspacePageHeading.vue'
import PolicyReviewRoundContent from './PolicyReviewRoundContent.vue'
import ProductReviewRecordCard from './ProductReviewRecordCard.vue'
import { authSession } from '../../composables/useAuthSession'
import { usePolicyReviewRound } from '../../composables/usePolicyReviewRound'
import { canOpen } from '../../constants/navigation'
import { reviewReturnLocation } from '../../utils/workspace-route'
import './policy-reviews.css'

const props = defineProps({
  policyId: { type: String, required: true },
  submissionVersion: { type: Number, required: true },
})
const router = useRouter()
const { round, loading, error, refresh } = usePolicyReviewRound(props)
const showEvidence = ref(false)
const banner = ref(null)
const closureTarget = ref(null)
const closureAction = computed(() => roundClosureAction(round.value))
function startClosure() {
  if (closureAction.value) {
    closureTarget.value = { ...round.value, action: closureAction.value }
  }
}
function finishClosure(action) {
  closureTarget.value = null
  ElMessage.success('政策已' + EXECUTION_ACTION_LABELS[action])
  void refresh()
}
const isProductRecord = computed(
  () => round.value?.productRecord && canOpen(authSession.user.value, 'product-history'),
)
const returnTo = computed(() => {
  if (!isProductRecord.value) {
    return reviewReturnLocation(authSession.user.value)
  }
  const page = router.options?.history?.state?.productHistoryPage
  return {
    name: 'product-history',
    query: { policyId: round.value.id, ...(page > 1 ? { page } : {}) },
  }
})
watch([() => props.policyId, () => props.submissionVersion], () => {
  showEvidence.value = false
  closureTarget.value = null
})
async function toggleEvidence(show) {
  showEvidence.value = show
  await nextTick()
  banner.value?.scrollIntoView?.({ block: 'start' })
}
</script>

<template>
  <section class="policy-reviews-page">
    <header ref="banner" class="workspace-page-banner">
      <WorkspacePageHeading :title="isProductRecord ? '初审记录详情' : '政策审核详情'" />
      <div>
        <el-button v-if="closureAction" type="danger" plain @click="startClosure">
          {{ EXECUTION_ACTION_LABELS[closureAction] }}政策
        </el-button>
        <el-button
          v-if="isProductRecord && showEvidence"
          link
          type="primary"
          @click="toggleEvidence(false)"
        >
          返回简要记录
        </el-button>
        <el-button @click="router.push(returnTo)">
          {{ returnTo.name === 'product-history' ? '返回初审记录' : '返回工作台' }}
        </el-button>
      </div>
    </header>
    <section v-if="(loading && !round) || error" class="review-panel">
      <p v-if="loading" role="status">正在读取本轮审核详情…</p>
      <el-alert v-else :title="error.message" type="error" :closable="false" show-icon>
        <el-button link type="primary" @click="refresh">重新读取本轮</el-button>
      </el-alert>
    </section>
    <ProductReviewRecordCard
      v-else-if="isProductRecord && !showEvidence"
      :round="round"
      @show-evidence="toggleEvidence(true)"
    />
    <PolicyReviewRoundContent v-else-if="round" :round="round" />
    <PolicyExecutionClosureDialog
      v-if="closureTarget"
      :target="closureTarget"
      @close="closureTarget = null"
      @completed="finishClosure"
      @refresh="refresh"
    />
  </section>
</template>
