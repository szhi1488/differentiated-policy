// @vitest-environment jsdom
import { roleSession } from '../fixtures/role-session'
import { afterEach, beforeEach, expect, it, vi } from 'vitest'
import { flushPromises, mount } from '@vue/test-utils'
import { defineComponent, nextTick, ref } from 'vue'
import { createMemoryHistory } from 'vue-router'
import AdminLayout from '../../src/layouts/AdminLayout.vue'
import { createWorkspaceRouter } from '../../src/router'
import PolicySubsidyTimeline from '../../src/components/PolicySubsidyTimeline.vue'
import AdminModelSubsidiesPage from '../../src/views/admin/policies/AdminModelSubsidiesPage.vue'
import { useSubsidyTimelineNavigation } from '../../src/composables/useSubsidyTimelineNavigation'
import { authSession } from '../../src/composables/useAuthSession'
import { readTimelineHistory } from '../../src/utils/policy-timeline'
import {
  billionGroupHistory,
  directory,
  history,
  midnightPolicyHistory,
  retailGroupHistory,
  splitPeriodHistory,
} from '../fixtures/subsidy-history'

const AS_OF = '2026-11-16T12:00:00'

const { charts } = vi.hoisted(() => ({ charts: [] }))
vi.mock('echarts/charts', () => ({ CustomChart: {} }))
vi.mock('echarts/components', () => ({
  DataZoomComponent: {},
  GridComponent: {},
  TooltipComponent: {},
}))
vi.mock('echarts/renderers', () => ({ SVGRenderer: {} }))
vi.mock('echarts/core', () => ({
  use: vi.fn(),
  graphic: { clipRectByRect: (shape) => shape },
  init: vi.fn(() => {
    let option
    const handlers = {}
    const chart = {
      on: (event, handler) => {
        handlers[event] = handler
      },
      resize: vi.fn(),
      dispose: vi.fn(),
      setOption: vi.fn((value) => {
        option = value
      }),
      getOption: () => option,
      convertFromPixel: vi.fn(() => [Date.parse('2026-11-05T12:00:00Z'), 0]),
      dispatchAction: vi.fn((action, config) => {
        if (action.type === 'dataZoom') {
          Object.assign(option.dataZoom[0], { start: action.start, end: action.end })
          if (!config?.silent) {
            handlers.datazoom?.(action)
          }
        }
      }),
      userZoom(start, end) {
        Object.assign(option.dataZoom[0], { start, end })
        handlers.datazoom({ start, end })
      },
      clickPolicy(entry, offsetX) {
        handlers.click({ data: entry, event: { offsetX } })
      },
    }
    charts.push(chart)
    return chart
  }),
}))

let wrapper
beforeEach(() => {
  charts.length = 0
  vi.stubGlobal(
    'fetch',
    vi.fn(async (path) => {
      const url = new URL(path, 'http://localhost')
      if (url.pathname === '/api/catalog/subsidy-options') {
        return Response.json(directory)
      }
      if (url.pathname !== '/api/admin/policies/subsidy-timeline') {
        throw new Error('接口路径错误')
      }
      const platform = url.searchParams.get('platformCode')
      return Response.json({
        ...history,
        tracks: history.tracks.filter(
          (t) =>
            (!platform || t.platformCode === platform) && url.searchParams.get('spuId') !== '22',
        ),
      })
    }),
  )
  vi.spyOn(Date, 'now').mockReturnValue(new Date(`${AS_OF}+08:00`).getTime())
})
afterEach(() => {
  wrapper?.unmount()
  authSession.setLogin(null)
  vi.restoreAllMocks()
  vi.unstubAllGlobals()
})
function render() {
  const range = ref(['2026-08-01T00:00:00', AS_OF])
  const all = readTimelineHistory(history).rows
  wrapper = mount(
    defineComponent({
      components: { PolicySubsidyTimeline },
      setup() {
        return {
          range,
          ...useSubsidyTimelineNavigation(range),
          retail: all.filter((row) => row.segment.channel === 'RETAIL'),
          billion: all.filter((row) => row.segment.channel === 'BILLION'),
          currentAt: AS_OF,
        }
      },
      template: `<div><PolicySubsidyTimeline v-for="(items,index) in [retail,billion]" :key="index" :rows="items" :range="range" :current-at="currentAt" :cursor-at="cursorAt" :zoom="zoom" label="预览" @zoom-change="setZoom" @cursor-change="setCursor" /></div>`,
    }),
  )
}

it('任一图缩放后另一张同步，静默回写不会造成事件循环', async () => {
  render()
  charts[0].userZoom(20, 70)
  await nextTick()
  expect(charts[1].dispatchAction).toHaveBeenCalledExactlyOnceWith(
    { type: 'dataZoom', dataZoomIndex: 0, start: 20, end: 70 },
    { silent: true },
  )
  expect(charts[0].dispatchAction).not.toHaveBeenCalled()
  charts[1].userZoom(40, 90)
  await nextTick()
  expect(charts[0].dispatchAction).toHaveBeenCalledExactlyOnceWith(
    { type: 'dataZoom', dataZoomIndex: 0, start: 40, end: 90 },
    { silent: true },
  )
  expect(
    wrapper.findAllComponents(PolicySubsidyTimeline).map((item) => item.props('zoom')),
  ).toEqual([
    { start: 40, end: 90 },
    { start: 40, end: 90 },
  ])
})

it('移动任一图的指针后两图同一时点，不重新创建时间轴或全量重绘', async () => {
  render()
  const before = charts.map((chart) => chart.setOption.mock.calls.length)
  await wrapper
    .findAll('.subsidy-timeline-layout')[1]
    .trigger('pointermove', { clientX: 300, clientY: charts[1].getOption().grid.top + 20 })
  expect(
    wrapper.findAllComponents(PolicySubsidyTimeline).map((item) => item.props('cursorAt')),
  ).toEqual(['2026-11-05T12:00:00', '2026-11-05T12:00:00'])
  const lines = wrapper.findAll('.subsidy-timeline-pointer line')
  expect(lines[0].attributes('x1')).toBe(lines[1].attributes('x1'))
  expect(charts.map((chart) => chart.setOption.mock.calls.length)).toEqual(before)
})

it('真实页面移动指针和更新时点补贴时保持图表数据稳定，避免悬停中重建图表', async () => {
  await openPage()
  const before = charts.map((chart) => chart.setOption.mock.calls.length)
  const data = wrapper.findAllComponents(PolicySubsidyTimeline).map((item) => item.props('rows'))
  await wrapper
    .find('.subsidy-timeline-layout')
    .trigger('pointermove', { clientX: 300, clientY: charts[0].getOption().grid.top + 20 })
  wrapper
    .findAllComponents(PolicySubsidyTimeline)[1]
    .vm.$emit('cursor-change', '2026-11-06T12:00:00')
  await nextTick()
  expect(adoptedPolicyCodes()).toEqual(['ZC-000002'])
  expect(panel().text()).not.toContain('核对时点')
  await move('2026-11-30T23:59:59')
  expect(panel().text()).toContain('该时点没有匹配的已通过计划')
  expect(panel().text()).not.toContain('核对时点')
  expect(charts.map((chart) => chart.setOption.mock.calls.length)).toEqual(before)
  wrapper.findAllComponents(PolicySubsidyTimeline).forEach((item, index) => {
    expect(item.props('rows')).toBe(data[index])
  })
})

