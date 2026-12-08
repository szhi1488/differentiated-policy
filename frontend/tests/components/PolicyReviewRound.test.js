// @vitest-environment jsdom
import { flushPromises, mount } from '@vue/test-utils'
import { routerKey } from 'vue-router'
import { afterEach, expect, it, vi } from 'vitest'
import AttachmentDownload from '../../src/components/AttachmentDownload.vue'
import { authSession } from '../../src/composables/useAuthSession'
import PolicyReviewRoundPage from '../../src/views/reviews/PolicyReviewRoundPage.vue'
import { reviewRound } from '../fixtures/policy-review-round'
import { roleSession } from '../fixtures/role-session'

let wrapper
const push = vi.fn()
const global = { provide: { [routerKey]: { push } } }
afterEach(() => {
  wrapper?.unmount()
  vi.unstubAllGlobals()
  authSession.invalidate()
  push.mockClear()
})
const button = (label) => wrapper.findAll('button').find((node) => node.text() === label)
const details = '/api/policy-reviews/5?submissionVersion=2'
const tab = (label) => wrapper.findAll('[role="tab"]').find((node) => node.text() === label)
const periods = () => wrapper.findAll('.review-execution .el-collapse-item')
const expand = (period) => period.get('.el-collapse-item__header').trigger('click')

async function open(fetch) {
  vi.stubGlobal('fetch', fetch)
  wrapper = mount(PolicyReviewRoundPage, {
    global,
    props: { policyId: '5', submissionVersion: 2 },
  })
  await flushPromises()
}

it('按轮链接可办理获授权的到期撤销，刷新后显示整轮撤销记录并移除入口', async () => {
  const round = {
    ...reviewRound(),
    status: 'APPROVED',
    reviewStage: null,
    allowedActions: ['CANCEL'],
    executionStatus: 'EXPIRED',
  }
  await open(() => Response.json(round))
  expect(button('撤销政策')).toBeDefined()
  expect(button('终止政策')).toBeUndefined()
  round.allowedActions = []
  round.executionStatus = 'CANCELLED'
  round.executionClosure = {
    id: '92',
    action: 'CANCEL',
    previousEnd: round.snapshot.form.endTime,
    effectiveAt: round.snapshot.form.startTime,
    handledAt: '2026-12-20T12:00:00+08:00',
    actorName: '王云',
    reason: '核销范围填错',
    sourcePolicyCode: null,
    attachmentInfo: [],
  }
  window.dispatchEvent(new Event('focus'))
  await flushPromises()
  expect(button('撤销政策')).toBeUndefined()
  await tab('本轮提交内容').trigger('click')
  const detail = wrapper.get('.submission-content')
  expect(detail.text()).toContain('申请开始时间2026-11-16 00:00:00')
  await tab('撤销记录').trigger('click')
  const record = wrapper.get('[aria-label="撤销记录"]')
  expect(record.text()).toContain('撤销追溯起点2026-11-16 00:00:00')
  expect(record.text()).toContain('办理时间2026-12-20 12:00:00')
  expect(record.text()).toContain('历史补贴查询已排除本轮')
})

it('终止在截止秒办结时仍显示执行期内，停止首秒起显示已终止，原单不能再撤销', async () => {
  const round = reviewRound()
  const lastSecond = '2026-12-05T23:59:59+08:00'
  Object.assign(round, {
    status: 'APPROVED',
    reviewStage: null,
    allowedActions: ['CANCEL'],
    executionStatus: 'IN_PERIOD',
    timeHistory: { initialEnd: round.snapshot.form.endTime, currentEnd: lastSecond, changes: [] },
    executionClosure: {
      id: '93',
      action: 'TERMINATE',
      previousEnd: round.snapshot.form.endTime,
      handledAt: lastSecond,
      effectiveAt: '2026-12-06T00:00:00+08:00',
      actorName: '采购张敏',
      reason: '原活动结束',
      sourcePolicyCode: 'ZC-000052',
      attachmentInfo: [],
    },
  })
  await open(() => Response.json(round))
  expect(wrapper.get('.round-heading').text()).toContain('执行状态 · 执行期内')
  expect(button('撤销政策')).toBeUndefined()
  await tab('终止记录').trigger('click')
  const record = wrapper.get('[aria-label="终止记录"]')
  expect(record.get('header').text()).toContain('已终止')
  expect(record.text()).toContain('办理时间2026-12-05 23:59:59')
  expect(record.text()).toContain('停止执行首秒2026-12-06 00:00:00')
  round.executionStatus = 'TERMINATED'
  window.dispatchEvent(new Event('focus'))
  await flushPromises()
  expect(wrapper.get('.round-heading').text()).toContain('执行状态 · 已终止')
  expect(button('撤销政策')).toBeUndefined()
})

