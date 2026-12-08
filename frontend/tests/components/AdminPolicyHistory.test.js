// @vitest-environment jsdom
import { readFileSync } from 'node:fs'
import { flushPromises, mount } from '@vue/test-utils'
import { afterEach, expect, it, vi } from 'vitest'
import { ElDatePicker, ElSelect } from 'element-plus'
import AdminPoliciesPage from '../../src/views/admin/policies/AdminPoliciesPage.vue'
import AdminPolicyHistory from '../../src/views/admin/policies/AdminPolicyHistory.vue'
import { auditLogs, currentDetail, historySnapshot } from '../fixtures/admin-policy-history'
import { reviewRound } from '../fixtures/policy-review-round'

let wrapper
afterEach(() => {
  wrapper?.unmount()
  document.body.innerHTML = ''
  vi.unstubAllGlobals()
})
const button = (root, label) => root.findAll('button').find((node) => node.text() === label)

it('台账可直接按关键词、平台和提交日期查询，重置后清空条件', async () => {
  const detail = currentDetail()
  const policy = {
    ...detail.policy,
    platforms: ['YUN_UNICOM'],
    perspective: 'RETAIL',
    sceneTypes: [],
  }
  const fetch = vi.fn(async () => Response.json({ items: [policy], total: 1, counts: {} }))
  vi.stubGlobal('fetch', fetch)
  wrapper = mount(AdminPoliciesPage, { attachTo: document.body })
  await flushPromises()
  expect(wrapper.get('[data-label="核销 / 场景"] small').text()).toBe('无')
  expect(wrapper.get('[data-label="渠道 / 平台"]').text()).toContain('云联通')
  const form = wrapper.get('form[aria-label="筛选政策"]')
  expect(form.get('input[placeholder="开始日期"]').isVisible()).toBe(true)
  expect(form.get('input[placeholder="结束日期"]').isVisible()).toBe(true)
  expect(form.findAllComponents(ElSelect).map((select) => select.props('ariaLabel'))).toEqual([
    '平台',
  ])
  expect(form.find('input[aria-label="提交人"]').exists()).toBe(false)
  expect(button(form, '高级筛选')).toBeUndefined()

  await form.get('input[aria-label="政策关键词"]').setValue('  ZC-000005  ')
  form.getComponent(ElSelect).vm.$emit('update:modelValue', 'YUN_UNICOM')
  const dates = form.getComponent(ElDatePicker)
  dates.vm.$emit('update:modelValue', ['2026-12-01', '2026-12-03'])
  await form.trigger('submit')
  await flushPromises()
  const lastParams = () =>
    Object.fromEntries(new URL(fetch.mock.lastCall[0], 'http://local').searchParams)
  expect(lastParams()).toEqual({
    keyword: 'ZC-000005',
    platformCode: 'YUN_UNICOM',
    submittedFrom: '2026-12-01',
    submittedTo: '2026-12-03',
    page: '1',
    pageSize: '10',
  })
  await button(form, '重置').trigger('click')
  await flushPromises()
  expect(dates.props('modelValue')).toBeNull()
  expect(lastParams()).toEqual({ page: '1', pageSize: '10' })
})

it('兼岗采购从列表打开自己的已结办轮次，可同时持有其他岗位的更新轮次', async () => {
  const detail = currentDetail()
  Object.assign(detail.policy, { status: 'REJECTED', recordVersion: null, reviewable: false })
  detail.audit = { ...detail.audit, auditStatus: 'REJECTED' }
  const round = {
    ...reviewRound(),
    currentSubmissionVersion: 3,
    recordVersion: null,
    status: 'REJECTED',
    reviewStage: null,
    rejectedAtStage: 'PURCHASE_REVIEW',
    allowedActions: [],
  }
  vi.stubGlobal('fetch', async (path) => {
    if (path === '/api/admin/policies/5') {
      return Response.json(detail)
    }
    if (path === '/api/policy-reviews/5?submissionVersion=2') {
      return Response.json(round)
    }
    return Response.json({ items: [{ ...detail.policy, platforms: ['JD'] }], total: 1, counts: {} })
  })
  wrapper = mount(AdminPoliciesPage, {
    global: { stubs: { teleport: true, ElSelect: true } },
  })
  await flushPromises()
  await wrapper.get('[aria-label="查看政策 ZC-000005"]').trigger('click')
  await flushPromises()
  expect(wrapper.get('[aria-label="本轮审核进度"]').text()).toContain('已驳回')
  expect(button(wrapper, '通过')).toBeUndefined()
})

