// @vitest-environment jsdom
import { flushPromises, mount } from '@vue/test-utils'
import { afterEach, expect, it, vi } from 'vitest'
import AdminPoliciesPage from '../../src/views/admin/policies/AdminPoliciesPage.vue'
import { SUBSIDY_UPDATE_KEY } from '../../src/api/subsidy-timeline'
import { groupedPolicyDetail } from '../fixtures/admin-policy-history'
import { reviewRound } from '../fixtures/policy-review-round'

const at = '2026-12-02T13:14:15+08:00'
const policyPath = '/api/admin/policies/5'
const amendmentPath = policyPath + '/amendments'
let wrapper
afterEach(() => {
  wrapper?.unmount()
  document.body.innerHTML = ''
  vi.restoreAllMocks()
  vi.unstubAllGlobals()
})
const button = (root, label) => root.findAll('button').find((item) => item.text() === label)
const dialog = () => wrapper.get('.admin-policy-dialog')
const editor = () => wrapper.get('.policy-amendment-dialog')
const chooseTab = async (name) => {
  const tab = dialog()
    .findAll('[role="tab"]')
    .find((item) => item.text() === name)
  expect(tab, name).toBeDefined()
  await tab.trigger('click')
  await flushPromises()
}
const click = async (root, name) => {
  const action = button(root, name)
  expect(action, name).toBeDefined()
  await action.trigger('click')
  await flushPromises()
}

function record(id = '71') {
  return {
    id,
    submissionVersion: 2,
    actorName: '登记管理员' + id,
    changedAt: at,
    changes: [
      {
        field: 'priceBase',
        cardKey: 'common-0',
        planKey: 'ratio',
        before: 'RETAIL_PRICE',
        after: 'HAND_PRICE',
        platformCodes: ['ZHAOSHANG', 'KUAISHOU'],
        goodsNames: ['Reno17 Pro 12GB+256GB 可可棕'],
        goodsIds: ['100'],
      },
      {
        field: 'endTime',
        cardKey: null,
        planKey: null,
        before: '2026-12-12T12:00:00+08:00',
        after: '2026-12-20T18:19:20+08:00',
        platformCodes: [],
        goodsNames: [],
        goodsIds: [],
      },
    ],
    segments: [
      {
        key: 'retained',
        platformCode: 'ZHAOSHANG',
        scopeLabel: '商品 100 · 可可棕',
        from: at,
        through: at,
        rangeKind: 'RETAINED',
        beforePolicyCodes: ['ZC-000002'],
        afterPolicyCodes: ['ZC-000005'],
        candidates: [],
        selectedPolicyIds: ['5'],
        selectable: false,
        groups: [],
      },
    ],
  }
}
async function open({
  canAmend = true,
  status = 'APPROVED',
  records = [],
  pageError,
  detail = groupedPolicyDetail(),
} = {}) {
  Object.assign(detail.policy, {
    status,
    platforms: ['JD'],
    executionStatus: 'IN_PERIOD',
    reviewable: false,
  })
  detail.audit.auditStatus = status === 'PENDING' ? 'SUBMITTED' : status
  detail.amendmentPeriod = {
    startTime: '2026-11-18T09:15:57+08:00',
    endTime: '2026-12-12T12:00:00+08:00',
  }
  detail.canAmend = canAmend
  const signed = structuredClone(detail.snapshot)
  const fetch = vi.fn(async (path, options) => {
    if (path.startsWith('/api/admin/policies?')) {
      return Response.json({ items: [detail.policy], total: 1, counts: { [status]: 1 } })
    }
    if (path === policyPath) {
      return Response.json(detail)
    }
    if (path === '/api/policy-reviews/5?submissionVersion=2') {
      return Response.json({
        ...reviewRound(),
        ...detail.policy,
        reviewStage: null,
        allowedActions: [],
        snapshot: signed,
      })
    }
    if (path.startsWith('/api/policy-reviews/6?')) {
      return Response.json({
        ...reviewRound(),
        id: '6',
        policyCode: 'ZC-000006',
        status: 'APPROVED',
        allowedActions: [],
        reviewStage: null,
        snapshot: { ...signed, id: '6', policyCode: 'ZC-000006' },
      })
    }
    if (path.startsWith(policyPath + '/audit-logs?')) {
      return Response.json({ items: [detail.audit], total: 1 })
    }
    if (path === policyPath + '/audit-logs/902') {
      return Response.json({ log: detail.audit, snapshot: signed })
    }
    if (path.startsWith(amendmentPath + '?')) {
      if (pageError?.()) {
        return Response.json({ message: '记录暂时无法读取' }, { status: 503 })
      }
      const params = new URL(path, 'http://local').searchParams
      const page = Number(params.get('page'))
      return Response.json({
        items: records.slice((page - 1) * 10, page * 10),
        page,
        pageSize: 10,
        total: records.length,
      })
    }
    if (path === amendmentPath + '/preview') {
      return Response.json({ scopeToken: 'scope', asOf: at, segments: [] })
    }
    if (path === amendmentPath + '/confirm-range') {
      return Response.json({ confirmationToken: 'confirmation', asOf: at, segments: [] })
    }
    if (path === amendmentPath && options.method === 'POST') {
      const body = JSON.parse(options.body)
      for (const edit of body.subsidyEdits) {
        const card = detail.snapshot.form.goodsForm.cards.find(({ key }) => key === edit.cardKey)
        card.subsidyPlans.find(({ key }) => key === edit.planKey)[edit.field] = edit.value
      }
      if (body.endTime) {
        detail.amendmentPeriod.endTime = body.endTime
      }
      detail.policy.recordVersion++
      return new Response(null, { status: 204 })
    }
    throw new Error('未预期的请求 ' + path)
  })
  vi.stubGlobal('fetch', fetch)
  wrapper = mount(AdminPoliciesPage, {
    attachTo: document.body,
    global: { stubs: { teleport: true, ElSelect: true } },
  })
  await flushPromises()
  await wrapper.get('[aria-label="查看政策 ZC-000005"]').trigger('click')
  await flushPromises()
  return { detail, fetch }
}

