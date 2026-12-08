import { PRICE_BASE_LABELS } from '../constants/policy'

export function subsidyText(plan) {
  if (!plan) {
    return '未找到对应补贴方案'
  }
  if (plan.subsidyMode === 'FIXED') {
    return `固定补贴 · ${plan.fixedAmount} 元`
  }
  const cap = plan.maxSubsidyAmount ? `${plan.maxSubsidyAmount} 元` : '未填写'
  return `比例补贴 · ${plan.ratio}% · ${PRICE_BASE_LABELS[plan.priceBase] ?? '—'} · 每台补贴上限 ${cap}`
}

const hundredths = (value) => {
  if (typeof value !== 'string' || !/^\d+(?:\.\d{1,2})?$/.test(value)) {
    return null
  }
  const [whole, fraction = ''] = value.split('.')
  return BigInt(whole) * 100n + BigInt(fraction.padEnd(2, '0'))
}

/** 按补贴方式比较业务参数，不受方案 key 或小数尾零影响。 */
export function subsidySignature(plan) {
  if (!plan) {
    return null
  }
  if (plan.subsidyMode === 'FIXED') {
    const amount = hundredths(plan.fixedAmount)
    return amount !== null ? JSON.stringify(['FIXED', amount.toString()]) : null
  }
  const ratio = hundredths(plan.ratio)
  const cap = hundredths(plan.maxSubsidyAmount)
  return plan.subsidyMode === 'RATIO' && ratio !== null && plan.priceBase && cap !== null
    ? JSON.stringify(['RATIO', ratio.toString(), plan.priceBase, cap.toString()])
    : null
}

function difference(before, after, unit) {
  const oldValue = hundredths(before),
    newValue = hundredths(after)
  if (oldValue === null || newValue === null) {
    return '参数不完整，无法计算差值'
  }
  const delta = newValue - oldValue
  if (delta === 0n) {
    return '不变'
  }
  const absolute = delta < 0n ? -delta : delta
  return `${delta > 0n ? '增加' : '减少'} ${absolute / 100n}.${String(absolute % 100n).padStart(2, '0')} ${unit}`
}

/** 十进制字符串转整数百分位计算差值，不经过浮点数，不推算实际结算金额。 */
export function subsidyChanges(before, after) {
  if (!before || !after) {
    return ['未找到完整补贴方案，请核对整单内容']
  }
  if (before.subsidyMode !== after.subsidyMode) {
    return ['补贴方式变更，金额与比例不直接比较']
  }
  if (after.subsidyMode === 'FIXED') {
    return [`固定金额：${difference(before.fixedAmount, after.fixedAmount, '元')}`]
  }
  return [
    before.priceBase === after.priceBase
      ? `补贴比例：${difference(before.ratio, after.ratio, '个百分点')}`
      : '计算基数变更，比例不直接比较',
    `每台补贴上限：${difference(before.maxSubsidyAmount, after.maxSubsidyAmount, '元')}`,
  ]
}
