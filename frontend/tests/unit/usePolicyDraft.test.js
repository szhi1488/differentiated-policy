import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest'
import { ref } from 'vue'
import * as policies from '../../src/api/policies'
import { readPolicyReviewRound } from '../../src/api/policy-reviews'
import { usePolicyDraft } from '../../src/composables/usePolicyDraft'
import { policyDraft } from '../../src/utils/policy-draft'
import { createForm } from '../../src/utils/policy-form'
import { direct, endOption, matchedPreview } from '../fixtures/policy-applicability'

vi.mock('../../src/api/policies', () => ({
  createPolicyDraft: vi.fn(),
  savePolicyDraft: vi.fn(),
  submitPolicy: vi.fn(),
  previewPolicySubmission: vi.fn(),
  previewPolicyAdjustments: vi.fn(),
  deletePolicyDraft: vi.fn(),
  readPolicy: vi.fn(),
}))
vi.mock('../../src/api/policy-reviews', () => ({ readPolicyReviewRound: vi.fn() }))

const NativeAbortController = globalThis.AbortController
let controllers

function deferred() {
  let resolve
  let reject
  const promise = new Promise((done, fail) => {
    resolve = done
    reject = fail
  })
  return { promise, resolve, reject }
}

function detail(id) {
  return {
    id,
    status: 'DRAFT',
    recordVersion: 1,
    submissionVersion: 0,
    form: policyDraft(createForm()),
    goods: [],
  }
}

function frozenRound(form, consent = { decisions: [] }) {
  return {
    id: '321',
    submissionVersion: 1,
    currentSubmissionVersion: 1,
    snapshot: { id: '321', submissionVersion: 1, form, goods: [], consent },
  }
}

beforeEach(() => {
  vi.resetAllMocks()
  controllers = []
  vi.stubGlobal(
    'AbortController',
    class extends NativeAbortController {
      constructor() {
        super()
        controllers.push(this)
      }
    },
  )
})

afterEach(() => vi.unstubAllGlobals())