it('管理员从当前执行内容保存补贴，刷新详情和台账一次；同轮审核记录仍回读签署的金额与时间', async () => {
  const storage = vi.spyOn(Storage.prototype, 'setItem')
  const { fetch } = await open()
  expect(dialog().text()).toContain('2026-11-18 09:15:57')
  expect(dialog().text()).toContain('整组配置')
  await click(dialog(), '修改已批政策')
  await editor().get('input[aria-label="固定补贴金额"]').setValue('68.90')
  fetch.mockClear()
  window.dispatchEvent(new Event('focus'))
  expect(fetch).not.toHaveBeenCalled()
  await click(editor(), '保存修改')
  expect(wrapper.find('.policy-amendment-dialog').exists()).toBe(false)
  const posts = fetch.mock.calls.filter(([, options]) => options.method === 'POST')
  expect(posts).toHaveLength(1)
  expect(posts[0][0]).toBe(amendmentPath)
  expect(posts[0][1].headers['Idempotency-Key']).toMatch(/^[\da-f-]{36}$/)
  expect(JSON.parse(posts[0][1].body)).toEqual({
    recordVersion: 4,
    submissionVersion: 2,
    subsidyEdits: [{ cardKey: 'common-0', planKey: 'fixed', field: 'fixedAmount', value: '68.90' }],
  })
  expect(storage.mock.calls.filter(([key]) => key === SUBSIDY_UPDATE_KEY)).toHaveLength(1)
  expect(fetch.mock.calls.filter(([path]) => path === policyPath)).toHaveLength(1)
  expect(fetch.mock.calls.filter(([path]) => path.startsWith('/api/admin/policies?'))).toHaveLength(
    1,
  )
  expect(dialog().text()).toContain('68.90 元')
  expect(dialog().text()).toContain('整组配置')
  await chooseTab('审核记录')
  await dialog().get('[aria-label="查看第 2 轮内容"]').trigger('click')
  await flushPromises()
  expect(dialog().text()).toContain('50.00 元')
  expect(dialog().text()).toContain('2026-11-16 00:00:00')
  expect(dialog().text()).not.toContain('68.90 元')
  expect(button(dialog(), '修改已批政策')).toBeUndefined()
})

