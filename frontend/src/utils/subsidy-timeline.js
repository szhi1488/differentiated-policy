import { PRICE_BASE_LABELS } from '../constants/policy'

/** 时间按北京时间解析；金额与比例只格式化十进制字符串。 */
export const timelineTimeValue = (value) => new Date(`${value}+08:00`).getTime()
// ECharts 的 UTC 时间刻度使用北京墙上时间，让日期线落在北京时间零点。
export const timelineAxisValue = (beijingTime) => Date.parse(beijingTime + 'Z')
export const timelineAxisTime = (value) => new Date(value).toISOString().slice(0, 19)
export const timelineTimeText = (value) => value.replace('T', ' ')
export const timelineTimeFromValue = (value) =>
  new Date(Math.floor(value / 1000) * 1000 + 8 * 3600000).toISOString().slice(0, 19)

export function timelineZoomRange(range, zoom) {
  if (!(range[0] <= range[1])) {
    return []
  }
  const start = timelineTimeValue(range[0])
  const span = timelineTimeValue(range[1]) - start
  return [
    timelineTimeFromValue(Math.ceil((start + (span * zoom.start) / 100) / 1000) * 1000),
    timelineTimeFromValue(start + (span * zoom.end) / 100),
  ]
}

export function timelineMonthDates(beijingTime) {
  const month = beijingTime.slice(0, 7)
  const [year, monthNumber] = month.split('-').map(Number)
  const lastDay = new Date(Date.UTC(year, monthNumber, 0)).toISOString().slice(0, 10)
  return [month + '-01', lastDay]
}

// 展示给业务人员的是包含在该段内的最后一秒。
export const timelineLastSecond = (exclusiveEnd) =>
  timelineTimeFromValue(timelineTimeValue(exclusiveEnd) - 1000)
export const timelineDecimal = (value) =>
  String(value)
    .replace(/\.0+$/, '')
    .replace(/(\.\d*?)0+$/, '$1')

export function timelineGoodsLabel(goods) {
  return goods.map((g) => g.label || g.color || '#' + g.id).join('、')
}

export function timelinePartStatus(part) {
  return part.status ?? (part.mixed ? '部分采用' : part.used ? '采用' : '未采用')
}

// 以获批轮次冻结的件数和商品 ID 核对整组。
export function timelineGoodsScope(goods, plans) {
  const fullConfiguration =
    goods.length > 0 &&
    plans.length > 0 &&
    plans.every((plan) => {
      if (plan.cardType !== 'COMMON' || goods.length !== plan.wholeConfigurationGoodsCount) {
        return false
      }
      const declared = new Set((plan.declaredGoods ?? plan.goods).map((g) => g.id))
      return goods.every((g) => declared.has(g.id))
    })
  return {
    fullConfiguration,
    label: fullConfiguration ? '整组配置' : timelineGoodsLabel(goods) || '原单未注明商品',
  }
}

export function appendTimelinePart(parts, startAt, endAt, used, open, planned) {
  const last = parts.at(-1)
  const status = planned ? (used ? '计划采用' : '计划未采用') : undefined
  if (last && last.used === used && last.status === status && last.endAt === startAt) {
    Object.assign(last, { endAt, open })
  } else {
    parts.push({ startAt, endAt, used, open, status })
  }
}

export function timelinePlanText(segment) {
  return segment.subsidyMode === 'FIXED'
    ? `固定 ${timelineDecimal(segment.fixedAmount)} 元`
    : `比例 ${timelineDecimal(segment.ratio)}%`
}

export function timelinePlanCaption(plan) {
  if (plan.subsidyMode === 'FIXED') {
    return timelinePlanText(plan)
  }
  const base = PRICE_BASE_LABELS[plan.priceBase] ?? '基数未填写'
  const formula = `${base} × ${timelineDecimal(plan.ratio)}%`
  return plan.maxSubsidyAmount
    ? `${formula} · 上限 ${timelineDecimal(plan.maxSubsidyAmount)} 元`
    : `${formula} · 上限未填写`
}

export function timelinePlanDetail(segment) {
  if (segment.subsidyMode === 'FIXED') {
    return ''
  }
  const cap = segment.maxSubsidyAmount
    ? timelineDecimal(segment.maxSubsidyAmount) + ' 元'
    : '未填写'
  return `计算基数：${PRICE_BASE_LABELS[segment.priceBase] ?? '未填写'} · 上限：${cap}`
}

/** 时点按左闭右开区间匹配。 */
export function timelineContainsAt(segment, at) {
  return Boolean(at && segment.startAt <= at && (!segment.endAt || at < segment.endAt))
}

export function timelineEndText(endAt, open = false) {
  if (!endAt) {
    return '尚无确定结束时间'
  }
  const end = timelineTimeText(timelineLastSecond(endAt))
  return open ? end + '（截至查询时）' : end
}
