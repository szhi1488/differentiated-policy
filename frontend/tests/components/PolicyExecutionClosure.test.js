// @vitest-environment jsdom
import { flushPromises, mount } from '@vue/test-utils'
import { afterEach, expect, it, vi } from 'vitest'
import AdminPoliciesPage from '../../src/views/admin/policies/AdminPoliciesPage.vue'
import PolicyExecutionImpacts from '../../src/components/PolicyExecutionImpacts.vue'
import { SUBSIDY_UPDATE_KEY } from '../../src/api/subsidy-timeline'
import { groupedPolicyDetail } from '../fixtures/admin-policy-history'
import { reviewRound } from '../fixtures/policy-review-round'

let wrapper
afterEach(() => {
  wrapper?.unmount()
  vi.restoreAllMocks()
  vi.unstubAllGlobals()
  document.body.innerHTML = ''
})
const button = (root, label) => root.findAll('button').find((item) => item.text() === label)
const closure = () => wrapper.get('.policy-execution-dialog')
const confirm = () => button(closure(), '确认撤销')
const reasonInput = () => closure().get('textarea[aria-label="撤销原因"]')
const roundPath = '/api/policy-reviews/5?submissionVersion=2'
const closePath = '/api/admin/policies/5/close-execution'
const at = '2026-11-28T11:22:33+08:00'
async function open(
  currentStatus = 'SCHEDULED',
  { firstWrite, linked = false, grantedAction = 'CANCEL', listOnly = false, earlierStatus } = {},
) {
  const detail = groupedPolicyDetail()
  const policy = Object.assign(detail.policy, {
    status: 'APPROVED',
    reviewable: false,
    executionAction: grantedAction,
    executionStatus: currentStatus,
    platforms: ['JD'],
  })
  detail.audit = { ...detail.audit, auditStatus: 'APPROVED' }
  detail.snapshot.form.startTime = at
  const end = detail.snapshot.form.endTime
  const handledAt = {
    SCHEDULED: '2026-11-27T12:00:00+08:00',
    IN_PERIOD: '2026-11-30T12:00:00+08:00',
    EXPIRED: '2026-12-20T12:00:00+08:00',
  }[currentStatus]
  detail.timeHistory = { initialEnd: end, currentEnd: end, changes: [] }
  const writes = []
  const requests = vi.fn(async (path, options) => {
    if (path === closePath) {
      writes.push({
        method: options.method,
        body: JSON.parse(options.body),
        key: options.headers['Idempotency-Key'],
      })
      if (writes.length === 1 && firstWrite) {
        const response = await firstWrite(policy)
        if (response) {
          return response
        }
      }
      policy.recordVersion++
      policy.executionStatus = 'CANCELLED'
      policy.executionAction = null
      detail.executionClosure = {
        id: '92',
        action: 'CANCEL',
        previousEnd: detail.timeHistory.currentEnd,
        effectiveAt: at,
        handledAt,
        actorName: '小顾',
        reason: writes.at(-1).body.reason,
        sourcePolicyCode: null,
        attachmentInfo: [],
      }
      detail.timeHistory.currentEnd = '2026-11-28T11:22:32+08:00'
      return new Response(null, { status: 204 })
    }
    if (path === roundPath) {
      return Response.json({
        ...reviewRound(),
        ...policy,
        reviewStage: null,
        allowedActions: policy.executionAction ? [policy.executionAction] : [],
        snapshot: detail.snapshot,
        timeHistory: detail.timeHistory,
        executionClosure: detail.executionClosure,
      })
    }
    if (path === '/api/admin/policies/5') {
      return Response.json(
        earlierStatus
          ? { ...detail, policy: { ...policy, executionStatus: earlierStatus } }
          : detail,
      )
    }
    if (path.startsWith('/api/admin/policies?')) {
      return Response.json({ items: [policy], total: 1, counts: { APPROVED: 1 } })
    }
    throw new Error('未预期的请求 ' + path)
  })
  vi.stubGlobal('fetch', requests)
  wrapper = mount(AdminPoliciesPage, {
    attachTo: document.body,
    props: linked ? { linkedReview: { id: '5', round: '2' } } : {},
    global: { stubs: { teleport: true, ElSelect: true } },
  })
  await flushPromises()
  if (!linked && !listOnly) {
    await wrapper.get('[aria-label="查看政策 ZC-000005"]').trigger('click')
    await flushPromises()
  }
  requests.mockClear()
  return { writes, requests }
}

async function startFromDetail() {
  await button(wrapper.get('.admin-policy-dialog'), '撤销政策').trigger('click')
  await flushPromises()
}