it('固定与比例补贴悬停只强调边框，点击后选中边框和底色保持正确', async () => {
  await openPage()
  const start = new Date('2026-08-01T00:00:00+08:00').getTime()
  const end = new Date(`${AS_OF}+08:00`).getTime()
  function rectangle(mode) {
    const series = charts[0].getOption().series[0]
    const rows = wrapper.findComponent(PolicySubsidyTimeline).props('rows')
    const index = series.data.findIndex(
      ([row, , , part]) => rows[row].plan.subsidyMode === mode && rows[row].displayParts[part].used,
    )
    const values = series.data[index]
    const group = series.renderItem(
      { dataIndex: index, coordSys: { x: 88, y: 35, width: 557, height: 280 } },
      {
        value: (dimension) => values[dimension],
        coord: ([time, row]) => [88 + ((time - start) / (end - start)) * 557, 35 + row * 56 + 28],
      },
    )
    return {
      shape: group.children.find((child) => child.type === 'rect' && !child.silent),
      entry: series.data[index],
    }
  }
  for (const [mode, fill] of [
    ['FIXED', '#346dc0'],
    ['RATIO', '#a55d19'],
  ]) {
    let rendered = rectangle(mode)
    expect(rendered.shape.style.fill).toBe(fill)
    expect(rendered.shape.emphasis.style.fill).toBe(fill)
    expect(rendered.shape.emphasis.style.lineWidth).toBe(2)
    charts[0].clickPolicy(rendered.entry)
    await nextTick()
    const outline = wrapper.find(
      '.subsidy-timeline-selection[stroke="' + rendered.shape.emphasis.style.stroke + '"]',
    )
    expect(outline.attributes('stroke-width')).toBe('2')
    rendered = rectangle(mode)
    expect(rendered.shape.style.fill).toBe(fill)
    expect(rendered.shape.style.lineWidth).toBe(1)
  }
})

async function openPage() {
  wrapper = mount(AdminModelSubsidiesPage)
  await flushPromises()
}

it.each([
  [false, true, ['内容场']],
  [true, true, ['预估政策', '内容场']],
  [true, false, ['预估政策']],
  [false, false, []],
])('零售标记独立展示（预估 %s，内容场 %s）', async (estimated, contentScene, labels) => {
  const sample = structuredClone(history)
  const policy = sample.tracks[0].policies[1]
  Object.assign(policy, { estimated, contentScene })
  vi.mocked(fetch)
    .mockResolvedValueOnce(Response.json(directory))
    .mockResolvedValueOnce(Response.json(sample))
  await openPage()

  const [retail, billion] = wrapper.findAll('.model-subsidy-chart-card')
  expect(retail.get('.model-subsidy-legend').text()).toContain('内容场')
  expect(billion.text()).not.toContain('内容场')
  const timeline = retail.getComponent(PolicySubsidyTimeline)
  const index = timeline.props('rows').findIndex((row) => row.plan.policyCode === policy.policyCode)
  const heading = timeline.findAll('.timeline-policy-id')[index]
  expect(heading.findAll('span').map((tag) => tag.text())).toEqual(labels)

  const {
    series: [series],
    tooltip,
  } = charts[0].getOption()
  const data = series.data.find(([row]) => row === index)
  const group = series.renderItem(
    { coordSys: { x: 0, y: 0, width: 200, height: 100 } },
    { value: (i) => data[i], coord: ([at]) => [at === data[1] ? 0 : 200, 50] },
  )
  const badges = group.children.filter((child) => child.style?.backgroundColor)
  expect(badges.map((badge) => badge.style.text)).toEqual(labels)
  const hover = tooltip.formatter({ data })
  expect(hover.includes('预估')).toBe(estimated)
  expect(hover.includes('内容场')).toBe(contentScene)

  await heading.get('button').trigger('click')
  const detail = panel().get('.model-subsidy-source.inspected header').text()
  expect(detail.includes('预估')).toBe(estimated)
  expect(detail.includes('内容场')).toBe(contentScene)
})

it('零售空场景显示无，时间轴和悬停显示申报比例和上限，原单保留零元上限', async () => {
  const result = structuredClone(history)
  const row = result.tracks[0].policies[1]
  row.sceneTypes = []
  row.selections[0].subsidy.maxSubsidyAmount = '0.00'
  vi.mocked(fetch)
    .mockResolvedValueOnce(Response.json(directory))
    .mockResolvedValueOnce(Response.json(result))
  await openPage()
  const timeline = wrapper.findComponent(PolicySubsidyTimeline)
  const rows = timeline.props('rows')
  const position = rows.findIndex((item) => item.plan.policyCode === row.policyCode)
  const option = charts[0].getOption()
  const caption = '政策价 × 2.5% · 上限 0 元'
  expect(timeline.findAll('.timeline-policy-amount')[position].text()).toBe(caption)
  expect(
    option.tooltip.formatter({ data: option.series[0].data.find(([index]) => index === position) }),
  ).toContain(caption)
  timeline.vm.$emit('select-policy', rows[position], AS_OF)
  await nextTick()
  const detail = wrapper.get('.model-subsidy-source.inspected')
  expect(detail.text()).toContain('无 · 销售维度')
  expect(detail.text()).toContain('政策价 × 2.5% · 上限 0 元')
})

it('不足一个像素的单秒交界可点击，定位到该秒且悬停显示真实截止', async () => {
  const at = '2026-12-08T00:00:00'
  const after = '2026-12-08T00:00:01'
  const base = readTimelineHistory(retailGroupHistory()).rows[0]
  const parts = [{ startAt: at, endAt: after, used: true, status: '计划采用' }]
  const row = {
    ...base,
    parts,
    displayParts: parts,
  }
  wrapper = mount(PolicySubsidyTimeline, {
    props: {
      rows: [row],
      range: [at, '2026-12-09T00:00:00'],
      currentAt: AS_OF,
      cursorAt: after,
      label: '零售',
    },
  })
  const option = charts[0].getOption()
  const series = option.series[0]
  const [entry] = series.data
  const group = series.renderItem(
    { coordSys: { x: 100, y: 0, width: 600, height: 150 } },
    {
      value: (i) => entry[i],
      coord: ([time]) => [200 + (time - entry[1]) / 120000, 80],
    },
  )
  expect(group.children.find((child) => child.type === 'circle')?.shape).toMatchObject({
    cx: 200,
    cy: group.children.find((child) => child.type === 'rect').shape.y,
    r: 5,
  })
  expect(option.tooltip.formatter({ data: entry })).toContain('本段计划结束 2026-12-08 00:00:00')
  charts[0].clickPolicy(entry)
  expect(wrapper.emitted('select-policy')[0][1]).toBe(at)
})
const select = (label) =>
  wrapper.findAllComponents({ name: 'ElSelect' }).find((s) => s.props('ariaLabel') === label)
const button = (label) => wrapper.findAll('button').find((b) => b.text() === label)
const timelines = () => wrapper.findAllComponents(PolicySubsidyTimeline)
const panel = () => wrapper.get('.model-subsidy-detail-card')
const firstPolicyGroupHeading = () =>
  panel().get('.model-subsidy-source-heading:has(~ .model-subsidy-source)').text()
const adoptedPolicyCodes = () =>
  panel()
    .findAll('.model-subsidy-source:not(.muted) header strong')
    .map((item) => item.text())
    .sort()
const lastParams = () => new URL(fetch.mock.calls.at(-1)[0], 'http://localhost').searchParams
async function move(at, chart = timelines()[0]) {
  chart.vm.$emit('cursor-change', at)
  await nextTick()
}

