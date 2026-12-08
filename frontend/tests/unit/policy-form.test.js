import { BILLION_PLATFORMS, RETAIL_PLATFORMS } from '../../src/constants/policy'
import { describe, expect, it } from 'vitest'
import { policyDraft, prepareDraftInputs, restorePolicyForm } from '../../src/utils/policy-draft'
import { policySceneLabel } from '../../src/utils/policy-adapter'
import {
  changeChannel,
  changeSubsidy,
  createForm,
  createPolicyModel,
  createSubsidy,
} from '../../src/utils/policy-form'
describe('申请表单的渠道和平台明细', () => {
  it('零售内容场默认选否，切换百亿清除零售专属值与平台明细', () => {
    const form = createForm()
    expect(form.contentScene).toBe(false)
    form.contentScene = true
    form.platforms = ['JD']
    form.cards.push(createPolicyModel())
    changeChannel(form, 'BILLION')
    expect(form.platforms).toEqual([])
    expect(form.cards).toEqual([])
    expect(form.contentScene).toBeNull()
    expect([form.verifyType, form.scenes, form.estimated]).toEqual([null, null, null])
    expect(BILLION_PLATFORMS.map(([code]) => code)).toEqual(['PDD', 'TAOBAO', 'UNICOM'])
    expect(RETAIL_PLATFORMS).toContainEqual(['ZHAOSHANG', '招行'])
    changeChannel(form, 'RETAIL')
    expect(form.estimated).toBe(false)
    expect(form.contentScene).toBe(false)
  })
  it.each([
    ['RETAIL', null, '未填写'],
    ['RETAIL', [], '无'],
    ['RETAIL', ['LOCAL_SUB', 'SELF_SUB'], '地补、自补'],
    ['BILLION', null, '未填写'],
  ])('%s 草稿保留场景 %j 并正确显示', (perspective, sceneTypes, label) => {
    const form = { ...policyDraft(createForm()), perspective, sceneTypes }
    const restored = restorePolicyForm({ form, goods: [] })
    expect(restored.scenes).toEqual(sceneTypes)
    expect(policyDraft(restored).sceneTypes).toEqual(sceneTypes)
    expect(policySceneLabel(form, '未填写')).toBe(label)
  })
  it('每张新表单独立初始化配置、平台和补贴状态', () => {
    const first = createPolicyModel()
    const second = createPolicyModel()
    first.goods.push({ config: '12+256' })
    first.subsidies[0].fixedAmount = '0.10'
    expect(second.goods).toEqual([])
    expect(second.platforms).toEqual({})
    expect(second.subsidies[0].fixedAmount).toBe('')
  })
  it('草稿保留未分配平台的比例方案，未填上限与零元可分别回读', () => {
    const form = createForm()
    const card = createPolicyModel()
    card.goods.push({ id: '101', spuId: '10', ram: '12GB', rom: '256GB' })
    form.cards.push(card)
    const extra = { ...createSubsidy(), mode: 'RATIO', ratio: '12.50', priceBase: 'POLICY_PRICE' }
    card.subsidies.push(extra)
    const saved = policyDraft(form)
    expect(saved.goodsForm.cards[0].subsidyPlans[1]).toEqual({
      key: extra.key,
      subsidyMode: 'RATIO',
      ratio: '12.50',
      priceBase: 'POLICY_PRICE',
      maxSubsidyAmount: null,
    })
    expect(restorePolicyForm({ form: saved, goods: [] }).cards[0].subsidies[1]).toEqual(extra)
    extra.maxAmount = '0.00'
    const filled = policyDraft(form)
    expect(filled.goodsForm.cards[0].subsidyPlans[1].maxSubsidyAmount).toBe('0.00')
    expect(restorePolicyForm({ form: filled, goods: [] }).cards[0].subsidies[1].maxAmount).toBe(
      '0.00',
    )
  })
  it('补贴方式切换时清除原方式的金额、比例、基数和每台补贴上限', () => {
    const row = { ...createSubsidy(), fixedAmount: '500.00' }
    changeSubsidy(row, 'RATIO')
    expect([row.fixedAmount, row.maxAmount]).toEqual(['', ''])
    row.ratio = '15.00'
    row.maxAmount = '150.00'
    row.priceBase = 'HAND_PRICE'
    changeSubsidy(row, 'FIXED')
    expect([row.ratio, row.priceBase, row.maxAmount]).toEqual(['', '', ''])
  })
})

