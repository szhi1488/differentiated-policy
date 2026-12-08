<script setup>
import { policyAttachmentDownloadUrl } from '../../../api/attachments'
import { computed } from 'vue'
import PolicyEndAdjustments from '../../../components/PolicyEndAdjustments.vue'
import AppIcon from '../../../components/AppIcon.vue'
import AttachmentDownload from '../../../components/AttachmentDownload.vue'
import PolicyReviewMembers from '../../../components/PolicyReviewMembers.vue'
import PolicyReviewChanges from '../../reviews/PolicyReviewChanges.vue'
import {
  CHANNEL_LABELS,
  EXECUTION_STATUS_LABELS,
  PLATFORM_LABELS,
  VERIFY_LABELS,
  executionStatusOf,
} from '../../../constants/policy'
import { REVIEW_STAGE_LABELS } from '../../../constants/review-workflow'
import { displayValue, policySceneLabel, policyTime } from '../../../utils/policy-adapter'
import { subsidyText } from '../../../utils/policy-coverage'
import { groupSnapshotProducts, snapshotProduct } from './policy-snapshot-products'

const props = defineProps({
  detail: { type: Object, required: true },
  round: { type: Object, default: null },
  roundBusy: Boolean,
  roundError: { type: Error, default: null },
  signed: Boolean,
  showStackRecords: Boolean,
})
defineEmits(['retry-round'])
const policy = computed(() => props.detail.policy)
const form = computed(() => props.detail.snapshot.form)
const audit = computed(() => props.detail.audit)
const executionStatus = computed(
  () =>
    executionStatusOf(props.round) ??
    policy.value.executionStatus ??
    executionStatusOf(props.detail),
)
const reviewed = computed(() => ['APPROVED', 'REJECTED'].includes(audit.value.auditStatus))
const auditComment = computed(() =>
  audit.value.auditComment?.trim()
    ? audit.value.auditComment
    : audit.value.auditStatus === 'REJECTED'
      ? '未填写审核意见'
      : '',
)
const goods = computed(
  () => new Map(props.detail.snapshot.goods.map((item) => [item.goodsId, item])),
)
const time = (value) => policyTime(value).replace('T', ' ')

const commonRows = computed(() => {
  const rows = []
  for (const card of form.value.goodsForm.cards.filter(({ cardType }) => cardType === 'COMMON')) {
    const products = card.targets.map((target) => snapshotProduct(target, goods.value))
    for (const group of groupSnapshotProducts(products)) {
      for (const subsidy of card.subsidyPlans) {
        const platformCodes = card.platformAssignments
          .filter(({ planKey }) => planKey === subsidy.key)
          .map(({ platformCode }) => platformCode)
        if (platformCodes.length) {
          rows.push({
            id: `${card.key}/${group.key}/${subsidy.key}`,
            model: group.model,
            config: group.config,
            selectedProducts: group.products,
            platformCodes,
            subsidy,
          })
        }
      }
    }
  }
  return rows
})
const specifiedRows = computed(() =>
  form.value.goodsForm.cards
    .filter(({ cardType }) => cardType === 'SPECIFIED')
    .flatMap((card) => {
      const item = snapshotProduct(card.targets[0], goods.value)
      return card.platformAssignments.map(({ platformCode, quantity, planKey }) => ({
        ...item,
        key: `${card.key}/${platformCode}`,
        platformCode,
        quantity,
        subsidy: card.subsidyPlans.find(({ key }) => key === planKey),
      }))
    }),
)

function platformNames(codes) {
  return codes.map((code) => PLATFORM_LABELS[code]).join('、')
}

const basicFields = computed(() => {
  const { perspective, selectedPlatforms, verifyType, estimated } = form.value
  return [
    ...(executionStatus.value
      ? [['执行状态', EXECUTION_STATUS_LABELS[executionStatus.value]]]
      : []),
    ...(policy.value.reviewStage
      ? [['当前阶段', REVIEW_STAGE_LABELS[policy.value.reviewStage]]]
      : []),
    ['渠道', CHANNEL_LABELS[perspective]],
    ['整单平台', platformNames(selectedPlatforms)],
    ['核销类型', VERIFY_LABELS[verifyType] ?? '—'],
    ['涉及场景', policySceneLabel(form.value)],
    ['预估政策', displayValue(estimated, '—')],
    ...(perspective === 'RETAIL'
      ? [['是否为内容场', displayValue(form.value.contentScene, '—')]]
      : []),
    ...(props.detail.snapshot.lateSubmission
      ? [['补提原因', props.detail.snapshot.lateSubmission.reason]]
      : []),
  ]
})

