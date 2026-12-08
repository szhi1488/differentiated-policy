import { PLATFORM_LABELS, PRICE_BASE_LABELS } from '../../../constants/policy'
import { decimalText, policyApiTime, policyTime } from '../../../utils/policy-adapter'
import { groupSnapshotProducts, snapshotProduct } from './policy-snapshot-products'

export const amendmentFields = {
  startTime: { label: '开始时间' },
  endTime: { label: '截止时间' },
  fixedAmount: { label: '固定补贴金额', unit: '元' },
  ratio: { label: '补贴比例', unit: '%' },
  priceBase: { label: '计算基数' },
  maxSubsidyAmount: { label: '每台补贴上限', unit: '元' },
}
export const periodFields = ['startTime', 'endTime'].map((field) => ({
  id: field,
  field,
  ...amendmentFields[field],
}))
const planFields = {
  FIXED: ['fixedAmount'],
  RATIO: ['ratio', 'priceBase', 'maxSubsidyAmount'],
}

export function readAmendment(detail) {
  const { policy, snapshot, amendmentPeriod, timeHistory } = detail
  const { form } = snapshot
  const goods = new Map(snapshot.goods.map((item) => [item.goodsId, item]))
  const values = {
    startTime: policyTime(amendmentPeriod?.startTime ?? policy.startTime ?? form.startTime),
    endTime: policyTime(
      amendmentPeriod?.endTime ?? policy.endTime ?? timeHistory?.currentEnd ?? form.endTime,
    ),
  }
  const fields = [...periodFields]
  const cards = form.goodsForm.cards.map((card, index) => {
    const products = card.targets.map((target) => snapshotProduct(target, goods))
    const common = card.cardType === 'COMMON'
    const plans = []
    for (const [position, plan] of card.subsidyPlans.entries()) {
      const platforms = card.platformAssignments
        .filter(({ planKey }) => planKey === plan.key)
        .map(({ platformCode }) => PLATFORM_LABELS[platformCode] ?? platformCode)
      if (!platforms.length) {
        continue
      }
      const title = `方案 ${position + 1} · ${plan.subsidyMode === 'FIXED' ? '固定补贴' : '比例补贴'}`
      const inputs = planFields[plan.subsidyMode].map((field) => {
        const id = `${card.key}/${plan.key}/${field}`
        values[id] = plan[field]
        return {
          id,
          field,
          ...amendmentFields[field],
          cardKey: card.key,
          planKey: plan.key,
          context: `商品卡 ${index + 1} · ${title} · ${platforms.join('、')}`,
        }
      })
      fields.push(...inputs)
      plans.push({ key: plan.key, title, platforms, inputs })
    }
    return {
      key: card.key,
      title: common ? '普通机型' : '指定适用机型',
      configurations: common ? groupSnapshotProducts(products) : [],
      wholeConfiguration: common && snapshot.wholeConfigurationSelection === true,
      products,
      plans,
    }
  })
  return {
    policyId: policy.id,
    policyCode: policy.policyCode,
    submissionVersion: policy.submissionVersion,
    recordVersion: policy.recordVersion,
    canAmend:
      detail.canAmend === true &&
      policy.status === 'APPROVED' &&
      Number.isInteger(policy.recordVersion),
    cards,
    fields,
    values,
  }
}

// 原生日期时间输入会省略值为零的秒。只补足北京时间文本，不转浏览器时区。
function withSeconds(value) {
  return /^\d{4}-\d\d-\d\dT\d\d:\d\d$/.test(value) ? value + ':00' : value.replace(/\.0+$/, '')
}

function decimalValue(text) {
  const [whole, fraction = ''] = text.split('.')
  return whole.replace(/^0+(?=\d)/, '') + '.' + fraction.padEnd(2, '0')
}

export function sameFieldValue(input, a, b) {
  if (a === b) {
    return true
  }
  if (!input.cardKey) {
    return withSeconds(a) === withSeconds(b)
  }
  if (input.field === 'priceBase') {
    return false
  }
  return (
    [a, b].every((value) => typeof value === 'string' && /^\d+(?:\.\d{1,2})?$/.test(value)) &&
    decimalValue(a) === decimalValue(b)
  )
}

export function amendmentValue(input, value) {
  if (!input.cardKey) {
    return policyTime(withSeconds(value)).replace('T', ' ')
  }
  if (input.field === 'priceBase') {
    return PRICE_BASE_LABELS[value] ?? value
  }
  return `${value} ${amendmentFields[input.field].unit}`
}

function validateSubsidyValue(input, value) {
  if (input.field === 'priceBase') {
    if (!Object.hasOwn(PRICE_BASE_LABELS, value)) {
      throw new Error('请选择有效的计算基数。')
    }
    return
  }
  const integerDigits = input.field === 'ratio' ? 3 : 8
  let amount
  try {
    amount = decimalText(value, input.label, integerDigits)
  } catch {
    throw new Error(`${input.label}须为非负数，整数最多 ${integerDigits} 位，小数最多 2 位。`)
  }
  if (amount === null) {
    throw new Error(`请填写${input.label}。`)
  }
}

export function amendmentChanges(base, draft) {
  const body = {
    recordVersion: base.recordVersion,
    submissionVersion: base.submissionVersion,
    subsidyEdits: [],
  }
  const changes = base.fields.filter(
    (input) => !sameFieldValue(input, base.values[input.id], draft[input.id]),
  )
  const timeChanged = changes.some((input) => !input.cardKey)
  let error = ''
  let errorField = ''
  try {
    for (const input of changes) {
      errorField = input.id
      const value = draft[input.id]
      if (!input.cardKey) {
        if (!value) {
          throw new Error(`请填写${input.label}。`)
        }
        if (value.slice(0, 4) < '1000') {
          throw new Error(`${input.label}须在 1000 至 9999 年之间。`)
        }
        body[input.field] = policyApiTime(withSeconds(value))
      } else {
        validateSubsidyValue(input, value)
        body.subsidyEdits.push({
          cardKey: input.cardKey,
          planKey: input.planKey,
          field: input.field,
          value,
        })
      }
    }
    if (timeChanged && withSeconds(draft.startTime) >= withSeconds(draft.endTime)) {
      errorField = Object.hasOwn(body, 'endTime') ? 'endTime' : 'startTime'
      throw new Error('开始时间须早于截止时间。')
    }
  } catch (cause) {
    error = cause.message
  }
  return { body, changes, timeChanged, error, errorField: error ? errorField : '' }
}