it.each([
  ['SCHEDULED', '待生效'],
  ['IN_PERIOD', '执行期内'],
  ['EXPIRED', '已到期'],
])('已通过台账按 %s 展示执行状态，可直接打开整轮撤销表单', async (status, label) => {
  const { requests } = await open(status, { listOnly: true })
  const table = wrapper.get('[aria-label="政策台账"]')
  expect(table.text()).toContain('已通过')
  expect(table.text()).toContain(label)
  const trigger = table.find('[aria-label="撤销政策 ZC-000005"]')
  expect(trigger.exists()).toBe(true)
  expect(table.find('[aria-label^="终止政策"]').exists()).toBe(false)
  await trigger.trigger('click')
  await flushPromises()
  expect(requests).not.toHaveBeenCalled()
  expect(closure().text()).toContain('ZC-000005')
  expect(closure().text()).toContain('第 2 轮')
  expect(closure().text()).toContain('本轮已执行和计划采用的时段将全部撤销')
  expect(closure().text()).not.toMatch(/空档|明细|展开|预览|下一步/)
  expect(closure().find('table').exists()).toBe(false)
  expect(confirm().element.disabled).toBe(true)
})

it('只读已批政策展示执行状态且不提供撤销操作', async () => {
  await open('IN_PERIOD', { listOnly: true, grantedAction: null })
  const table = wrapper.get('[aria-label="政策台账"]')
  expect(table.text()).toContain('执行期内')
  expect(table.find('[aria-label^="撤销政策"]').exists()).toBe(false)
})

it.each([
  ['IN_PERIOD', false, '2026-11-30 12:00:00'],
  ['EXPIRED', true, '2026-12-20 12:00:00'],
])(
  '%s 整轮撤销在详情中一次确认，写入期间锁定表单，办理时间可按轮回读',
  async (status, linked, handledAt) => {
    const storage = vi.spyOn(Storage.prototype, 'setItem')
    const write = Promise.withResolvers()
    const { writes, requests } = await open(status, { linked, firstWrite: () => write.promise })
    await startFromDetail()
    await reasonInput().setValue('  采购确认促销已取消  ')
    expect(requests).not.toHaveBeenCalled()
    const submit = confirm()
    await Promise.all([submit.trigger('click'), submit.trigger('click')])
    expect(reasonInput().element.disabled).toBe(true)
    expect(button(closure(), '取消').element.disabled).toBe(true)
    expect(closure().find('.el-dialog__headerbtn').exists()).toBe(false)
    expect(requests.mock.calls.map(([path]) => path)).toEqual([closePath])
    write.resolve()
    await flushPromises()
    expect(writes).toEqual([
      {
        method: 'POST',
        body: {
          recordVersion: 4,
          submissionVersion: 2,
          reason: '采购确认促销已取消',
        },
        key: expect.stringMatching(
          /^[a-f0-9]{8}-[a-f0-9]{4}-4[a-f0-9]{3}-[89ab][a-f0-9]{3}-[a-f0-9]{12}$/,
        ),
      },
    ])
    expect(storage).toHaveBeenCalledWith(SUBSIDY_UPDATE_KEY, expect.any(String))
    expect(wrapper.text()).toContain('已通过')
    expect(wrapper.text()).toContain('已撤销')
    expect(button(wrapper, '撤销政策')).toBeUndefined()
    await wrapper
      .findAll('[role="tab"]')
      .find((tab) => tab.text() === '时间调整记录')
      .trigger('click')
    expect(wrapper.text()).toContain('暂无时间调整记录')
    expect(wrapper.text()).not.toContain('采购确认促销已取消')
    await wrapper
      .findAll('[role="tab"]')
      .find((tab) => tab.text() === '撤销记录')
      .trigger('click')
    const history = wrapper.get('[aria-label="撤销记录"]')
    expect(history.text()).toContain('已撤销')
    expect(history.text()).toContain('采购确认促销已取消')
    expect(history.text()).toContain('小顾')
    expect(history.text()).not.toContain('提前结束')
    expect(history.text()).toContain('办理时间' + handledAt)
    expect(history.text()).toContain('撤销追溯起点2026-11-28 11:22:33')
    expect(history.text()).toContain('历史补贴查询已排除本轮')
    expect(history.text()).not.toContain('本轮未执行')
  },
)

it('必填撤销原因，首尾空白不计入 512 字限制，取消不会写入', async () => {
  const { requests } = await open()
  await startFromDetail()
  await reasonInput().setValue('   ')
  expect(confirm().element.disabled).toBe(true)
  const boundary = '𠮷'.repeat(512)
  await reasonInput().setValue('  ' + boundary + '  ')
  expect(confirm().element.disabled).toBe(false)
  await reasonInput().setValue(boundary + '超')
  expect(confirm().element.disabled).toBe(true)
  await vi.waitFor(() => expect(closure().text()).toContain('最多填写 512 字'))
  await button(closure(), '取消').trigger('click')
  expect(wrapper.find('.policy-execution-dialog').exists()).toBe(false)
  expect(requests).not.toHaveBeenCalled()
})

