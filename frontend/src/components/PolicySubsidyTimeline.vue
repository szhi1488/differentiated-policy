<script setup>
import { computed, onBeforeUnmount, onMounted, ref, watch } from 'vue'
import { graphic, init, use } from 'echarts/core'
import { CustomChart } from 'echarts/charts'
import { DataZoomComponent, GridComponent, TooltipComponent } from 'echarts/components'
import { SVGRenderer } from 'echarts/renderers'
import { policyTimelineSeries } from '../utils/policy-timeline'
import {
  boundaryLaneCount,
  placeBoundaryLabels,
  timelineBoundaries,
} from '../utils/policy-timeline-boundaries'
import { PLATFORM_LABELS } from '../constants/policy'
import {
  timelineContainsAt,
  timelineAxisTime,
  timelineEndText,
  timelineGoodsLabel,
  timelinePartStatus,
  timelineTimeText,
  timelineAxisValue,
  timelineZoomRange,
} from '../utils/subsidy-timeline'

// 仅注册时间轴实际使用的模块；组件随管理员查询路由加载。
use([CustomChart, GridComponent, TooltipComponent, DataZoomComponent, SVGRenderer])
const props = defineProps({
  rows: { type: Array, required: true },
  range: { type: Array, required: true },
  policyKey: { type: String, default: '' },
  label: { type: String, required: true },
  currentAt: { type: String, required: true },
  cursorAt: { type: String, default: '' },
  zoom: { type: Object, default: () => ({ start: 0, end: 100 }) },
})
const emit = defineEmits(['select-policy', 'select-boundary', 'cursor-change', 'zoom-change'])
const container = ref(null)
const chartWidth = ref(660)
const leftMargin = computed(() =>
  chartWidth.value < 360 ? 112 : chartWidth.value < 520 ? 148 : 204,
)
const rowHeight = 88
const gridBottom = 48
const plotRight = computed(() => chartWidth.value - 15)
const plotWidth = computed(() => plotRight.value - leftMargin.value)
const crossYear = computed(() => props.range[0].slice(0, 4) !== props.range[1].slice(0, 4))
const labelWidth = computed(() => Math.min(crossYear.value ? 106 : 76, plotWidth.value))
const laneHeight = 37
const labelTop = (lane) => 28 + lane * laneHeight
function pixelAt(value, zoom = props.zoom) {
  const start = timelineAxisValue(props.range[0])
  const span = Math.max(1000, timelineAxisValue(props.range[1]) - start)
  const from = start + (span * zoom.start) / 100
  const to = start + (span * zoom.end) / 100
  const at = timelineAxisValue(value)
  return leftMargin.value + ((at - from) / (to - from)) * plotWidth.value
}
const boundaries = computed(() =>
  timelineBoundaries(props.rows).filter(({ at }) => at >= props.range[0] && at <= props.range[1]),
)
// 按整个查询范围预留轴顶空间，拖动缩放条时政策色带保持在原来的行。
const gridTop = computed(() => {
  const points = boundaries.value.map(({ at }) => ({ x: pixelAt(at, { start: 0, end: 100 }) }))
  return 52 + laneHeight * boundaryLaneCount(points, plotWidth.value, labelWidth.value)
})
const height = computed(() => gridTop.value + props.rows.length * rowHeight + gridBottom)
const visibleMarkers = computed(() => {
  const [from, through] = timelineZoomRange(props.range, props.zoom)
  const points = boundaries.value
    .filter(({ at }) => at >= from && at <= through)
    .map((point) => ({ ...point, x: pixelAt(point.at) }))
  return placeBoundaryLabels(points, leftMargin.value, plotRight.value, labelWidth.value)
})
const cursorX = computed(() => {
  if (!props.cursorAt) {
    return null
  }
  const x = pixelAt(props.cursorAt)
  return x < leftMargin.value - 0.01 || x > chartWidth.value - 14.99 ? null : x
})
// 指针跨段时仅更新选中轮廓，保留 ECharts 的缩放和悬停状态。
const selectionBand = computed(() => {
  const index = props.rows.findIndex((row) => row.key === props.policyKey)
  const row = props.rows[index]
  const part = row?.displayParts.find((item) => timelineContainsAt(item, props.cursorAt))
  if (!part) {
    return null
  }
  const x = Math.max(leftMargin.value, pixelAt(part.startAt))
  const end = Math.min(chartWidth.value - 15, pixelAt(part.endAt))
  return end > x
    ? {
        x,
        y: gridTop.value + (index + 0.5) * rowHeight - 16,
        width: end - x,
        color: row.plan.subsidyMode === 'FIXED' ? '#275da7' : '#925416',
      }
    : null
})
function selectRow(row) {
  const at = props.cursorAt
  if (
    row.segment.fullConfiguration !== undefined &&
    row.parts.length &&
    !row.parts.some((part) => timelineContainsAt(part, at))
  ) {
    const closest = row.parts.find((part) => part.startAt >= at) ?? row.parts.at(-1)
    emit('select-policy', row, closest.startAt)
    return
  }
  emit('select-policy', row, timelineContainsAt(row, at) ? at : row.startAt)
}
const cursorParts = computed(() =>
  props.rows.map((row) => row.parts.find((part) => timelineContainsAt(part, props.cursorAt))),
)
const pointerLabelX = computed(() =>
  Math.max(
    leftMargin.value,
    Math.min((cursorX.value ?? leftMargin.value) - 46, chartWidth.value - 111),
  ),
)
let draggingPointer = false
let chart
let observer
const escape = (value) =>
  String(value).replace(
    /[&<>"']/g,
    (char) => ({ '&': '&amp;', '<': '&lt;', '>': '&gt;', '"': '&quot;', "'": '&#39;' })[char],
  )
function mixedGoods(row, part, used) {
  const ids = new Set(
    part.scopes
      .filter((item) => item.used === used)
      .flatMap(({ scope }) => scope.goods.map((goods) => goods.id)),
  )
  const goods = row.plan.goods.filter((goods) => ids.has(goods.id))
  const names = timelineGoodsLabel(goods.slice(0, 3))
  return goods.length > 3 ? names + ' 等 ' + goods.length + ' 件' : names
}
function renderChart() {
  if (!chart) {
    return
  }
  const range = props.range
  const chartRows = props.rows
  // 更新选中项或商品范围前结束旧悬停，避免高亮样式混入下一轮的普通样式。
  if (chart.getOption()?.series?.length) {
    chart.dispatchAction({ type: 'downplay', seriesIndex: 0 }, { silent: true })
  }
  chart.resize({ height: height.value })
  chart.setOption(
    {
      animation: false,
      useUTC: true,
      textStyle: { fontFamily: 'Microsoft YaHei, sans-serif' },
      grid: { left: leftMargin.value, right: 15, top: gridTop.value, bottom: gridBottom },
      tooltip: {
        confine: true,
        trigger: 'item',
        backgroundColor: '#fff',
        borderColor: '#e0e8f5',
        textStyle: { color: '#253550', fontSize: 12 },
        formatter: ({ data }) => {
          const row = chartRows[data[0]]
          const part = row.displayParts[data[3]]
          const segmentType = part.status ? '本段计划' : '本段实际'
          const times = part.spansQueryTime
            ? [
                '本段开始 ' + escape(timelineTimeText(part.startAt)),
                '本段结束 ' + escape(timelineEndText(part.endAt)),
                '实际记录截至 ' + escape(timelineTimeText(props.currentAt)) + '，之后为计划',
              ]
            : [
                segmentType + '开始 ' + escape(timelineTimeText(part.startAt)),
                (part.open ? '实际记录截至 ' : segmentType + '结束 ') +
                  escape(timelineEndText(part.endAt)),
              ]
          return [
            '<strong>' +
              escape(row.plan.policyCode) +
              (row.plan.estimated ? ' · 预估' : '') +
              (row.plan.contentScene ? ' · 内容场' : '') +
              '</strong>',
            escape(row.caption) + ' · ' + timelinePartStatus(part),
            ...(part.mixed
              ? [
                  '采用商品 ' + escape(mixedGoods(row, part, true)),
                  '未采用商品 ' + escape(mixedGoods(row, part, false)),
                ]
              : []),
            '政策开始 ' + escape(timelineTimeText(row.plan.policyFrom)),
            '当前截止 ' + escape(timelineTimeText(row.plan.effectiveThrough)),
            ...times,
          ].join('<br>')
        },
      },
      xAxis: {
        type: 'time',
        position: 'top',
        min: timelineAxisValue(range[0]),
        max: Math.max(timelineAxisValue(range[1]), timelineAxisValue(range[0]) + 1000),
        splitNumber: 4,
        axisLine: { show: false },
        axisTick: { show: false },
        splitLine: { show: true, lineStyle: { color: '#e8edf5', type: 'dashed' } },
        axisLabel: {
          color: '#71819a',
          fontSize: 11,
          hideOverlap: true,
          formatter: (value) => {
            const time = timelineAxisTime(value)
            return range[0].slice(0, 10) === range[1].slice(0, 10)
              ? time.slice(11, 16)
              : time.slice(5, 10).replace('-', '/')
          },
        },
      },
      yAxis: {
        type: 'category',
        inverse: true,
        data: chartRows.map((row) => row.key),
        axisLine: { show: false },
        axisTick: { show: false },
        splitLine: { show: false },
        axisLabel: {
          show: false,
        },
      },
      dataZoom: [
        {
          type: 'slider',
          start: props.zoom.start,
          end: props.zoom.end,
          minSpan: 5,
          xAxisIndex: 0,
          filterMode: 'weakFilter',
          height: 16,
          bottom: 8,
          borderColor: '#e5ebf5',
          showDetail: false,
          brushSelect: false,
          handleSize: '100%',
          dataBackground: { lineStyle: { opacity: 0 }, areaStyle: { opacity: 0 } },
        },
      ],
      series: [policyTimelineSeries(chartRows, graphic.clipRectByRect, props.currentAt)],
    },
    { notMerge: true },
  )
}

function syncZoom() {
  if (!chart) {
    return
  }
  const current = chart.getOption()?.dataZoom?.[0]
  if (
    current &&
    Math.abs(current.start - props.zoom.start) < 0.00001 &&
    Math.abs(current.end - props.zoom.end) < 0.00001
  ) {
    return
  }
  chart.dispatchAction(
    { type: 'dataZoom', dataZoomIndex: 0, start: props.zoom.start, end: props.zoom.end },
    { silent: true },
  )
}

function movePointer(event) {
  if (!chart) {
    return
  }
  const bounds = container.value.getBoundingClientRect()
  const x = event.clientX - bounds.left
  const y = event.clientY - bounds.top
  if (
    !draggingPointer &&
    (x < leftMargin.value ||
      x > plotRight.value ||
      y < gridTop.value ||
      y > height.value - gridBottom)
  ) {
    return
  }
  const point = chart.convertFromPixel({ gridIndex: 0 }, [
    Math.max(leftMargin.value, Math.min(x, plotRight.value)),
    Math.max(gridTop.value, Math.min(y, height.value - gridBottom)),
  ])
  if (Number.isFinite(point?.[0])) {
    emit('cursor-change', timelineAxisTime(point[0]))
  }
}
function startPointerDrag(event) {
  draggingPointer = true
  event.currentTarget.setPointerCapture(event.pointerId)
}
function stopPointerDrag() {
  draggingPointer = false
}

onMounted(() => {
  chart = init(container.value, null, { renderer: 'svg' })
  chart.on('click', (event) => {
    if (Array.isArray(event.data)) {
      const row = props.rows[event.data[0]]
      const part = row.displayParts[event.data[3]]
      const pixel = event.event?.offsetX
      const value = Number.isFinite(pixel)
        ? chart.convertFromPixel({ gridIndex: 0 }, [pixel, gridTop.value + 8])?.[0]
        : null
      const at = Number.isFinite(value) ? timelineAxisTime(value) : props.cursorAt
      emit('select-policy', row, timelineContainsAt(part, at) ? at : part.startAt)
    }
  })
  chart.on('datazoom', (event) => {
    const value = event.batch?.[0] ?? event
    if (Number.isFinite(value.start) && Number.isFinite(value.end)) {
      emit('zoom-change', { start: value.start, end: value.end })
    }
  })
  observer = new ResizeObserver(() => {
    chartWidth.value = container.value?.clientWidth || 660
    chart?.resize()
  })
  observer.observe(container.value)
  chartWidth.value = container.value.clientWidth || 660
  renderChart()
})
watch(
  () => [props.rows, leftMargin.value, gridTop.value, props.range, props.currentAt],
  renderChart,
  {
    flush: 'post',
  },
)
watch(() => props.zoom, syncZoom, { deep: true, flush: 'post' })
onBeforeUnmount(() => {
  observer?.disconnect()
  chart?.dispose()
  chart = null
})
</script>

<template>
  <div class="subsidy-timeline-scroll">
    <div
      class="subsidy-timeline-layout"
      :style="{
        height: height + 'px',
        '--policy-width': leftMargin - 8 + 'px',
      }"
      @pointerdown="movePointer"
      @pointermove="movePointer"
      @pointerup="stopPointerDrag"
      @pointercancel="stopPointerDrag"
    >
      <span v-if="visibleMarkers.length" class="timeline-boundary-heading">
        时段分界
        <small>北京时间</small>
      </span>
      <span class="timeline-policy-column-title" :style="{ top: gridTop - 24 + 'px' }">
        政策与补贴
      </span>
      <div
        v-for="(row, index) in rows"
        :key="row.key"
        class="timeline-track"
        :style="{ top: gridTop + index * rowHeight + 'px', height: rowHeight + 'px' }"
      >
        <div class="timeline-policy-row">
          <div class="timeline-policy-id">
            <button
              type="button"
              :aria-label="'查看 ' + row.plan.policyCode + ' ' + row.segment.label + '的政策明细'"
              @click="selectRow(row)"
            >
              {{ row.plan.policyCode }}
            </button>
            <span v-if="row.plan.estimated" class="model-subsidy-estimate">预估政策</span>
            <span v-if="row.plan.contentScene" class="model-subsidy-content-scene">内容场</span>
          </div>
          <div
            class="timeline-policy-amount"
            :class="row.plan.subsidyMode.toLowerCase()"
            :title="row.caption"
          >
            {{ row.caption }}
          </div>
          <small>{{ PLATFORM_LABELS[row.segment.platformCode] }} · {{ row.segment.label }}</small>
          <div class="timeline-policy-states">
            <span v-if="cursorParts[index]" :class="{ used: cursorParts[index].used }">
              {{ cursorParts[index].status ?? '该时点' + timelinePartStatus(cursorParts[index]) }}
            </span>
          </div>
        </div>
      </div>
      <div
        ref="container"
        class="subsidy-timeline-chart"
        :style="{ height: `${height}px` }"
        role="img"
        :aria-label="label"
      />
      <svg
        v-if="visibleMarkers.length"
        class="timeline-boundaries"
        :width="chartWidth"
        :height="height - gridBottom"
        aria-hidden="true"
      >
        <g v-for="mark in visibleMarkers" :key="mark.at">
          <path
            class="timeline-boundary-stem"
            :d="`M${mark.left + labelWidth / 2} ${labelTop(mark.lane) + 32} L${mark.x} ${gridTop - 6} V${gridTop}`"
          />
          <line
            class="timeline-boundary-line"
            :x1="mark.x"
            :x2="mark.x"
            :y1="gridTop"
            :y2="height - gridBottom"
          />
        </g>
      </svg>
      <button
        v-for="mark in visibleMarkers"
        :key="mark.at"
        class="timeline-boundary-label"
        type="button"
        :style="{
          left: mark.left + 'px',
          top: labelTop(mark.lane) + 'px',
          width: labelWidth + 'px',
        }"
        :title="mark.title"
        :aria-label="mark.title"
        :aria-pressed="cursorAt === mark.at"
        @pointerdown.stop
        @pointermove.stop
        @click.stop="emit('select-boundary', mark.at)"
      >
        <time :datetime="mark.at + '+08:00'">
          <span class="timeline-boundary-date">
            {{ mark.at.slice(crossYear ? 0 : 5, 10).replaceAll('-', '/') }}
          </span>
          <span class="timeline-boundary-kind">{{ mark.kind }}</span>
          <span class="timeline-boundary-clock">{{ mark.at.slice(11) }}</span>
        </time>
      </button>
      <svg
        v-if="cursorX !== null"
        class="subsidy-timeline-pointer"
        :width="chartWidth"
        :height="height - gridBottom"
        aria-hidden="true"
      >
        <rect
          v-if="selectionBand"
          class="subsidy-timeline-selection"
          :x="selectionBand.x"
          :y="selectionBand.y"
          :width="selectionBand.width"
          height="32"
          rx="5"
          fill="none"
          :stroke="selectionBand.color"
          stroke-width="2"
        />
        <line
          :x1="cursorX"
          :x2="cursorX"
          y1="24"
          :y2="height - gridBottom"
          stroke="#657cbd"
          stroke-width="1"
          stroke-dasharray="4 3"
        />
        <g class="subsidy-timeline-pointer-grip" @pointerdown.stop.prevent="startPointerDrag">
          <rect :x="pointerLabelX" y="2" width="96" height="20" rx="4" fill="#526fae" />
          <text :x="pointerLabelX + 48" y="16" text-anchor="middle" fill="#fff" font-size="10">
            {{ cursorAt.slice(5).replace('T', ' ') }}
          </text>
          <path :d="`M${cursorX - 4} 22 L${cursorX + 4} 22 L${cursorX} 27Z`" fill="#526fae" />
        </g>
      </svg>
    </div>
  </div>
