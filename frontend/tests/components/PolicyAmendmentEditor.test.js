// @vitest-environment jsdom
import { flushPromises, mount } from '@vue/test-utils'
import { afterEach, expect, it, vi } from 'vitest'
import Editor from '../../src/views/admin/policies/PolicyAmendmentEditor.vue'
import { groupedPolicyDetail } from '../fixtures/admin-policy-history'
let wrapper
afterEach(() => {
  wrapper?.unmount()
  document.body.innerHTML = ''
})

function approved() {
  const detail = groupedPolicyDetail()
  detail.canAmend = true
  detail.policy.status = 'APPROVED'
  detail.audit.auditStatus = 'APPROVED'
  detail.snapshot.goods[0].onSale = false
  detail.timeHistory = {
    initialEnd: detail.snapshot.form.endTime,
    currentEnd: '2026-12-12T12:34:56+08:00',
    changes: [],
  }
  return detail
}

async function open(detail = approved(), overrides = {}) {
  const callbacks = {
    previewChange: vi.fn(),
    confirmScope: vi.fn(),
    saveChange: vi.fn().mockResolvedValue(undefined),
    reloadDetail: vi.fn(),
    ...overrides,
  }
  wrapper = mount(Editor, {
    props: { detail, ...callbacks },
    attachTo: document.body,
    global: { stubs: { teleport: true } },
  })
  await flushPromises()
  return callbacks
}

const button = (label) => wrapper.findAll('button').find((node) => node.text() === label)
const inputs = (label) => wrapper.findAll(`input[aria-label="${label}"]`)
const input = (label) => inputs(label)[0]
const click = async (label) => {
  const action = button(label)
  expect(action, label).toBeDefined()
  await action.trigger('click')
  await flushPromises()
}

it('逐项显示原值，可还原单个字段并按实际差异更新保存动作', async () => {
  await open()
  const summary = () => wrapper.find('[aria-label="修改状态"]').text()
  expect(summary()).toBe('尚未修改')
  await input('固定补贴金额').setValue('75')
  await input('截止时间').setValue('2026-12-13T12:34:56')
  expect(summary()).toContain('已修改 2 项')
  const fixed = input('固定补贴金额')
  expect(document.getElementById(fixed.attributes('aria-describedby')).textContent).toContain(
    '原值 50.00 元',
  )
  await wrapper.get('button[aria-label="还原截止时间"]').trigger('click')
  expect(summary()).toContain('已修改 1 项')
  expect(button('保存修改').element.disabled).toBe(false)
  expect(button('核对叠加范围')).toBeUndefined()
  expect(fixed.element.value).toBe('75')
  await wrapper.get('button[aria-label="还原固定补贴金额"]').trigger('click')
  expect(summary()).toBe('尚未修改')
  expect(button('保存修改').element.disabled).toBe(true)
  expect(document.activeElement).toBe(fixed.element)
})

it('普通卡按原单机型及配置各显示一次，展开核对冻结的颜色和商品编号时保留补贴输入', async () => {
  const detail = approved()
  const card = detail.snapshot.form.goodsForm.cards[0]
  for (const [goodsId, spuId, rom] of [
    ['201', '10', '256GB'],
    ['202', '10', '512GB'],
    ['203', '12', '256GB'],
  ]) {
    detail.snapshot.goods.push({ ...detail.snapshot.goods[0], goodsId, spuId, rom })
    card.targets.push({ ...card.targets[0], goodsId, spuId, rom })
  }
  detail.snapshot.goods.push({ ...detail.snapshot.goods[0], goodsId: '900', colorName: '后来新增' })
  await open(detail)
  const first = wrapper.get('[aria-label="商品卡"]')
  expect(first.findAll('input[aria-label="固定补贴金额"]')).toHaveLength(1)
  const groups = first.findAll('details')
  expect(groups).toHaveLength(3)
  expect(groups.map((group) => group.get('summary').text())).toEqual([
    expect.stringMatching(/Reno17 Pro.*12GB\+256GB.*整组配置.*4 件商品/),
    expect.stringMatching(/Reno17 Pro.*12GB\+512GB.*整组配置.*1 件商品/),
    expect.stringMatching(/Reno17 Pro.*12GB\+256GB.*整组配置.*1 件商品/),
  ])
  const [group] = groups
  expect(group.element.open).toBe(false)
  expect(group.get('summary').text()).not.toContain('可可棕')
  await input('固定补贴金额').setValue('78.5')
  await group.get('summary').trigger('click')
  expect(group.element.open).toBe(true)
  const cells = group.findAll('tbody tr').map((row) => row.findAll('td').map((cell) => cell.text()))
  expect(cells).toEqual([
    ['可可棕', '100'],
    ['初雪白', '101'],
    ['奇遇喵', '102'],
    ['可可棕', '201'],
  ])
  expect(first.text()).not.toContain('后来新增')
  expect(groups[1].element.open).toBe(false)
  await group.get('summary').trigger('click')
  expect(group.element.open).toBe(false)
  expect(input('固定补贴金额').element.value).toBe('78.5')
})