it('汇总整份预览，已有空档和仅调整顺序的名单记为执行不变，多页时可只看新增空档', async () => {
  const stable = {
    platformCode: 'JD',
    scopeLabel: 'Reno17 初雪白',
    from: at,
    through: at,
    beforePolicyCodes: ['ZC-000005', 'ZC-000003'],
    afterPolicyCodes: ['ZC-000003', 'ZC-000005'],
  }
  const impacts = [
    ...Array.from({ length: 6 }, (_, i) => ({ ...stable, scopeLabel: '商品 ' + i })),
    { ...stable, beforePolicyCodes: [], afterPolicyCodes: [] },
    { ...stable, beforePolicyCodes: [], afterPolicyCodes: ['ZC-000012'] },
    { ...stable, platformCode: 'TMALL', scopeLabel: '最后一项', afterPolicyCodes: [] },
  ]
  wrapper = mount(PolicyExecutionImpacts, { props: { impacts, action: 'CANCEL' } })
  const summary = () => wrapper.get('[aria-label="执行影响汇总"]').text()
  expect(summary()).toContain('新增空档1 项')
  expect(summary()).toContain('政策变更1 项')
  expect(summary()).toContain('执行不变7 项')
  expect(wrapper.text()).toContain('2 个平台')
  expect(wrapper.findAll('tbody tr')).toHaveLength(8)
  expect(wrapper.text()).toContain('原有空档')
  await wrapper.get('.btn-next').trigger('click')
  await wrapper.get('input[type="checkbox"]').setValue(true)
  expect(wrapper.findAll('tbody tr')).toHaveLength(1)
  expect(wrapper.get('tbody').text()).toContain('最后一项')
  expect(summary()).toContain('执行不变7 项')
  await wrapper.get('input[type="checkbox"]').setValue(false)
  expect(wrapper.get('tbody').text()).toContain('商品 0')
  await wrapper.setProps({ impacts: [] })
  expect(wrapper.text()).toContain('本次操作未涉及有政策执行的时段')
  expect(wrapper.find('table').exists()).toBe(false)
})

function versionConflict(policy) {
  policy.recordVersion++
  return Response.json(
    { code: 'POLICY_VERSION_CONFLICT', message: '政策状态或版本已变化，请保留原因并重新核对。' },
    { status: 409 },
  )
}

it('版本冲突后保留原因，重新读取相同轮次后由用户再次确认', async () => {
  const { writes, requests } = await open('EXPIRED', { firstWrite: versionConflict })
  await startFromDetail()
  await reasonInput().setValue('结束采购活动')
  await confirm().trigger('click')
  await flushPromises()
  expect(closure().text()).toContain('版本已变化')
  expect(reasonInput().element.value).toBe('结束采购活动')
  expect(confirm()).toBeUndefined()
  await button(closure(), '重新读取本轮').trigger('click')
  await flushPromises()
  expect(requests.mock.calls.map(([path]) => path)).toEqual([closePath, roundPath])
  expect(writes).toHaveLength(1)
  expect(closure().text()).toContain('再次确认')
  expect(reasonInput().element.value).toBe('结束采购活动')
  await confirm().trigger('click')
  await flushPromises()
  expect(writes[1].body).toEqual({
    recordVersion: 5,
    submissionVersion: 2,
    reason: '结束采购活动',
  })
  expect(writes[1].key).not.toBe(writes[0].key)
})

it.each([
  ['CANCELLED', '已撤销'],
  ['TERMINATED', '已终止'],
])('冲突重读发现轮次已关闭（%s），刷新台账及详情并允许退出', async (state, label) => {
  const { writes } = await open('IN_PERIOD', {
    firstWrite: (policy) => {
      policy.executionStatus = state
      policy.executionAction = null
      return versionConflict(policy)
    },
  })
  await startFromDetail()
  await reasonInput().setValue('采购来函')
  await confirm().trigger('click')
  await flushPromises()
  await button(closure(), '重新读取本轮').trigger('click')
  await flushPromises()
  expect(closure().text()).toContain(label)
  expect(confirm()).toBeUndefined()
  expect(wrapper.get('[aria-label="政策台账"]').text()).toContain(label)
  expect(button(wrapper.get('.admin-policy-dialog'), '撤销政策')).toBeUndefined()
  await button(closure(), '关闭').trigger('click')
  expect(wrapper.find('.policy-execution-dialog').exists()).toBe(false)
  expect(writes).toHaveLength(1)
})