</template>

<style scoped>
.timeline-policy-column-title {
  position: absolute;
  left: 14px;
  font-size: 11px;
  color: #566a83;
}
.timeline-track {
  position: absolute;
  z-index: 2;
  left: 8px;
  right: 15px;
  display: grid;
  grid-template-columns: var(--policy-width) minmax(0, 1fr);
  border-top: 1px solid #e8eef6;
  pointer-events: none;
}
.timeline-policy-row {
  display: flex;
  flex-direction: column;
  justify-content: center;
  gap: 2px;
  min-width: 0;
  min-height: 0;
  padding: 3px 6px;
  border-right: 1px solid #e0e8f3;
}
.timeline-policy-id {
  display: flex;
  flex-wrap: wrap;
  align-items: center;
  gap: 1px 4px;
  font-size: 12px;
  line-height: 16px;
  color: #2a405e;
}
.timeline-policy-id span {
  padding-inline: 2px;
  line-height: 14px;
}
.timeline-policy-amount {
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
  pointer-events: auto;
  font-size: 12px;
  line-height: 16px;
  font-weight: 600;
  color: #275da7;
}
.timeline-policy-amount.ratio {
  color: #925416;
}
.timeline-policy-id button {
  border: 0;
  background: none;
  padding: 0;
  color: inherit;
  font: inherit;
  font-weight: 650;
  white-space: nowrap;
  cursor: pointer;
  pointer-events: auto;
}
.timeline-policy-id button:hover {
  text-decoration: underline;
}
.timeline-policy-row small {
  color: #576b85;
  font-size: 10px;
  line-height: 1.3;
  font-variant-numeric: tabular-nums;
  overflow: hidden;
  white-space: nowrap;
  text-overflow: ellipsis;
}
.timeline-policy-states {
  min-height: 13px;
  font-size: 10px;
  line-height: 13px;
  color: #65768c;
}
.timeline-policy-states .used {
  color: #276a50;
}
.timeline-boundary-heading {
  position: absolute;
  top: 29px;
  left: 14px;
  color: #345478;
  font-size: 12px;
  font-weight: 600;
  line-height: 16px;
}
.timeline-boundary-heading small {
  display: block;
  color: #697c94;
  font-size: 10px;
  font-weight: normal;
}
.timeline-boundaries {
  position: absolute;
  inset: 0;
  z-index: 1;
  pointer-events: none;
}
.timeline-boundary-line {
  stroke: #7691b8;
  stroke-width: 1.25;
  stroke-dasharray: 4 3;
}
.timeline-boundary-stem {
  stroke: #a7b9d1;
  fill: none;
}
.timeline-boundary-label {
  position: absolute;
  z-index: 3;
  display: flex;
  flex-direction: column;
  align-items: center;
  justify-content: center;
  height: 32px;
  padding: 0 4px;
  border: 1px solid #becde1;
  border-radius: 4px;
  background: #f4f8fe;
  color: #2e4e76;
  font-family: inherit;
  font-variant-numeric: tabular-nums;
  line-height: 14px;
  white-space: nowrap;
  cursor: pointer;
}
.timeline-boundary-label time {
  display: block;
  font-size: 11px;
}
.timeline-boundary-date {
  font-weight: 650;
}
.timeline-boundary-kind {
  margin-left: 4px;
  color: #4e6889;
  font-size: 10px;
}
.timeline-boundary-clock {
  display: block;
  letter-spacing: 0.15px;
}
.timeline-boundary-label:hover,
.timeline-boundary-label[aria-pressed='true'] {
  border-color: #6383b9;
  background: #e9f1fc;
}
.timeline-boundary-label:focus-visible {
  outline: 2px solid var(--el-color-primary);
  outline-offset: 1px;
}
.subsidy-timeline-scroll {
  min-width: 0;
  overflow-x: auto;
}
.subsidy-timeline-layout {
  position: relative;
  min-width: 0;
  width: 100%;
}
.subsidy-timeline-chart {
  width: 100%;
}
.subsidy-timeline-pointer {
  position: absolute;
  inset: 0 auto auto 0;
  z-index: 2;
  overflow: visible;
  pointer-events: none;
}
.subsidy-timeline-pointer-grip {
  pointer-events: auto;
  cursor: ew-resize;
  touch-action: none;
}
</style>