it('真实请求依次预览、确认完整范围、带两份凭据覆盖，只有写入成功才通知时间轴', async () => {
  const storage = vi.spyOn(Storage.prototype, 'setItem')
  const { fetch } = await open()
  await click(dialog(), '修改已批政策')
  await editor().get('input[aria-label="截止时间"]').setValue('2026-12-13T23:59:59')
  await click(editor(), '核对叠加范围')
  await click(editor(), '确认叠加范围')
  expect(storage).not.toHaveBeenCalled()
  await click(editor(), '确认覆盖并保存')
  const posts = fetch.mock.calls.filter(([, options]) => options.method === 'POST')
  expect(posts.map(([path]) => path)).toEqual([
    amendmentPath + '/preview',
    amendmentPath + '/confirm-range',
    amendmentPath,
  ])
  expect(JSON.parse(posts[2][1].body)).toEqual({
    recordVersion: 4,
    submissionVersion: 2,
    subsidyEdits: [],
    endTime: '2026-12-13T23:59:59+08:00',
    scopeToken: 'scope',
    selections: [],
    confirmationToken: 'confirmation',
  })
  expect(dialog().text()).toContain('2026-12-13 23:59:59')
})

it('采购可查当前执行条款和签署原文，详情不提供管理员修改入口或读取逐笔记录', async () => {
  const { fetch } = await open({ canAmend: false })
  expect(
    dialog()
      .findAll('[role=tab]')
      .map((tab) => tab.text()),
  ).toEqual(['当前执行内容', '时间调整记录', '撤销记录', '审核记录'])
  expect(button(dialog(), '修改已批政策')).toBeUndefined()
  expect(dialog().text()).toContain('2026-11-18 09:15:57')
  await chooseTab('审核记录')
  await dialog().get('[aria-label="查看第 2 轮内容"]').trigger('click')
  await flushPromises()
  expect(dialog().text()).toContain('2026-11-16 00:00:00')
  expect(fetch.mock.calls.some(([path]) => path.startsWith(amendmentPath))).toBe(false)
})

it('管理员在修改记录页刷新后保留页签，失去管理员资格后回到当前执行内容', async () => {
  const { detail, fetch } = await open({ records: [record()] })
  await chooseTab('修改记录')
  window.dispatchEvent(new Event('focus'))
  await flushPromises()
  expect(dialog().get('#tab-amendments').attributes('aria-selected')).toBe('true')
  expect(dialog().text()).toContain('登记管理员71')
  fetch.mockClear()
  detail.canAmend = false
  window.dispatchEvent(new Event('focus'))
  await flushPromises()
  expect(dialog().find('#tab-amendments').exists()).toBe(false)
  expect(dialog().get('#tab-current').attributes('aria-selected')).toBe('true')
  expect(dialog().text()).not.toContain('登记管理员71')
  expect(fetch.mock.calls.some(([path]) => path.startsWith(amendmentPath))).toBe(false)
})

it('管理员可查看本轮修改人、字段差异和当时的名单，并可翻页与重试', async () => {
  let fail = true
  const { fetch } = await open({
    records: Array.from({ length: 11 }, (_, index) => record(String(71 + index))),
    pageError: () => fail,
  })
  await chooseTab('修改记录')
  expect(dialog().text()).toContain('记录暂时无法读取')
  fail = false
  await click(dialog(), '重试读取修改记录')
  const history = () => dialog().get('[aria-label="已批政策修改记录"]')
  for (const value of [
    '登记管理员71',
    '2026-12-02 13:14:15',
    'Reno17 Pro 12GB+256GB 可可棕',
    '招行',
    '快手',
    '计算基数',
    '零售价',
    '到手价',
    '2026-12-20 18:19:20',
    'ZC-000002',
    'ZC-000005',
  ]) {
    expect(history().text()).toContain(value)
  }
  expect(history().find('input[type="checkbox"]').exists()).toBe(false)
  await history().get('.btn-next').trigger('click')
  await flushPromises()
  expect(history().text()).toContain('登记管理员81')
  expect(history().text()).not.toContain('登记管理员71')
  expect(fetch.mock.calls.map(([path]) => path)).toContain(
    amendmentPath + '?submissionVersion=2&page=2&pageSize=10',
  )
})

