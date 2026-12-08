import { RETAIL_PLATFORMS, BILLION_PLATFORMS } from '../../src/constants/policy'
import { describe, expect, it, vi } from 'vitest'
import { ref } from 'vue'
import { usePolicyForm } from '../../src/composables/usePolicyForm'
import { policyDraft } from '../../src/utils/policy-draft'
import { catalogCenterSamples } from '../fixtures/catalog-center'

const retail = RETAIL_PLATFORMS.map(([platformCode]) => ({ perspective: 'RETAIL', platformCode }))
const crossChannel = [
  { perspective: 'RETAIL', platformCode: 'JD' },
  ...BILLION_PLATFORMS.map(([platformCode]) => ({ perspective: 'BILLION', platformCode })),
]

const [firstGoods, secondGoods] = catalogCenterSamples

describe('申请表单状态', () => {
  it('云联通按零售提交席位单独授权，选择联通不会同时选中云联通', async () => {
    const assigned = ref([
      { perspective: 'RETAIL', platformCode: 'UNICOM' },
      { perspective: 'BILLION', platformCode: 'UNICOM' },
    ])
    const state = usePolicyForm(assigned, () => true)
    await state.togglePlatform('YUN_UNICOM')
    expect(state.form.value.platforms).toEqual([])
    assigned.value.push({ perspective: 'RETAIL', platformCode: 'YUN_UNICOM' })
    await state.togglePlatform('UNICOM')
    expect(state.selectedPlatforms.value).toEqual([['UNICOM', '联通']])
    await state.togglePlatform('YUN_UNICOM')
    expect(state.selectedPlatforms.value).toContainEqual(['YUN_UNICOM', '云联通'])
    expect(policyDraft(state.form.value).selectedPlatforms).toEqual(['UNICOM', 'YUN_UNICOM'])
    await state.switchChannel('BILLION')
    state.selectAll()
    expect(state.selectedPlatforms.value).toEqual([['UNICOM', '联通']])
  })

  it.each([
    ['scenes', [], 'sceneTypes'],
    ['contentScene', true, 'contentScene'],
  ])(
    '仅修改 %s 时，取消切换渠道保留选择，确认后百亿草稿清空该项',
    async (field, value, apiField) => {
      const confirm = vi.fn().mockReturnValue(false)
      const state = usePolicyForm({ value: crossChannel }, confirm)
      state.updateField(field, value)
      expect(await state.switchChannel('BILLION')).toBe(false)
      expect(state.form.value[field]).toEqual(value)
      confirm.mockReturnValue(true)
      expect(await state.switchChannel('BILLION')).toBe(true)
      expect(policyDraft(state.form.value)[apiField]).toBeNull()
    },
  )

  it.each(['RETAIL', 'BILLION'])(
    '%s 普通和指定卡分别保存申报比例和每台金额上限，切换固定补贴清空比例方案',
    async (channel) => {
      const state = usePolicyForm({ value: crossChannel }, () => true)
      await state.switchChannel(channel)
      state.selectAll()
      const common = {
        ...firstGoods,
        id: '101',
        ram: '12GB',
        rom: '256GB',
        brandId: '1',
        seriesId: '2',
      }
      state.addGoods([common])
      state.addSpecialGood({ ...common, id: '102', ram: '16GB', config: '16+256' })
      for (const card of state.form.value.cards) {
        const [plan] = card.subsidies
        state.updateSubsidy(plan.key, 'mode', 'RATIO', card.key)
        state.updateSubsidy(plan.key, 'ratio', '10.00', card.key)
        state.updateSubsidy(plan.key, 'priceBase', 'POLICY_PRICE', card.key)
        state.updateSubsidy(
          plan.key,
          'maxAmount',
          card.id === undefined ? '0.00' : '99999999.99',
          card.key,
        )
        state.updateSubsidy(plan.key, 'fixedAmount', '100', card.key)
      }
      const plans = () =>
        policyDraft(state.form.value).goodsForm.cards.map((card) => card.subsidyPlans[0])
      const ratioPlan = {
        key: expect.any(String),
        subsidyMode: 'RATIO',
        ratio: '10.00',
        priceBase: 'POLICY_PRICE',
      }
      expect(plans()).toEqual([
        { ...ratioPlan, maxSubsidyAmount: '0.00' },
        { ...ratioPlan, maxSubsidyAmount: '99999999.99' },
      ])
      const [card] = state.form.value.cards
      const key = card.subsidies[0].key
      for (const invalid of [' ', '100000000', '0.001', '-2', '1e2', 'abc', 0]) {
        state.updateSubsidy(key, 'maxAmount', invalid, card.key)
        expect(plans).toThrow(/每台补贴上限/)
      }
      state.updateSubsidy(key, 'maxAmount', '123.45', card.key)
      state.updateSubsidy(key, 'ratio', '1000', card.key)
      expect(plans).toThrow(/补贴比例/)
      state.updateSubsidy(key, 'mode', 'FIXED', card.key)
      state.updateSubsidy(key, 'maxAmount', '123.45', card.key)
      state.updateSubsidy(key, 'fixedAmount', '0.10', card.key)
      expect(plans()[0]).toEqual({
        key,
        subsidyMode: 'FIXED',
        fixedAmount: '0.10',
      })
      state.updateSubsidy(key, 'mode', 'RATIO', card.key)
      expect(plans()[0]).toEqual({
        key,
        subsidyMode: 'RATIO',
        ratio: null,
        priceBase: null,
        maxSubsidyAmount: null,
      })
    },
  )
  it('清理使待确认动作过期，重复点击不清空新状态', async () => {
    let accept
    const confirm = vi
      .fn()
      .mockReturnValueOnce(true)
      .mockImplementation(
        () =>
          new Promise((resolve) => {
            accept = resolve
          }),
      )
    const state = usePolicyForm({ value: retail }, confirm)
    await state.togglePlatform('JD')
    state.addGoods([firstGoods, secondGoods])
    await state.removeModel(state.form.value.cards[0].key)
    expect(state.form.value.cards).toEqual([])
    const pending = state.switchChannel('BILLION')
    expect(await state.switchChannel('BILLION')).toBe(false)
    state.clear()
    accept(true)
    expect(await pending).toBe(false)
    expect(state.form.value.channel).toBe('RETAIL')
    expect(state.form.value.platforms).toEqual([])
    expect(confirm).toHaveBeenCalledTimes(2)
  })

  it('普通型号可共用或分配不同方案，仅指定特殊商品可填写数量', async () => {
    const state = usePolicyForm({ value: retail }, () => true)
    await state.togglePlatform('KUAISHOU')
    await state.togglePlatform('PDD')
    await state.togglePlatform('JD')
    state.addGoods([firstGoods])
    const [model] = state.form.value.cards
    const [shared] = model.subsidies
    await state.setModelPlatforms(['KUAISHOU', 'PDD', 'JD', 'UNKNOWN'], model.key)
    state.updateModelPlatform('KUAISHOU', 'quantity', '12', model.key)
    state.updateSubsidy(shared.key, 'fixedAmount', '0.10', model.key)
    state.addSubsidy(model.key)
    const separate = model.subsidies[1]
    state.updateSubsidy(separate.key, 'mode', 'RATIO', model.key)
    state.updateSubsidy(separate.key, 'ratio', '8.5', model.key)
    state.updateModelPlatform('JD', 'subsidyKey', separate.key, model.key)
    state.selectAll()
    expect(Object.keys(model.platforms)).toHaveLength(11)
    expect(model.platforms.JD.subsidyKey).toBe(separate.key)
    expect(model.platforms.KUAISHOU).toEqual({ subsidyKey: shared.key })
    expect(shared.fixedAmount).toBe('0.10')
    expect(separate).toMatchObject({ mode: 'RATIO', ratio: '8.5', fixedAmount: '' })
    expect(state.form.value.platforms).toHaveLength(11)
    await state.removeSubsidy(separate.key, model.key)
    expect(model.platforms.JD.subsidyKey).toBe(shared.key)
    state.addSpecialGood(firstGoods)
    const [, special] = state.form.value.cards
    expect(Object.keys(special.platforms)).toHaveLength(11)
    await state.setModelPlatforms(['KUAISHOU', 'PDD'], special.key)
    expect(Object.keys(special.platforms)).toEqual(['KUAISHOU', 'PDD'])
    expect(special.platforms.KUAISHOU.quantity).toBe('')
    state.updateModelPlatform('KUAISHOU', 'quantity', '12', special.key)
    expect(special.platforms.KUAISHOU.quantity).toBe('12')
    expect(special.platforms.PDD.quantity).toBe('')
    await state.setModelPlatforms(null, special.key)
    expect(Object.keys(special.platforms)).toHaveLength(11)
    expect(special.platforms.KUAISHOU.quantity).toBe('12')
    state.updateModelPlatform('KUAISHOU', 'quantity', '', special.key)
    expect(special.platforms.KUAISHOU.quantity).toBe('')
  })

  it('取消清除时保留已填写的平台数量，确认后仍保留机型公共字段', async () => {
    const confirm = vi.fn().mockReturnValue(false)
    const state = usePolicyForm({ value: crossChannel }, confirm)
    await state.togglePlatform('JD')
    state.addSpecialGood(firstGoods)
    const [model] = state.form.value.cards
    state.updateModelPlatform('JD', 'quantity', '0', model.key)
    await state.setModelPlatforms([], model.key)
    expect(confirm).toHaveBeenCalledOnce()
    expect(model.platforms.JD.quantity).toBe('0')
    await state.togglePlatform('JD')
    expect(state.form.value.platforms).toEqual(['JD'])
    expect(await state.switchChannel('BILLION')).toBe(false)
    confirm.mockReturnValue(true)
    await state.togglePlatform('JD')
    expect(model.platforms).toEqual({})
    expect(model.goods[0]).toMatchObject({ name: firstGoods.name, config: firstGoods.config })
    await state.switchChannel('BILLION')
    state.selectAll()
    expect(state.form.value.platforms).toEqual(['PDD', 'TAOBAO', 'UNICOM'])
    expect(state.form.value.verifyType).toBeNull()
    expect(state.form.value.cards).toEqual([])
  })

  it('同规格不同颜色保留各自 ID，可一起加入并保留已填补贴', async () => {
    const state = usePolicyForm({ value: retail })
    await state.togglePlatform('JD')
    const [first, second] = catalogCenterSamples
      .filter((goods) => goods.model === 'Find X8')
      .map((item) => {
        const [ram, rom] = item.config.split('+').map((size) => size + 'GB')
        return { ...item, ram, rom }
      })
    const anotherColor = { ...first, id: 'other-color', color: '黑色' }
    const offline = catalogCenterSamples.find((goods) => goods.status === 'offline')
    state.addGoods([first])
    const [model] = state.form.value.cards
    state.updateSubsidy(model.subsidies[0].key, 'fixedAmount', '50.00', model.key)
    state.addGoods([anotherColor, second, offline, second], model.key)
    expect(model.goods.map(({ id }) => id)).toEqual([first.id, anotherColor.id, second.id])
    expect(model.subsidies).toHaveLength(1)
    expect(model.subsidies[0].fixedAmount).toBe('50.00')
    state.removeConfiguration([first.spuId, first.ram, first.rom].join('/'), model.key)
    expect(model.goods.map(({ id }) => id)).toEqual([second.id])
    state.addGoods([firstGoods], model.key)
    expect(model.goods.map(({ name }) => name)).toEqual([second.name, firstGoods.name])
    expect(model.subsidies[0].fixedAmount).toBe('50.00')
  })
})