it('指定卡直接列所选商品，即使本轮普通卡已确认整组', async () => {
  const detail = approved()
  detail.snapshot.form.goodsForm.cards[1].cardType = 'SPECIFIED'
  await open(detail)
  const specified = wrapper.findAll('[aria-label="商品卡"]')[1]
  expect(specified.text()).toContain('指定适用机型')
  expect(specified.find('details').exists()).toBe(false)
  expect(specified.get('table').text()).toContain('103')
  expect(specified.get('table').text()).toContain('可可棕')
  expect(specified.text()).not.toContain('整组配置')
})

it('缺少整组确认的快照按配置展示已选商品，不从件数推定整组', async () => {
  const detail = approved()
  delete detail.snapshot.wholeConfigurationSelection
  await open(detail)
  const first = wrapper.get('[aria-label="商品卡"]')
  expect(first.get('summary').text()).toContain('已选商品')
  expect(first.get('summary').text()).toContain('3 件商品')
  expect(first.text()).not.toContain('整组配置')
})

it('多配置卡按组展开其余配置，展开或收起不重置补贴输入', async () => {
  const detail = approved()
  const card = detail.snapshot.form.goodsForm.cards[0]
  for (const id of ['204', '205', '206', '207']) {
    detail.snapshot.goods.push({ ...detail.snapshot.goods[0], goodsId: id, spuId: id })
    card.targets.push({ ...card.targets[0], goodsId: id, spuId: id })
  }
  await open(detail)
  const first = wrapper.get('[aria-label="商品卡"]')
  expect(first.findAll('details')).toHaveLength(4)
  await input('固定补贴金额').setValue('28')
  await click('展开其余 1 组配置')
  expect(first.findAll('details')).toHaveLength(5)
  await click('收起配置')
  expect(first.findAll('details')).toHaveLength(4)
  expect(input('固定补贴金额').element.value).toBe('28')
})

it('输入错误标在对应方案字段旁，修正后即可保存', async () => {
  await open()
  const fixed = inputs('固定补贴金额')[1]
  await fixed.setValue('-1')
  expect(fixed.attributes('aria-invalid')).toBe('true')
  const descriptions = fixed
    .attributes('aria-describedby')
    .split(' ')
    .map((id) => document.getElementById(id).textContent)
  expect(descriptions).toContain('固定补贴金额须为非负数，整数最多 8 位，小数最多 2 位。')
  expect(inputs('固定补贴金额')[0].attributes('aria-invalid')).not.toBe('true')
  await fixed.setValue('27.5')
  expect(fixed.attributes('aria-invalid')).not.toBe('true')
  expect(button('保存修改').element.disabled).toBe(false)
})