it('目录联动使用真实机型 ID 和容量，编辑条件后点查询才替换已应用结果', async () => {
  await openPage()
  expect(fetch).toHaveBeenCalledTimes(2)
  expect(Object.fromEntries(lastParams())).toEqual({
    spuId: '9007199254740993',
    ram: '16GB',
    rom: '1024GB',
    dateFrom: '2026-11-01',
    dateTo: '2026-11-30',
  })
  expect(timelines()[0].props('label')).toContain('16GB + 1T')
  const catalog = () => panel().get('[aria-label="整组配置商品"]').text()
  expect(catalog()).toContain('浮光白')
  select('品牌').vm.$emit('update:modelValue', '一加手机')
  await nextTick()
  expect(select('机型').props('modelValue')).toBe('22')
  expect(select('配置').props('modelValue')).toBe('12GB+256GB')
  expect(timelines()[0].props('label')).toContain('Find X8')
  expect(catalog()).toContain('浮光白')
  fetch.mockResolvedValueOnce(
    Response.json({
      ...history,
      configurationGoodsCount: 1,
      configurationGoods: [{ goodsId: '91', colorName: '极夜黑', goodsName: '极夜黑手机' }],
      tracks: [],
    }),
  )
  await wrapper.get('form').trigger('submit')
  await flushPromises()
  expect(lastParams().get('spuId')).toBe('22')
  expect(timelines()).toHaveLength(0)
  expect(wrapper.text()).toContain('暂无已通过政策')
  expect(panel().find('.model-subsidy-source').exists()).toBe(false)
  expect(catalog()).toContain('极夜黑')
  expect(catalog()).not.toContain('浮光白')
  await button('重置').trigger('click')
  await flushPromises()
  expect(timelines()).toHaveLength(2)
})

it('切回机型补贴查询时按上次已应用的条件重新取数，重置后记住默认条件', async () => {
  vi.stubGlobal('matchMedia', () => ({
    matches: false,
    addEventListener() {},
    removeEventListener() {},
  }))
  const catalog = structuredClone(directory)
  catalog.models.find(({ id }) => id === '22').name = '一加Ace5'
  catalog.models.push({ seriesId: '12', id: '23', name: '一加Ace5 至尊版' })
  catalog.configurations.push(
    { spuId: '23', ram: '12GB', rom: '256GB' },
    { spuId: '23', ram: '16GB', rom: '1024GB' },
  )
  const requests = []
  let tracks = []
  fetch.mockImplementation(async (path) => {
    const url = new URL(path, 'http://localhost')
    if (url.pathname === '/api/catalog/subsidy-options') {
      return Response.json(catalog)
    }
    if (url.pathname === '/api/admin/policies') {
      return Response.json({ items: [], total: 0 })
    }
    requests.push(Object.fromEntries(url.searchParams))
    return Response.json({ ...history, tracks })
  })
  const user = { id: '1', ...roleSession('ADMIN') }
  const router = createWorkspaceRouter(createMemoryHistory(), { user: ref(user) })
  async function navigate(name) {
    await router.push({ name })
    await flushPromises()
  }
  await navigate('admin-model-subsidies')
  wrapper = mount(AdminLayout, { props: { user }, global: { plugins: [router] } })
  await flushPromises()
  const defaults = requests[0]
  select('品牌').vm.$emit('update:modelValue', '一加手机')
  await nextTick()
  const models = select('机型').findAllComponents({ name: 'ElOption' })
  expect(models.map((option) => [option.props('value'), option.props('label')])).toEqual([
    ['22', '一加Ace5'],
    ['23', '一加Ace5 至尊版'],
  ])
  select('机型').vm.$emit('update:modelValue', '23')
  select('配置').vm.$emit('update:modelValue', '16GB+1024GB')
  select('平台').vm.$emit('update:modelValue', 'PDD')
  const dates = ['2026-11-04', '2026-11-20']
  wrapper.getComponent({ name: 'ElDatePicker' }).vm.$emit('update:modelValue', dates)
  await wrapper.get('form').trigger('submit')
  await flushPromises()
  expect(timelines()).toHaveLength(0)
  select('平台').vm.$emit('update:modelValue', 'JD')
  await navigate('admin-policies')
  tracks = history.tracks.filter((track) => track.platformCode === 'PDD')
  await navigate('admin-model-subsidies')
  expect(requests).toHaveLength(3)
  expect(requests[2]).toEqual({
    spuId: '23',
    ram: '16GB',
    rom: '1024GB',
    platformCode: 'PDD',
    dateFrom: dates[0],
    dateTo: dates[1],
  })
  expect(select('品牌').props('modelValue')).toBe('一加手机')
  expect(select('机型').props('modelValue')).toBe('23')
  expect(select('配置').props('modelValue')).toBe('16GB+1024GB')
  expect(select('平台').props('modelValue')).toBe('PDD')
  expect(wrapper.getComponent({ name: 'ElDatePicker' }).props('modelValue')).toEqual(dates)
  expect(
    timelines()[0]
      .props('rows')
      .some((row) => row.plan.cardType === 'SPECIFIED'),
  ).toBe(true)
  expect(timelines()[0].props('label')).toContain('一加Ace5 至尊版')

  await navigate('admin-policies')
  catalog.configurations.pop()
  await navigate('admin-model-subsidies')
  expect(requests.at(-1)).toEqual({ ...requests[2], ram: '12GB', rom: '256GB' })
  await button('重置').trigger('click')
  await flushPromises()
  await navigate('admin-policies')
  await navigate('admin-model-subsidies')
  expect(requests.at(-1)).toEqual(defaults)
})

it('默认两张时间轴展示整月，跨月政策保留原单日期', async () => {
  const sample = structuredClone(history)
  Object.assign(sample.tracks[0].policies[0], {
    policyFrom: '2026-10-15T00:00:00+08:00',
    policyThrough: '2026-12-15T23:59:59+08:00',
    effectiveThrough: '2026-12-15T23:59:59+08:00',
  })
  fetch.mockResolvedValueOnce(Response.json(directory)).mockResolvedValueOnce(Response.json(sample))
  await openPage()
  for (const chart of timelines()) {
    expect(chart.props('range')).toEqual(['2026-11-01T00:00:00', '2026-11-30T23:59:59'])
  }
  expect(timelines()[0].find('.timeline-policy-row time').exists()).toBe(false)
  const option = charts[0].getOption()
  const tooltip = option.tooltip.formatter({ data: option.series[0].data[0] })
  expect(tooltip).toContain('政策开始 2026-10-15 00:00:00')
  expect(tooltip).toContain('当前截止 2026-12-15 23:59:59')
})

it.each([
  ['2026-12-31T16:00:00Z', '2027-01-01', '2027-01-31'],
  ['2027-01-31T16:00:00Z', '2027-02-01', '2027-02-28'],
  ['2028-02-29T15:59:59Z', '2028-02-01', '2028-02-29'],
])('页面跨月后重置按当时的北京时间查询完整月份 %s', async (now, start, end) => {
  await openPage()
  Date.now.mockReturnValue(Date.parse(now))
  await button('重置').trigger('click')
  await flushPromises()
  expect(wrapper.getComponent({ name: 'ElDatePicker' }).props('modelValue')).toEqual([start, end])
  expect(lastParams().get('dateFrom')).toBe(start)
  expect(lastParams().get('dateTo')).toBe(end)
})

it.each([
  [['2026-09-01', '2026-09-30'], '2026-09-01'],
  [['2026-12-01', '2026-12-31'], '2026-11-16'],
])('当前时间应用平台与日期，恢复完整缩放并定位北京时间 %j', async (dates, start) => {
  await openPage()
  charts[0].userZoom(20, 70)
  const picker = wrapper.getComponent({ name: 'ElDatePicker' })
  picker.vm.$emit('update:modelValue', dates)
  select('平台').vm.$emit('update:modelValue', 'PDD')
  await button('当前时间').trigger('click')
  await flushPromises()
  expect(lastParams().get('dateFrom')).toBe(start)
  expect(lastParams().get('dateTo')).toBe('2026-11-16')
  expect(lastParams().get('platformCode')).toBe('PDD')
  expect(timelines()).toHaveLength(1)
  expect(timelines()[0].props('cursorAt')).toBe(AS_OF)
  expect(timelines()[0].props('zoom')).toEqual({ start: 0, end: 100 })
  expect(adoptedPolicyCodes()).toEqual(['ZC-000004'])
})