it('同单的延期和撤销各归对应页签，切换申请后各自显示空记录', async () => {
  const detail = currentDetail()
  const initialEnd = detail.snapshot.form.endTime
  const newEnd = '2027-01-16T00:00:00+08:00'
  detail.policy.status = 'APPROVED'
  detail.canAmend = true
  detail.audit = { ...detail.audit, auditStatus: 'APPROVED' }
  detail.snapshot.form.startTime = '2026-12-01T08:00:00+08:00'
  detail.executionClosure = {
    id: '21',
    action: 'CANCEL',
    previousEnd: newEnd,
    effectiveAt: detail.snapshot.form.startTime,
    handledAt: '2026-11-28T12:00:00+08:00',
    actorName: '王云',
    reason: '开场前品牌取消活动',
    sourcePolicyCode: 'ZC-000042',
    attachmentInfo: [{ id: 'closure-proof', originalName: '品牌通知.pdf' }],
  }
  detail.timeHistory = {
    initialEnd,
    currentEnd: newEnd,
    changes: [
      {
        id: '17',
        direction: 'EXTEND',
        previousEnd: initialEnd,
        requestedEnd: newEnd,
        actualEnd: newEnd,
        reason: '平台活动延续',
        actorName: '胡源',
        changedAt: '2026-11-25T13:35:07+08:00',
        effectiveAt: '2026-12-16T00:00:01+08:00',
        sourcePolicyCode: 'ZC-000030',
        attachmentInfo: [{ id: 'proof', originalName: '档期证明.pdf' }],
      },
    ],
  }
  detail.snapshot.consent = {
    endAdjustments: [
      { target: { policyId: '28', previousEnd: initialEnd }, endTime: newEnd, reason: '随单申请' },
    ],
  }
  const other = currentDetail()
  Object.assign(other.policy, { id: '6', policyCode: 'ZC-000006' })
  Object.assign(other.snapshot, { id: '6', policyCode: 'ZC-000006' })
  const fetch = vi.fn(async (path) => {
    if (path === '/api/admin/policies/5') {
      return Response.json(detail)
    }
    if (path === '/api/admin/policies/6') {
      return Response.json(other)
    }
    if (path.startsWith('/api/policy-reviews/')) {
      const id = path.includes('/6?') ? '6' : '5'
      return Response.json({ ...reviewRound(), id })
    }
    return Response.json({
      items: [detail, other].map(({ policy }) => ({ ...policy, platforms: ['JD'] })),
      total: 2,
      counts: {},
    })
  })
  vi.stubGlobal('fetch', fetch)
  wrapper = mount(AdminPoliciesPage, {
    attachTo: document.body,
    global: { stubs: { teleport: true, ElSelect: true } },
  })
  await flushPromises()
  await wrapper.get('[aria-label="查看政策 ZC-000005"]').trigger('click')
  await flushPromises()
  const tabs = () => wrapper.get('[aria-label="政策详情内容"]').findAll('[role=tab]')
  expect(tabs().map((tab) => tab.text())).toEqual([
    '当前执行内容',
    '时间调整记录',
    '撤销记录',
    '修改记录',
    '审核记录',
  ])
  expect(tabs()[0].attributes('aria-selected')).toBe('true')
  expect(wrapper.text()).toContain('执行状态已撤销')
  expect(wrapper.text()).not.toContain('当前截止')
  expect(wrapper.text()).toContain('申请开始时间2026-12-01 08:00:00')
  expect(wrapper.text()).toContain('首次获批截止2026-12-16 00:00:00')
  expect(wrapper.text()).toContain('随单申请')
  expect(wrapper.text()).not.toContain('平台活动延续')

  await tabs()[1].trigger('click')
  await flushPromises()
  const pane = wrapper.get('[role=tabpanel][aria-labelledby=tab-timeHistory]')
  expect(tabs()[1].attributes('aria-selected')).toBe('true')
  expect(pane.text()).toContain('延期')
  const row = pane.get('table tbody tr')
  const cells = row.findAll('td')
  expect(cells[1].get('time').text()).toBe('2026-12-16 00:00:00')
  expect(cells[2].get('time').text()).toBe('2027-01-16 00:00:00')
  expect(pane.text()).toContain('平台活动延续')
  expect(pane.text()).toContain('胡源')
  expect(pane.text()).toContain('来源单号ZC-000030')
  expect(pane.getComponent({ name: 'AttachmentDownload' }).props('url')).toBe(
    '/api/policy-reviews/5/time-changes/17/attachments/proof/content?submissionVersion=2',
  )
  expect(wrapper.text()).not.toContain('随单申请')
  expect(wrapper.text()).not.toContain('开场前品牌取消活动')
  expect(fetch.mock.calls.some(([path]) => path.includes('audit-logs'))).toBe(false)
  await tabs()[2].trigger('click')
  const closed = wrapper.get('[aria-label="撤销记录"]')
  const fields = closed.get('dl[aria-label="办理信息"]')
  expect(fields.text()).toContain('办理时间2026-11-28 12:00:00')
  expect(fields.text()).toContain('撤销追溯起点2026-12-01 08:00:00')
  expect(closed.get('header').text()).toContain('历史补贴查询已排除本轮')
  expect(closed.text()).toContain('王云')
  expect(closed.text()).toContain('开场前品牌取消活动')
  expect(closed.text()).toContain('ZC-000042')
  expect(closed.getComponent({ name: 'AttachmentDownload' }).props('url')).toBe(
    '/api/policy-reviews/5/execution-closures/21/attachments/closure-proof/content?submissionVersion=2',
  )
  expect(wrapper.text()).not.toContain('平台活动延续')
  expect(closed.text()).not.toContain('停止执行首秒')
  await tabs()[0].trigger('click')
  expect(wrapper.text()).toContain('随单申请')
  expect(wrapper.text()).not.toContain('平台活动延续')
  await tabs()[1].trigger('click')
  await wrapper.get('[role=dialog] .el-dialog__headerbtn').trigger('click')
  await flushPromises()
  await wrapper.get('[aria-label="查看政策 ZC-000006"]').trigger('click')
  await flushPromises()
  expect(tabs()[0].attributes('aria-selected')).toBe('true')
  await tabs()[1].trigger('click')
  expect(wrapper.text()).toContain('暂无时间调整记录')
  expect(wrapper.text()).not.toContain('平台活动延续')
  await tabs()[2].trigger('click')
  expect(tabs()[2].text()).toBe('撤销记录')
  expect(wrapper.text()).toContain('暂无撤销记录')
  expect(wrapper.text()).not.toContain('开场前品牌取消活动')
})