it('用原轮商品及其全部关联平台定位方案，仅向原卡片写入实际修改的字段', async () => {
  const detail = approved()
  detail.snapshot.form.goodsForm.cards[0].subsidyPlans.push({
    key: 'unused',
    subsidyMode: 'FIXED',
    fixedAmount: '999.00',
  })
  const { saveChange, previewChange } = await open(detail)
  const cards = wrapper.findAll('[aria-label="商品卡"]')
  expect(cards).toHaveLength(2)
  for (const name of ['Reno17 Pro', '12GB+256GB', '可可棕', '初雪白', '奇遇喵']) {
    expect(cards[0].text()).toContain(name)
  }
  for (const name of ['12GB+512GB', '快手', '招行']) {
    expect(cards[1].text()).toContain(name)
  }
  expect(inputs('固定补贴金额').map((node) => node.element.value)).toEqual(['50.00', '10.00'])
  expect(input('开始时间').element.value).toContain('2026-11-16T00:00')
  expect(input('截止时间').element.value.replace(/\.0+$/, '')).toBe('2026-12-12T12:34:56')
  await inputs('固定补贴金额')[0].setValue('50.0')
  expect(button('保存修改').element.disabled).toBe(true)
  await inputs('固定补贴金额')[1].setValue('0.01')
  await input('补贴比例').setValue('25')
  await input('每台补贴上限').setValue('99999999.99')
  await click('保存修改')
  expect(previewChange).not.toHaveBeenCalled()
  expect(saveChange).toHaveBeenCalledExactlyOnceWith(
    {
      recordVersion: 4,
      submissionVersion: 2,
      subsidyEdits: [
        { cardKey: 'common-0', planKey: 'ratio', field: 'maxSubsidyAmount', value: '99999999.99' },
        { cardKey: 'common-1', planKey: 'fixed', field: 'fixedAmount', value: '0.01' },
      ],
    },
    expect.any(String),
    expect.any(AbortSignal),
  )
  expect(wrapper.emitted('saved')).toHaveLength(1)
  expect(detail.snapshot.form.goodsForm.cards[1].subsidyPlans[0].fixedAmount).toBe('10.00')
})

it('校验原方式的金额和比例精度，同时允许变更比例方案的计算基数', async () => {
  const { saveChange } = await open()
  for (const [label, invalid] of [
    ['固定补贴金额', '1.001'],
    ['补贴比例', '1000'],
    ['每台补贴上限', '-1'],
  ]) {
    const field = input(label)
    const original = field.element.value
    await field.setValue(invalid)
    expect(button('保存修改').element.disabled).toBe(true)
    expect(wrapper.get('[role="alert"]').text()).toContain(label)
    await field.setValue(original)
  }
  await wrapper.get('select[aria-label="计算基数"]').setValue('HAND_PRICE')
  await click('保存修改')
  expect(saveChange.mock.calls[0][0].subsidyEdits).toEqual([
    { cardKey: 'common-0', planKey: 'ratio', field: 'priceBase', value: 'HAND_PRICE' },
  ])
})

const asOf = '2026-12-02T12:00:00+08:00'
const before = '2026-11-20T09:15:07+08:00'
const through = '2026-11-21T18:37:43+08:00'
function segment(key, values = {}) {
  return {
    key,
    platformCode: 'JD',
    scopeLabel: 'Reno17 Pro · 12GB+256GB · 初雪白',
    from: before,
    through,
    rangeKind: 'RETAINED',
    beforePolicyCodes: ['ZC-000005'],
    afterPolicyCodes: ['ZC-000005'],
    selectable: false,
    candidates: [],
    groups: [],
    selectedPolicyIds: [],
    ...values,
  }
}
const candidates = ['5', '9', '11'].map((id) => ({ id, policyCode: 'ZC-' + id.padStart(6, '0') }))
const choiceSegment = (groups) =>
  segment('choices', {
    selectable: true,
    selectedPolicyIds: ['5'],
    candidates,
    groups,
  })
const checkChoice = async (code, value) => {
  const label = wrapper.findAll('label').find((item) => item.text() === code)
  expect(label, code).toBeDefined()
  await label.get('input[type="checkbox"]').setValue(value)
}