it('同平台整组只占一行，交叉段在原行标出部分采用，并可查看独立商品', async () => {
  fetch
    .mockResolvedValueOnce(Response.json(directory))
    .mockResolvedValueOnce(Response.json(retailGroupHistory('SPECIFIED')))
  await openPage()
  const chart = timelines()[0]
  const rows = chart.props('rows')
  expect(chart.text()).toContain('京东 · 整组配置')
  expect(rows.map((row) => row.segment.label).sort()).toEqual(
    ['整组配置', '独立商品 · 可可棕'].sort(),
  )
  async function clickPart(code, label, time) {
    const at = '2026-11-' + time
    await move(at, chart)
    const entry = charts[0].getOption().series[0].data.find(([index, , , partIndex]) => {
      const row = rows[index]
      const part = row.displayParts[partIndex]
      return (
        row.plan.policyCode === code &&
        row.segment.label === label &&
        part.startAt <= at &&
        at < part.endAt
      )
    })
    expect(entry).toBeDefined()
    charts[0].clickPolicy(entry)
    await nextTick()
    expect(panel().get('.model-subsidy-source.inspected').text()).toContain(code)
  }
  await clickPart('ZC-000023', '整组配置', '14T23:59:59')
  expect(panel().get('.model-subsidy-source.inspected').text()).not.toMatch(
    /原单申报|商品明细|可可棕|初雪白/,
  )
  const upcoming = panel().findAll('.model-subsidy-upcoming li')
  expect(upcoming.map((item) => [item.get('span').text(), item.get('strong').text()])).toEqual(
    expect.arrayContaining([
      ['可可棕', 'ZC-000024'],
      ['初雪白、奇遇喵', 'ZC-000023'],
      ['整组配置', 'ZC-000023'],
    ]),
  )
  await move('2026-11-15T00:00:00', chart)
  expect(chart.get('.timeline-policy-states').text()).toContain('该时点部分采用')
  const mixedEntry = charts[0]
    .getOption()
    .series[0].data.find(([index, , , part]) => rows[index].displayParts[part].mixed)
  const tooltip = charts[0].getOption().tooltip.formatter({ data: mixedEntry })
  expect(tooltip).toContain('采用商品 初雪白、奇遇喵')
  expect(tooltip).toContain('未采用商品 可可棕')
  await clickPart('ZC-000023', '整组配置', '15T00:00:00')
  await clickPart('ZC-000024', '独立商品 · 可可棕', '15T00:00:00')
  expect(panel().get('.model-subsidy-source.inspected').text()).toContain('可可棕')
  expect(panel().get('.model-subsidy-source.muted').text()).toContain('ZC-000023')
  expect(panel().get('.model-subsidy-source.inspected').text()).not.toContain('初雪白')
  await move('2026-11-18T00:00:00', chart)
  expect(panel().get('.model-subsidy-source:not(.muted)').text()).toContain('ZC-000023')
  expect(adoptedPolicyCodes()).toEqual(['ZC-000023'])
  await clickPart('ZC-000023', '整组配置', '18T00:00:00')
  expect(panel().text()).toContain('本段计划采用')
  expect(panel().find('.model-subsidy-source.muted').exists()).toBe(false)
  expect(fetch).toHaveBeenCalledTimes(2)
})

it('采用名单按轨道及审核轮次，展示对照单、缺口、晚审切换、恢复和截止后的未知状态', async () => {
  await openPage()
  const chart = timelines()[0]
  const [old, estimate] = chart.props('rows')
  expect(chart.props('rows')).toHaveLength(2)
  expect(old.plan.usePeriods.map(({ startAt, endAt }) => [startAt, endAt])).toEqual([
    ['2026-11-01T00:00:00', '2026-11-03T00:00:00'],
    ['2026-11-03T00:00:00', '2026-11-05T10:29:59'],
    ['2026-11-09T00:00:00', '2026-11-16T12:00:01'],
  ])
  expect(estimate.plan.estimated).toBe(true)
  chart.vm.$emit('select-policy', estimate, '2026-11-02T23:59:59')
  await nextTick()
  expect(panel().get('.model-subsidy-source.inspected.muted').text()).toContain('ZC-000002')
  expect(panel().text()).toContain('ZC-000003')
  await move('2026-11-05T10:29:59')
  expect(panel().find('.model-subsidy-source').exists()).toBe(false)
  await move('2026-11-05T10:30:00')
  expect(panel().get('.model-subsidy-source.inspected:not(.muted)').text()).toContain('国补、地补')
  await move('2026-11-08T23:59:59')
  expect(panel().get('.model-subsidy-source.muted').text()).toContain('ZC-000001')
  await move('2026-11-09T00:00:00')
  expect(adoptedPolicyCodes()).toEqual(['ZC-000001', 'ZC-000002'])
  await move(AS_OF)
  expect(firstPolicyGroupHeading()).toMatch(/该时点采用\s*2 单/)
  const periods = panel().findAll('.model-subsidy-upcoming li strong')
  expect(periods.map((item) => item.text())).toEqual(['ZC-000001', 'ZC-000001、ZC-000002'])
  await move('2026-11-16T12:00:01')
  expect(panel().get('.model-subsidy-source:not(.muted)').text()).toContain('ZC-000001')
  expect(panel().get('.model-subsidy-source.muted').text()).toContain('ZC-000002')
  expect(panel().text()).toContain('本段计划未采用')
  expect(wrapper.get('.timeline-policy-states span').text()).toBe('计划采用')
  await move('2026-11-20T00:00:00')
  expect(adoptedPolicyCodes()).toEqual(['ZC-000001', 'ZC-000002'])
  expect(fetch).toHaveBeenCalledTimes(2)
  await button('当前时间').trigger('click')
  await flushPromises()
  await move('2026-11-16T12:00:01')
  expect(panel().text()).toContain('本段计划采用')
  expect(panel().text()).not.toContain('实际开始')
})

it('当前查询仅命中独立商品时，两渠道首次进入直接显示商品及数量', async () => {
  const sample = structuredClone(history)
  const original = sample.tracks[1].policies[1]
  const only = {
    ...sample.tracks[1],
    policies: [original],
    segments: [
      {
        startAt: original.policyFrom,
        endAt: null,
        adoptedAuditLogIds: [original.auditLogId],
        excludedAuditLogIds: [],
      },
    ],
    plannedSegments: [],
  }
  sample.tracks = [{ ...only, perspective: 'RETAIL', platformCode: 'JD', goodsIds: ['52'] }, only]
  fetch.mockResolvedValueOnce(Response.json(directory)).mockResolvedValueOnce(Response.json(sample))
  await openPage()
  expect(timelines()).toHaveLength(2)
  for (const chart of timelines()) {
    const [row] = chart.props('rows')
    expect(row.segment.label).toBe('独立商品 · #52')
    chart.vm.$emit('select-policy', row, AS_OF)
    await nextTick()
    expect(panel().find('.model-subsidy-detail-summary').exists()).toBe(false)
    expect(panel().text()).not.toMatch(/单独适用|本段(?:申报)?商品|审核范围/)
    expect(panel().text()).not.toMatch(/补贴明细|审核已通过|Find X8|本段实际开始|实际记录截至/)
    expect(panel().get('.model-subsidy-source.inspected header strong').text()).toBe('ZC-000005')
    const card = panel().get('.model-subsidy-source.inspected').text()
    expect(card).toMatch(/指定商品\s*名称未填写\s*·\s*(?:京东|拼多多)申报数量\s*未填写/)
    expect(card).not.toContain('#52')
  }
})