it('审核窗口可查看原轮次快照及附件，历史隐藏写入与覆盖入口，返回当前申请继续审核', async () => {
  const style = document.createElement('style')
  style.textContent = readFileSync(
    import.meta.dirname + '/../../src/views/admin/policies/admin-policies.css',
    'utf8',
  )
  document.body.append(style)
  const detail = currentDetail()
  let latestAudit = auditLogs[0]
  const fetch = vi.fn(async (path) => {
    if (path === '/api/admin/policies/5/audit-logs/901') {
      return Response.json({ log: auditLogs[1], snapshot: historySnapshot(1) })
    }
    if (path === '/api/admin/policies/5/audit-logs/902') {
      return Response.json({ log: latestAudit, snapshot: historySnapshot(2) })
    }
    if (path.startsWith('/api/admin/policies/5/audit-logs?')) {
      return Response.json({ items: auditLogs, total: 2 })
    }
    if (path === '/api/admin/policies/5') {
      return Response.json(detail)
    }
    if (path === '/api/policy-reviews/5?submissionVersion=2') {
      return Response.json({ ...reviewRound(), reviewStage: 'PURCHASE_REVIEW' })
    }
    if (path === '/api/policy-reviews/5?submissionVersion=1') {
      return Response.json({
        ...reviewRound(),
        submissionVersion: 1,
        status: 'REJECTED',
        reviewStage: null,
        allowedActions: [],
      })
    }
    return Response.json({
      items: [
        { ...detail.policy, perspective: 'RETAIL', platforms: ['JD'], applicant: '测试申请人' },
      ],
      total: 1,
      counts: { PENDING: 1 },
    })
  })
  vi.stubGlobal('fetch', fetch)
  wrapper = mount(AdminPoliciesPage, {
    attachTo: document.body,
    global: { stubs: { teleport: true, ElSelect: true } },
  })
  await flushPromises()
  await wrapper.get('[aria-label="审核政策 ZC-000005"]').trigger('click')
  await flushPromises()
  expect(wrapper.text()).toContain('第二轮最新备注')
  expect(wrapper.text()).toContain('是否为内容场是')
  expect(wrapper.text()).toContain('国补、地补')
  expect(fetch.mock.calls.some(([path]) => path.includes('audit-logs'))).toBe(false)
  await wrapper.get('#tab-history').trigger('click')
  await flushPromises()
  expect(wrapper.text()).toContain('请核对第一轮补贴')
  expect(wrapper.get('.admin-policy-history').text()).toContain('待审核')
  expect(wrapper.get('.admin-policy-history').text()).not.toContain('SUBMITTED')
  expect(wrapper.get('.admin-policy-history').text()).not.toContain('未填写审核意见')
  expect(button(wrapper, '通过')).toBeUndefined()
  await wrapper.get('[aria-label="查看第 1 轮内容"]').trigger('click')
  await flushPromises()
  const history = wrapper.get('.admin-policy-history')
  expect(history.find('[role=tablist]').exists()).toBe(false)
  expect(wrapper.get('#tab-history').isVisible()).toBe(false)
  expect(history.text()).toContain('第一轮原始备注')
  expect(history.text()).toContain('是否为内容场否')
  expect(history.text()).toContain('自补')
  expect(history.text()).not.toContain('国补、地补')
  expect(history.text()).toContain('历史机型名称')
  expect(history.text()).toContain('0.10 元')
  expect(history.text()).toContain('历史审核员')
  expect(history.text()).toContain('2026-11-15 14:00:00')
  expect(history.text()).not.toContain('第二轮最新备注')
  expect(history.find('.admin-policy-coverage').exists()).toBe(false)
  expect(history.findComponent({ name: 'AttachmentDownload' }).props('url')).toBe(
    '/api/admin/policies/5/audit-logs/901/attachments/file-1/content',
  )
  await button(wrapper, '返回审核记录').trigger('click')
  await flushPromises()
  expect(wrapper.get('#tab-history').isVisible()).toBe(true)
  expect(wrapper.get('#tab-history').attributes('aria-selected')).toBe('true')
  expect(wrapper.find('[aria-label="查看第 2 轮内容"]').exists()).toBe(true)
  await wrapper.get('[aria-label="查看第 2 轮内容"]').trigger('click')
  await flushPromises()
  expect(wrapper.get('.admin-policy-history-summary').text()).toContain('审核结果：待审核')
  expect(wrapper.find('.admin-policy-audit').exists()).toBe(false)
  latestAudit = {
    ...auditLogs[0],
    auditStatus: 'APPROVED',
    auditorName: '通过审核员',
    auditTime: '2026-11-16T12:00:00+08:00',
  }
  await button(wrapper, '返回审核记录').trigger('click')
  await wrapper.get('[aria-label="查看第 2 轮内容"]').trigger('click')
  await flushPromises()
  const approved = wrapper.get('.admin-policy-audit')
  expect(approved.text()).toContain('通过审核员')
  expect(approved.text()).toContain('2026-11-16 12:00:00')
  expect(approved.text()).not.toContain('审核意见')
  await button(wrapper, '返回审核记录').trigger('click')
  await wrapper.get('#tab-current').trigger('click')
  await flushPromises()
  expect(wrapper.text()).toContain('第二轮最新备注')
  expect(wrapper.text()).toContain('国补、地补')
  expect(button(wrapper, '通过')).toBeDefined()
  expect(fetch.mock.calls.every(([, options]) => !options.method || options.method === 'GET')).toBe(
    true,
  )
})