it('按秒核对改前改后全部时段，零售同组互斥，确认执行名单后另行确认覆盖', async () => {
  const detail = approved()
  detail.amendmentPeriod = { startTime: before, endTime: '2026-12-12T12:15:31+08:00' }
  const segments = [
    choiceSegment([{ policyIds: ['5', '9'] }, { policyIds: ['11'] }]),
    segment('new', { platformCode: 'TMALL', rangeKind: 'ADDED', beforePolicyCodes: [] }),
    segment('old', { platformCode: 'TAOBAO', rangeKind: 'REMOVED', afterPolicyCodes: [] }),
  ]
  const { previewChange, confirmScope, saveChange } = await open(detail, {
    previewChange: vi.fn().mockResolvedValue({ scopeToken: 'scope-1', asOf, segments }),
    confirmScope: vi.fn().mockResolvedValue({
      confirmationToken: 'confirmed-1',
      asOf,
      segments: [
        { ...segments[0], afterPolicyCodes: ['ZC-000009', 'ZC-000011'] },
        ...segments.slice(1),
      ],
    }),
  })
  expect(input('开始时间').element.value).toContain('2026-11-20T09:15:07')
  expect(input('截止时间').element.value).toContain('2026-12-12T12:15:31')
  await input('固定补贴金额').setValue('0')
  await input('开始时间').setValue('2026-11-19T10:00')
  await input('截止时间').setValue('2026-12-11T23:59:59')
  expect(button('保存修改')).toBeUndefined()
  await click('核对叠加范围')
  const body = {
    recordVersion: 4,
    submissionVersion: 2,
    subsidyEdits: [{ cardKey: 'common-0', planKey: 'fixed', field: 'fixedAmount', value: '0' }],
    startTime: '2026-11-19T10:00:00+08:00',
    endTime: '2026-12-11T23:59:59+08:00',
  }
  expect(previewChange).toHaveBeenCalledExactlyOnceWith(body, expect.any(AbortSignal))
  const scope = wrapper.get('[aria-label="执行范围"]')
  for (const value of [
    '京东',
    '天猫',
    '淘宝',
    '初雪白',
    '保留时段',
    '新增时段',
    '移出时段',
    '2026-11-20 09:15:07',
    '2026-11-21 18:37:43',
  ]) {
    expect(scope.text()).toContain(value)
  }
  await checkChoice('ZC-000005', false)
  expect(button('确认叠加范围').element.disabled).toBe(true)
  await checkChoice('ZC-000005', true)
  await checkChoice('ZC-000009', true)
  await checkChoice('ZC-000011', true)
  expect(scope.findAll('[aria-label="拟采用政策"]')[0].text()).toBe('ZC-000009、ZC-000011')
  const selectedBody = {
    ...body,
    scopeToken: 'scope-1',
    selections: [{ key: 'choices', selectedPolicyIds: ['9', '11'] }],
  }
  await click('确认叠加范围')
  expect(confirmScope).toHaveBeenCalledExactlyOnceWith(selectedBody, expect.any(AbortSignal))
  expect(saveChange).not.toHaveBeenCalled()
  expect(wrapper.get('[aria-label="执行范围"]').find('input').exists()).toBe(false)
  expect(wrapper.get('[aria-label="执行范围"]').text()).toContain('ZC-000009、ZC-000011')
  expect(wrapper.get('[aria-label="本次修改"]').text()).toContain('50.00 元')
  await click('确认覆盖并保存')
  expect(saveChange).toHaveBeenCalledExactlyOnceWith(
    { ...selectedBody, confirmationToken: 'confirmed-1' },
    expect.any(String),
    expect.any(AbortSignal),
  )
})

it.each([
  ['只有缩期', [segment('old', { rangeKind: 'REMOVED', afterPolicyCodes: [] })]],
  ['没有交叉', []],
])('%s 时也必须核对范围并最终确认，且只传实际修改的时间字段', async (_, segments) => {
  const { previewChange, confirmScope, saveChange } = await open(approved(), {
    previewChange: vi.fn().mockResolvedValue({ scopeToken: 'scope', asOf, segments }),
    confirmScope: vi.fn().mockResolvedValue({ confirmationToken: 'confirmed', asOf, segments }),
  })
  await input('截止时间').setValue('2026-11-15T23:59:59')
  expect(button('核对叠加范围').element.disabled).toBe(true)
  await input('截止时间').setValue('2026-12-10T07:08:09')
  await click('核对叠加范围')
  expect(previewChange.mock.calls[0][0]).toEqual({
    recordVersion: 4,
    submissionVersion: 2,
    subsidyEdits: [],
    endTime: '2026-12-10T07:08:09+08:00',
  })
  expect(button('确认覆盖并保存')).toBeUndefined()
  await click('确认叠加范围')
  expect(confirmScope.mock.calls[0][0].selections).toEqual([])
  expect(saveChange).not.toHaveBeenCalled()
  await click('确认覆盖并保存')
  expect(saveChange).toHaveBeenCalledOnce()
})

