<script setup>
import { computed, ref, watch } from 'vue'
import PolicyReviewMembers from '../../components/PolicyReviewMembers.vue'
import PolicyReviewChanges from './PolicyReviewChanges.vue'
import PolicySubmissionContent from '../apply/components/PolicySubmissionContent.vue'
import { reviewRoundAttachmentUrl } from '../../api/policy-reviews'
import { REVIEW_STAGE_LABELS } from '../../constants/review-workflow'
import { policyTime } from '../../utils/policy-adapter'
import {
  policyStatusLabel,
  POLICY_STATUS_LABELS,
  POLICY_STATUS_TYPES,
  EXECUTION_STATUS_LABELS,
  executionStatusOf,
} from '../../constants/policy'

const props = defineProps({
  round: { type: Object, required: true },
  node: { type: String, default: 'PRODUCT_REVIEW' },
})
const activeTab = ref()
watch(
  [() => props.round.id, () => props.round.submissionVersion],
  () => {
    activeTab.value = props.round.changes.length ? 'execution' : 'current'
  },
  { immediate: true },
)
const snapshot = computed(() => {
  const submitted = props.round.snapshot
  // 分流依据含每张旧单的截止，提交快照同时保存申请人填写的原因和证明。
  const adjustments = new Map(props.round.adjustments.map((item) => [item.target.policyId, item]))
  for (const item of submitted.consent?.endAdjustments ?? []) {
    adjustments.set(item.target.policyId, item)
  }
  return {
    ...submitted,
    executionStatus: executionStatusOf(props.round),
    timeHistory: props.round.timeHistory,
    executionClosure: props.round.executionClosure,
    endAdjustments: [...adjustments.values()],
  }
})
const attachmentUrl = (fileId) =>
  reviewRoundAttachmentUrl(props.round.id, props.round.submissionVersion, fileId)
</script>

<template>
  <section class="review-panel round-overview">
    <header class="round-heading">
      <h2>
        {{ round.policyCode }}
        <span>· 第 {{ round.submissionVersion }} 轮</span>
      </h2>
      <el-tag
        v-if="round.settingsVersion == null"
        :type="POLICY_STATUS_TYPES[round.status]"
        effect="plain"
      >
        {{ policyStatusLabel(round) }}
      </el-tag>
      <el-tag v-if="executionStatusOf(round)" type="info" effect="plain">
        执行状态 · {{ EXECUTION_STATUS_LABELS[executionStatusOf(round)] }}
      </el-tag>
    </header>
    <p v-if="round.currentSubmissionVersion !== round.submissionVersion" class="round-note">
      已有新一轮，本页仅显示所查轮次。
    </p>
    <p v-else-if="round.status === 'REJECTED'" class="round-note">
      本轮已由{{ REVIEW_STAGE_LABELS[round.rejectedAtStage] || '审核人' }}退回给原申请人{{
        snapshot.applicantName
      }}。
    </p>
    <p v-else-if="round.status !== 'PENDING'" class="round-note">
      本轮已处理 · {{ POLICY_STATUS_LABELS[round.status] }}
    </p>
    <p v-else-if="node !== round.reviewStage" class="round-note">
      当前环节为{{ REVIEW_STAGE_LABELS[round.reviewStage] }}，此链接仅供查看。
    </p>
    <p
      v-else-if="round.reviewStage === 'PRODUCT_REVIEW' && round.allowedActions?.length"
      class="round-note"
    >
      请回到飞书私聊审核卡确认本轮申请。
    </p>
    <PolicyReviewMembers
      v-if="round.settingsVersion != null"
      class="round-progress"
      :round="round"
    />
    <template v-else-if="round.status === 'WITHDRAWN'">
      <p class="round-note">
        撤回人 {{ round.withdrawnByName }} · {{ policyTime(round.withdrawnAt).replace('T', ' ') }}
      </p>
      <p v-if="round.withdrawReason" class="round-note">撤回原因：{{ round.withdrawReason }}</p>
    </template>
  </section>
  <section class="review-panel round-detail">
    <PolicySubmissionContent
      v-model="activeTab"
      :detail="snapshot"
      :attachment-url="attachmentUrl"
      current-label="本轮提交内容"
      aria-label="本轮审核详情"
    >
      <template #before>
        <el-tab-pane v-if="round.changes.length" label="逐段执行依据" name="execution">
          <PolicyReviewChanges :changes="round.changes" />
        </el-tab-pane>
      </template>
    </PolicySubmissionContent>
  </section>
</template>

<style scoped>
.round-heading {
  display: flex;
  align-items: baseline;
  flex-wrap: wrap;
  gap: 6px 12px;
}
.round-overview .round-heading h2 {
  margin: 0;
  color: #203651;
  font-size: clamp(18px, 2vw, 22px);
  font-variant-numeric: tabular-nums;
}
.round-heading h2 span {
  color: var(--el-text-color-secondary);
  font-size: 14px;
  font-weight: 500;
}
.round-note {
  margin: 3px 0 0;
  color: var(--el-text-color-secondary);
}
.round-progress {
  margin-top: 14px;
  padding-top: 12px;
  border-top: 1px solid var(--el-border-color-lighter);
}
.review-panel.round-detail {
  padding-top: 8px;
}
.round-detail :deep(.el-tabs__item) {
  padding-inline: clamp(8px, 2vw, 20px);
}
</style>