const periodFields = computed(() => {
  const { startTime, endTime } = form.value
  const { amendmentPeriod: period, timeHistory } = props.detail
  const cancelled = executionStatus.value === 'CANCELLED'
  const terminal = cancelled || executionStatus.value === 'TERMINATED'
  const fields = [[cancelled ? '申请开始时间' : '开始时间', period?.startTime ?? startTime]]
  if (!timeHistory) {
    return [...fields, ['到期时间', period?.endTime ?? endTime]]
  }
  if (props.signed) {
    fields.push(['提交截止时间', endTime])
  }
  fields.push(['首次获批截止', timeHistory.initialEnd])
  if (terminal && period) {
    fields.push(['政策截止时间', period.endTime])
  }
  if (!cancelled) {
    const currentEnd = terminal
      ? timeHistory.currentEnd
      : (period?.endTime ?? timeHistory.currentEnd)
    fields.push(['当前截止', currentEnd])
  }
  return fields
})
</script>

<template>
  <section v-if="round || roundBusy || roundError" class="admin-policy-detail-section">
    <p v-if="roundBusy" role="status">正在读取本轮审核信息…</p>
    <el-alert
      v-else-if="roundError"
      title="本轮审核信息未能读取"
      type="warning"
      :closable="false"
      show-icon
    >
      <p>{{ roundError.message }}</p>
      <el-button link type="primary" @click="$emit('retry-round')">
        {{ roundError.code === 'ROUND_RELOAD_REQUIRED' ? '重新读取政策' : '重新读取本轮审核信息' }}
      </el-button>
    </el-alert>
    <PolicyReviewMembers v-else-if="round" :round="round" />
    <section
      v-if="showStackRecords && audit.auditStatus === 'APPROVED' && round?.status === 'APPROVED'"
      class="admin-policy-stack-records"
      aria-label="本轮获批叠加记录"
    >
      <header>
        <h3>叠加记录</h3>
        <span>第 {{ round.submissionVersion }} 轮终审通过时的安排 · 北京时间</span>
      </header>
      <PolicyReviewChanges :changes="round.changes" :approved-round="round" />
    </section>
  </section>
  <div class="admin-policy-detail-grid">
    <section class="admin-policy-detail-section">
      <h3>基本信息</h3>
      <dl class="admin-policy-detail-fields">
        <div v-for="[label, value] in basicFields" :key="label">
          <dt>{{ label }}</dt>
          <dd>{{ value }}</dd>
        </div>
      </dl>
      <dl class="admin-policy-detail-fields admin-policy-period-fields" aria-label="政策时间">
        <div v-for="[label, value] in periodFields" :key="label">
          <dt>{{ label }}</dt>
          <dd>
            <time v-if="value" :datetime="value">{{ time(value) }}</time>
          </dd>
        </div>
      </dl>
    </section>

    <section class="admin-policy-detail-section">
      <PolicyEndAdjustments
        :changes="detail.snapshot.consent?.endAdjustments"
        :policy-id="policy.id"
        :log-id="audit.id"
        admin
      />
      <h3>机型及补贴信息</h3>
      <section v-if="commonRows.length" class="admin-policy-goods-group">
        <h4>普通机型</h4>
        <el-table :data="commonRows" row-key="id" class="admin-policy-table" size="small">
          <el-table-column prop="model" label="型号" min-width="116" />
          <el-table-column label="配置" min-width="148">
            <template #default="{ row }">
              {{ row.config }}
              <span v-if="detail.snapshot.wholeConfigurationSelection === true">· 整组配置</span>
              <details class="admin-policy-colors">
                <summary :aria-label="`查看 ${row.model} ${row.config} 的已选颜色`">
                  查看颜色（{{ row.selectedProducts.length }}）
                </summary>
                <ul aria-label="已选颜色">
                  <li v-for="product in row.selectedProducts" :key="product.id">
                    <el-tag size="small" effect="plain">{{ product.color }}</el-tag>
                  </li>
                </ul>
              </details>
            </template>
          </el-table-column>
          <el-table-column label="适用平台" min-width="96">
            <template #default="{ row }">
              {{ platformNames(row.platformCodes ?? policy.platforms) }}
            </template>
          </el-table-column>
          <el-table-column label="补贴" min-width="186">
            <template #default="{ row }">{{ subsidyText(row.subsidy) }}</template>
          </el-table-column>
        </el-table>
      </section>

      <section v-if="specifiedRows.length" class="admin-policy-goods-group">
        <h4>指定适用机型</h4>
        <el-table :data="specifiedRows" row-key="key" class="admin-policy-table" size="small">
          <el-table-column prop="model" label="型号" min-width="106" />
          <el-table-column prop="config" label="配置" min-width="114" />
          <el-table-column prop="color" label="颜色" min-width="90" />
          <el-table-column label="适用平台" min-width="92">
            <template #default="{ row }">{{ PLATFORM_LABELS[row.platformCode] }}</template>
          </el-table-column>
          <el-table-column label="数量" min-width="76">
            <template #default="{ row }">{{ row.quantity ?? '未填写' }}</template>
          </el-table-column>
          <el-table-column label="补贴" min-width="186">
            <template #default="{ row }">{{ subsidyText(row.subsidy) }}</template>
          </el-table-column>
        </el-table>
      </section>
    </section>

    <section class="admin-policy-detail-section admin-policy-support">
      <h3>其他信息</h3>
      <dl class="admin-policy-support-fields">
        <div>
          <dt>特别备注</dt>
          <dd class="admin-policy-note">{{ form.specialRemark || '无' }}</dd>
        </div>
        <div>
          <dt>
            附件及链接
            <span v-if="form.attachmentInfo.length" class="admin-policy-attachment-count">
              {{ form.attachmentInfo.length }} 项
            </span>
          </dt>
          <dd>
            <ul v-if="form.attachmentInfo.length" class="admin-policy-attachments">
              <li
                v-for="attachment in form.attachmentInfo"
                :key="attachment.id ?? attachment.url"
                class="admin-policy-attachment"
              >
                <AppIcon name="document" :size="16" />
                <AttachmentDownload
                  v-if="attachment.type === 'FILE'"
                  :url="policyAttachmentDownloadUrl(policy.id, attachment.id, audit.id, true)"
                  :filename="attachment.originalName"
                />
                <span v-else class="admin-policy-attachment-url">{{ attachment.url }}</span>
              </li>
            </ul>
            <span v-else class="admin-policy-support-empty">无</span>
          </dd>
        </div>
      </dl>
      <section v-if="reviewed || audit.auditTime || audit.auditComment" class="admin-policy-audit">
        <h4>审核信息</h4>
        <dl class="admin-policy-support-fields">
          <div v-if="audit.auditTime" class="admin-policy-audit-meta">
            <dt>审核人</dt>
            <dd>{{ audit.auditorName }}</dd>
          </div>
          <div v-if="audit.auditTime" class="admin-policy-audit-meta">
            <dt>审核时间</dt>
            <dd>{{ time(audit.auditTime) }}</dd>
          </div>
          <div v-if="auditComment">
            <dt>审核意见</dt>
            <dd class="admin-policy-note">{{ auditComment }}</dd>
          </div>
        </dl>
      </section>
      <section v-if="audit.auditStatus === 'WITHDRAWN' && !round" class="admin-policy-audit">
        <h4>撤回记录</h4>
        <dl class="admin-policy-support-fields">
          <div>
            <dt>撤回人</dt>
            <dd>{{ audit.withdrawnByName ?? '—' }}</dd>
          </div>
          <div>
            <dt>撤回时间</dt>
            <dd>{{ time(audit.withdrawnAt) }}</dd>
          </div>
          <div v-if="audit.withdrawReason">
            <dt>撤回原因</dt>
            <dd class="admin-policy-note">{{ audit.withdrawReason }}</dd>
          </div>
        </dl>
      </section>
    </section>
  </div>
</template>