it('百亿同一轮的多个分配只计一单，独立商品直接显示并保留采用名单及数量', async () => {
  await openPage()
  const chart = timelines()[1]
  const first = chart.props('rows').find((r) => r.plan.quantity === 0)
  chart.vm.$emit('select-policy', first, AS_OF)
  await nextTick()
  expect(firstPolicyGroupHeading()).toMatch(/采用\s*1 单/)
  expect(panel().findAll('.model-subsidy-source:not(.muted)')).toHaveLength(1)
  expect(panel().text()).toMatch(/拼多多申报数量\s*0 台/)
  expect(panel().get('.model-subsidy-source.muted').text()).toMatch(/拼多多申报数量\s*未填写/)
  expect(chart.props('rows')).toHaveLength(3)
  expect(new Set(chart.props('rows').map((r) => r.key)).size).toBe(3)
  expect(
    chart
      .props('rows')
      .find((r) => r.plan.policyCode === 'ZC-000005')
      .parts.map((p) => p.status ?? p.used),
  ).toEqual([true, false, '计划未采用'])
  expect(wrapper.text()).toContain('独立商品 · #52')
  await move('2026-11-07T23:59:59', chart)
  expect(adoptedPolicyCodes()).toEqual(['ZC-000004', 'ZC-000005'])
  expect(fetch).toHaveBeenCalledTimes(2)
})

it('百亿按原单展示整组和独立商品，逐商品换单和叠加在相应时段显示', async () => {
  fetch
    .mockResolvedValueOnce(Response.json(directory))
    .mockResolvedValueOnce(Response.json(billionGroupHistory('SPECIFIED')))
  await openPage()
  const chart = timelines()[0]
  const rows = () => chart.props('rows')
  expect(chart.text()).toContain('拼多多 · 整组配置')
  expect(rows().some((row) => row.plan.cardType === 'SPECIFIED')).toBe(true)
  expect(rows()).toHaveLength(2)
  const group = rows().find(
    (row) => row.plan.policyCode === 'ZC-000023' && row.segment.label === '整组配置',
  )
  expect(group).toBeDefined()
  chart.vm.$emit('select-policy', group, AS_OF)
  await nextTick()
  const schedule = panel().get('.model-subsidy-upcoming').text()
  for (const label of ['可可棕', '初雪白、奇遇喵', '整组配置', 'ZC-000023、ZC-000024']) {
    expect(schedule).toContain(label)
  }
  expect(panel().get('[aria-label="逐商品审核结果"]').text()).toContain('初雪白')
  expect(panel().text()).toContain('该时点部分采用')
  expect(panel().findAll('.model-subsidy-source')).toHaveLength(2)
  expect(panel().text()).toMatch(/拼多多申报数量\s*0 台/)
  const decisions = panel().get('[aria-label="逐商品审核结果"]').text()
  for (const color of ['可可棕', '初雪白', '奇遇喵']) {
    expect(decisions).toContain(color)
    expect(panel().get('.model-subsidy-source.inspected').text()).not.toContain(color)
  }
  await move('2026-11-17T00:00:00', chart)
  expect(panel().get('[aria-label="逐商品审核结果"]').text()).toContain('ZC-000023、ZC-000024')
  const specified = rows().find((row) => row.plan.cardType === 'SPECIFIED')
  expect(specified.segment.label).toBe('独立商品 · 可可棕')
  chart.vm.$emit('select-policy', specified, '2026-11-17T23:59:59')
  await nextTick()
  expect(panel().get('.model-subsidy-source.inspected').text()).toContain('ZC-000024')
  await move('2026-11-18T00:00:00', chart)
  expect(adoptedPolicyCodes()).toEqual(['ZC-000023'])
  expect(panel().findAll('.model-subsidy-source')).toHaveLength(1)
  expect(fetch).toHaveBeenCalledTimes(2)
})

it('百亿同单两张不同金额的补贴卡按颜色展示，按当前商品核对金额', async () => {
  const sample = billionGroupHistory()
  const [track] = sample.tracks
  const allocations = track.policies[0].selections
  const [first] = allocations
  first.subsidy = { ...first.subsidy, fixedAmount: '50.00' }
  sample.tracks[1].policies[0].selections[0].subsidy.fixedAmount = '80.00'
  fetch.mockResolvedValueOnce(Response.json(directory)).mockResolvedValueOnce(Response.json(sample))
  await openPage()
  const chart = timelines()[0]
  const white = chart
    .props('rows')
    .find((r) => r.plan.policyCode === 'ZC-000023' && r.segment.label === '初雪白、奇遇喵')
  expect(white).toBeDefined()
  chart.vm.$emit('select-policy', white, '2026-11-14T23:59:59')
  await nextTick()
  expect(
    panel()
      .findAll('.model-subsidy-source:not(.muted)')
      .map((p) => p.get('header span').text())
      .sort(),
  ).toEqual(['固定 80 元'])
  await move('2026-11-15T00:00:00', chart)
  expect(panel().findAll('.model-subsidy-source.muted')).toHaveLength(0)
  expect(panel().get('.model-subsidy-source.inspected').text()).toMatch(/ZC-000023.*固定 80 元/)
})

it('保留整段未采用政策及旧单超过原截止的已知采用段，查询一天仍显示完整原单', async () => {
  const sample = structuredClone(history)
  sample.tracks[1].plannedSegments = []
  sample.tracks[1].policies[0].policyThrough = '2026-11-06T23:59:59+08:00'
  sample.tracks[1].policies[0].effectiveThrough = sample.tracks[1].policies[0].policyThrough
  sample.tracks[1].segments[0].adoptedAuditLogIds = ['104']
  sample.tracks[1].segments[0].excludedAuditLogIds = ['105']
  const { rows } = readTimelineHistory(sample)
  const old = rows.find((r) => r.plan.auditLogId === '104')
  expect(old.endAt).toBe('2026-11-16T12:00:01')
  const unused = rows.find((r) => r.plan.auditLogId === '105')
  expect(unused.parts.map(({ startAt, endAt, used }) => [startAt, endAt, used])).toEqual([
    ['2026-11-01T00:00:00', '2026-11-16T12:00:01', false],
  ])
  await openPage()
  wrapper
    .getComponent({ name: 'ElDatePicker' })
    .vm.$emit('update:modelValue', ['2026-11-08', '2026-11-08'])
  await wrapper.get('form').trigger('submit')
  await flushPromises()
  expect(timelines()[0].props('range')).toEqual(['2026-11-01T00:00:00', '2026-11-30T23:59:59'])
  expect(timelines()[0].props('cursorAt')).toBe('2026-11-08T23:59:59')
})
it('十二月的已通过百亿政策定位到计划首日，展示原单金额但不生成实际采用记录', async () => {
  await openPage()
  const plan = structuredClone(history.tracks[2].policies[0])
  Object.assign(plan, {
    policyCode: 'ZC-000008',
    policyFrom: '2026-12-02T00:00:00+08:00',
    policyThrough: '2026-12-05T23:59:59+08:00',
    effectiveThrough: '2026-12-05T23:59:59+08:00',
  })
  plan.selections = [plan.selections[0]]
  plan.selections[0].subsidy.fixedAmount = '100.00'
  fetch.mockResolvedValueOnce(
    Response.json({
      asOf: history.asOf,
      configurationGoodsCount: 1,
      configurationGoods: [history.configurationGoods[0]],
      tracks: [
        {
          ...history.tracks[2],
          policies: [plan],
          segments: [],
          plannedSegments: [
            {
              startAt: plan.policyFrom,
              endAt: '2026-12-06T00:00:00+08:00',
              adoptedAuditLogIds: [plan.auditLogId],
              excludedAuditLogIds: [],
            },
          ],
        },
      ],
    }),
  )
  select('平台').vm.$emit('update:modelValue', 'PDD')
  wrapper
    .getComponent({ name: 'ElDatePicker' })
    .vm.$emit('update:modelValue', ['2026-12-01', '2026-12-24'])
  await wrapper.get('form').trigger('submit')
  await flushPromises()
  const [chart] = timelines()
  expect(chart.props('cursorAt')).toBe('2026-12-02T00:00:00')
  const [row] = chart.props('rows')
  expect(row.parts).toMatchObject([
    {
      startAt: '2026-12-02T00:00:00',
      endAt: '2026-12-06T00:00:00',
      status: '计划采用',
      used: true,
      open: false,
      mixed: false,
      scopes: [{ used: true, scope: { planned: true, label: '浮光白' } }],
    },
  ])
  expect(row.plan.usePeriods).toEqual([])
  const header = panel().get('.model-subsidy-source header')
  expect(header.findAll('strong,small,span').map((field) => field.text())).toEqual([
    'ZC-000008',
    '待生效',
    '固定 100 元',
  ])
  expect(panel().text()).not.toContain('该时点采用')
  expect(panel().text()).not.toContain('未采用')
  await move('2026-12-05T23:59:59', chart)
  expect(panel().text()).toContain('本段计划采用')
  await move('2026-12-06T00:00:00', chart)
  expect(panel().find('.model-subsidy-source').exists()).toBe(false)
})

