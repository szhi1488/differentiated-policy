// @vitest-environment jsdom
import { flushPromises, mount } from '@vue/test-utils'
import { afterEach, expect, it, vi } from 'vitest'
import AdminPoliciesPage from '../../src/views/admin/policies/AdminPoliciesPage.vue'
import { auditLogs, currentDetail, historySnapshot } from '../fixtures/admin-policy-history'
import { reviewRound } from '../fixtures/policy-review-round'

let wrapper
afterEach(() => {
  wrapper?.unmount()
  vi.unstubAllGlobals()
})

function stackChanges() {
  const [change] = reviewRound().changes
  const [original, application] = change.after
  const secondOriginal = { ...original, policyId: '7', policyCode: 'ZC-000007' }
  const unselected = { ...original, policyId: '8', policyCode: 'ZC-000008' }
  const candidates = [original, application, secondOriginal, unselected]
  return [
    { ...change, candidates, through: '2026-11-17T09:59:59+08:00' },
    {
      ...change,
      kind: 'UNCHANGED',
      candidates,
      from: '2026-11-17T10:00:00+08:00',
      through: '2026-11-17T11:00:00+08:00',
      before: [original, secondOriginal],
      after: [original, secondOriginal],
    },
    { ...change, candidates, from: '2026-11-17T11:00:01+08:00', after: [application] },
  ]
}

async function open({ status = 'APPROVED', admin = true, changes = stackChanges() } = {}) {
  const detail = currentDetail()
  Object.assign(detail.policy, { status, platforms: ['JD'], reviewable: false })
  detail.canAmend = admin && status === 'APPROVED'
  detail.audit = { ...detail.audit, auditStatus: status === 'PENDING' ? 'SUBMITTED' : status }
  detail.snapshot.form.goodsForm.cards[0].subsidyPlans[0].fixedAmount = '86.00'
  const round = {
    ...reviewRound(),
    changes,
    status,
    requiresProductReview: false,
    allowedActions: [],
  }
  vi.stubGlobal('fetch', async (path) => {
    if (path.startsWith('/api/admin/policies?')) {
      return Response.json({ items: [detail.policy], total: 1, counts: { [status]: 1 } })
    }
    if (path === '/api/admin/policies/5') {
      return Response.json(detail)
    }
    if (path === '/api/policy-reviews/5?submissionVersion=2') {
      return Response.json(round)
    }
    if (path === '/api/policy-reviews/5?submissionVersion=1') {
      return Response.json({ ...round, status: 'REJECTED', submissionVersion: 1 })
    }
    if (path.startsWith('/api/admin/policies/5/audit-logs?')) {
      return Response.json({ items: [detail.audit, auditLogs[1]], total: 2 })
    }
    if (path === '/api/admin/policies/5/audit-logs/901') {
      return Response.json({ log: auditLogs[1], snapshot: historySnapshot(1) })
    }
    if (path === '/api/admin/policies/5/audit-logs/902') {
      return Response.json({ log: detail.audit, snapshot: historySnapshot(2) })
    }
    throw new Error('未预期的请求 ' + path)
  })
  wrapper = mount(AdminPoliciesPage, { global: { stubs: { teleport: true, ElSelect: true } } })
  await flushPromises()
  await wrapper.get('[aria-label="查看政策 ZC-000005"]').trigger('click')
  await flushPromises()
}

const records = '[aria-label="本轮获批叠加记录"]'

it('采购直审获批后按商品和含截止秒的时段列出参与单，沿用两张旧单也能回查', async () => {
  await open()
  const section = wrapper.get(records)
  const segments = section.findAll('.el-collapse-item__header')
  expect(segments).toHaveLength(2)
  expect(segments[0].text()).toContain('京东')
  expect(segments[0].text()).toContain('初雪白')
  expect(segments[0].text()).toContain('2026-11-17 09:59:59')
  expect(segments[0].text()).toMatch(/ZC-000004.*ZC-000005/)
  expect(segments[1].text()).toMatch(/ZC-000004.*ZC-000007/)
  await segments[1].trigger('click')
  expect(section.text()).toContain('本次申请未在本段采用')
  await segments[0].trigger('click')
  expect(section.text()).toContain('第 3 轮')
  expect(section.text()).toContain('商品 ID 100')
  expect(section.text()).toContain('20.00')
  expect(section.text()).not.toContain('86.00')
  expect(section.text()).not.toContain('ZC-000008')
  expect(section.text()).not.toContain('2026-11-17 11:00:01')
  expect(section.text()).not.toContain('拟执行')
})

it('回看审核记录时只在获批轮次显示该轮的叠加', async () => {
  await open()
  await wrapper.get('#tab-history').trigger('click')
  await flushPromises()
  await wrapper.get('[aria-label="查看第 1 轮内容"]').trigger('click')
  await flushPromises()
  expect(wrapper.find(records).exists()).toBe(false)
  await wrapper
    .findAll('button')
    .find((item) => item.text() === '返回审核记录')
    .trigger('click')
  await wrapper.get('[aria-label="查看第 2 轮内容"]').trigger('click')
  await flushPromises()
  expect(wrapper.get(records).text()).toContain('ZC-000007')
})

it.each(['PENDING', 'REJECTED', 'WITHDRAWN'])('%s 轮次不展示获批叠加', async (status) => {
  await open({ status })
  expect(wrapper.find(records).exists()).toBe(false)
})

it('仅具采购资格的账号不显示管理员详情中的叠加记录', async () => {
  await open({ admin: false })
  expect(wrapper.find(records).exists()).toBe(false)
})

it.each([
  ['本轮只选一张', stackChanges().slice(-1)],
  ['已有多单执行但本轮未参与选单', [{ ...stackChanges()[1], candidates: [] }]],
  ['没有交叉时段', []],
])('获批后%s时显示空记录', async (_label, changes) => {
  await open({ changes })
  expect(wrapper.get(records).text()).toContain('本轮无获批叠加')
})