it('记录和快照读取失败分别显示实际错误并可重试，空历史不生成演示记录', async () => {
  let failList = true,
    failSnapshot = true,
    failRound = true
  vi.stubGlobal(
    'fetch',
    vi.fn(async (path) => {
      if (path === '/api/policy-reviews/5?submissionVersion=1') {
        if (failRound) {
          return Response.json({ message: '第一轮成员暂不可用' }, { status: 503 })
        }
        return Response.json({
          ...reviewRound(),
          submissionVersion: 1,
          status: 'REJECTED',
          reviewStage: null,
          allowedActions: [],
        })
      }
      if (path.endsWith('/901')) {
        if (failSnapshot) {
          return Response.json({ message: '本轮快照暂不可用' }, { status: 503 })
        }
        return Response.json({
          log: { ...auditLogs[1], auditComment: null },
          snapshot: historySnapshot(1),
        })
      }
      if (failList) {
        return Response.json({ message: '历史记录暂不可用' }, { status: 503 })
      }
      return Response.json({ items: auditLogs, total: 2 })
    }),
  )
  wrapper = mount(AdminPolicyHistory, { props: { policyId: '5' } })
  await flushPromises()
  expect(wrapper.text()).toContain('历史记录暂不可用')
  failList = false
  await button(wrapper, '重试读取审核记录').trigger('click')
  await flushPromises()
  await wrapper.get('[aria-label="查看第 1 轮内容"]').trigger('click')
  await flushPromises()
  expect(wrapper.text()).toContain('本轮快照暂不可用')
  expect(wrapper.findComponent({ name: 'AdminPolicyDetail' }).exists()).toBe(false)
  failSnapshot = false
  await button(wrapper, '重试读取本轮内容').trigger('click')
  await flushPromises()
  expect(wrapper.text()).toContain('未填写审核意见')
  expect(wrapper.text()).toContain('历史机型名称')
  expect(wrapper.text()).toContain('第一轮成员暂不可用')
  expect(wrapper.find('[aria-label="本轮审核进度"]').exists()).toBe(false)
  failRound = false
  await button(wrapper, '重新读取本轮审核信息').trigger('click')
  await flushPromises()
  expect(wrapper.find('[aria-label="本轮审核进度"]').exists()).toBe(true)
  expect(fetch.mock.calls.filter(([path]) => path.endsWith('/901'))).toHaveLength(2)
  await button(wrapper, '返回审核记录').trigger('click')
  vi.mocked(fetch).mockResolvedValue(Response.json({ items: [], total: 0 }))
  await wrapper.setProps({ policyId: '6' })
  await flushPromises()
  expect(wrapper.text()).toContain('暂无审核记录')
  expect(wrapper.find('[aria-label="查看第 1 轮内容"]').exists()).toBe(false)
})