async function queryDecember(sample) {
  await openPage()
  fetch.mockResolvedValueOnce(Response.json(sample))
  wrapper
    .getComponent({ name: 'ElDatePicker' })
    .vm.$emit('update:modelValue', ['2026-12-01', '2026-12-31'])
  await wrapper.get('form').trigger('submit')
  await flushPromises()
  return timelines()[0]
}

it('同一条件重复查询，两张图的固定分界保持一致，同秒的真实换单仍标为换段', async () => {
  await openPage()
  const markers = () =>
    timelines().map((chart) =>
      chart
        .findAll('.timeline-boundary-label')
        .map((label) => [
          label.get('time').attributes('datetime'),
          label.get('.timeline-boundary-kind').text(),
        ]),
    )
  const first = markers()
  const change = '2026-11-16T12:00:01+08:00'
  expect(first[0]).toContainEqual([change, '换段'])
  expect(first[1]).toEqual([
    ['2026-11-01T00:00:00+08:00', '开始'],
    ['2026-11-08T00:00:00+08:00', '换段'],
    ['2026-11-29T23:59:59+08:00', '截止'],
  ])

  const sample = structuredClone(history)
  sample.asOf = '2026-11-16T15:55:06+08:00'
  const [retail] = sample.tracks
  retail.segments.at(-1).endAt = change
  retail.segments.push({ ...retail.plannedSegments[0], endAt: null })
  for (const track of sample.tracks) {
    track.plannedSegments[0].startAt = '2026-11-16T15:55:07+08:00'
  }
  vi.mocked(Date.now).mockReturnValue(Date.parse(sample.asOf))
  fetch.mockResolvedValueOnce(Response.json(sample))
  await wrapper.get('form').trigger('submit')
  await flushPromises()
  expect(timelines()[0].props('currentAt')).toBe('2026-11-16T15:55:06')
  expect(markers()).toEqual(first)
  expect(timelines().map((chart) => chart.findAll('.timeline-boundary-line').length)).toEqual(
    first.map((labels) => labels.length),
  )
})

it('每个真实分界用一条固定竖线贯穿所有政策，换单和截止精确到秒，缩放和指针独立', async () => {
  const chart = await queryDecember(splitPeriodHistory())
  const labels = () => chart.findAll('.timeline-boundary-label')
  const times = () => labels().map((button) => button.get('time').attributes('datetime'))
  const lines = () => chart.findAll('.timeline-boundary-line')
  expect(chart.get('.timeline-policy-column-title').text()).not.toContain('有效期')
  expect(chart.findAll('.timeline-policy-row time')).toHaveLength(0)
  expect(chart.find('.timeline-periods').exists()).toBe(false)
  expect(times()).toEqual([
    '2026-12-06T00:00:00+08:00',
    '2026-12-10T00:00:01+08:00',
    '2026-12-12T00:00:01+08:00',
    '2026-12-14T00:00:00+08:00',
  ])
  expect(labels().map((label) => label.get('.timeline-boundary-kind').text())).toEqual([
    '开始',
    '换段',
    '换段',
    '截止',
  ])
  expect(labels()[1].attributes('title')).toContain('上一段截至 2026-12-10 00:00:00')
  const option = charts.at(-1).getOption()
  const height = Number.parseFloat(chart.get('.subsidy-timeline-layout').element.style.height)
  const positions = lines().map((line) => Number(line.attributes('x1')))
  expect(lines()).toHaveLength(4)
  for (const line of lines()) {
    expect(line.attributes('x1')).toBe(line.attributes('x2'))
    expect(Number(line.attributes('y1'))).toBe(option.grid.top)
    expect(Number(line.attributes('y2'))).toBe(height - option.grid.bottom)
  }
  expect(positions).toEqual([...new Set(positions)].sort((a, b) => a - b))
  const calls = fetch.mock.calls.length
  const row = chart.props('rows').find((row) => row.plan.policyCode === 'ZC-000004')
  chart.vm.$emit('select-policy', row, '2026-12-08T12:30:00')
  await nextTick()
  await labels()[1].trigger('click')
  expect(chart.props('cursorAt')).toBe('2026-12-10T00:00:01')
  expect(labels()[1].attributes('aria-pressed')).toBe('true')
  expect(panel().get('.model-subsidy-source.inspected').text()).toContain('ZC-000004')
  expect(panel().text()).not.toContain('ZC-000007')
  expect(adoptedPolicyCodes()).toEqual(['ZC-000004', 'ZC-000006'])
  await move('2026-12-11T03:04:05', chart)
  expect(lines().map((line) => Number(line.attributes('x1')))).toEqual(positions)
  expect(positions).not.toContain(
    Number(chart.get('.subsidy-timeline-pointer line').attributes('x1')),
  )
  chart.vm.$emit('zoom-change', { start: 25, end: 40 })
  await nextTick()
  expect(times()).toEqual(['2026-12-10T00:00:01+08:00', '2026-12-12T00:00:01+08:00'])
  expect(Number(lines()[0].attributes('x1'))).not.toBe(positions[1])
  expect(fetch).toHaveBeenCalledTimes(calls)
})

it('零售和百亿同时有政策时，点哪张图的分界就查看该图该秒的商品', async () => {
  const sample = midnightPolicyHistory('RETAIL')
  const [billion] = midnightPolicyHistory('BILLION').tracks
  const policy = billion.policies[0]
  policy.policyCode = 'ZC-000014'
  policy.auditLogId = '1014'
  billion.plannedSegments[0].adoptedAuditLogIds = ['1014']
  sample.tracks.push(billion)
  await queryDecember(sample)
  const [retailChart, billionChart] = timelines()
  for (const [chart, code] of [
    [billionChart, 'ZC-000014'],
    [retailChart, 'ZC-000013'],
  ]) {
    await chart.get('.timeline-boundary-label').trigger('click')
    expect(chart.props('cursorAt')).toBe('2026-12-07T00:00:00')
    expect(adoptedPolicyCodes()).toEqual([code])
  }
})

it('另一个标签页改了京东金额，已打开的补贴明细跟随原平台及商品显示新金额', async () => {
  const sample = midnightPolicyHistory('RETAIL')
  const jd = structuredClone(sample.tracks[0])
  jd.platformCode = 'JD'
  const selection = jd.policies[0].selections[0]
  selection.subsidy.fixedAmount = '200'
  sample.tracks.push(jd)
  const chart = await queryDecember(sample)
  const row = chart.props('rows').find((item) => item.segment.platformCode === 'JD')
  const at = '2026-12-07T10:00:00'
  chart.vm.$emit('select-policy', row, at)
  await nextTick()
  const inspected = () => panel().get('.model-subsidy-source.inspected')
  expect(inspected().text()).toContain('固定 200 元')

  selection.subsidy.fixedAmount = '220.50'
  fetch.mockResolvedValueOnce(Response.json(sample))
  window.dispatchEvent(
    new StorageEvent('storage', { key: 'policy-subsidy-updated', newValue: '1' }),
  )
  await flushPromises()
  expect(inspected().text()).toContain('固定 220.5 元')
  expect(chart.props('cursorAt')).toBe(at)
})

