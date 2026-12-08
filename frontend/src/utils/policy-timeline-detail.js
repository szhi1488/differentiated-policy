import { timelineContainsAt } from './subsidy-timeline'

export const timelineGoodsWithIds = (goods) =>
  goods.map(({ color, id }) => [color, '#' + id].filter(Boolean).join(' ')).join('、')

/** 按当前平台和时段汇总，同一政策在不同商品上有两种结果时列为部分采用。 */
export function timelineDetailGroups(segment, at) {
  if (!segment) {
    return []
  }
  const allocations = new Map()
  for (const scope of segment.byGoods ?? [segment]) {
    for (const [decision, plans] of [
      ['adopted', scope.policies],
      ['excluded', scope.excluded],
    ]) {
      for (const plan of plans) {
        if (!allocations.has(plan.rowKey)) {
          allocations.set(plan.rowKey, { plan, adopted: false, excluded: false })
        }
        allocations.get(plan.rowKey)[decision] ||= plan.goods.length > 0
      }
    }
  }

  const prefix = segment.planned ? '本段计划' : '该时点'
  const groups = {
    adopted: { title: prefix + '采用', plans: [], used: true },
    mixed: { title: prefix + '部分采用', plans: [], used: true },
    excluded: { title: prefix + '未采用', plans: [], used: false },
  }
  for (const { plan, adopted, excluded } of allocations.values()) {
    const group = adopted ? (excluded ? groups.mixed : groups.adopted) : groups.excluded
    group.plans.push({
      ...plan,
      key: plan.rowKey,
      // 分轨结果只在当前段共同成立，其他实际时段仍按单条轨道核对。
      otherUsePeriods: segment.byGoods
        ? []
        : plan.usePeriods.filter((period) => !timelineContainsAt(period, at)),
    })
  }
  return Object.values(groups)
    .filter((group) => group.plans.length)
    .map((group) => ({
      ...group,
      count: new Set(group.plans.map((plan) => plan.auditLogId)).size,
    }))
}