it('百亿候选可叠加选择，返回修改后重新获取范围与确认凭据', async () => {
  const detail = approved()
  detail.snapshot.form.perspective = 'BILLION'
  const segments = [choiceSegment([])]
  const { previewChange, confirmScope, saveChange } = await open(detail, {
    previewChange: vi
      .fn()
      .mockResolvedValueOnce({ scopeToken: 'previous-scope', asOf, segments })
      .mockResolvedValueOnce({ scopeToken: 'current-scope', asOf, segments }),
    confirmScope: vi
      .fn()
      .mockResolvedValue({ confirmationToken: 'previous-acceptance', asOf, segments }),
  })
  await input('开始时间').setValue('2026-11-15T09:00:00')
  await click('核对叠加范围')
  await checkChoice('ZC-000009', true)
  await click('确认叠加范围')
  expect(confirmScope.mock.calls[0][0].selections).toEqual([
    { key: 'choices', selectedPolicyIds: ['5', '9'] },
  ])
  await click('返回编辑')
  await input('开始时间').setValue('2026-11-14T08:00:00')
  await click('核对叠加范围')
  expect(previewChange.mock.calls[1][0].startTime).toBe('2026-11-14T08:00:00+08:00')
  expect(button('确认覆盖并保存')).toBeUndefined()
  expect(saveChange).not.toHaveBeenCalled()
})

const conflict = () => Object.assign(new Error('政策或采用范围已变化。'), { status: 409 })

it('并发冲突保留输入，核对原值、最新值及拟改值后，仅覆盖管理员主动修改的字段', async () => {
  const fresh = approved()
  fresh.policy.recordVersion = 5
  fresh.snapshot.form.goodsForm.cards[0].subsidyPlans[1].fixedAmount = '61.00'
  fresh.snapshot.form.goodsForm.cards[0].subsidyPlans[0].ratio = '33.33'
  fresh.timeHistory.currentEnd = '2026-12-11T12:00:05+08:00'
  const { saveChange, reloadDetail } = await open(approved(), {
    saveChange: vi.fn().mockRejectedValueOnce(conflict()).mockResolvedValueOnce(undefined),
    reloadDetail: vi.fn().mockResolvedValue(fresh),
  })
  await input('固定补贴金额').setValue('72.45')
  await click('保存修改')
  expect(wrapper.emitted('saved')).toBeUndefined()
  expect(input('固定补贴金额').element.value).toBe('72.45')
  expect(button('保存修改')).toBeUndefined()
  expect(reloadDetail).not.toHaveBeenCalled()
  await click('读取最新版本')
  expect(reloadDetail).toHaveBeenCalledExactlyOnceWith(expect.any(AbortSignal))
  const comparison = wrapper.get('[aria-label="版本核对"]').text()
  for (const text of ['固定补贴金额', '50.00 元', '61.00 元', '72.45 元']) {
    expect(comparison).toContain(text)
  }
  expect(button('保存修改')).toBeUndefined()
  await click('采用最新版本继续编辑')
  expect(saveChange).toHaveBeenCalledTimes(1)
  expect(input('补贴比例').element.value).toBe('33.33')
  expect(input('截止时间').element.value).toContain('2026-12-11T12:00:05')
  expect(input('固定补贴金额').element.value).toBe('72.45')
  await click('保存修改')
  expect(saveChange.mock.calls[1][0]).toEqual({
    recordVersion: 5,
    submissionVersion: 2,
    subsidyEdits: [{ cardKey: 'common-0', planKey: 'fixed', field: 'fixedAmount', value: '72.45' }],
  })
  expect(saveChange.mock.calls[0][1]).not.toBe(saveChange.mock.calls[1][1])
})