describe('草稿按字段保存已填内容', () => {
  it('按卡片、方案与平台取回原有效值，同时保留其他编辑及尚未写完的输入', () => {
    const previous = { ...createForm(), platforms: ['JD'] }
    const card = {
      ...createPolicyModel(),
      id: '101',
      goods: [{ id: '101', spuId: '10', ram: '12GB', rom: '256GB' }],
    }
    const fixed = { ...createSubsidy(), fixedAmount: '0.00' }
    const ratio = {
      ...createSubsidy(),
      mode: 'RATIO',
      ratio: '5.25',
      maxAmount: '140.00',
      priceBase: 'HAND_PRICE',
    }
    card.subsidies = [fixed, ratio]
    card.platforms = { JD: { subsidyKey: ratio.key, quantity: '4' } }
    previous.cards = [card]
    const form = structuredClone(previous)
    const editing = form.cards[0]
    const newRatio = { ...ratio, key: 'new', ratio: '12.50', maxAmount: '9.' }
    editing.subsidies = [
      { ...ratio, ratio: '5.', maxAmount: '125.50' },
      { ...fixed, fixedAmount: '120.000' },
      newRatio,
    ]
    editing.platforms.JD = { subsidyKey: fixed.key, quantity: '2.5' }
    editing.platforms.PDD = { subsidyKey: newRatio.key, quantity: '2147483648' }
    form.platforms.push('PDD')
    const added = createPolicyModel()
    added.goods.push({ id: '102', spuId: '10', ram: '16GB', rom: '256GB' })
    added.platforms = {
      JD: { subsidyKey: added.subsidies[0].key },
      PDD: { subsidyKey: added.subsidies[0].key },
    }
    form.cards.unshift(added)
    form.remark = '一起保存的新备注'
    const input = structuredClone(form)
    const { writable, skipped } = prepareDraftInputs(form, previous)
    expect(form).toEqual(input)
    expect(skipped).toEqual([
      '商品卡 2 方案 1 补贴比例',
      '商品卡 2 方案 2 固定补贴金额',
      '商品卡 2 方案 3 每台补贴上限',
      '商品卡 2 京东数量',
      '商品卡 2 拼多多数量',
    ])
    expect(writable.remark).toBe('一起保存的新备注')
    expect(policyDraft(writable).goodsForm.cards[1]).toMatchObject({
      subsidyPlans: [
        { key: ratio.key, ratio: '5.25', maxSubsidyAmount: '125.50', priceBase: 'HAND_PRICE' },
        { key: fixed.key, fixedAmount: '0.00' },
        { key: newRatio.key, ratio: '12.50', maxSubsidyAmount: null },
      ],
      platformAssignments: [
        { platformCode: 'JD', planKey: fixed.key, quantity: 4 },
        { platformCode: 'PDD', planKey: newRatio.key, quantity: null },
      ],
    })
    expect(() => policyDraft(form)).toThrow()
    expect(previous.cards[0].subsidies[1].maxAmount).toBe('140.00')
  })

  it.each([
    'https://',
    'ftp://docs.example.cn/a',
    'https://name:pass@docs.example.cn/a',
    'https://docs_test/a',
    'https://docs-',
    'http://127.1/',
    'https://docs.example.cn/{id}',
  ])('暂不能保存的链接 %s 保留在当前输入，继续保存本次其他内容', (links) => {
    const previous = { ...createForm(), links: 'https://docs.example.cn/原附件' }
    const form = { ...previous, links, remark: '其他可保存内容' }
    const { writable, skipped } = prepareDraftInputs(form, previous)
    expect(skipped).toEqual(['附件链接'])
    expect(writable.links).toBe(previous.links)
    expect(writable.remark).toBe('其他可保存内容')
    expect(form.links).toBe(links)
    expect(prepareDraftInputs(form).writable.links).toBe('')
  })

  it('清空已有数值和链接可直接保存，合法的链接保留原样', () => {
    const card = createPolicyModel()
    card.subsidies[0].fixedAmount = '150.00'
    const previous = { ...createForm(), cards: [card], links: 'http://docs.example.cn/a' }
    const form = structuredClone(previous)
    form.cards[0].subsidies[0].fixedAmount = ''
    form.links = ''
    expect(prepareDraftInputs(form, previous)).toEqual({ writable: form, skipped: [] })
    form.links = 'https://docs.example.cn/附件?q=1#预览'
    expect(prepareDraftInputs(form, previous)).toEqual({ writable: form, skipped: [] })
  })

  it('合并结果超过十个文件时保留已存附件，当前文件和其他可保存字段都保留', () => {
    const files = Array.from({ length: 11 }, (_, index) => ({
      type: 'FILE',
      id: String(index + 1),
      originalName: `附件 ${index + 1}.pdf`,
    }))
    const previous = { ...createForm(), attachments: files.slice(3, 10) }
    const form = { ...previous, attachments: files, remark: '更新备注' }
    const { writable, skipped } = prepareDraftInputs(form, previous)
    expect(writable.attachments).toEqual(previous.attachments)
    expect(writable.remark).toBe('更新备注')
    expect(skipped).toEqual(['附件文件（最多 10 个，请移除多余文件）'])
    expect(form.attachments).toHaveLength(11)
  })

  it('日期无效时沿用原端点，另一端与其他字段照常保存', () => {
    const previous = {
      ...createForm(),
      startTime: '2026-11-01 08:00:00',
      endTime: '2026-11-15 17:00:00',
    }
    const form = {
      ...previous,
      startTime: '2026-11-31 08:00:00',
      endTime: '2026-12-01 17:30:01',
      remark: '延长至十二月',
    }
    const { writable, skipped } = prepareDraftInputs(form, previous)
    expect(skipped).toEqual(['政策开始时间'])
    expect(policyDraft(writable)).toMatchObject({
      startTime: '2026-11-01T08:00:00+08:00',
      endTime: '2026-12-01T17:30:01+08:00',
      specialRemark: '延长至十二月',
    })
    expect(form.startTime).toBe('2026-11-31 08:00:00')
    const first = prepareDraftInputs({ ...form, startTime: '', endTime: '0999-11-20 10:00:00' })
    expect(first.writable.endTime).toBe('')
    expect(first.skipped).toEqual(['政策到期时间'])
    const oneEnd = prepareDraftInputs({ ...form, startTime: '' })
    expect(oneEnd.writable.endTime).toBe(form.endTime)
    expect(oneEnd.skipped).toEqual([])
  })

  it.each(['2026-11-01 08:00:00', '2026-11-01 07:59:59'])(
    '到期 %s 早于或等于开始时回退整组起止时间，原输入保留',
    (endTime) => {
      const previous = {
        ...createForm(),
        startTime: '2026-10-01 08:00:00',
        endTime: '2026-10-31 20:00:00',
      }
      const form = {
        ...previous,
        startTime: '2026-11-01T08:00:00+08:00',
        endTime,
        remark: '新备注',
      }
      const { writable, skipped } = prepareDraftInputs(form, previous)
      expect(writable).toMatchObject({
        startTime: previous.startTime,
        endTime: previous.endTime,
        remark: '新备注',
      })
      expect(skipped).toEqual(['政策起止时间（开始须早于到期）'])
      expect(form.endTime).toBe(endTime)
      expect(prepareDraftInputs(form).writable).toMatchObject({ startTime: '', endTime: '' })
    },
  )
})