it('切回窗口按已应用条件读取连续改期，保留核对时点、缩放、选中政策和正在编辑的筛选', async () => {
  const sample = midnightPolicyHistory('RETAIL')
  const [track] = sample.tracks
  const [policy] = track.policies
  policy.selections[0].subsidy = {
    subsidyMode: 'RATIO',
    ratio: '12.00',
    priceBase: 'HAND_PRICE',
    maxSubsidyAmount: '180.00',
  }
  const chart = await queryDecember(sample)
  const at = '2026-12-07T10:00:00'
  chart.vm.$emit('select-policy', chart.props('rows')[0], at)
  chart.vm.$emit('zoom-change', { start: 5, end: 50 })
  await nextTick()
  const applied = Object.fromEntries(lastParams())
  const picker = wrapper.getComponent({ name: 'ElDatePicker' })
  const draftDates = ['2026-12-20', '2026-12-26']
  picker.vm.$emit('update:modelValue', draftDates)
  select('平台').vm.$emit('update:modelValue', 'JD')
  await nextTick()
  for (const [through, exclusive, event] of [
    ['2026-12-18T00:00:00', '2026-12-18T00:00:01', 'focus'],
    ['2026-12-07T12:00:00', '2026-12-07T12:00:01', 'visibilitychange'],
    ['2026-12-12T23:59:59', '2026-12-13T00:00:00', 'storage'],
  ]) {
    policy.effectiveThrough = through + '+08:00'
    track.plannedSegments[0].endAt = exclusive + '+08:00'
    fetch.mockResolvedValueOnce(Response.json(sample))
    const before = fetch.mock.calls.length
    if (event === 'storage') {
      window.dispatchEvent(
        new StorageEvent('storage', { key: 'policy-subsidy-updated', newValue: '1' }),
      )
      window.dispatchEvent(
        new StorageEvent('storage', { key: 'policy-subsidy-updated', newValue: null }),
      )
    } else {
      const target = event === 'focus' ? window : document
      target.dispatchEvent(new Event(event))
    }
    await flushPromises()
    expect(fetch).toHaveBeenCalledTimes(before + 1)
    expect(Object.fromEntries(lastParams())).toEqual(applied)
    expect(chart.props('zoom')).toEqual({ start: 5, end: 50 })
    expect(chart.props('cursorAt')).toBe(at)
    expect(chart.find('.timeline-policy-row time').exists()).toBe(false)
    const cutoff = chart.find('.timeline-boundary-label time[datetime="' + through + '+08:00"]')
    expect(cutoff.exists()).toBe(through < '2026-12-16T12:00:00')
    const selected = panel().get('.model-subsidy-source.inspected header')
    expect(selected.findAll('strong,small,span').map((field) => field.text())).toEqual([
      policy.policyCode,
      '待生效',
      '到手价 × 12% · 上限 180 元',
    ])
    const option = charts.at(-1).getOption()
    expect(option.tooltip.formatter({ data: option.series[0].data[0] })).toContain(
      '本段计划结束 ' + through.replace('T', ' '),
    )
    expect(picker.props('modelValue')).toEqual(draftDates)
    expect(select('平台').props('modelValue')).toBe('JD')
  }
})

it.each(['RETAIL', 'BILLION'])(
  '%s 时间轴与悬停显示最新有效期，截止秒仍可查看对应政策',
  async (channel) => {
    const chart = await queryDecember(midnightPolicyHistory(channel))
    const from = '2026-12-07 00:00:00'
    const through = '2026-12-08 00:00:00'
    expect(chart.find('.timeline-policy-row time').exists()).toBe(false)
    expect(
      chart.findAll('.timeline-boundary-label time').map((time) => time.attributes('datetime')),
    ).toEqual([from, through].map((at) => at.replace(' ', 'T') + '+08:00'))
    const option = charts.at(-1).getOption()
    const tooltip = option.tooltip.formatter({ data: option.series[0].data[0] })
    for (const text of [
      '政策开始 ' + from,
      '当前截止 ' + through,
      '本段计划开始 ' + from,
      '本段计划结束 ' + through,
    ]) {
      expect(tooltip).toContain(text)
    }
    await move('2026-12-06T23:59:59', chart)
    expect(panel().find('.model-subsidy-source').exists()).toBe(false)
    for (const at of ['2026-12-07T00:00:00', '2026-12-07T23:59:59', '2026-12-08T00:00:00']) {
      await move(at, chart)
      const source = panel().get('.model-subsidy-source')
      expect(source.text()).toContain('ZC-000013')
      expect(source.text()).not.toMatch(/原单申报时间|审核通过|获批调整后截止|2026-\d{2}-\d{2}/)
      expect(panel().text()).not.toMatch(/本段计划开始|本段计划结束/)
    }
    await move('2026-12-08T00:00:01', chart)
    expect(panel().find('.model-subsidy-source').exists()).toBe(false)
  },
)

it.each([
  ['2026-12-07T19:39:07+08:00', '生效中'],
  ['2026-12-07T19:39:08+08:00', '已结束'],
])('历史阶段的政策按查询当秒 %s 和获批调整后的截止展示状态 %s', async (asOf, status) => {
  const sample = midnightPolicyHistory('RETAIL')
  sample.asOf = asOf
  const [track] = sample.tracks
  const [policy] = track.policies
  policy.effectiveThrough = '2026-12-07T19:39:07+08:00'
  track.segments = [{ ...track.plannedSegments[0], endAt: '2026-12-07T19:39:08+08:00' }]
  track.plannedSegments = []
  const chart = await queryDecember(sample)
  await move('2026-12-07T12:00:00', chart)
  expect(panel().get('.model-subsidy-source header small').text()).toBe(status)
  const cutoff = chart.get('.timeline-boundary-label time[datetime="2026-12-07T19:39:07+08:00"]')
  expect(cutoff.text()).toContain('截止')
})

it.each(['RETAIL', 'BILLION'])(
  '%s 原单获批缩短后连续画到最新截止，悬停交代查询时刻，点击同一条两侧可分别核对实际与计划',
  async (channel) => {
    const sample = midnightPolicyHistory(channel)
    sample.asOf = '2026-12-07T08:00:00+08:00'
    const [track] = sample.tracks
    const [original] = track.policies
    original.policyFrom = '2026-12-07T07:59:59+08:00'
    original.policyThrough = '2026-12-07T12:30:45+08:00'
    original.effectiveThrough = '2026-12-07T08:00:01+08:00'
    const [plan] = track.plannedSegments
    track.segments = [{ ...plan, startAt: original.policyFrom, endAt: null }]
    plan.startAt = original.effectiveThrough
    plan.endAt = '2026-12-07T08:00:02+08:00'
    const chart = await queryDecember(sample)
    expect(chart.props('rows')[0].endAt).toBe('2026-12-07T08:00:02')
    expect(chart.find('.timeline-policy-row time').exists()).toBe(false)
    const markers = chart.findAll('.timeline-boundary-label')
    expect(markers.map((label) => label.get('time').attributes('datetime'))).toEqual([
      '2026-12-07T07:59:59+08:00',
      '2026-12-07T08:00:01+08:00',
    ])
    expect(markers[1].get('.timeline-boundary-kind').text()).toBe('截止')
    expect(markers[1].attributes('title')).toContain('截止 2026-12-07 08:00:01')
    const drawing = charts.at(-1)
    const option = drawing.getOption()
    expect(option.series[0].data).toHaveLength(1)
    const [entry] = option.series[0].data
    const tooltip = option.tooltip.formatter({ data: entry })
    for (const text of [
      '当前截止 2026-12-07 08:00:01',
      '本段开始 2026-12-07 07:59:59',
      '本段结束 2026-12-07 08:00:01',
      '实际记录截至 2026-12-07 08:00:00',
      '之后为计划',
    ]) {
      expect(tooltip).toContain(text)
    }
    let outline
    for (const [time, heading] of [
      ['08:00:00', '该时点采用'],
      ['08:00:01', '本段计划采用'],
    ]) {
      const at = '2026-12-07T' + time
      drawing.convertFromPixel.mockReturnValue([Date.parse(at + 'Z'), 0])
      drawing.clickPolicy(entry, 320)
      await nextTick()
      expect(chart.props('cursorAt')).toBe(at)
      expect(firstPolicyGroupHeading()).toContain(heading)
      const selected = chart.get('.subsidy-timeline-selection').attributes()
      if (outline) {
        expect([selected.x, selected.width]).toEqual(outline)
      }
      outline = [selected.x, selected.width]
    }
    expect(panel().get('.model-subsidy-source').text()).not.toMatch(
      /原单申报时间|审核通过|获批调整后截止|12:30:45/,
    )
    await move('2026-12-07T08:00:02', chart)
    expect(panel().find('.model-subsidy-source').exists()).toBe(false)
  },
)

