<script setup>
import {
  CHANNEL_LABELS,
  EXECUTION_ACTION_LABELS,
  EXECUTION_STATUS_LABELS,
  PLATFORM_LABELS,
  POLICY_STATUS_LABELS,
  POLICY_STATUS_TYPES,
  VERIFY_LABELS,
  policyClosureAction,
} from '../../../constants/policy'
import { REVIEW_STAGE_LABELS } from '../../../constants/review-workflow'
import { policySceneLabel, policyTime } from '../../../utils/policy-adapter'

defineProps({ rows: { type: Array, required: true }, busy: Boolean })
defineEmits(['open', 'close-policy'])
</script>

<template>
  <div v-loading="busy" class="policy-register-scroll" :aria-busy="busy">
    <table class="policy-register" aria-label="政策台账">
      <thead>
        <tr>
          <th scope="col">政策编号</th>
          <th scope="col">审核状态</th>
          <th scope="col">执行状态</th>
          <th scope="col">渠道 / 平台</th>
          <th scope="col">核销 / 场景</th>
          <th scope="col">提交人 / 时间</th>
          <th scope="col">初审办理人</th>
          <th scope="col" class="register-actions">操作</th>
        </tr>
      </thead>
      <tbody>
        <tr v-for="row in rows" :key="row.id">
          <th scope="row" class="register-id">
            <strong>{{ row.policyCode }}</strong>
            <small>第 {{ row.submissionVersion }} 轮</small>
          </th>
          <td class="register-approval">
            <el-tag :type="POLICY_STATUS_TYPES[row.status]" size="small" effect="light">
              {{ POLICY_STATUS_LABELS[row.status] }}
            </el-tag>
            <small v-if="row.reviewStage">{{ REVIEW_STAGE_LABELS[row.reviewStage] }}</small>
          </td>
          <td class="register-execution">
            <span
              v-if="EXECUTION_STATUS_LABELS[row.executionStatus]"
              :data-state="row.executionStatus"
            >
              {{ EXECUTION_STATUS_LABELS[row.executionStatus] }}
            </span>
            <span v-else class="register-missing">—</span>
          </td>
          <td class="register-pair" data-label="渠道 / 平台">
            {{ CHANNEL_LABELS[row.perspective] }}
            <small>
              {{ row.platforms.map((code) => PLATFORM_LABELS[code] ?? code).join('、') }}
            </small>
          </td>
          <td class="register-pair" data-label="核销 / 场景">
            {{ VERIFY_LABELS[row.verifyType] ?? '—' }}
            <small>{{ policySceneLabel(row) }}</small>
          </td>
          <td class="register-pair" data-label="提交人 / 时间">
            {{ row.applicant }}
            <small>{{ row.submittedAt }}</small>
          </td>
          <td class="register-pair" data-label="初审办理人">
            {{ row.productReviewerName || '—' }}
            <small v-if="row.productReviewedAt">
              {{ policyTime(row.productReviewedAt).replace('T', ' ') }}
            </small>
          </td>
          <td class="register-actions">
            <el-button
              link
              type="primary"
              :aria-label="`查看政策 ${row.policyCode}`"
              @click="$emit('open', row)"
            >
              查看
            </el-button>
            <el-button
              v-if="row.reviewable"
              link
              type="primary"
              :aria-label="`审核政策 ${row.policyCode}`"
              @click="$emit('open', row, 'review')"
            >
              审核
            </el-button>
            <el-button
              v-if="policyClosureAction(row)"
              link
              type="danger"
              :aria-label="EXECUTION_ACTION_LABELS[row.executionAction] + '政策 ' + row.policyCode"
              @click="$emit('close-policy', row, row.executionAction)"
            >
              {{ EXECUTION_ACTION_LABELS[row.executionAction] }}政策
            </el-button>
          </td>
        </tr>
      </tbody>
    </table>
    <el-empty v-if="!busy && !rows.length" :image-size="48" description="没有符合条件的政策" />
  </div>
</template>

<style scoped>
.policy-register-scroll {
  position: relative;
  overflow: auto;
  min-height: 110px;
  border-block: 1px solid var(--erp-border);
}
.policy-register {
  width: 100%;
  min-width: 825px;
  border-spacing: 0;
  color: var(--el-text-color-primary);
  font-size: 13px;
  text-align: left;
  font-variant-numeric: tabular-nums;
}
.policy-register :is(th, td) {
  padding: 10px 12px;
  font-weight: 400;
  vertical-align: middle;
  overflow-wrap: anywhere;
}
.policy-register thead th {
  padding-block: 9px;
  background: var(--erp-subtle);
  color: var(--erp-muted);
  font-weight: 600;
  white-space: nowrap;
}
.policy-register tbody :is(th, td) {
  border-top: 1px solid var(--erp-border);
  background-color: white;
}
.policy-register tbody tr:hover > * {
  background-color: #f6f9fe;
}
.policy-register small {
  display: block;
  margin-top: 3px;
  color: var(--erp-muted);
  font-size: 11px;
  line-height: 1.5;
}
.register-id strong {
  white-space: nowrap;
}
.register-execution [data-state] {
  display: inline-flex;
  align-items: center;
  gap: 6px;
  white-space: nowrap;
}
.register-execution [data-state]::before {
  content: '';
  width: 6px;
  height: 6px;
  flex: none;
  border-radius: 50%;
  background: #78879a;
}
.register-execution [data-state='SCHEDULED']::before {
  background: #2c6fc0;
}
.register-execution [data-state='IN_PERIOD']::before {
  background: #19805d;
}
.register-execution :is([data-state='CANCELLED'], [data-state='TERMINATED'])::before {
  background: #ab4b3b;
}
.register-missing {
  color: var(--erp-muted);
}
.register-actions {
  position: sticky;
  right: 0;
  white-space: nowrap;
  border-left: 1px solid var(--erp-border);
  text-align: right;
}
.register-actions .el-button + .el-button {
  margin-left: 8px;
}
@media (max-width: 640px) {
  .policy-register-scroll {
    overflow: visible;
  }
  .policy-register,
  .policy-register tbody {
    display: block;
    min-width: 0;
  }
  .policy-register thead {
    position: absolute;
    width: 1px;
    height: 1px;
    overflow: hidden;
    clip-path: inset(50%);
  }
  .policy-register tbody tr {
    display: grid;
    grid-template-columns: repeat(2, minmax(0, 1fr));
    gap: 9px 12px;
    padding: 12px 2px 6px;
  }
  .policy-register tbody tr + tr {
    border-top: 1px solid var(--erp-border);
  }
  .policy-register tbody :is(td, th) {
    border: 0;
    padding: 0;
    background: transparent;
  }
  .register-id {
    grid-column: 1 / -1;
  }
  .register-id strong {
    font-size: 15px;
  }
  .register-id small {
    display: inline;
    margin-left: 8px;
  }
  .register-pair::before {
    content: attr(data-label);
    display: block;
    margin-bottom: 2px;
    color: var(--erp-muted);
    font-size: 11px;
  }
  .register-actions {
    position: static;
    grid-column: 1 / -1;
  }
  .register-actions .el-button {
    min-height: 32px;
    padding-inline: 6px;
  }
}
</style>