it('已撤回的旧轮展示撤回人、时间和原原因，冻结的原审核阶段不再提示待办', async () => {
  const round = {
    ...reviewRound(),
    status: 'WITHDRAWN',
    currentSubmissionVersion: 3,
    allowedActions: [],
    withdrawnByName: '运营小张',
    withdrawnAt: '2026-11-28T11:12:13+08:00',
    withdrawReason: '调整本轮金额',
  }
  await open(() => Response.json(round))
  const progress = wrapper.get('[aria-label="本轮审核进度"]')
  expect(progress.text()).toContain('已撤回')
  expect(progress.text()).toContain('运营小张')
  expect(progress.text()).toContain('2026-11-28 11:12:13')
  expect(progress.text()).toContain('调整本轮金额')
  expect(progress.text()).not.toContain('待初审通过')
  expect(progress.find('[aria-current="step"]').exists()).toBe(false)
  expect(button('撤回申请')).toBeUndefined()
  await tab('撤销记录').trigger('click')
  const closures = wrapper.get('[aria-label="撤销记录"]')
  expect(closures.text()).toContain('暂无撤销记录')
  expect(closures.text()).not.toContain(round.withdrawReason)
})

it('按冻结路由展示运营提交、当前审核人和待接手采购，初审退回止于该节点', async () => {
  const round = reviewRound()
  round.snapshot.lateSubmission = { reason: '活动开始后才收到品牌确认' }
  await open(() => Response.json(round))
  await tab('本轮提交内容').trigger('click')
  expect(wrapper.get('.submission-content').text()).toContain('补提原因')
  expect(wrapper.get('.submission-content').text()).toContain('活动开始后才收到品牌确认')
  const progress = () => wrapper.get('[aria-label="本轮审核进度"]')
  const stages = () =>
    progress()
      .findAll('h4')
      .map((item) => item.text())
  expect(stages()).toEqual(['运营提交', '产品运营初审', '采购终审'])
  expect(progress().text()).toContain(round.applicantName)
  expect(progress().text()).toContain('2026-11-23 09:01:02')
  expect(progress().get('[aria-current="step"]').text()).toContain('周晨')
  expect(progress().text()).toContain('待初审通过')

  Object.assign(round, { status: 'REJECTED', rejectedAtStage: 'PRODUCT_REVIEW', reviewStage: null })
  Object.assign(round.productReviewers[0], {
    decision: 'REJECT',
    reason: '请确认叠加金额',
    decidedAt: '2026-11-23T10:11:12+08:00',
  })
  window.dispatchEvent(new Event('focus'))
  await flushPromises()
  expect(stages()).toEqual(['运营提交', '产品运营初审'])
  expect(progress().text()).toContain('请确认叠加金额')
  expect(progress().text()).toContain('2026-11-23 10:11:12')
})

it('直达采购时仅显示运营提交和指派采购', async () => {
  const round = reviewRound()
  Object.assign(round, {
    reviewStage: 'PURCHASE_REVIEW',
    requiresProductReview: false,
    productReviewers: [],
    changeSummary: null,
  })
  await open(() => Response.json(round))
  const progress = wrapper.get('[aria-label="本轮审核进度"]')
  expect(progress.findAll('h4').map((item) => item.text())).toEqual(['运营提交', '采购终审'])
  expect(progress.get('[aria-current="step"]').text()).toContain('陈杉')
  expect(progress.text()).not.toContain('待初审通过')
})