it('改期保存冲突后按最新预览重核，仍相同的时段保留原勾选，凭据重新生成', async () => {
  const fresh = approved()
  fresh.policy.recordVersion = 5
  const segments = [choiceSegment([])]
  const { previewChange, confirmScope, saveChange } = await open(approved(), {
    previewChange: vi
      .fn()
      .mockResolvedValueOnce({ scopeToken: 'first', asOf, segments })
      .mockResolvedValueOnce({ scopeToken: 'second', asOf, segments: structuredClone(segments) }),
    confirmScope: vi
      .fn()
      .mockResolvedValueOnce({ confirmationToken: 'old', asOf, segments })
      .mockResolvedValueOnce({ confirmationToken: 'fresh', asOf, segments }),
    saveChange: vi.fn().mockRejectedValueOnce(conflict()).mockResolvedValue(undefined),
    reloadDetail: vi.fn().mockResolvedValue(fresh),
  })
  await input('截止时间').setValue('2026-12-10T09:10:11')
  await click('核对叠加范围')
  await checkChoice('ZC-000009', true)
  await click('确认叠加范围')
  await click('确认覆盖并保存')
  expect(input('截止时间').element.value).toContain('2026-12-10T09:10:11')
  await click('读取最新版本')
  await click('采用最新版本继续编辑')
  expect(button('确认覆盖并保存')).toBeUndefined()
  await click('核对叠加范围')
  expect(previewChange.mock.calls[1][0].recordVersion).toBe(5)
  expect(wrapper.get('[aria-label="拟采用政策"]').text()).toBe('ZC-000005、ZC-000009')
  await click('确认叠加范围')
  expect(confirmScope.mock.calls[1][0].scopeToken).toBe('second')
  await click('确认覆盖并保存')
  expect(saveChange.mock.calls[1][0]).toEqual({
    recordVersion: 5,
    submissionVersion: 2,
    subsidyEdits: [],
    endTime: '2026-12-10T09:10:11+08:00',
    scopeToken: 'second',
    confirmationToken: 'fresh',
    selections: [{ key: 'choices', selectedPolicyIds: ['5', '9'] }],
  })
})

it.each(['撤回修改资格', '切换提交轮次'])(
  '重读失败可重试，%s 时不能把草稿套用到新目标',
  async (change) => {
    const fresh = approved()
    if (change === '撤回修改资格') {
      fresh.canAmend = false
    }
    if (change === '切换提交轮次') {
      fresh.policy.submissionVersion++
    }
    const { saveChange } = await open(approved(), {
      saveChange: vi.fn().mockRejectedValueOnce(conflict()),
      reloadDetail: vi.fn().mockRejectedValueOnce(new Error('连接中断')).mockResolvedValue(fresh),
    })
    await input('每台补贴上限').setValue('222.22')
    await click('保存修改')
    await click('读取最新版本')
    expect(wrapper.get('[role="alert"]').text()).toContain('连接中断')
    await click('读取最新版本')
    expect(input('每台补贴上限').element.value).toBe('222.22')
    expect(button('保存修改')).toBeUndefined()
    expect(button('采用最新版本继续编辑')).toBeUndefined()
    expect(saveChange).toHaveBeenCalledOnce()
  },
)

it.each([
  ['73.12', true],
  ['80', false],
])('写入中锁定重复操作，结果未知后按相同请求复用幂等键（%s）', async (retry, identical) => {
  const pending = Promise.withResolvers()
  const { saveChange } = await open(approved(), {
    saveChange: vi.fn().mockReturnValueOnce(pending.promise).mockResolvedValue(undefined),
  })
  await input('固定补贴金额').setValue('73.12')
  const submit = button('保存修改')
  await Promise.all([submit.trigger('click'), submit.trigger('click')])
  expect(saveChange).toHaveBeenCalledOnce()
  expect(button('取消').element.disabled).toBe(true)
  expect(input('固定补贴金额').element.disabled).toBe(true)
  pending.reject(new Error('连接中断'))
  await flushPromises()
  await input('固定补贴金额').setValue(retry)
  await click('保存修改')
  expect(saveChange.mock.calls[0][1] === saveChange.mock.calls[1][1]).toBe(identical)
  expect(saveChange.mock.calls[1][0].subsidyEdits[0].value).toBe(retry)
  expect(wrapper.emitted('saved')).toHaveLength(1)
})