it('重读发现办理资格已收回时，保留原因并移除再次提交的入口', async () => {
  const { writes } = await open('IN_PERIOD', {
    firstWrite: (policy) => {
      policy.executionAction = null
      return versionConflict(policy)
    },
  })
  await startFromDetail()
  await reasonInput().setValue('品牌活动取消')
  await confirm().trigger('click')
  await flushPromises()
  await button(closure(), '重新读取本轮').trigger('click')
  await flushPromises()
  expect(reasonInput().element.value).toBe('品牌活动取消')
  expect(closure().text()).toContain('办理资格')
  expect(confirm()).toBeUndefined()
  expect(wrapper.find('[aria-label="撤销政策 ZC-000005"]').exists()).toBe(false)
  expect(writes).toHaveLength(1)
})

it('重读失败保留原因和重读入口，返回其他提交轮次时不切换目标', async () => {
  const { writes, requests } = await open('EXPIRED', { firstWrite: versionConflict })
  await startFromDetail()
  await reasonInput().setValue('核对第二轮')
  await confirm().trigger('click')
  await flushPromises()
  requests.mockRejectedValueOnce(new TypeError('连接中断'))
  await button(closure(), '重新读取本轮').trigger('click')
  await flushPromises()
  expect(confirm()).toBeUndefined()
  requests.mockResolvedValueOnce(Response.json({ ...reviewRound(), submissionVersion: 3 }))
  await button(closure(), '重新读取本轮').trigger('click')
  await flushPromises()
  expect(closure().text()).toContain('轮次不符')
  expect(closure().text()).toContain('第 2 轮')
  expect(reasonInput().element.value).toBe('核对第二轮')
  expect(confirm()).toBeUndefined()
  expect(writes).toHaveLength(1)
})

it.each([
  ['  结束采购活动  ', true],
  ['理由已补充', false],
])('网络结果未知时保留原因，按请求内容重试（%s）', async (retryReason, sameRequest) => {
  const { writes, requests } = await open('IN_PERIOD', {
    firstWrite: () => {
      throw new TypeError('连接中断')
    },
  })
  await startFromDetail()
  await reasonInput().setValue('结束采购活动')
  await confirm().trigger('click')
  await flushPromises()
  expect(closure().text()).toContain('无法连接')
  expect(reasonInput().element.value).toBe('结束采购活动')
  await reasonInput().setValue(retryReason)
  await confirm().trigger('click')
  await flushPromises()
  expect(requests.mock.calls.slice(0, 2).map(([path]) => path)).toEqual([closePath, closePath])
  expect(writes).toHaveLength(2)
  expect(writes[1].body.reason).toBe(retryReason.trim())
  expect(writes[1].key === writes[0].key).toBe(sameRequest)
  expect(wrapper.get('[aria-label="政策台账"]').text()).toContain('已撤销')
})

it.each([
  ['SCHEDULED', 'IN_PERIOD', '执行期内'],
  ['IN_PERIOD', 'EXPIRED', '已到期'],
])(
  '打开详情跨过 %s 边界时，状态和按钮采用同一份轮次',
  async (earlierStatus, currentStatus, label) => {
    await open(currentStatus, { earlierStatus })
    const dialog = wrapper.get('.admin-policy-dialog')
    expect(dialog.get('.admin-policy-detail-fields').text()).toContain('执行状态' + label)
    expect(button(dialog, '撤销政策')).toBeDefined()
    expect(button(dialog, '终止政策')).toBeUndefined()
  },
)

it.each([
  ['CANCELLED', 'CANCEL'],
  ['TERMINATED', 'CANCEL'],
  ['EXPIRED', null],
  ['IN_PERIOD', 'TERMINATE'],
])('已关闭或未授予独立撤销时仅可查台账与原轮次（%s/%s）', async (status, grantedAction) => {
  const { writes } = await open(status, { linked: true, grantedAction })
  const list = wrapper.get('[aria-label="政策台账"]')
  expect(list.find('[aria-label^="撤销政策"]').exists()).toBe(false)
  expect(list.find('[aria-label^="终止政策"]').exists()).toBe(false)
  const detail = wrapper.get('.admin-policy-dialog')
  expect(detail.text()).toContain('已通过')
  expect(button(detail, '撤销政策')).toBeUndefined()
  expect(button(detail, '终止政策')).toBeUndefined()
  expect(writes).toEqual([])
})

it('其他标签页完成执行操作时重读打开的管理列表及详情', async () => {
  await open('IN_PERIOD')
  const calls = vi.spyOn(globalThis, 'fetch')
  window.dispatchEvent(new StorageEvent('storage', { key: SUBSIDY_UPDATE_KEY, newValue: '1' }))
  await flushPromises()
  expect(calls.mock.calls.some(([path]) => path.startsWith('/api/admin/policies?'))).toBe(true)
  expect(calls.mock.calls.some(([path]) => path === '/api/admin/policies/5')).toBe(true)
})