it('查看历轮提交原文时不再生成页签，返回政策详情后可查终止记录及证明', async () => {
  const approved = { ...auditLogs[0], auditStatus: 'APPROVED', auditComment: null }
  const closure = {
    id: '47',
    action: 'TERMINATE',
    previousEnd: '2026-12-16T00:00:00+08:00',
    effectiveAt: '2026-12-06T00:00:00+08:00',
    handledAt: '2026-12-10T09:00:07+08:00',
    actorName: '采购张敏',
    reason: '原活动于本轮结束',
    sourcePolicyCode: 'ZC-000052',
    attachmentInfo: [{ id: 'end-file', originalName: '结项证明.pdf' }],
  }
  const detail = currentDetail()
  Object.assign(detail.policy, { status: 'APPROVED', reviewable: false, platforms: ['JD'] })
  detail.audit = approved
  detail.executionClosure = closure
  detail.timeHistory = {
    initialEnd: closure.previousEnd,
    currentEnd: '2026-12-05T23:59:59+08:00',
    changes: [],
  }
  vi.stubGlobal('fetch', async (path) => {
    if (path.startsWith('/api/admin/policies?')) {
      return Response.json({ items: [detail.policy], total: 1, counts: { APPROVED: 1 } })
    }
    if (path === '/api/admin/policies/5') {
      return Response.json(detail)
    }
    if (path.includes('/audit-logs?')) {
      return Response.json({ items: [approved, auditLogs[1]], total: 2 })
    }
    if (path.endsWith('/901') || path.endsWith('/902')) {
      const latest = path.endsWith('/902')
      return Response.json({
        log: latest ? approved : auditLogs[1],
        snapshot: historySnapshot(latest ? 2 : 1),
        timeHistory: latest ? detail.timeHistory : null,
        executionClosure: latest ? closure : null,
      })
    }
    const first = path.endsWith('submissionVersion=1')
    return Response.json({
      ...reviewRound(),
      submissionVersion: first ? 1 : 2,
      status: first ? 'REJECTED' : 'APPROVED',
      allowedActions: [],
    })
  })
  wrapper = mount(AdminPoliciesPage, {
    attachTo: document.body,
    global: { stubs: { teleport: true, ElSelect: true } },
  })
  await flushPromises()
  await wrapper.get('[aria-label="查看政策 ZC-000005"]').trigger('click')
  await flushPromises()
  await wrapper.get('#tab-history').trigger('click')
  await flushPromises()
  const openRound = async (version) => {
    await wrapper.get(`[aria-label="查看第 ${version} 轮内容"]`).trigger('click')
    await flushPromises()
    const dialog = wrapper.get('.admin-policy-dialog')
    expect(dialog.findAll('[role=tab]').map((tab) => tab.text())).toEqual([
      '当前执行内容',
      '时间调整记录',
      '终止记录',
      '审核记录',
    ])
    expect(dialog.get('#tab-history').attributes('aria-selected')).toBe('true')
  }
  await openRound(2)
  expect(wrapper.text()).toContain('当前截止2026-12-05 23:59:59')
  expect(wrapper.text()).not.toContain(closure.reason)
  await button(wrapper, '返回审核记录').trigger('click')
  await openRound(1)
  expect(wrapper.text()).toContain('第一轮原始备注')
  expect(wrapper.text()).not.toContain('当前截止2026-12-05 23:59:59')
  await button(wrapper, '返回审核记录').trigger('click')
  await wrapper.get('#tab-executionClosure').trigger('click')
  const record = wrapper.get('[aria-label="终止记录"]')
  expect(record.text()).toContain(closure.reason)
  expect(record.text()).toMatch(/批准截止（含）\s*2026-12-05 23:59:59/)
  expect(record.text()).toContain('停止执行首秒2026-12-06 00:00:00')
  expect(record.text()).toContain('办理时间2026-12-10 09:00:07')
  expect(record.text()).toContain('此前的执行历史可查')
  expect(record.text()).not.toContain('撤销追溯起点')
  expect(record.getComponent({ name: 'AttachmentDownload' }).props('url')).toBe(
    '/api/policy-reviews/5/execution-closures/47/attachments/end-file/content?submissionVersion=2',
  )
})