it('遇到整轮已撤销也允许原方案金额修改，保存不附带倒置的执行时段', async () => {
  const detail = approved()
  detail.policy.executionStatus = 'CANCELLED'
  detail.timeHistory.currentEnd = '2026-11-15T23:59:59+08:00'
  const { saveChange } = await open(detail)
  await input('固定补贴金额').setValue('12.34')
  await click('保存修改')
  expect(saveChange.mock.calls[0][0]).not.toHaveProperty('endTime')
  expect(saveChange.mock.calls[0][0]).not.toHaveProperty('startTime')
})

it('关闭弹窗取消待返回的范围读取，迟到的响应不会推进保存', async () => {
  const pending = Promise.withResolvers()
  const { previewChange, saveChange } = await open(approved(), {
    previewChange: vi.fn(() => pending.promise),
  })
  await input('截止时间').setValue('2026-12-10T07:08:09')
  await click('核对叠加范围')
  const signal = previewChange.mock.calls[0][1]
  await click('取消')
  expect(signal.aborted).toBe(true)
  pending.resolve({ scopeToken: 'stale', asOf, segments: [] })
  await flushPromises()
  expect(wrapper.emitted('close')).toHaveLength(1)
  expect(button('确认叠加范围')).toBeUndefined()
  expect(saveChange).not.toHaveBeenCalled()
})

it('核对时显示已终止的执行边界及零售互斥组的真实场景和核销类型', async () => {
  const executionNotice = '本轮已终止，仅核对至 2026-11-30T12:34:56+08:00（含）为止的执行时段。'
  const segments = [
    choiceSegment([{ policyIds: ['5', '9'], sceneTypes: ['NATIONAL_SUB'], verifyType: 'SALES' }]),
  ]
  await open(approved(), {
    previewChange: vi
      .fn()
      .mockResolvedValue({ scopeToken: 'range', asOf, segments, executionNotice }),
    confirmScope: vi
      .fn()
      .mockResolvedValue({ confirmationToken: 'confirm', asOf, segments, executionNotice }),
  })
  await input('开始时间').setValue('0999-12-01T00:00:00')
  expect(button('核对叠加范围').element.disabled).toBe(true)
  await input('开始时间').setValue('2026-11-18T10:00:00')
  await click('核对叠加范围')
  let scope = wrapper.get('[aria-label="执行范围"]')
  expect(scope.text()).toContain(executionNotice)
  expect(scope.get('legend').text()).toContain('国补')
  expect(scope.get('legend').text()).toContain('销售维度')
  await click('确认叠加范围')
  scope = wrapper.get('[aria-label="执行范围"]')
  expect(scope.text()).toContain(executionNotice)
})

it('大范围核对可定位待选时段，分页保留其他页的选择并回传完整名单', async () => {
  const segments = Array.from({ length: 12 }, (_, i) => ({
    ...choiceSegment([]),
    key: String(i),
    scopeLabel: '商品 ' + (i + 1),
    selectedPolicyIds: i === 11 ? [] : ['5'],
  }))
  const { confirmScope } = await open(approved(), {
    previewChange: vi.fn().mockResolvedValue({ scopeToken: 'scope', asOf, segments }),
    confirmScope: vi.fn().mockResolvedValue({ confirmationToken: 'confirmed', asOf, segments }),
  })
  await input('截止时间').setValue('2026-12-10T09:10:11')
  await click('核对叠加范围')
  const rows = () => wrapper.get('[aria-label="执行范围"]').findAll('article')
  expect(rows().length).toBeLessThan(12)
  await rows()[0]
    .findAll('label')
    .find((label) => label.text() === 'ZC-000009')
    .get('input')
    .setValue(true)
  await click('定位待选时段')
  const missing = rows().find((row) => row.get('h4').text().includes('商品 12'))
  expect(missing.get('[aria-label="拟采用政策"]').text()).toBe('待选择')
  await missing
    .findAll('label')
    .find((label) => label.text() === 'ZC-000011')
    .get('input')
    .setValue(true)
  await click('确认叠加范围')
  const all = confirmScope.mock.calls[0][0].selections
  expect(all).toHaveLength(12)
  expect(all[0]).toEqual({ key: '0', selectedPolicyIds: ['5', '9'] })
  expect(all[11]).toEqual({ key: '11', selectedPolicyIds: ['11'] })
})