it('目录为空时只读目录，目录错误可重试，无示例回退', async () => {
  fetch.mockResolvedValueOnce(Response.json({ message: '目录服务不可用' }, { status: 503 }))
  await openPage()
  expect(wrapper.get('[role="alert"]').text()).toContain('目录服务不可用')
  fetch.mockResolvedValueOnce(
    Response.json({ brands: [], series: [], models: [], configurations: [] }),
  )
  await button('重试').trigger('click')
  await flushPromises()
  expect(wrapper.text()).toContain('商品目录暂无可查询的机型配置')
  expect(fetch).toHaveBeenCalledTimes(2)
  expect(timelines()).toHaveLength(0)
})

function mockPurchaseSubsidies() {
  authSession.setLogin({ user: roleSession('PURCHASE') })
  const scope = { brandId: null, requests: [] }
  fetch.mockImplementation(async (path) => {
    const url = new URL(path, 'http://localhost')
    const brands = directory.brands.filter((item) => item.id === scope.brandId)
    const series = directory.series.filter((item) => item.brandId === scope.brandId)
    const models = directory.models.filter((item) => series.some((s) => s.id === item.seriesId))
    if (url.pathname === '/api/catalog/subsidy-options') {
      return Response.json({
        brands,
        series,
        models,
        configurations: directory.configurations.filter((item) =>
          models.some((m) => m.id === item.spuId),
        ),
      })
    }
    const spuId = url.searchParams.get('spuId')
    scope.requests.push(spuId)
    if (!models.some((item) => item.id === spuId)) {
      return Response.json(
        { code: 'POLICY_SUBSIDY_BRAND_FORBIDDEN', message: '该品牌分工已变更' },
        { status: 403 },
      )
    }
    return Response.json(history)
  })
  return scope
}

it('采购在原页取得、切换及撤销品牌后只查当前机型，返回页面时丢弃旧品牌的查询缓存', async () => {
  const scope = mockPurchaseSubsidies()
  const cache = ref(null)
  const options = { global: { provide: { modelSubsidyLastQuery: cache } } }
  wrapper = mount(AdminModelSubsidiesPage, options)
  await flushPromises()
  expect(wrapper.text()).toContain('暂无可查询的采购品牌机型')
  expect(scope.requests).toEqual([])

  scope.brandId = '1'
  await button('刷新目录').trigger('click')
  await flushPromises()
  const oppo = directory.models[0].id
  expect(scope.requests).toEqual([oppo])
  expect(select('品牌').props('modelValue')).toBe('OPPO手机')
  const picker = wrapper.getComponent({ name: 'ElDatePicker' })
  const draftDates = ['2026-12-01', '2026-12-10']
  picker.vm.$emit('update:modelValue', draftDates)
  select('平台').vm.$emit('update:modelValue', 'JD')
  window.dispatchEvent(new Event('focus'))
  await flushPromises()
  expect(scope.requests).toEqual([oppo, oppo])
  expect(lastParams().has('platformCode')).toBe(false)
  expect(picker.props('modelValue')).toEqual(draftDates)
  expect(select('平台').props('modelValue')).toBe('JD')

  scope.brandId = '2'
  document.dispatchEvent(new Event('visibilitychange'))
  await flushPromises()
  expect(scope.requests).toEqual([oppo, oppo, '22'])
  expect(select('品牌').props('modelValue')).toBe('一加手机')
  expect(timelines()[0].props('label')).toContain('一加 13')

  wrapper.unmount()
  scope.brandId = '1'
  wrapper = mount(AdminModelSubsidiesPage, options)
  await flushPromises()
  expect(scope.requests).toEqual([oppo, oppo, '22', oppo])
  expect(select('品牌').props('modelValue')).toBe('OPPO手机')
  scope.brandId = null
  window.dispatchEvent(new Event('focus'))
  await flushPromises()
  expect(cache.value).toBeNull()
  expect(scope.requests).toHaveLength(4)
  expect(timelines()).toHaveLength(0)
  expect(select('品牌').props('modelValue')).toBe('')
  scope.brandId = '2'
  window.dispatchEvent(new Event('focus'))
  await flushPromises()
  expect(scope.requests.at(-1)).toBe('22')
})

it('采购打开页面后分工变动，服务端拒绝旧品牌后重试会重新取目录', async () => {
  const scope = mockPurchaseSubsidies()
  scope.brandId = '1'
  await openPage()
  scope.brandId = '2'
  await wrapper.get('form').trigger('submit')
  await flushPromises()
  expect(wrapper.get('[role="alert"]').text()).toContain('该品牌分工已变更')
  expect(timelines()).toHaveLength(0)
  await button('重试').trigger('click')
  await flushPromises()
  expect(scope.requests).toEqual([directory.models[0].id, directory.models[0].id, '22'])
  expect(select('品牌').props('modelValue')).toBe('一加手机')
  expect(timelines()[0].props('label')).toContain('一加 13')
})

it('查询错误清除旧明细，重试沿用原请求并显示后端结果', async () => {
  await openPage()
  select('平台').vm.$emit('update:modelValue', 'PDD')
  fetch.mockResolvedValueOnce(Response.json({ message: '请配置实际规则上线时间' }, { status: 409 }))
  await wrapper.get('form').trigger('submit')
  await flushPromises()
  expect(wrapper.get('[role="alert"]').text()).toContain('请配置实际规则上线时间')
  expect(wrapper.find('.model-subsidy-detail-card').exists()).toBe(false)
  select('平台').vm.$emit('update:modelValue', 'JD')
  await button('重试').trigger('click')
  await flushPromises()
  expect(lastParams().get('platformCode')).toBe('PDD')
  expect(adoptedPolicyCodes()).toEqual(['ZC-000004'])
})
it('同页连续查询取消旧请求，即使旧请求最后返回也不会覆盖新结果', async () => {
  await openPage()
  let finish
  fetch.mockImplementationOnce(
    () =>
      new Promise((resolve) => {
        finish = resolve
      }),
  )
  await wrapper.get('form').trigger('submit')
  const { signal } = fetch.mock.calls.at(-1)[1]
  expect(wrapper.get('[role="status"]').text()).toContain('正在查询')
  select('平台').vm.$emit('update:modelValue', 'DEWU')
  await wrapper.get('form').trigger('submit')
  await flushPromises()
  expect(signal.aborted).toBe(true)
  finish(Response.json(history))
  await flushPromises()
  expect(wrapper.text()).toContain('暂无已通过政策')
  expect(timelines()).toHaveLength(0)
})