it('逐段呈现原拟名单、商品、核销和补贴，并将表单与调整证明固定到所查轮次', async () => {
  await open(() => Response.json(reviewRound()))
  expect(wrapper.find('.change-policies').exists()).toBe(false)
  expect(wrapper.find('.submission-content').exists()).toBe(false)
  await expand(periods()[0])
  const changes = wrapper.get('[aria-label="逐段执行依据"]').text()
  for (const word of [
    '原执行名单',
    '拟执行名单',
    'ZC-000005',
    'ZC-000004',
    '第 3 轮',
    '初雪白',
    '指定数量 0',
    '12.50%',
    '到手价',
    '销售维度',
    '2026-12-16 00:00:00',
  ]) {
    expect(changes).toContain(word)
  }
  expect(changes).not.toContain('申请人已选')
  expect(periods()[0].findAll('.change-policy')).toHaveLength(2)
  await tab('本轮提交内容').trigger('click')
  expect(wrapper.findAllComponents(AttachmentDownload).map((file) => file.props('url'))).toEqual([
    '/api/policy-reviews/5/attachments/file-2/content?submissionVersion=2',
    '/api/policy-reviews/5/attachments/proof-2/content?submissionVersion=2',
  ])
})

it('本轮依据按原单显示连续叠加时段，另列随单延期的原截止、新截止和原因', async () => {
  const round = reviewRound()
  const change = round.changes[0]
  const [source, current] = change.after
  const oldEnd = '2027-01-10T00:00:00+08:00'
  const mainEnd = '2027-01-13T00:00:00+08:00'
  const newEnd = '2027-01-16T00:00:00+08:00'
  change.from = '2027-01-01T00:00:00+08:00'
  change.through = mainEnd
  change.candidates = [source, current]
  const consent = round.snapshot.consent
  consent.endAdjustments = [
    {
      target: { policyId: source.policyId, previousEnd: oldEnd },
      endTime: newEnd,
      reason: '活动延长',
    },
  ]
  consent.decisions = [
    { scope: change.scope, from: change.from, through: oldEnd, selectedPolicyIds: ['4', '5'] },
    {
      scope: change.scope,
      from: '2027-01-10T00:00:01+08:00',
      through: mainEnd,
      selectedPolicyIds: ['extension:5:4', '5'],
    },
  ]
  await open(() => Response.json(round))
  expect(periods()).toHaveLength(1)
  const [period] = periods()
  expect(period.findAll('time').map((item) => item.text())).toEqual([
    '2027-01-01 00:00:00',
    '2027-01-13 00:00:00',
  ])
  await expand(period)
  expect(period.findAll('.change-policy h3').map((item) => item.text())).toEqual([
    'ZC-000004 第 3 轮',
    'ZC-000005 第 2 轮',
  ])
  await tab('本轮提交内容').trigger('click')
  const adjustment = wrapper.get('.policy-end-changes article')
  expect(adjustment.text()).toContain('ZC-000004')
  expect(adjustment.text()).toContain('原截止 2027-01-10 00:00:00 → 延长至 2027-01-16 00:00:00')
  expect(adjustment.text()).toContain('活动延长')
})

it('每个时段逐单显示原执行、拟执行和未选名单归属，条款只展示一次', async () => {
  const round = reviewRound()
  const change = round.changes[0]
  const [original, alternative] = change.after
  change.candidates = [original, alternative]
  Object.assign(change, { kind: 'UNCHANGED', after: [original], added: [] })
  round.changes.push({
    ...change,
    from: change.through,
    kind: 'REPLACEMENT',
    after: [alternative],
    retained: [],
    removed: [original],
    added: [alternative],
  })
  await open(() => Response.json(round))
  const [retained, replaced] = periods()
  await expand(retained)
  const [before, omitted] = retained.findAll('.change-policy')
  expect(before.text()).toContain(original.policyCode)
  expect(before.text()).toContain('原执行名单')
  expect(before.text()).toContain('拟执行名单（申请人已选）')
  expect(before.text()).not.toContain(alternative.policyCode)
  for (const text of [
    '申请人未选的候选政策',
    alternative.policyCode,
    '12.50%',
    '到手价',
    '初雪白',
  ]) {
    expect(omitted.text()).toContain(text)
  }
  expect(omitted.text()).not.toContain(original.policyCode)
  await expand(replaced)
  const replacedOmitted = replaced.findAll('.change-policy')[0]
  expect(replacedOmitted.text()).toContain(original.policyCode)
  expect(replacedOmitted.text()).toContain('原执行名单')
  expect(replacedOmitted.text()).toContain('申请人未选的候选政策')
  expect(replacedOmitted.findAll('.change-selection')).toHaveLength(1)
})

