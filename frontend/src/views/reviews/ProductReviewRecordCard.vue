<script setup>
import { computed } from 'vue'
import { PRODUCT_REVIEW_DECISIONS } from '../../constants/review-workflow'
import { EXECUTION_STATUS_LABELS, executionStatusOf } from '../../constants/policy'
import { policyTime } from '../../utils/policy-adapter'

const props = defineProps({ round: { type: Object, required: true } })
defineEmits(['show-evidence'])
const record = computed(() => props.round.productRecord)
const evidence = computed(() => record.value.evidence)
const decision = computed(() => PRODUCT_REVIEW_DECISIONS[record.value.decision])
const executionStatus = computed(() => EXECUTION_STATUS_LABELS[executionStatusOf(props.round)])
</script>

<template>
  <section class="review-panel product-record" aria-label="本轮初审记录">
    <header class="record-heading">
      <div>
        <h2>
          {{ round.policyCode }}
          <span>· 第 {{ round.submissionVersion }} 轮</span>
        </h2>
        <p class="record-meta">
          {{ record.reviewerName }}
          <time v-if="record.decidedAt" :datetime="record.decidedAt">
            {{ policyTime(record.decidedAt).replace('T', ' ') }}
          </time>
        </p>
      </div>
      <el-tag v-if="decision" class="product-decision" :type="decision.type" effect="light">
        初审{{ decision.label }}
      </el-tag>
      <el-tag v-if="executionStatus" type="info" effect="plain">
        执行状态 · {{ executionStatus }}
      </el-tag>
    </header>

    <p
      v-if="record.reason"
      class="record-reason"
      :class="{ 'is-rejected': record.decision === 'REJECT' }"
    >
      <strong>{{ record.decision === 'REJECT' ? '拒绝原因' : '审核意见' }}</strong>
      <span>{{ record.reason }}</span>
    </p>

    <article
      v-for="group in evidence.groups"
      :key="group.scope + '/' + group.period"
      class="record-group"
    >
      <header>
        <h3>{{ group.decision }} · {{ group.policyNames.join(' ＋ ') }}</h3>
        <p>{{ group.scope }}</p>
        <p class="record-muted">{{ group.period }}</p>
      </header>
      <ul class="record-policies">
        <li v-for="policy in group.policies" :key="policy.name">
          <strong :class="{ 'current-policy': policy.application }">{{ policy.name }}</strong>
          <span class="record-muted">（{{ policy.role }}）</span>
          <p>{{ policy.terms }}</p>
        </li>
      </ul>
      <p
        v-if="group.policyNames.length > group.policies.length"
        class="record-muted record-group-note"
      >
        另有 {{ group.policyNames.length - group.policies.length }} 张拟采用政策，详见完整依据。
      </p>
      <p v-if="!group.includesApplication" class="record-muted record-group-note">
        本次申请未在本段采用
      </p>
      <p v-if="group.removedPolicyNames.length" class="record-muted record-group-note">
        退出本段 · {{ group.removedPolicyNames.join('、') }}
      </p>
    </article>
    <p v-if="evidence.remainingGroups" class="record-muted record-more">
      另有 {{ evidence.remainingGroups }} 组叠加安排，详见完整依据。
    </p>

    <section v-if="evidence.adjustments.length" class="record-adjustments">
      <h3>随单截止调整</h3>
      <ul>
        <li v-for="adjustment in evidence.adjustments" :key="adjustment.summary">
          <p>{{ adjustment.summary }}</p>
          <p v-if="adjustment.reason" class="record-muted">{{ adjustment.reason }}</p>
        </li>
      </ul>
      <p v-if="evidence.remainingAdjustments" class="record-muted">
        另有 {{ evidence.remainingAdjustments }} 项调整，详见完整依据。
      </p>
    </section>

    <footer class="record-footer">
      <span>本单提交人 {{ round.snapshot.applicantName }}</span>
      <el-button link type="primary" @click="$emit('show-evidence')">查看完整依据</el-button>
    </footer>
  </section>
</template>

<style scoped>
.product-record {
  box-sizing: border-box;
  justify-self: center;
  width: min(100%, 760px);
}
.record-heading,
.record-footer {
  display: flex;
  flex-wrap: wrap;
  align-items: center;
  justify-content: space-between;
  gap: 6px 12px;
}
.product-record .record-heading h2 {
  margin: 0;
  font-size: 20px;
  line-height: 1.4;
}
.record-heading h2 span {
  font-size: 14px;
  font-weight: 500;
  color: var(--el-text-color-secondary);
}
.record-meta {
  display: flex;
  flex-wrap: wrap;
  gap: 0 10px;
  margin: 4px 0 0;
}
.record-meta,
.record-muted,
.record-footer {
  color: var(--el-text-color-secondary);
  font-size: 13px;
}
.record-reason {
  margin: 12px 0 0;
  padding: 8px 12px;
  border-left: 3px solid var(--el-border-color);
  border-radius: 4px;
  background: var(--el-fill-color-light);
}
.record-reason.is-rejected {
  border-color: var(--el-color-danger-light-5);
  background: var(--el-color-danger-light-9);
}
.record-reason strong {
  margin-inline-end: 8px;
}
.record-reason span,
.record-policies p,
.record-adjustments p {
  white-space: pre-wrap;
}
.record-group,
.record-adjustments,
.record-footer {
  margin-top: 14px;
}
.record-group {
  border: 1px solid var(--el-border-color-lighter);
  border-radius: 8px;
}
.record-group > header {
  padding: 9px 12px;
  border-radius: 7px 7px 0 0;
  background: var(--el-color-primary-light-9);
}
.record-group h3,
.record-adjustments h3 {
  margin: 0;
  font-size: 14px;
}
.record-group h3,
.current-policy {
  color: var(--el-color-primary-dark-2);
}
.record-group p,
.record-adjustments p {
  margin: 3px 0 0;
}
.record-policies,
.record-adjustments ul {
  margin: 0;
  padding: 0;
  list-style: none;
}
.record-policies > li {
  padding: 8px 12px;
}
.record-policies > li + li {
  border-top: 1px solid var(--el-border-color-lighter);
}
.record-group .record-group-note {
  margin: 0;
  padding: 0 12px 8px;
}
.record-more {
  margin: 6px 0 0;
}
.record-adjustments > ul > li + li {
  margin-top: 6px;
}
.record-footer {
  padding-top: 10px;
  border-top: 1px solid var(--el-border-color-lighter);
}
</style>