it('修改记录优先列出本轮完整配置，展开可核对颜色和商品编号，部分命中的配置逐件列出', async () => {
  const detail = groupedPolicyDetail()
  const [card, other] = detail.snapshot.form.goodsForm.cards
  // 一张普通卡包含两组配置，第二组与第一组有同名颜色。
  card.targets.push(...other.targets)
  detail.snapshot.form.goodsForm.cards = [card]
  const entry = record()
  const change = entry.changes[0]
  const names = new Map(detail.snapshot.goods.map((item) => [item.goodsId, item.goodsName]))
  change.goodsIds = ['103', '102', '100', '101']
  change.goodsNames = change.goodsIds.map((id) => names.get(id))
  entry.changes.push({
    ...change,
    field: 'maxSubsidyAmount',
    before: '100',
    after: '200',
    goodsIds: ['100', '103'],
    goodsNames: [names.get('100'), names.get('103')],
  })
  await open({ detail, records: [entry] })
  await chooseTab('修改记录')
  const fields = dialog().findAll('.record-change')
  const groups = fields[0].findAll('details')
  expect(groups.map((group) => group.get('summary').text())).toEqual([
    expect.stringMatching(/Reno17 Pro\s+12GB\+256GB.*整组配置.*3 件商品/),
    expect.stringMatching(/Reno17\s+12GB\+512GB.*整组配置.*1 件商品/),
  ])
  expect(groups.every((group) => !group.element.open)).toBe(true)
  expect(groups[0].get('summary').text()).not.toContain('可可棕')
  await groups[0].get('summary').trigger('click')
  expect(groups[0].element.open).toBe(true)
  expect(groups[0].findAll('li').map((row) => row.text())).toEqual([
    expect.stringMatching(/可可棕.*100/),
    expect.stringMatching(/初雪白.*101/),
    expect.stringMatching(/奇遇喵.*102/),
  ])
  expect(fields[0].text()).not.toContain('适用商品')
  expect(fields[1].text()).not.toContain('适用配置')
  expect(fields[2].findAll('dt').map((label) => label.text())).toEqual([
    '修改前',
    '修改后',
    '适用平台',
    '适用配置',
    '适用商品',
  ])
  expect(fields[2].findAll('summary')).toHaveLength(1)
  expect(fields[2].get('summary').text()).toContain('Reno17 12GB+512GB')
  expect(fields[2].text()).toContain(names.get('100'))
  expect(fields[2].text()).not.toContain('初雪白')
})

it.each(['指定商品', '缺少整组标记'])(
  '修改记录遇到%s时保留逐件商品，不标为整组',
  async (scenario) => {
    const detail = groupedPolicyDetail()
    const card = detail.snapshot.form.goodsForm.cards[0]
    if (scenario === '指定商品') {
      card.cardType = 'SPECIFIED'
      card.targets = [card.targets[0]]
    } else {
      delete detail.snapshot.wholeConfigurationSelection
    }
    const entry = record()
    const change = entry.changes[0]
    change.goodsIds = card.targets.map(({ goodsId }) => goodsId)
    change.goodsNames = change.goodsIds.map((id) => '留存商品 ' + id)
    await open({ detail, records: [entry] })
    await chooseTab('修改记录')
    const field = dialog().get('.record-change')
    expect(field.find('details').exists()).toBe(false)
    expect(field.text()).not.toContain('整组配置')
    for (const name of change.goodsNames) {
      expect(field.text()).toContain(name)
    }
  },
)

it('待审单和历史采购链接都不提供编辑或修改记录入口，切换目标会丢弃上一张弹窗', async () => {
  await open({ status: 'PENDING', canAmend: false })
  expect(button(dialog(), '修改已批政策')).toBeUndefined()
  expect(
    dialog()
      .findAll('[role=tab]')
      .some((tab) => tab.text() === '修改记录'),
  ).toBe(false)
  wrapper.unmount()
  await open()
  await click(dialog(), '修改已批政策')
  await editor().get('input[aria-label="补贴比例"]').setValue('87.65')
  await wrapper.setProps({ linkedReview: { id: '6', round: '2' } })
  await flushPromises()
  expect(wrapper.find('.policy-amendment-dialog').exists()).toBe(false)
  expect(button(dialog(), '修改已批政策')).toBeUndefined()
  expect(dialog().text()).toContain('ZC-000006')
  expect(
    dialog()
      .findAll('[role=tab]')
      .some((tab) => tab.text() === '修改记录'),
  ).toBe(false)
})
