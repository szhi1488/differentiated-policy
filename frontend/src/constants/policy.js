export const RETAIL_PLATFORMS = [
  ['KUAISHOU', '快手'],
  ['PDD', '拼多多'],
  ['JD', '京东'],
  ['DOUYIN', '抖音'],
  ['TMALL', '天猫'],
  ['TAOBAO', '淘宝'],
  ['ZHAOSHANG', '招行'],
  ['DEWU', '得物'],
  ['UNICOM', '联通'],
  ['YUN_UNICOM', '云联通'],
  ['GOV_ENTERPRISE', '政企'],
]
export const BILLION_PLATFORMS = RETAIL_PLATFORMS.filter(([code]) =>
  ['PDD', 'TAOBAO', 'UNICOM'].includes(code),
)
export const CHANNEL_LABELS = { RETAIL: '零售渠道', BILLION: '百亿渠道' }
export const POLICY_STATUS_LABELS = {
  DRAFT: '草稿',
  PENDING: '待审核',
  APPROVED: '已通过',
  REJECTED: '已驳回',
  WITHDRAWN: '已撤回',
}
export function policyStatusLabel({ status, reviewStage }) {
  if (status === 'PENDING') {
    if (reviewStage === 'PRODUCT_REVIEW') {
      return '待产品运营确认'
    }
    if (reviewStage === 'PURCHASE_REVIEW') {
      return '待采购终审'
    }
  }
  return POLICY_STATUS_LABELS[status]
}
export const POLICY_STATUS_TYPES = {
  DRAFT: 'info',
  PENDING: 'warning',
  APPROVED: 'success',
  REJECTED: 'danger',
  WITHDRAWN: 'info',
}
// 审核日志以 SUBMITTED 表示待审，申请主表对应状态为 PENDING。
export const AUDIT_STATUS_LABELS = {
  SUBMITTED: '待审核',
  APPROVED: '已通过',
  REJECTED: '已驳回',
  WITHDRAWN: '已撤回',
}
export const AUDIT_STATUS_TYPES = {
  SUBMITTED: 'warning',
  APPROVED: 'success',
  REJECTED: 'danger',
  WITHDRAWN: 'info',
}
export const policyIsEditable = (status) => ['DRAFT', 'REJECTED', 'WITHDRAWN'].includes(status)
export const policyCanWithdraw = (policy) =>
  policy?.status === 'PENDING' && policy.canWithdraw === true
export const EXECUTION_STATUS_LABELS = {
  SCHEDULED: '待生效',
  IN_PERIOD: '执行期内',
  EXPIRED: '已到期',
  CANCELLED: '已撤销',
  TERMINATED: '已终止',
}
export const EXECUTION_ACTION_LABELS = { CANCEL: '撤销', TERMINATE: '终止' }
export function executionStatusOf(policy) {
  return (
    policy?.executionStatus ??
    { CANCEL: 'CANCELLED', TERMINATE: 'TERMINATED' }[policy?.executionClosure?.action]
  )
}
export function policyClosureAction(policy, action = policy?.executionAction) {
  if (
    action !== 'CANCEL' ||
    policy?.status !== 'APPROVED' ||
    policy.executionClosure ||
    !Number.isInteger(policy.recordVersion) ||
    !['SCHEDULED', 'IN_PERIOD', 'EXPIRED'].includes(executionStatusOf(policy))
  ) {
    return null
  }
  return action
}
export function roundClosureAction(round) {
  if (!round || round.currentSubmissionVersion !== round.submissionVersion) {
    return null
  }
  return round.allowedActions?.find((action) => policyClosureAction(round, action)) ?? null
}
export const PLATFORM_LABELS = Object.fromEntries(RETAIL_PLATFORMS)
export const VERIFY_LABELS = { SALES: '销售维度', ACTIVATION: '激活维度' }
export const SCENE_LABELS = { NATIONAL_SUB: '国补', LOCAL_SUB: '地补', SELF_SUB: '自补' }
export const SCENE_CODES = Object.keys(SCENE_LABELS)
export const PRICE_BASE_LABELS = {
  RETAIL_PRICE: '零售价',
  POLICY_PRICE: '政策价',
  HAND_PRICE: '到手价',
  LOCAL_ACTUAL: '地补实际',
  MERCHANT_CONTROL: '商家配控',
}
export const PRICE_BASES = Object.entries(PRICE_BASE_LABELS)
