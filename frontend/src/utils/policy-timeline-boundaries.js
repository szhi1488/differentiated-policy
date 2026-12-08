import { timelineLastSecond, timelineTimeText } from './subsidy-timeline'

// 每个时点只画一条线，相邻段共用下一段的起点，单独截止用最后有效秒。
export function timelineBoundaries(rows) {
  const starts = new Set()
  const ends = new Map()
  for (const row of rows) {
    // 竖线与色带使用同一组时段，查询当秒两侧的采用结果相同时共用一段。
    for (const part of row.displayParts) {
      starts.add(part.startAt)
      ends.set(part.endAt, (ends.get(part.endAt) ?? true) && part.open)
    }
  }
  const marks = new Map()
  function mark(at, kind) {
    if (!marks.has(at)) {
      marks.set(at, [])
    }
    marks.get(at).push(kind)
  }
  for (const at of starts) {
    mark(at, ends.has(at) ? '换段' : '开始')
  }
  for (const [end, open] of ends) {
    if (!starts.has(end)) {
      mark(timelineLastSecond(end), open ? '截至' : '截止')
    }
  }
  return [...marks.keys()].sort().map((at) => {
    const kinds = marks.get(at)
    const kind = kinds.length > 1 && kinds[0] === '开始' ? '起止' : kinds[0]
    const details = kinds.map((name) => name + ' ' + timelineTimeText(at))
    if (kinds.includes('换段')) {
      details.push('上一段截至 ' + timelineTimeText(timelineLastSecond(at)))
    }
    return { at, kind, title: '北京时间，' + details.join('，') }
  })
}

const labelGap = 5
export function boundaryLaneCount(points, plotWidth, labelWidth) {
  if (!points.length) {
    return 0
  }
  const capacity = Math.max(1, Math.floor((plotWidth + labelGap) / (labelWidth + labelGap)))
  const crowded = points.some((point, i) => i && point.x - points[i - 1].x < labelWidth + labelGap)
  return Math.max(crowded ? 2 : 1, Math.ceil(points.length / capacity))
}

// 标签在各行内依时间顺序排布并避开两侧边缘，引线仍指向真实的横坐标。
export function placeBoundaryLabels(points, left, right, width) {
  const lanes = boundaryLaneCount(points, right - left, width)
  const nextLeft = Array(lanes).fill(left)
  const labels = points.map((point, index) => {
    const lane = index % lanes
    const labelLeft = Math.max(nextLeft[lane], point.x - width / 2)
    nextLeft[lane] = labelLeft + width + labelGap
    return { ...point, lane, left: labelLeft }
  })
  const maxLeft = Array(lanes).fill(right - width)
  for (let i = labels.length - 1; i >= 0; i--) {
    const item = labels[i]
    item.left = Math.min(item.left, maxLeft[item.lane])
    maxLeft[item.lane] = item.left - labelGap - width
  }
  return labels
}
