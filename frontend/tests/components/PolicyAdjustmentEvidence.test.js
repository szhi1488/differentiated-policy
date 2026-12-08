// @vitest-environment jsdom
import { flushPromises, mount } from '@vue/test-utils'
import { afterEach, expect, it, vi } from 'vitest'
import { ElDatePicker } from 'element-plus'
import PolicySubmissionCoverage from '../../src/views/apply/components/PolicySubmissionCoverage.vue'
import PolicySubmissionContent from '../../src/views/apply/components/PolicySubmissionContent.vue'
import PolicyEndAdjustments from '../../src/components/PolicyEndAdjustments.vue'
import AttachmentDownload from '../../src/components/AttachmentDownload.vue'
import { endOption } from '../fixtures/policy-applicability'

const extension = {
  ...endOption,
  canExtend: true,
  canShorten: false,
  earliestEnd: null,
  latestEnd: null,
  target: { ...endOption.target, previousEnd: '2096-12-31T23:59:59+08:00' },
}
const file = { type: 'FILE', id: 'proof-1', originalName: '活动延期.pdf' }
let wrapper
afterEach(() => {
  wrapper?.unmount()
  vi.restoreAllMocks()
  vi.unstubAllGlobals()
  document.body.innerHTML = ''
})
it('运营详情保留首次及当前截止，改期页只列延期、提前结束及各自的证明', async () => {
  const initialEnd = '2026-12-03T23:59:59+08:00'
  const extendedEnd = '2026-12-31T00:00:00+08:00'
  const currentEnd = '2026-12-29T12:30:00+08:00'
  wrapper = mount(PolicySubmissionContent, {
    props: {
      detail: {
        id: '24',
        submissionVersion: 2,
        applicantName: '申请人',
        form: {
          perspective: 'RETAIL',
          selectedPlatforms: ['KS'],
          sceneTypes: ['NATIONAL'],
          attachmentInfo: [],
          goodsForm: { cards: [] },
          endTime: initialEnd,
        },
        goods: [],
        executionClosure: null,
        timeHistory: {
          initialEnd,
          currentEnd,
          changes: [
            {
              actorName: '经办人',
              changedAt: '2026-12-11T08:00:00+08:00',
              id: '8',
              direction: 'SHORTEN',
              previousEnd: extendedEnd,
              requestedEnd: currentEnd,
              actualEnd: currentEnd,
              effectiveAt: '2026-12-29T12:30:01+08:00',
              reason: '平台活动收官',
              attachmentInfo: [],
            },
            {
              actorName: '经办人',
              changedAt: '2026-12-10T08:00:00+08:00',
              id: '7',
              direction: 'EXTEND',
              previousEnd: initialEnd,
              requestedEnd: extendedEnd,
              actualEnd: extendedEnd,
              effectiveAt: '2026-12-04T00:00:00+08:00',
              reason: '活动延续',
              attachmentInfo: [file],
            },
          ],
        },
      },
    },
  })
  expect(wrapper.text()).toContain('首次获批截止2026-12-03 23:59:59')
  expect(wrapper.text()).toContain('当前截止2026-12-29 12:30:00')
  const tab = (name) => wrapper.findAll('[role=tab]').find((item) => item.text() === name)
  expect(wrapper.text()).not.toContain('平台活动收官')
  await tab('时间调整记录').trigger('click')
  const ledger = wrapper.get('table[aria-label="时间调整明细"]')
  expect(ledger.findAll('thead th').map((header) => header.text())).toEqual([
    '调整类型',
    '调整前截止',
    '调整后截止',
    '调整生效首秒',
    '办理人',
    '办理时间',
  ])
  const records = ledger.findAll('tbody')
  expect(records).toHaveLength(2)
  expect(records[0].text()).toContain('提前结束')
  expect(records[0].text()).toContain('平台活动收官')
  expect(records[0].text()).toContain('调整生效首秒2026-12-29 12:30:01')
  expect(records[0].findComponent(AttachmentDownload).exists()).toBe(false)
  expect(records[1].text()).toContain('活动延续')
  expect(records[1].text()).toContain('经办人')
  expect(records[1].text()).toContain('调整生效首秒2026-12-04 00:00:00')
  expect(records[1].text()).toContain('办理时间2026-12-10 08:00:00')
  expect(records[1].getComponent(AttachmentDownload).props('url')).toBe(
    '/api/policy-reviews/24/time-changes/7/attachments/proof-1/content?submissionVersion=2',
  )
  await tab('撤销记录').trigger('click')
  expect(wrapper.text()).toContain('暂无撤销记录')
  expect(wrapper.text()).not.toContain('平台活动收官')
})
const button = (title) => wrapper.findAll('button').find((b) => b.text() === title)
async function openEditor(option = extension) {
  const base = { scopes: [], ranges: [], options: [option] }
  const recalculate = vi.fn(async () => ({ ...base, confirmationToken: 'time-change' }))
  wrapper = mount(PolicySubmissionCoverage, {
    props: { preview: { ...base, recalculate } },
    attachTo: document.body,
  })
  await flushPromises()
  await button('调整政策时间').trigger('click')
  await flushPromises()
  await wrapper.get('.end-options input[type=checkbox]').setValue(true)
  await button('添加所选政策').trigger('click')
  await wrapper.get('textarea').setValue('延续活动')
  return recalculate
}
async function selectProof() {
  const picker = wrapper.get('input[type=file]')
  Object.defineProperty(picker.element, 'files', {
    configurable: true,
    value: [new File(['pdf'], file.originalName)],
  })
  await picker.trigger('change')
}

