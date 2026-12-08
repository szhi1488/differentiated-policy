// @vitest-environment jsdom
import { flushPromises, mount } from '@vue/test-utils'
import { afterEach, expect, it, vi } from 'vitest'
import AdminPoliciesPage from '../../src/views/admin/policies/AdminPoliciesPage.vue'
import { groupedPolicyDetail } from '../fixtures/admin-policy-history'
import { reviewRound } from '../fixtures/policy-review-round'

let wrapper
const dialog = () => wrapper.get('.admin-policy-approval')
const button = (root, label) => root.findAll('button').find((el) => el.text() === label)
const at = '2026-11-28T12:00:00+08:00'
const end = '2026-12-31T23:59:59+08:00'
const stopAt = '2026-12-06T00:00:00+08:00'
const cuts = ['4', '6'].map((id) => ({
  target: { policyId: id, previousEnd: end },
  endTime: id === '4' ? '2026-11-28T11:59:59+08:00' : '2026-12-05T23:59:59+08:00',
  reason: '促销取消 ' + id,
}))
const preview = () => ({
  requiresResubmission: false,
  executionClosures: cuts.map(({ target, reason }, i) => ({
    policyId: target.policyId,
    policyCode: 'ZC-00000' + target.policyId,
    reason,
    action: i ? 'TERMINATE' : 'CANCEL',
    effectiveAt: i ? stopAt : at,
    impacts: [
      {
        platformCode: i ? 'TMALL' : 'JD',
        scopeLabel: i ? 'Reno17 可可棕' : 'Reno17 初雪白',
        from: i ? stopAt : at,
        through: end,
        beforePolicyCodes: ['ZC-00000' + target.policyId],
        afterPolicyCodes: i ? ['ZC-000003'] : [],
      },
    ],
  })),
  closureConfirmationToken: '随单预览-1',
})
afterEach(() => {
  wrapper?.unmount()
  document.body.innerHTML = ''
  vi.unstubAllGlobals()
})
async function open({
  adjustments = cuts,
  response = () => Response.json(preview()),
  rejectOnce = false,
} = {}) {
  const detail = groupedPolicyDetail()
  detail.snapshot.consent = { ...detail.snapshot.consent, endAdjustments: adjustments }
  detail.policy.reviewStage = 'PURCHASE_REVIEW'
  const writes = [],
    reads = []
  const fetch = async (path, options) => {
    if (path.startsWith('/api/admin/policies/5/override-preview?')) {
      reads.push(path)
      return response(reads.length)
    }
    if (path === '/api/admin/policies/5/review') {
      writes.push(JSON.parse(options.body))
      if (rejectOnce && writes.length === 1) {
        return Response.json({ message: '执行范围已变化。' }, { status: 409 })
      }
      const receipt = {
        id: '5',
        status: writes.at(-1).decision === 'APPROVE' ? 'APPROVED' : 'REJECTED',
        recordVersion: detail.policy.recordVersion + 1,
        submissionVersion: detail.policy.submissionVersion,
        reviewTime: '2026-11-28T12:00:00+08:00',
        reviewStage: null,
      }
      Object.assign(detail.policy, receipt, { reviewable: false })
      return Response.json(receipt)
    }
    if (path === '/api/admin/policies/5') {
      return Response.json(detail)
    }
    if (path.startsWith('/api/policy-reviews/5?')) {
      return Response.json({
        ...reviewRound(),
        status: detail.policy.status,
        reviewStage: detail.policy.reviewStage,
        recordVersion: detail.policy.recordVersion,
        allowedActions: detail.policy.reviewable ? ['APPROVE', 'REJECT'] : [],
      })
    }
    return Response.json({
      items: [{ ...detail.policy, platforms: ['JD'] }],
      total: 1,
      counts: { PENDING: 1 },
    })
  }
  vi.stubGlobal('fetch', fetch)
  wrapper = mount(AdminPoliciesPage, {
    attachTo: document.body,
    global: { stubs: { teleport: true, ElSelect: true } },
  })
  await flushPromises()
  await wrapper.get('[aria-label="审核政策 ZC-000005"]').trigger('click')
  await flushPromises()
  await button(wrapper, '通过').trigger('click')
  await flushPromises()
  return { reads, writes }
}
it('随单缩期终审先读当前版本的原单影响及原因，核对后按本轮凭证通过', async () => {
  let reply
  const { reads, writes } = await open({
    response: () =>
      new Promise((resolve) => {
        reply = resolve
      }),
  })
  expect(reads).toEqual([
    '/api/admin/policies/5/override-preview?recordVersion=4&submissionVersion=2',
  ])
  expect(button(dialog(), '确认通过').element.disabled).toBe(true)
  expect(writes).toEqual([])
  reply(Response.json(preview()))
  await flushPromises()
  for (const label of [
    'ZC-000004',
    'ZC-000006',
    '促销取消 4',
    '促销取消 6',
    '撤销',
    '终止',
    '京东',
    '天猫',
    'Reno17 可可棕',
    '空档',
    'ZC-000003',
    '2026-12-31 23:59:59',
  ]) {
    expect(dialog().text()).toContain(label)
  }
  const [cancel, terminate] = dialog().findAll('.review-closure')
  expect(cancel.text()).toContain('撤销追溯起点')
  expect(cancel.text()).toContain('撤销后执行政策')
  expect(terminate.text()).toMatch(/原单截止（含）\s*2026-12-05 23:59:59/)
  expect(terminate.text()).toMatch(/停止执行首秒\s*2026-12-06 00:00:00/)
  expect(terminate.text()).toContain('终止后执行政策')
  const ok = button(dialog(), '确认通过')
  await Promise.all([ok.trigger('click'), ok.trigger('click')])
  await flushPromises()
  expect(writes).toEqual([
    {
      recordVersion: 4,
      submissionVersion: 2,
      decision: 'APPROVE',
      reviewRemark: null,
      closureConfirmationToken: '随单预览-1',
    },
  ])
})
it('预览要求重新选单时，取消保留待审，确认驳回会把重新提交的说明给运营', async () => {
  const { writes, reads } = await open({
    response: () => Response.json({ ...preview(), requiresResubmission: true }),
  })
  expect(dialog().text()).toContain('需重新确认政策范围')
  expect(button(dialog(), '确认通过')).toBeUndefined()
  await button(dialog(), '去驳回').trigger('click')
  await flushPromises()
  const rejection = wrapper.get('.admin-policy-rejection')
  expect(rejection.get('textarea').exists()).toBe(true)
  await button(rejection, '取消').trigger('click')
  await flushPromises()
  expect(button(wrapper.get('.admin-policy-dialog'), '通过')).toBeUndefined()
  expect(reads).toHaveLength(1)
  expect(writes).toEqual([])
  await button(wrapper.get('.admin-policy-dialog'), '去驳回').trigger('click')
  await flushPromises()
  const form = wrapper.get('.admin-policy-rejection')
  const instruction =
    '部分申报时段与其他政策重叠，仍有叠加选项需要确认。请打开原申请，逐段确认执行哪些政策、是否叠加，再重新提交。'
  expect(form.text()).toContain(instruction)
  const note = form.get('textarea')
  const confirm = button(form, '确认驳回')
  const capacity = 512 - Array.from(instruction).length - 1
  await note.setValue('核'.repeat(capacity) + '对')
  expect(confirm.element.disabled).toBe(true)
  await confirm.trigger('click')
  expect(writes).toEqual([])
  await note.setValue('📅'.repeat(capacity))
  expect(confirm.element.disabled).toBe(false)
  await note.setValue('')
  await confirm.trigger('click')
  await flushPromises()
  expect(writes).toEqual([
    { recordVersion: 4, submissionVersion: 2, decision: 'REJECT', reviewRemark: instruction },
  ])
})