it.each(['RETAIL', 'BILLION'])(
  '%s 同配置同条款的普通颜色合并显示，补贴有差异的颜色单列，重新核对保留展开状态',
  async (perspective) => {
    const round = reviewRound()
    const source = round.changes[0]
    const newColor = (goodsId, colorName) => {
      const segment = structuredClone(source)
      segment.perspective = perspective
      segment.scope.perspective = perspective
      segment.scope.goodsId = goodsId
      for (const policy of [...segment.before, ...segment.after, ...segment.candidates]) {
        const [row] = policy.selections
        row.cardType = 'COMMON'
        row.quantity = null
        Object.assign(row.products[0], { goodsId, colorName, goodsName: '测试机型 ' + colorName })
      }
      return segment
    }
    const different = newColor('102', '奇遇喵')
    different.after[1].selections[0].subsidy.ratio = '8.00'
    round.changes = [newColor('100', '初雪白'), newColor('101', '可可棕'), different]
    round.changeSummary.summary = '重复的逐段文字摘要'
    await open(() => Response.json(round))
    const [combined, separate] = periods()
    expect(periods()).toHaveLength(2)
    expect(combined.get('.change-heading').text()).toContain('初雪白、可可棕（2 件）')
    expect(separate.get('.change-heading').text()).toContain('奇遇喵')
    expect(wrapper.text()).not.toContain('重复的逐段文字摘要')
    await expand(combined)
    expect(combined.findAll('.change-policy')).toHaveLength(2)
    expect(combined.get('.scope-products ul').text()).toContain('商品 ID 101')
    await tab('本轮提交内容').trigger('click')
    window.dispatchEvent(new Event('focus'))
    await flushPromises()
    expect(tab('本轮提交内容').attributes('aria-selected')).toBe('true')
    await tab('逐段执行依据').trigger('click')
    expect(combined.get('.el-collapse-item__header').attributes('aria-expanded')).toBe('true')
  },
)

it('产品运营能从审核详情返回我的初审记录', async () => {
  authSession.setLogin({ user: { id: '3', ...roleSession('PRODUCT_OPS') } })
  await open(() => Response.json(reviewRound()))
  await button('返回初审记录').trigger('click')
  expect(push).toHaveBeenCalledWith({ name: 'product-history' })
})

it.each([
  ['APPROVE', '初审通过', null],
  ['REJECT', '初审拒绝', '请核对原政策补贴'],
])('本人签署的 %s 默认读取对应轮次的简要卡片', async (decision, label, reason) => {
  authSession.setLogin({ user: { id: '3', ...roleSession('PRODUCT_OPS') } })
  const round = reviewRound()
  round.productRecord = {
    reviewerName: '周晨',
    decision,
    reason,
    decidedAt: '2026-11-23T10:11:12+08:00',
    evidence: {
      groups: [
        {
          decision: '拟叠加执行',
          policyNames: ['ZC-000004', 'ZC-000005'],
          scope: 'Reno17 Pro 12GB+256GB 整组配置',
          period: '得物零售 · 2026-11-16 00:00:00 至 2026-12-16 00:00:00',
          includesApplication: true,
          removedPolicyNames: [],
          policies: [
            { name: 'ZC-000004', role: '原政策', terms: '地补 · 固定补贴 20 元/台' },
            {
              name: 'ZC-000005',
              role: '本次申请',
              terms: '国补 · 到手价 × 12.50%',
              application: true,
            },
          ],
        },
      ],
      remainingGroups: 0,
      adjustments: [],
      remainingAdjustments: 0,
    },
  }
  round.currentSubmissionVersion = 3
  if (decision === 'APPROVE') {
    round.status = 'APPROVED'
    round.executionStatus = 'TERMINATED'
    round.allowedActions = []
  }
  await open(() => Response.json(round))
  const card = wrapper.get('[aria-label="本轮初审记录"]')
  if (decision === 'APPROVE') {
    expect(card.text()).toContain('已终止')
  }
  for (const expected of [
    label,
    '第 2 轮',
    '周晨',
    '2026-11-23 10:11:12',
    '拟叠加执行',
    '得物零售',
    '本次申请',
    '到手价 × 12.50%',
    round.snapshot.applicantName,
  ]) {
    expect(card.text()).toContain(expected)
  }
  if (reason) {
    expect(card.get('.record-reason').text()).toContain(reason)
  } else {
    expect(card.find('.record-reason').exists()).toBe(false)
  }
  expect(tab('本轮提交内容')).toBeUndefined()
  expect(button('通过')).toBeUndefined()
  expect(button('拒绝')).toBeUndefined()
  await button('查看完整依据').trigger('click')
  await tab('本轮提交内容').trigger('click')
  expect(wrapper.text()).toContain('第2轮附件.pdf')
  await button('返回简要记录').trigger('click')
  expect(wrapper.get('[aria-label="本轮初审记录"]').text()).toContain(label)
  await button('返回初审记录').trigger('click')
  expect(push).toHaveBeenCalledWith({ name: 'product-history', query: { policyId: '5' } })
})

