// @vitest-environment jsdom
import { afterEach, expect, it, vi } from 'vitest'
import { flushPromises, mount } from '@vue/test-utils'
import { nextTick } from 'vue'
import AdminModelSubsidiesPage from '../../src/views/admin/policies/AdminModelSubsidiesPage.vue'
import PolicySubsidyTimeline from '../../src/components/PolicySubsidyTimeline.vue'
import {
  billionGroupHistory,
  directory,
  goodsDecisionHistory,
  history,
  retailGroupHistory,
  specifiedGoodsDecisionHistory,
} from '../fixtures/subsidy-history'

let wrapper
afterEach(() => {
  wrapper?.unmount()
  vi.restoreAllMocks()
  vi.unstubAllGlobals()
})

async function open(sample) {
  vi.spyOn(Date, 'now').mockReturnValue(Date.parse(sample.asOf))
  vi.stubGlobal(
    'fetch',
    vi
      .fn()
      .mockResolvedValueOnce(Response.json(directory))
      .mockResolvedValueOnce(Response.json(sample)),
  )
  wrapper = mount(AdminModelSubsidiesPage, { global: { stubs: { PolicySubsidyTimeline: true } } })
  await flushPromises()
  return wrapper.getComponent(PolicySubsidyTimeline)
}

it.each([
  [false, retailGroupHistory],
  [true, retailGroupHistory],
  [false, billionGroupHistory],
  [true, billionGroupHistory],
])('整组原行在一秒交叉逐件核对并只显示一次原单金额，计划=%s', async (planned, history) => {
  const sample = history('SPECIFIED')
  const [brown, others] = sample.tracks
  const tick = '2026-11-15T00:00:00'
  const next = '2026-11-15T00:00:01'
  const single = brown.policies[1]
  single.effectiveThrough = single.policyThrough = tick + '+08:00'
  const before = brown.segments[0]
  const during = { ...brown.segments[1], endAt: next + '+08:00' }
  const after = { ...before, startAt: next + '+08:00', endAt: '2026-11-20T00:00:00+08:00' }
  const whole = { ...others.segments[0], endAt: after.endAt }
  sample.asOf = planned ? '2026-11-13T00:00:00+08:00' : '2026-11-20T00:00:00+08:00'
  for (const [track, periods] of [
    [brown, [before, during, after]],
    [others, [whole]],
  ]) {
    track.segments = planned ? [] : periods
    track.plannedSegments = planned ? periods : []
  }
  const chart = await open(sample)
  const rows = chart.props('rows')
  const group = rows.find((row) => row.plan.cardType === 'COMMON')
  const individual = rows.find((row) => row.plan.cardType === 'SPECIFIED')
  expect(rows).toHaveLength(2)
  chart.vm.$emit('select-policy', group, tick)
  await nextTick()
  const panel = wrapper.get('[aria-label="所选补贴明细"]')
  const outcomes = panel.get('[aria-label="逐商品审核结果"]').findAll('li')
  expect(outcomes.map((outcome) => outcome.text())).toEqual(
    expect.arrayContaining([
      expect.stringMatching(/可可棕 #61.*采用 · ZC-000024.*未采用 · ZC-000023/),
      expect.stringMatching(/初雪白 #62.*奇遇喵 #63.*采用 · ZC-000023/),
    ]),
  )
  expect(panel.text()).toContain(planned ? '本段计划部分采用' : '该时点部分采用')
  expect(chart.props('cursorAt')).toBe(tick)
  expect(panel.find('.model-subsidy-detail-fields').exists()).toBe(false)
  expect(panel.findAll('.model-subsidy-source')).toHaveLength(2)
  expect(panel.findAll('.model-subsidy-source.inspected')).toHaveLength(1)
  expect(panel.get('.model-subsidy-source.inspected').text()).toContain('固定 0.1 元')
  expect(panel.text()).toMatch(/申报数量\s*0 台/)
  chart.vm.$emit('select-policy', individual, tick)
  await nextTick()
  expect(panel.get('.model-subsidy-source.inspected').text()).toContain('ZC-000024')
  expect(panel.find('[aria-label="逐商品审核结果"]').exists()).toBe(false)
  chart.vm.$emit('select-policy', group, next)
  await nextTick()
  expect(panel.find('[aria-label="逐商品审核结果"]').exists()).toBe(false)
  expect(panel.findAll('.model-subsidy-source')).toHaveLength(1)
  expect(panel.text()).not.toContain('ZC-000024')
})

const detailPanel = () => wrapper.get('[aria-label="所选补贴明细"]')
const policyCard = (code) =>
  detailPanel()
    .findAll('article')
    .find((card) => card.get('header strong').text() === code)
async function selectPolicy(chart, code, at = '2026-12-08T12:00:00') {
  const row = chart.props('rows').find((item) => item.plan.policyCode === code)
  chart.vm.$emit('select-policy', row, at)
  await nextTick()
}

it('右侧顶部显示已查询配置的全部目录商品，切换指定单和没有政策的时点也可核对', async () => {
  const sample = goodsDecisionHistory()
  sample.configurationGoods.push(
    { goodsId: '207', colorName: null, goodsName: '仅在目录中的商品' },
    { goodsId: '208', colorName: '极夜黑', goodsName: '极夜黑手机套装' },
  )
  sample.configurationGoodsCount = sample.configurationGoods.length
  const chart = await open(sample)
  const panel = detailPanel()
  const catalog = () => panel.get('[aria-label="整组配置商品"]')
  const initial = catalog().text()
  expect(panel.element.firstElementChild.contains(catalog().element)).toBe(true)
  expect(
    catalog()
      .findAll('li')
      .map((item) => item.text()),
  ).toEqual(['破风', '极夜黑手机', '仅在目录中的商品', '极夜黑手机套装'])
  for (const code of ['ZC-000004', 'ZC-000007']) {
    await selectPolicy(chart, code)
    expect(catalog().text()).toBe(initial)
  }
  chart.vm.$emit('cursor-change', '2026-12-20T12:00:00')
  await nextTick()
  expect(panel.find('article').exists()).toBe(false)
  expect(catalog().text()).toBe(initial)
})

it('两张整组单的补贴逐单列示，卡片不再重复申报范围', async () => {
  const chart = await open(goodsDecisionHistory(false))
  await selectPolicy(chart, 'ZC-000006')
  const panel = detailPanel()
  expect(panel.text()).not.toMatch(/补贴明细|审核已通过|Find X8|零售渠道|本段计划开始|本段计划结束/)
  expect(panel.text()).not.toMatch(/共同申报商品|原单申报|商品明细/)
  expect(policyCard('ZC-000006').text()).not.toContain('整组配置')
  expect(panel.findAll('article')).toHaveLength(2)
  expect(policyCard('ZC-000006').text()).toContain('政策价 × 10% · 上限 1000 元')
  expect(policyCard('ZC-000004').text()).toContain('地补实际 × 10% · 上限 200 元')
})

it('两单报整组、一单指定破风时，逐商品结果可核对，指定单同一行显示商品名和数量', async () => {
  const chart = await open(goodsDecisionHistory())
  await selectPolicy(chart, 'ZC-000004')
  const panel = detailPanel()
  expect(panel.get('[aria-label="逐商品审核结果"]').element.open).toBe(true)
  expect(panel.find('[aria-label="共同申报商品"]').exists()).toBe(false)
  const black = panel
    .findAll('[aria-label="逐商品审核结果"] li')
    .find((row) => row.text().includes('极夜黑'))
  expect(black.text()).toContain('ZC-000006、ZC-000004')
  expect(black.text()).not.toContain('ZC-000007')
  for (const code of ['ZC-000006', 'ZC-000004']) {
    expect(policyCard(code).text()).not.toMatch(
      /原单申报|商品明细|整组配置|计划采用|计划未采用|破风|极夜黑/,
    )
  }
  const single = policyCard('ZC-000007')
  const line = single.get('.model-subsidy-specified')
  expect(line.text()).toMatch(/指定商品.*破风.*京东申报数量\s*20 台/)
  expect(single.text()).not.toContain('#178')
  await selectPolicy(chart, 'ZC-000007')
  expect(panel.find('[aria-label="逐商品审核结果"]').exists()).toBe(false)
  expect(policyCard('ZC-000004').classes()).toContain('muted')
  expect(policyCard('ZC-000006').classes()).not.toContain('muted')
  await selectPolicy(chart, 'ZC-000004', '2026-12-12T00:00:01')
  expect(panel.findAll('article')).toHaveLength(1)
  expect(policyCard('ZC-000004').classes()).not.toContain('muted')
})

it('查看一个指定商品时按该件的结果给普通单分组', async () => {
  const sample = goodsDecisionHistory()
  const [wind, black] = sample.tracks.map((track) => track.plannedSegments[0])
  wind.adoptedAuditLogIds = ['106', '104']
  wind.excludedAuditLogIds = ['107']
  black.adoptedAuditLogIds = ['106']
  black.excludedAuditLogIds = ['104']
  const chart = await open(sample)
  await selectPolicy(chart, 'ZC-000007')
  expect(detailPanel().find('[aria-label="共同申报商品"]').exists()).toBe(false)
  for (const code of ['ZC-000006', 'ZC-000004']) {
    expect(policyCard(code).classes()).not.toContain('muted')
    expect(policyCard(code).text()).not.toMatch(/破风|极夜黑|整组配置/)
  }
  expect(policyCard('ZC-000007').classes()).toContain('muted')
})

it('同色商品的两个审核结果仍可核对，指定商品行只显示名称', async () => {
  const sample = goodsDecisionHistory()
  for (const plan of sample.tracks[1].policies) {
    plan.selections[0].products[0].colorName = '破风'
  }
  const black = sample.tracks[1].plannedSegments[0]
  black.adoptedAuditLogIds = ['104']
  black.excludedAuditLogIds = ['106']
  const chart = await open(sample)
  await selectPolicy(chart, 'ZC-000004')
  const results = detailPanel().get('[aria-label="逐商品审核结果"]').findAll('li')
  const adopted = results.map((item) => [item.get('strong').text(), item.get('span').text()])
  expect(adopted).toEqual(
    expect.arrayContaining([
      ['破风 #178', '计划采用 · ZC-000006'],
      ['破风 #185', '计划采用 · ZC-000004'],
    ]),
  )
  expect(policyCard('ZC-000007').get('.model-subsidy-specified').text()).toContain('破风')
  expect(policyCard('ZC-000007').text()).not.toContain('#178')
})

it('普通单缺少整组确认时仍列出原单补贴，省略商品范围', async () => {
  const sample = goodsDecisionHistory(false)
  for (const track of sample.tracks) {
    delete track.policies[1].selections[0].wholeConfigurationGoodsCount
  }
  const chart = await open(sample)
  await selectPolicy(chart, 'ZC-000006')
  expect(detailPanel().find('[aria-label="共同申报商品"]').exists()).toBe(false)
  expect(policyCard('ZC-000006').text()).toContain('上限 1000 元')
  expect(policyCard('ZC-000004').text()).toContain('上限 200 元')
  expect(policyCard('ZC-000004').text()).not.toMatch(/整组配置|已选商品|商品明细/)
})

it('两单指定同一件未命名商品时逐单显示数量，零台与未填写清晰可辨', async () => {
  const chart = await open({ ...history, tracks: [history.tracks[1]] })
  await selectPolicy(chart, 'ZC-000004', '2026-11-06T12:00:00')
  for (const [code, quantity] of [
    ['ZC-000004', '0 台'],
    ['ZC-000005', '未填写'],
  ]) {
    const line = policyCard(code).get('.model-subsidy-specified')
    expect(line.text()).toMatch(/指定商品.*名称未填写/)
    expect(line.text()).toContain('拼多多申报数量 ' + quantity)
    expect(line.text()).not.toContain('#52')
  }
})

it('同一单分别指定两件时，点任意一件都可逐件核对该平台的申报量、补贴和时点结果', async () => {
  const sample = specifiedGoodsDecisionHistory()
  const outside = structuredClone(sample.tracks[0])
  outside.platformCode = 'PDD'
  outside.goodsIds = ['371']
  outside.policies[0].selections[0].products = [{ goodsId: '371', colorName: '其他平台颜色' }]
  sample.tracks.push(outside)
  const chart = await open(sample)
  const rows = chart.props('rows')
  for (const [id, current, other, quantity, caption, decision] of [
    ['178', '破风', '极夜黑', '5 台', '固定 30 元', '计划采用'],
    ['185', '极夜黑', '破风', '20 台', '政策价 × 20% · 上限 1000 元', '计划未采用'],
  ]) {
    const row = rows.find((candidate) => candidate.plan.goods[0].id === id)
    chart.vm.$emit('select-policy', row, '2026-12-08T12:00:00')
    await nextTick()
    expect(detailPanel().get('article.inspected').text()).toContain(current)
    const siblings = detailPanel().get('[aria-label="同单其他指定商品"]')
    expect(siblings.findAll('li')).toHaveLength(1)
    const line = siblings.get('.model-subsidy-specified')
    expect(line.text()).toContain(other)
    expect(line.text()).toContain('京东申报数量 ' + quantity)
    expect(siblings.text()).not.toMatch(/#(?:178|185)|其他平台颜色/)
    for (const expected of ['ZC-000007', other, quantity, caption, decision]) {
      expect(siblings.text()).toContain(expected)
    }
    expect(siblings.text()).not.toContain(current)
  }
})