it.each([
  ['缺失凭证', () => Response.json({ ...preview(), closureConfirmationToken: '' }), '凭证'],
  [
    '把晚批时间当作停止执行首秒',
    () => {
      const result = preview()
      result.executionClosures[1].effectiveAt = '2026-12-10T09:00:07+08:00'
      return Response.json(result)
    },
    '重新核对',
  ],
  [
    '读取失败',
    () => Response.json({ message: '读取随单影响失败' }, { status: 503 }),
    '读取随单影响失败',
  ],
  [
    '缺少分段数据',
    () =>
      Response.json({
        ...preview(),
        executionClosures: [{ ...preview().executionClosures[0], impacts: null }],
      }),
    '影响',
  ],
])('预览%s时禁止通过，驳回不触发预览', async (_scenario, response, message) => {
  const { writes, reads } = await open({ response })
  expect(reads).toHaveLength(1)
  expect(dialog().text()).toContain(message)
  expect(button(dialog(), '确认通过').element.disabled).toBe(true)
  await button(dialog(), '确认通过').trigger('click')
  expect(writes).toEqual([])
  await button(dialog(), '取消').trigger('click')
  await flushPromises()
  await button(wrapper, '驳回').trigger('click')
  await flushPromises()
  expect(reads).toHaveLength(1)
  const rejection = wrapper.get('.admin-policy-rejection')
  await rejection.get('textarea').setValue('请重新核对范围')
  await button(rejection, '确认驳回').trigger('click')
  await flushPromises()
  expect(writes[0]).toEqual({
    decision: 'REJECT',
    reviewRemark: '请重新核对范围',
    recordVersion: 4,
    submissionVersion: 2,
  })
})
it('批准时原预览过期，重新核对再明确通过才提交新的凭证', async () => {
  const { reads, writes } = await open({
    rejectOnce: true,
    response: (n) => Response.json({ ...preview(), closureConfirmationToken: '凭证-' + n }),
  })
  expect(reads).toHaveLength(1)
  await button(dialog(), '确认通过').trigger('click')
  await flushPromises()
  expect(writes[0].closureConfirmationToken).toBe('凭证-1')
  expect(reads).toHaveLength(1)
  expect(button(dialog(), '确认通过').element.disabled).toBe(true)
  await button(dialog(), '重新读取政策').trigger('click')
  await flushPromises()
  await button(wrapper, '通过').trigger('click')
  await flushPromises()
  expect(reads).toHaveLength(2)
  expect(writes).toHaveLength(1)
  await button(dialog(), '确认通过').trigger('click')
  await flushPromises()
  expect(writes.map((x) => x.closureConfirmationToken)).toEqual(['凭证-1', '凭证-2'])
})
it('仅延期保持普通终审确认，无终态的缩期预览不添加凭证', async () => {
  const { reads, writes } = await open({
    adjustments: [{ ...cuts[0], target: { ...cuts[0].target, previousEnd: at }, endTime: end }],
  })
  expect(reads).toHaveLength(0)
  await button(dialog(), '确认通过').trigger('click')
  await flushPromises()
  expect(writes).toEqual([
    { recordVersion: 4, submissionVersion: 2, decision: 'APPROVE', reviewRemark: null },
  ])
  wrapper.unmount()
  const noClosure = await open({
    response: () => Response.json({ requiresResubmission: false, executionClosures: [] }),
  })
  expect(noClosure.reads).toHaveLength(1)
  await button(dialog(), '确认通过').trigger('click')
  await flushPromises()
  expect(noClosure.writes[0]).not.toHaveProperty('closureConfirmationToken')
})
