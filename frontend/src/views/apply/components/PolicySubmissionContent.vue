<script setup>
import { computed } from 'vue'
import {
  CHANNEL_LABELS,
  EXECUTION_STATUS_LABELS,
  PLATFORM_LABELS,
  VERIFY_LABELS,
  executionStatusOf,
} from '../../../constants/policy'
import { displayValue, policySceneLabel, policyTime } from '../../../utils/policy-adapter'
import { policyAttachmentDownloadUrl } from '../../../api/attachments'
import AttachmentDownload from '../../../components/AttachmentDownload.vue'
import PolicyEndAdjustments from '../../../components/PolicyEndAdjustments.vue'
import PolicyRecordTabs from '../../../components/PolicyRecordTabs.vue'
import PolicyReviewMembers from '../../../components/PolicyReviewMembers.vue'
import PolicySubmissionGoods from './PolicySubmissionGoods.vue'

const props = defineProps({
  detail: { type: Object, required: true },
  logId: { type: String, default: null },
  attachmentUrl: Function,
  currentLabel: { type: String, default: '当前申请' },
})
const activeTab = defineModel({ type: String, default: 'current' })
defineEmits(['retry-progress'])
const form = computed(() => props.detail.form)
const executionStatus = computed(() => executionStatusOf(props.detail))
const platformName = (code) => PLATFORM_LABELS[code] ?? code
const time = (value) => policyTime(value).replace('T', ' ')
</script>

<template>
  <PolicyRecordTabs
    v-model="activeTab"
    :policy-id="detail.id"
    :submission-version="detail.submissionVersion"
    :time-history="detail.timeHistory"
    :execution-closure="detail.executionClosure"
    :current-label="currentLabel"
    aria-label="申请详情内容"
  >
    <template #before><slot name="before" /></template>
    <div class="submission-content">
      <PolicyReviewMembers
        v-if="detail.status !== 'DRAFT' && detail.reviewProgress"
        class="submission-review-progress"
        :round="detail.reviewProgress"
      />
      <el-alert
        v-else-if="['PENDING', 'APPROVED', 'REJECTED', 'WITHDRAWN'].includes(detail.status)"
        class="submission-review-progress"
        type="warning"
        title="暂时无法读取本轮审核进度"
        :closable="false"
        show-icon
      >
        <el-button link type="primary" @click="$emit('retry-progress')">重新读取详情</el-button>
      </el-alert>
      <el-descriptions :column="1" border>
        <el-descriptions-item label="申请人">{{ detail.applicantName }}</el-descriptions-item>
        <el-descriptions-item v-if="executionStatus" label="执行状态">
          {{ EXECUTION_STATUS_LABELS[executionStatus] }}
        </el-descriptions-item>
        <el-descriptions-item label="渠道">
          {{ CHANNEL_LABELS[form.perspective] }}
        </el-descriptions-item>
        <el-descriptions-item label="整单平台">
          {{ form.selectedPlatforms.map(platformName).join('、') || '未选择' }}
        </el-descriptions-item>
        <template v-if="form.perspective === 'RETAIL'">
          <el-descriptions-item label="核销类型">
            {{ VERIFY_LABELS[form.verifyType] ?? '未填写' }}
          </el-descriptions-item>
          <el-descriptions-item label="补贴场景">
            {{ policySceneLabel(form, '未填写') }}
          </el-descriptions-item>
          <el-descriptions-item label="是否预估">
            {{ displayValue(form.estimated) }}
          </el-descriptions-item>
          <el-descriptions-item label="是否为内容场">
            {{ displayValue(form.contentScene) }}
          </el-descriptions-item>
        </template>
        <el-descriptions-item
          :label="executionStatus === 'CANCELLED' ? '申请开始时间' : '开始时间'"
        >
          {{ time(form.startTime) || '未填写' }}
        </el-descriptions-item>
        <el-descriptions-item v-if="detail.lateSubmission" label="补提原因">
          {{ detail.lateSubmission.reason }}
        </el-descriptions-item>
        <el-descriptions-item :label="detail.timeHistory ? '首次获批截止' : '到期时间'">
          {{ time(detail.timeHistory?.initialEnd ?? form.endTime) || '未填写' }}
        </el-descriptions-item>
        <el-descriptions-item
          v-if="detail.timeHistory && executionStatus !== 'CANCELLED'"
          label="当前截止"
        >
          {{ time(detail.timeHistory.currentEnd) }}
        </el-descriptions-item>
        <el-descriptions-item label="特别备注">
          {{ displayValue(form.specialRemark) }}
        </el-descriptions-item>
        <el-descriptions-item label="附件及链接">
          <span v-if="!form.attachmentInfo.length">未填写</span>
          <div v-for="attachment in form.attachmentInfo" :key="attachment.id ?? attachment.url">
            <AttachmentDownload
              v-if="attachment.type === 'FILE'"
              :url="
                attachmentUrl
                  ? attachmentUrl(attachment.id)
                  : policyAttachmentDownloadUrl(detail.id, attachment.id, logId)
              "
              :filename="attachment.originalName"
            />
            <span v-else>{{ attachment.url }}</span>
          </div>
        </el-descriptions-item>
      </el-descriptions>

      <PolicyEndAdjustments
        :changes="detail.endAdjustments"
        :policy-id="detail.id"
        :log-id="logId"
        :attachment-url="attachmentUrl"
      />
      <PolicySubmissionGoods :cards="form.goodsForm.cards" :goods="detail.goods" />
    </div>
  </PolicyRecordTabs>
</template>

<style scoped>
.submission-content {
  overflow-wrap: anywhere;
}
.submission-review-progress {
  margin-bottom: 20px;
}
.submission-content :deep(.el-descriptions__content) {
  white-space: pre-wrap;
}
.submission-content :deep(.el-descriptions__label) {
  width: 98px;
}
</style>