it('到期后延期可选办理当秒，提前一秒会提示并阻止核对', async () => {
  vi.spyOn(Date, 'now').mockReturnValue(Date.parse('2026-12-10T09:00:07+08:00'))
  const option = {
    ...extension,
    target: { ...extension.target, previousEnd: '2026-12-05T23:59:59+08:00' },
  }
  await openEditor(option)
  const picker = wrapper.getComponent(ElDatePicker)
  picker.vm.$emit('update:modelValue', '2026-12-10T09:00:06')
  await flushPromises()
  expect(button('核对调整').element.disabled).toBe(true)
  await vi.waitFor(() =>
    expect(wrapper.get('.end-rows').text()).toContain('请选择允许范围内的截止时间'),
  )
  picker.vm.$emit('update:modelValue', '2026-12-10T09:00:07')
  await flushPromises()
  expect(button('核对调整').element.disabled).toBe(false)
})

it('仅可延期时限制新增区间，上传中及失败阻止确认，重试后按目标保留文件', async () => {
  const recalculate = await openEditor()
  const picker = wrapper.getComponent(ElDatePicker)
  for (const end of ['2096-12-30T00:00:00', '2096-12-31T23:59:59']) {
    picker.vm.$emit('update:modelValue', end)
    await flushPromises()
    expect(button('核对调整').element.disabled).toBe(true)
  }
  picker.vm.$emit('update:modelValue', '2097-01-01T00:00:00')
  await flushPromises()
  expect(button('核对调整').element.disabled).toBe(false)
  let finishUpload
  const fetch = vi
    .fn()
    .mockImplementationOnce(
      () =>
        new Promise((resolve) => {
          finishUpload = resolve
        }),
    )
    .mockResolvedValueOnce(Response.json(file))
  vi.stubGlobal('fetch', fetch)
  await selectProof()
  expect(button('核对调整').element.disabled).toBe(true)
  finishUpload(Response.json({ message: '上传失败' }, { status: 503 }))
  await flushPromises()
  expect(button('核对调整').element.disabled).toBe(true)
  await button('重试').trigger('click')
  await flushPromises()
  await button('核对调整').trigger('click')
  expect(wrapper.get('.policy-end-confirm-dialog').text()).toContain(file.originalName)
  await button('确认调整').trigger('click')
  await flushPromises()
  expect(recalculate).toHaveBeenCalledWith([
    {
      target: extension.target,
      endTime: '2097-01-01T00:00:00+08:00',
      reason: '延续活动',
      attachmentInfo: [file],
    },
  ])
  await button('修改时间调整').trigger('click')
  await flushPromises()
  expect(wrapper.get('.end-rows').text()).toContain(file.originalName)
  await button('取消').trigger('click')
  expect(fetch).toHaveBeenCalledTimes(2)
  await button('确认整单并提交').trigger('click')
  await button('确认提交').trigger('click')
  expect(wrapper.emitted('confirm')[0][0].endAdjustments[0].attachmentInfo).toEqual([file])
})

it('取消时释放本次新上传的文件，包括关闭后才收到的上传结果', async () => {
  await openEditor()
  let finishUpload
  const fetch = vi
    .fn()
    .mockImplementationOnce(
      () =>
        new Promise((resolve) => {
          finishUpload = resolve
        }),
    )
    .mockResolvedValueOnce(new Response(null, { status: 204 }))
  vi.stubGlobal('fetch', fetch)
  await selectProof()
  await button('取消').trigger('click')
  finishUpload(Response.json(file))
  await flushPromises()
  expect(fetch).toHaveBeenCalledTimes(2)
  expect(fetch.mock.calls[1][0]).toBe('/api/attachments/' + file.id)
  expect(fetch.mock.calls[1][1].method).toBe('DELETE')
})

it.each([
  [true, '48', '/api/admin/policies/9/audit-logs/48/attachments/proof-1/content'],
  [false, null, '/api/policies/9/attachments/proof-1/content'],
  [false, '48', '/api/policies/9/audit-logs/48/attachments/proof-1/content'],
])('随单调整明细按发起单和查看的轮次提供文件 (%s, %s)', (admin, logId, url) => {
  const change = {
    target: extension.target,
    endTime: '2097-01-10T12:00:00+08:00',
    reason: '延续活动',
    attachmentInfo: [file],
  }
  wrapper = mount(PolicyEndAdjustments, {
    props: { admin, logId, policyId: '9', changes: [change] },
  })
  expect(wrapper.findAll('article')).toHaveLength(1)
  expect(wrapper.text()).toContain('延长至')
  expect(wrapper.text()).toContain(change.reason)
  expect(wrapper.getComponent(AttachmentDownload).props('url')).toBe(url)
})