describe('政策草稿请求生命周期', () => {
  it('初审人未配置时草稿仍可编辑和保存，下次提交可直接重试', async () => {
    const form = ref({ ...createForm(), contentScene: true, remark: '先存下来' })
    const state = usePolicyDraft(form, ref(false))
    const initial = detail('321')
    policies.createPolicyDraft.mockResolvedValue(initial)
    policies.previewPolicySubmission.mockResolvedValue({ applicability: direct })
    policies.submitPolicy.mockRejectedValueOnce(
      Object.assign(new Error('请管理员修改初审人分工。'), {
        status: 409,
        code: 'POLICY_REVIEW_ASSIGNEES_MISSING',
      }),
    )
    expect(await state.submit()).toBeFalsy()
    expect(state.notice.value).toContain('草稿已保存')
    expect(state.conflict.value).toBe(false)
    form.value.remark = '补写的内容'
    policies.savePolicyDraft
      .mockResolvedValueOnce({ ...initial, recordVersion: 2 })
      .mockResolvedValueOnce({ ...initial, recordVersion: 3 })
    expect(await state.saveDraft()).toBe(true)
    policies.submitPolicy.mockResolvedValue({
      ...initial,
      status: 'PENDING',
      recordVersion: 4,
      submissionVersion: 1,
    })
    expect(await state.submit()).toBe(true)
    expect(policies.readPolicy).not.toHaveBeenCalled()
  })

  it('尚未写完的附件链接留在页面，其余已填内容可保存，修正链接后才可送审', async () => {
    const form = ref({ ...createForm(), remark: '活动备注', links: 'https://', contentScene: true })
    const state = usePolicyDraft(form, ref(false))
    const initial = detail('321')
    policies.createPolicyDraft.mockResolvedValue(initial)
    expect(await state.submit()).toBeFalsy()
    expect(policies.createPolicyDraft.mock.calls[0][0]).toMatchObject({
      specialRemark: '活动备注',
      attachmentInfo: [],
    })
    expect(state.hasUnsavedChanges()).toBe(true)
    expect(form.value.links).toBe('https://')
    expect(state.notice.value).toContain('附件链接')
    expect(policies.previewPolicySubmission).not.toHaveBeenCalled()
    form.value.links = 'https://example.org/evidence'
    policies.savePolicyDraft.mockResolvedValue({ ...initial, recordVersion: 2 })
    policies.previewPolicySubmission.mockResolvedValue({ applicability: direct })
    policies.submitPolicy.mockResolvedValue({
      ...initial,
      status: 'PENDING',
      recordVersion: 3,
      submissionVersion: 1,
    })
    expect(await state.submit()).toBe(true)
    expect(policies.savePolicyDraft.mock.calls[0][1].attachmentInfo).toEqual([
      { type: 'LINK', url: 'https://example.org/evidence' },
    ])
  })

  it('重试时已证实原来的保存成功，直接结束且不重复写入', async () => {
    const form = ref(createForm())
    const state = usePolicyDraft(form, ref(false))
    const initial = detail('321')
    state.record.value = initial
    form.value.remark = '原保存'
    const offline = Object.assign(new Error('断网'), { kind: 'network' })
    policies.savePolicyDraft.mockRejectedValueOnce(offline)
    policies.readPolicy.mockRejectedValueOnce(offline).mockResolvedValueOnce({
      ...initial,
      recordVersion: 2,
      form: { ...initial.form, specialRemark: '原保存' },
    })
    expect(await state.saveDraft()).toBeFalsy()
    expect(await state.saveDraft()).toBe(true)
    expect(policies.savePolicyDraft).toHaveBeenCalledTimes(1)
    expect(state.hasUnsavedChanges()).toBe(false)
  })

  it('两个窗口改到备注时先保存独立修改，只有再次点保存才采用本页备注', async () => {
    const form = ref(createForm())
    const state = usePolicyDraft(form, ref(false))
    const initial = detail('321')
    const latest = {
      ...initial,
      recordVersion: 2,
      form: { ...initial.form, specialRemark: '别处备注', estimated: true },
    }
    policies.readPolicy.mockResolvedValueOnce(initial).mockResolvedValueOnce(latest)
    await state.load('321')
    form.value.remark = '本页备注'
    form.value.contentScene = true
    policies.savePolicyDraft
      .mockRejectedValueOnce(
        Object.assign(new Error('草稿已变化'), { status: 409, code: 'POLICY_VERSION_CONFLICT' }),
      )
      .mockResolvedValueOnce({ ...initial, recordVersion: 3 })
      .mockResolvedValueOnce({ ...initial, recordVersion: 4 })
    expect(await state.saveDraft()).toBeFalsy()
    expect(policies.savePolicyDraft.mock.calls[1]?.[1]).toMatchObject({
      recordVersion: 2,
      specialRemark: '别处备注',
      contentScene: true,
      estimated: true,
    })
    expect(form.value).toMatchObject({ remark: '本页备注', contentScene: true, estimated: true })
    expect(state.saveWarning.value).toContain('特别备注')
    expect(state.hasUnsavedChanges()).toBe(true)
    expect(await state.submit()).toBeFalsy()
    expect(policies.previewPolicySubmission).not.toHaveBeenCalled()
    expect(await state.saveDraft()).toBe(true)
    expect(policies.savePolicyDraft.mock.calls[2][1]).toMatchObject({
      recordVersion: 3,
      specialRemark: '本页备注',
      contentScene: true,
      estimated: true,
    })
    expect(state.hasUnsavedChanges()).toBe(false)
    expect(state.saveWarning.value).toBe('')
  })

  it.each([
    [403, 'POLICY_PLATFORM_FORBIDDEN'],
    [409, 'POLICY_REVIEWER_CHANGED'],
    [503, undefined],
  ])('提交中断 %s 后重读，回填补提原因、改期证明及仍匹配的逐段选择', async (status, code) => {
    const state = usePolicyDraft(ref({ ...createForm(), contentScene: false }), ref(false))
    policies.createPolicyDraft.mockResolvedValue(detail('321'))
    policies.savePolicyDraft.mockResolvedValue({ ...detail('321'), recordVersion: 2 })
    const preview = (token, changed = false) => {
      const applicability = matchedPreview()
      applicability.adjustmentOptions = [endOption]
      if (changed) {
        applicability.scopes[0].policies[2].auditLogId = 'another-round'
      }
      return {
        applicability,
        confirmationToken: token,
        lateSubmission: { required: true, recipientConfigured: true },
      }
    }
    const initial = preview('base')
    policies.previewPolicySubmission.mockResolvedValue(initial)
    policies.previewPolicyAdjustments
      .mockResolvedValueOnce(preview('before'))
      .mockResolvedValueOnce(preview('after', true))
    const denied = Object.assign(new Error('办理中断'), { status, code })
    policies.readPolicy.mockResolvedValue(detail('321'))
    policies.submitPolicy.mockRejectedValueOnce(denied).mockResolvedValueOnce({
      ...detail('321'),
      status: 'PENDING',
      submissionVersion: 1,
      recordVersion: 3,
    })
    const changes = [
      {
        target: endOption.target,
        endTime: '2026-12-12T12:00:00+08:00',
        reason: '两平台活动分期开办',
        attachmentInfo: [{ type: 'FILE', id: 'proof' }],
      },
    ]
    const { scope, segments } = initial.applicability.scopes[0]
    const decisions = segments.map(({ through }, index) => ({
      scope,
      through,
      choice: 'SELECT',
      selectedPolicyIds: [index ? '119' : '118'],
    }))
    const first = state.submit()
    await vi.waitFor(() => expect(state.submissionPreview.value).toBeTruthy())
    await state.submissionPreview.value.recalculate(changes)
    state.lateReason.value = '供应商补发了材料'
    state.confirmSubmission({ decisions, endAdjustments: changes, confirmationToken: 'before' })
    await first
    if (status !== 503) {
      expect(state.notice.value).toContain('办理中断')
      expect(state.conflict.value).toBe(false)
    } else {
      expect(state.conflict.value).toBe(true)
    }
    expect(state.hasUnsavedChanges()).toBe(true)

    const second = state.submit()
    await vi.waitFor(() => expect(state.submissionPreview.value).toBeTruthy())
    const latest = state.submissionPreview.value
    expect(latest.previousAdjustments).toEqual(changes)
    expect(latest.confirmationToken).toBe('after')
    expect(latest.ranges.map((range) => range.initialChoice)).toEqual([['118'], undefined])
    expect(policies.submitPolicy).toHaveBeenCalledTimes(1)
    state.confirmSubmission({
      decisions,
      endAdjustments: changes,
      confirmationToken: latest.confirmationToken,
    })
    expect(await second).toBe(true)
    expect(policies.submitPolicy.mock.calls[1][1]).toMatchObject({
      recordVersion: 2,
      confirmationToken: 'after',
      endAdjustments: changes,
      lateReason: '供应商补发了材料',
    })
    expect(state.hasUnsavedChanges()).toBe(false)
  })

  it('切换申请后清空替班失效时暂存的确认输入', async () => {
    const state = usePolicyDraft(ref({ ...createForm(), contentScene: false }), ref(false))
    const preview = { applicability: matchedPreview(), confirmationToken: 'before' }
    policies.createPolicyDraft.mockResolvedValue(detail('321'))
    policies.previewPolicySubmission.mockResolvedValue(preview)
    policies.submitPolicy.mockRejectedValueOnce(
      Object.assign(new Error('替班已结束'), {
        status: 403,
        code: 'POLICY_PLATFORM_FORBIDDEN',
      }),
    )
    const first = state.submit()
    await vi.waitFor(() => expect(state.submissionPreview.value).toBeTruthy())
    const { scope, segments } = preview.applicability.scopes[0]
    state.confirmSubmission(
      segments.map(({ through }) => ({
        scope,
        through,
        choice: 'SELECT',
        selectedPolicyIds: ['321'],
      })),
    )
    await first
    expect(state.hasUnsavedChanges()).toBe(true)

    const other = detail('322')
    other.form.contentScene = false
    policies.readPolicy.mockResolvedValue(other)
    await state.load('322')
    expect(state.hasUnsavedChanges()).toBe(false)
    policies.savePolicyDraft.mockResolvedValue({ ...other, recordVersion: 2 })
    const second = state.submit()
    await vi.waitFor(() => expect(state.submissionPreview.value).toBeTruthy())
    expect(state.submissionPreview.value.ranges.every((range) => !range.initialChoice)).toBe(true)
    state.confirmSubmission()
    await second
  })

  it.each(['REJECTED', 'WITHDRAWN'])('提交响应中断时核对同一轮已%s的结果', async (status) => {
    const form = ref({ ...createForm(), contentScene: false })
    const state = usePolicyDraft(form, ref(false))
    readPolicyReviewRound.mockResolvedValue(frozenRound(policyDraft(form.value)))
    policies.createPolicyDraft.mockResolvedValue(detail('321'))
    policies.previewPolicySubmission.mockResolvedValue({ applicability: direct })
    policies.submitPolicy.mockRejectedValue(Object.assign(new Error(), { kind: 'timeout' }))
    policies.readPolicy.mockResolvedValue({
      ...detail('321'),
      status,
      recordVersion: 3,
      submissionVersion: 1,
    })

    expect(await state.submit()).toBe(true)
    expect(state.record.value.status).toBe(status)
    expect(policies.submitPolicy).toHaveBeenCalledTimes(1)
  })

  it('冻结快照确认同一表单、逐段选单、补提和改期证明后才结束未知提交', async () => {
    const form = ref({ ...createForm(), contentScene: false, remark: '供应商已确认' })
    const state = usePolicyDraft(form, ref(false))
    const applicability = matchedPreview()
    policies.createPolicyDraft.mockResolvedValue(detail('321'))
    policies.previewPolicySubmission.mockResolvedValue({
      applicability,
      confirmationToken: 'token',
      lateSubmission: { required: true },
    })
    const { scope, segments } = applicability.scopes[0]
    const decisions = segments.map(({ through, eligiblePolicyIds }) => ({
      scope,
      through,
      choice: 'SELECT',
      selectedPolicyIds: [eligiblePolicyIds[0]],
    }))
    const change = {
      target: endOption.target,
      endTime: '2026-12-11T12:34:56+08:00',
      reason: '调整活动',
      attachmentInfo: [{ type: 'FILE', id: 'proof', originalName: '依据.pdf' }],
    }
    const round = frozenRound(policyDraft(form.value), {
      decisions: decisions
        .map(({ scope, through, selectedPolicyIds }) => ({ scope, through, selectedPolicyIds }))
        .reverse(),
      endAdjustments: [change],
    })
    round.snapshot.lateSubmission = { reason: '补发报价单' }
    readPolicyReviewRound.mockResolvedValue(round)
    policies.submitPolicy.mockRejectedValue(Object.assign(new Error(), { kind: 'network' }))
    policies.readPolicy.mockResolvedValue({
      ...detail('321'),
      status: 'PENDING',
      recordVersion: 2,
      submissionVersion: 1,
    })
    const result = state.submit()
    await vi.waitFor(() => expect(state.submissionPreview.value).toBeTruthy())
    state.lateReason.value = ' 补发报价单 '
    state.confirmSubmission({ decisions, endAdjustments: [change], confirmationToken: 'token' })
    expect(await result).toBe(true)
    expect(readPolicyReviewRound).toHaveBeenCalledWith('321', 1, expect.anything())
    expect(policies.submitPolicy).toHaveBeenCalledTimes(1)
  })

  it.each([
    ['322', 'PENDING', 1, 2],
    ['321', 'PENDING', 2, 4],
    ['321', 'PENDING', 1, 1],
    ['321', '未知状态', 1, 2],
  ])(
    '回读 %s %s 轮次 %i 版本 %i 不能确认原单本轮已提交',
    async (id, status, submissionVersion, recordVersion) => {
      const form = ref({ ...createForm(), remark: '保留本地备注', contentScene: false })
      const state = usePolicyDraft(form, ref(false))
      policies.createPolicyDraft.mockResolvedValue(detail('321'))
      policies.previewPolicySubmission.mockResolvedValue({ applicability: direct })
      policies.submitPolicy.mockRejectedValue(Object.assign(new Error(), { status: 503 }))
      policies.readPolicy.mockResolvedValue({
        ...detail(id),
        status,
        recordVersion,
        submissionVersion,
      })

      expect(await state.submit()).toBeFalsy()
      expect(state.conflict.value).toBe(true)
      expect(state.record.value.id).toBe('321')
      expect(form.value.remark).toBe('保留本地备注')
      await state.submit()
      expect(policies.submitPolicy).toHaveBeenCalledTimes(1)
      policies.readPolicy.mockResolvedValue({
        ...detail('321'),
        status: 'WITHDRAWN',
        recordVersion: 3,
        submissionVersion: 1,
      })
      readPolicyReviewRound.mockResolvedValue(frozenRound(policyDraft(form.value)))
      expect(await state.submit()).toBe(true)
      expect(state.conflict.value).toBe(false)
    },
  )

  it('直接提交回执跳过了请求版本时回读原单，不能据此清空表单', async () => {
    const form = ref({ ...createForm(), contentScene: false, remark: '本次填写' })
    const state = usePolicyDraft(form, ref(false))
    policies.createPolicyDraft.mockResolvedValue(detail('321'))
    policies.previewPolicySubmission.mockResolvedValue({ applicability: direct })
    policies.submitPolicy.mockResolvedValue({
      ...detail('321'),
      status: 'PENDING',
      recordVersion: 9,
      submissionVersion: 1,
    })
    policies.readPolicy.mockResolvedValue(detail('321'))
    expect(await state.submit()).toBeFalsy()
    expect(state.conflict.value).toBe(true)
    expect(form.value.remark).toBe('本次填写')
    expect(policies.readPolicy).toHaveBeenCalledTimes(1)
  })

  it.each(['表单', '逐段选单', '补提原因', '改期'])(
    '同一轮的快照属于另一笔提交时保留原输入（%s）',
    async (difference) => {
      const form = ref({ ...createForm(), contentScene: false, remark: '我的补贴' })
      const state = usePolicyDraft(form, ref(false))
      policies.createPolicyDraft.mockResolvedValue(detail('321'))
      policies.previewPolicySubmission.mockResolvedValue({ applicability: direct })
      policies.submitPolicy.mockRejectedValue(Object.assign(new Error(), { kind: 'timeout' }))
      const stored = policyDraft(form.value)
      const round = frozenRound(stored)
      if (difference === '表单') {
        stored.specialRemark = '另一标签页修改的补贴'
      }
      if (difference === '逐段选单') {
        round.snapshot.consent.decisions = [
          {
            scope: { perspective: 'RETAIL', platformCode: 'JD', goodsId: '42' },
            through: '2026-12-28T00:00:00+08:00',
            selectedPolicyIds: ['922'],
          },
        ]
      }
      if (difference === '补提原因') {
        round.snapshot.lateSubmission = { reason: '另一笔补提' }
      }
      if (difference === '改期') {
        round.snapshot.consent.endAdjustments = [
          { target: endOption.target, endTime: '2026-12-11T00:00:00+08:00', reason: '其他调整' },
        ]
      }
      readPolicyReviewRound.mockResolvedValue(round)
      policies.readPolicy.mockResolvedValue({
        ...detail('321'),
        form: stored,
        status: 'PENDING',
        recordVersion: 4,
        submissionVersion: 1,
      })
      expect(await state.submit()).toBeFalsy()
      expect(await state.submit()).toBeFalsy()
      expect(state.conflict.value).toBe(true)
      expect(form.value.remark).toBe('我的补贴')
      expect(policies.submitPolicy).toHaveBeenCalledTimes(1)
    },
  )

  it.each(['network', 'parse', 'timeout', 'server'])(
    '既有草稿保存回执丢失 %s，核对已保存的本轮完整输入',
    async (kind) => {
      const form = ref(createForm())
      const state = usePolicyDraft(form, ref(false))
      const previous = detail('321')
      state.record.value = previous
      form.value.remark = '拟保存内容'
      form.value.attachments = [{ type: 'FILE', id: 'file-proof', originalName: '证明.pdf' }]
      policies.savePolicyDraft.mockRejectedValue(
        Object.assign(new Error(), kind === 'server' ? { status: 500 } : { kind }),
      )
      policies.readPolicy.mockResolvedValue({
        ...previous,
        recordVersion: 2,
        form: {
          ...previous.form,
          specialRemark: '拟保存内容',
          attachmentInfo: [...form.value.attachments],
        },
      })

      expect(await state.saveDraft()).toBe(true)
      expect(state.record.value.recordVersion).toBe(2)
      expect(state.hasUnsavedChanges()).toBe(false)
      expect(policies.savePolicyDraft).toHaveBeenCalledTimes(1)
    },
  )

  it('草稿回执丢失且内容不同，再点保存时保留同项修改并提示', async () => {
    const form = ref(createForm())
    const state = usePolicyDraft(form, ref(false))
    const previous = detail('321')
    state.record.value = previous
    form.value.remark = '本地输入'
    policies.savePolicyDraft.mockRejectedValue(Object.assign(new Error(), { kind: 'network' }))
    policies.readPolicy.mockResolvedValue({
      ...previous,
      recordVersion: 2,
      form: { ...previous.form, specialRemark: '他处修改' },
    })

    expect(await state.saveDraft()).toBeFalsy()
    expect(policies.readPolicy).toHaveBeenCalledTimes(1)
    await state.saveDraft()
    expect(form.value.remark).toBe('本地输入')
    expect(policies.savePolicyDraft).toHaveBeenCalledTimes(1)
    expect(state.saveWarning.value).toContain('特别备注')
    expect(state.record.value.recordVersion).toBe(2)
    expect(state.hasUnsavedChanges()).toBe(true)
  })

  it('首存回执缺少原单标识，主动重试复用原创建标识与原请求体', async () => {
    const form = ref({ ...createForm(), remark: '初始内容' })
    const state = usePolicyDraft(form, ref(false))
    policies.createPolicyDraft.mockResolvedValueOnce({}).mockResolvedValueOnce(detail('321'))
    policies.savePolicyDraft.mockResolvedValue({ ...detail('321'), recordVersion: 2 })
    expect(await state.saveDraft()).toBeFalsy()
    expect(state.record.value).toBeNull()
    expect(policies.createPolicyDraft).toHaveBeenCalledTimes(1)
    form.value.cards = [
      {
        key: 'edited-card',
        goods: [],
        subsidies: [{ key: 's', mode: 'INVALID' }],
        platforms: {},
      },
    ]
    expect(await state.saveDraft()).toBeFalsy()
    expect(policies.createPolicyDraft).toHaveBeenCalledTimes(1)
    form.value.cards = []
    form.value.remark = '首存后修改'
    expect(await state.saveDraft()).toBe(true)
    const [first, second] = policies.createPolicyDraft.mock.calls
    expect(first[1]).toBeTruthy()
    expect(second.slice(0, 2)).toEqual(first.slice(0, 2))
    expect(first[0].specialRemark).toBe('初始内容')
    expect(policies.savePolicyDraft).toHaveBeenCalledWith(
      '321',
      expect.objectContaining({ specialRemark: '首存后修改', recordVersion: 1 }),
      expect.anything(),
    )
  })

  it('重试保存若读到不完整详情则保留输入，读到可编辑的原轮才能继续保存', async () => {
    const form = ref(createForm())
    const state = usePolicyDraft(form, ref(false))
    state.record.value = detail('321')
    form.value.remark = '本地输入'
    state.conflict.value = true
    policies.readPolicy
      .mockResolvedValueOnce({
        id: '321',
        status: 'DRAFT',
        submissionVersion: 0,
        recordVersion: 2,
      })
      .mockResolvedValueOnce({ ...detail('321'), recordVersion: 2 })

    await state.saveDraft()
    expect(policies.savePolicyDraft).not.toHaveBeenCalled()
    expect(state.record.value.recordVersion).toBe(1)
    expect(form.value.remark).toBe('本地输入')
    expect(state.conflict.value).toBe(true)
    policies.savePolicyDraft.mockResolvedValue({ ...detail('321'), recordVersion: 3 })
    expect(await state.saveDraft()).toBe(true)
    expect(state.record.value.recordVersion).toBe(3)
    expect(form.value.remark).toBe('本地输入')
  })

  it('正式提交前的草稿保存结果待核对，证实原单已保存后停留编辑，不继续写入', async () => {
    const form = ref({ ...createForm(), contentScene: false })
    const state = usePolicyDraft(form, ref(false))
    state.record.value = detail('321')
    policies.savePolicyDraft.mockResolvedValue({ ...detail('322'), recordVersion: 2 })
    policies.readPolicy.mockResolvedValue({
      ...detail('321'),
      recordVersion: 2,
      form: { ...detail('321').form, contentScene: false },
    })

    expect(await state.submit()).toBeFalsy()
    expect(state.record.value).toMatchObject({ id: '321', recordVersion: 2, status: 'DRAFT' })
    expect(policies.previewPolicySubmission).not.toHaveBeenCalled()
    expect(policies.submitPolicy).not.toHaveBeenCalled()
  })

  it('删除冲突回读本单，核对仍失败时再次操作只查状态', async () => {
    const state = usePolicyDraft(ref(createForm()), ref(false))
    const conflict = Object.assign(new Error('草稿已变化'), { status: 409 })
    policies.deletePolicyDraft.mockRejectedValue(conflict)
    policies.readPolicy
      .mockRejectedValueOnce(new Error('读取失败'))
      .mockResolvedValueOnce(detail('321'))
    await expect(state.deleteDraft('321', 1)).rejects.toThrow('草稿已变化')
    expect(policies.readPolicy).toHaveBeenCalledTimes(1)
    await expect(state.deleteDraft('321', 1)).rejects.toThrow()
    expect(policies.readPolicy).toHaveBeenCalledTimes(2)
    expect(policies.deletePolicyDraft).toHaveBeenCalledTimes(1)
  })
  it.each(['load', 'save', 'submit', 'delete'])(
    '%s 请求取消后解除禁用且不显示错误',
    async (kind) => {
      const state = usePolicyDraft(ref(createForm()), ref(false))
      const request = deferred()
      policies.readPolicy.mockReturnValue(request.promise)
      policies.createPolicyDraft.mockReturnValue(request.promise)
      policies.deletePolicyDraft.mockReturnValue(request.promise)
      const pending =
        kind === 'load'
          ? state.load('1')
          : kind === 'delete'
            ? state.deleteDraft('1', 1)
            : kind === 'submit'
              ? state.submit()
              : state.saveDraft()

      expect(state.busy.value).toBe(true)
      expect(state.locked.value).toBe(true)
      controllers[0].abort()
      request.reject(new DOMException('请求已取消', 'AbortError'))
      await pending

      expect(state.loading.value).toBe(false)
      expect(state.writing.value).toBe('')
      expect(state.busy.value).toBe(false)
      expect(state.locked.value).toBe(false)
      expect(state.notice.value).toBe('')
      expect(state.loadError.value).toBe('')
      expect(state.record.value).toBeNull()
    },
  )

  it('旧读取晚结束时保留新读取的加载状态及最终内容', async () => {
    const state = usePolicyDraft(ref(createForm()), ref(false))
    const oldRequest = deferred()
    const newRequest = deferred()
    policies.readPolicy
      .mockReturnValueOnce(oldRequest.promise)
      .mockReturnValueOnce(newRequest.promise)
    const oldLoad = state.load('1')
    const newLoad = state.load('2')
    expect(controllers[0].signal.aborted).toBe(true)

    oldRequest.resolve(detail('1'))
    expect(await oldLoad).toBe(false)
    expect(state.loading.value).toBe(true)
    expect(state.locked.value).toBe(true)
    expect(state.record.value).toBeNull()

    newRequest.resolve(detail('2'))
    expect(await newLoad).toBe(true)
    expect(state.record.value.id).toBe('2')
    expect(state.busy.value).toBe(false)
  })

  it.each(['save', 'submit', 'delete'])(
    '清理 %s 后重新保存，旧请求晚结束不会解除新请求的禁用状态',
    async (kind) => {
      const state = usePolicyDraft(ref(createForm()), ref(false))
      const oldRequest = deferred()
      const newRequest = deferred()
      policies.createPolicyDraft.mockReturnValueOnce(
        kind === 'delete' ? newRequest.promise : oldRequest.promise,
      )
      if (kind !== 'delete') {
        policies.createPolicyDraft.mockReturnValueOnce(newRequest.promise)
      }
      policies.deletePolicyDraft.mockReturnValueOnce(oldRequest.promise)
      const oldWrite =
        kind === 'delete'
          ? state.deleteDraft('1', 1)
          : kind === 'submit'
            ? state.submit()
            : state.saveDraft()
      state.clear()
      expect(controllers[0].signal.aborted).toBe(true)
      expect(state.locked.value).toBe(false)
      const newWrite = state.saveDraft()

      oldRequest.resolve(detail('1'))
      await oldWrite
      expect(state.writing.value).toBe('save')
      expect(state.busy.value).toBe(true)
      expect(state.locked.value).toBe(true)
      expect(state.record.value).toBeNull()
      expect(policies.submitPolicy).not.toHaveBeenCalled()

      newRequest.resolve(detail('2'))
      expect(await newWrite).toBe(true)
      expect(state.record.value.id).toBe('2')
      expect(state.writing.value).toBe('')
      expect(state.locked.value).toBe(false)
    },
  )
})