it('运营只在卡片上确认，查看本轮依据及返回详情页均不提交决定', async () => {
  const round = reviewRound()
  const fetch = vi.fn(() => Response.json(round))
  await open(fetch)
  expect(wrapper.text()).toContain('请回到飞书私聊审核卡确认本轮申请')
  expect(wrapper.find('textarea').exists()).toBe(false)
  for (const label of ['同意，转采购', '退回修改', '驳回', '终审通过']) {
    expect(button(label)).toBeUndefined()
  }
  round.reviewStage = 'PURCHASE_REVIEW'
  round.allowedActions = ['APPROVE', 'REJECT']
  window.dispatchEvent(new Event('focus'))
  await flushPromises()
  expect(wrapper.text()).toContain('当前环节为采购终审')
  expect(button('终审通过')).toBeUndefined()
  expect(fetch.mock.calls.every(([path, options]) => path === details && !options.method)).toBe(
    true,
  )
})

it('仍能按轮读取全部冻结的截止调整、历史退回节点及签署意见', async () => {
  const round = reviewRound()
  round.changes = []
  round.status = 'REJECTED'
  round.reviewStage = null
  round.rejectedAtStage = 'PURCHASE_REVIEW'
  round.productReviewers = []
  const submitted = round.snapshot.consent.endAdjustments[0]
  round.adjustments = [
    submitted,
    {
      target: { policyId: '16', previousEnd: submitted.target.previousEnd },
      endTime: submitted.endTime,
      extension: false,
    },
  ]
  Object.assign(round.purchaseReviewers[0], {
    memberStatus: 'HANDLED',
    decision: 'REJECT',
    reason: '请修改补贴',
    decidedAt: '2026-11-23T12:34:50+08:00',
  })
  await open(() => Response.json(round))
  const changes = wrapper.get('.policy-end-changes')
  expect(changes.findAll('article')).toHaveLength(2)
  expect(changes.text()).toContain('ZC-000016')
  expect(changes.text()).toContain('活动提前结束')
  expect(wrapper.text()).toContain('采购终审退回给原申请人测试申请人')
  expect(wrapper.get('.member-reason').text()).toBe('请修改补贴')
  expect(button('驳回')).toBeUndefined()
})

it('历史轮只读，节点变化重新核对，转发给不可见用户时显示服务端错误', async () => {
  const round = reviewRound()
  round.currentSubmissionVersion = 3
  let visible = true
  await open(() =>
    visible
      ? Response.json(round)
      : Response.json({ message: '未找到可查看的提交轮次。' }, { status: 404 }),
  )
  expect(wrapper.text()).toContain('已有新一轮')
  expect(button('同意，转采购')).toBeUndefined()
  round.currentSubmissionVersion = 2
  round.reviewStage = 'PURCHASE_REVIEW'
  window.dispatchEvent(new Event('focus'))
  await flushPromises()
  expect(wrapper.text()).toContain('此链接仅供查看')
  expect(button('同意，转采购')).toBeUndefined()
  visible = false
  await wrapper.setProps({ submissionVersion: 1 })
  await flushPromises()
  expect(wrapper.text()).toContain('未找到可查看的提交轮次')
  expect(wrapper.text()).not.toContain('ZC-000005')
})
