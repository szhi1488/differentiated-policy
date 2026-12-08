import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest'
import { effectScope, nextTick } from 'vue'
import { flushPromises } from '@vue/test-utils'
import { readApplicantCatalogOptions, readApplicantGoods } from '../../src/api/catalog'
import { usePolicyGoodsPicker } from '../../src/composables/usePolicyGoodsPicker'
import { applicantGood } from '../../src/utils/policy-draft'

vi.mock('../../src/api/catalog', () => ({
  readApplicantCatalogOptions: vi.fn(),
  readApplicantGoods: vi.fn(),
}))

const item = (id, ram = '12GB') => ({
  goodsId: String(id),
  brandId: '1',
  brandName: '测试品牌',
  seriesId: '1',
  seriesName: '测试系列',
  spuId: '1',
  modelName: '测试机型',
  ram,
  rom: '256GB',
  goodsName: `测试商品${id}`,
  colorName: `颜色${id}`,
  onSale: true,
})
const key = (ram = '12GB') => `1/${ram}/256GB`
let scope
let rows

beforeEach(() => {
  scope = effectScope()
  rows = [item(1), item(2), item(3, '16GB')]
  readApplicantCatalogOptions.mockResolvedValue({
    brands: [{ id: '1', name: '测试品牌' }],
    series: [{ id: '1', name: '测试系列', brandId: '1' }],
    models: [{ id: '1', name: '测试机型', seriesId: '1' }],
    configurations: ['12GB', '16GB'].map((ram) => ({ spuId: '1', ram, rom: '256GB' })),
  })
  readApplicantGoods.mockImplementation(async ({ configuration = [], spuId, page, size }) => {
    const filtered = rows.filter(
      (row) =>
        (!spuId || row.spuId === spuId) &&
        (!configuration.length || configuration.includes([row.spuId, row.ram, row.rom].join('/'))),
    )
    return { items: filtered.slice((page - 1) * size, page * size), total: filtered.length }
  })
})
afterEach(() => {
  scope.stop()
  vi.resetAllMocks()
})

async function picker(existing = rows, editing = true) {
  const goods = existing.map(applicantGood)
  const state = scope.run(() =>
    usePolicyGoodsPicker({
      initialGoods: goods,
      existingGoods: goods,
      addedKeys: goods.map(({ id }) => id),
      blockedConfigurations: new Set(),
      specifiedIds: [],
      editing,
    }),
  )
  await flushPromises()
  return state
}

describe('商品筛选与分页', () => {
  it('快速更换品牌后丢弃迟到的系列，切回时重新读取被取消的范围并复用成功的空目录', async () => {
    const state = await picker([], false)
    const pending = Promise.withResolvers()
    const series = [{ id: '22', brandId: '2', name: '第二品牌系列' }]
    readApplicantCatalogOptions
      .mockReturnValueOnce(pending.promise)
      .mockResolvedValueOnce({ series })
    state.changeBrand('1')
    await nextTick()
    const signal = readApplicantCatalogOptions.mock.lastCall[1]
    state.changeBrand('2')
    await flushPromises()
    expect(signal.aborted).toBe(true)
    pending.resolve({ series: [{ id: '11', brandId: '1', name: '旧系列' }] })
    await flushPromises()
    expect(state.series.value).toEqual(series)

    readApplicantCatalogOptions.mockResolvedValueOnce({ series: [] })
    state.changeBrand('1')
    await flushPromises()
    expect(state.series.value).toEqual([])
    state.changeBrand('2')
    await flushPromises()
    expect(state.series.value).toEqual(series)
    state.changeBrand('1')
    await flushPromises()
    expect(state.series.value).toEqual([])
    expect(
      readApplicantCatalogOptions.mock.calls
        .filter(([params]) => params.level === 'SERIES')
        .map(([params]) => params.brandId),
    ).toEqual(['1', '2', '1'])
  })

  it('切换筛选后查询失败时清除旧件数，重试保留指定模式在其他页选中的商品', async () => {
    rows = Array.from({ length: 41 }, (_, index) => item(index + 1))
    const state = await picker([], false)
    state.changeMode('SPECIFIED')
    state.page.value = 3
    await flushPromises()
    state.toggle(state.rows.value[0], true)

    readApplicantGoods.mockRejectedValueOnce(new Error('商品查询失败'))
    state.keyword.value = ' 颜色2 '
    state.applySearch()
    await flushPromises()
    expect(state.page.value).toBe(1)
    expect(state.rows.value).toEqual([])
    expect(state.listError.value).toBe('商品查询失败')
    expect(state.total.value).toBe(0)

    readApplicantGoods.mockResolvedValueOnce({ items: [item(2)], total: 1 })
    await state.loadPage()
    expect(readApplicantGoods.mock.lastCall[0]).toMatchObject({ keyword: '颜色2', page: 1 })
    expect(state.rows.value.map(({ id }) => id)).toEqual(['2'])
    expect(state.total.value).toBe(1)
    expect(state.listError.value).toBe('')
    expect([...state.selected.value.keys()]).toEqual(['41'])
  })

  it.each([
    ['商品', { items: [item(99)], total: 1 }],
    ['空页', { items: [], total: 0 }],
    ['错误', new Error('过期的错误')],
  ])('旧请求迟到的%s无法干扰新筛选回退到末页', async (_, outcome) => {
    rows = Array.from({ length: 41 }, (_, index) => item(index + 1))
    const state = await picker([], false)
    const oldPage = Promise.withResolvers()
    readApplicantGoods.mockReturnValueOnce(oldPage.promise)
    state.page.value = 3
    await nextTick()
    const oldSignal = readApplicantGoods.mock.lastCall[1]

    state.keyword.value = '测试商品'
    state.applySearch()
    await flushPromises()
    expect(oldSignal.aborted).toBe(true)

    const lastPage = Promise.withResolvers()
    readApplicantGoods
      .mockResolvedValueOnce({ items: [], total: 21 })
      .mockReturnValueOnce(lastPage.promise)
    state.page.value = 3
    await flushPromises()
    expect(readApplicantGoods.mock.lastCall[0]).toMatchObject({ keyword: '测试商品', page: 2 })
    if (outcome instanceof Error) {
      oldPage.reject(outcome)
    } else {
      oldPage.resolve(outcome)
    }
    await flushPromises()
    expect(state.page.value).toBe(2)
    expect(state.listBusy.value).toBe(true)
    expect(state.listError.value).toBe('')
    expect(state.total.value).toBe(21)
    expect(state.rows.value).toEqual([])

    lastPage.resolve({ items: [item(21)], total: 21 })
    await flushPromises()
    expect(state.total.value).toBe(21)
    expect(state.rows.value.map(({ id }) => id)).toEqual(['21'])
  })

  it('重试目录后，先前请求返回的空目录不能清掉编辑卡片的已有配置', async () => {
    const oldOptions = Promise.withResolvers()
    const normal = readApplicantCatalogOptions.getMockImplementation()
    readApplicantCatalogOptions.mockImplementation((filters) =>
      filters.level === 'CONFIGURATIONS' ? oldOptions.promise : normal(filters),
    )
    const state = await picker([item(1)])
    const oldSignal = readApplicantCatalogOptions.mock.calls.find(
      ([filters]) => filters.level === 'CONFIGURATIONS',
    )[1]
    readApplicantCatalogOptions.mockImplementation(normal)
    await state.loadOptions()
    expect(oldSignal.aborted).toBe(true)

    oldOptions.resolve({ brands: [], series: [], models: [], configurations: [] })
    await flushPromises()
    expect(state.brandId.value).toBe('1')
    expect(state.spuId.value).toBe('1')
    expect(state.config.value).toEqual([key()])
  })

  it('关闭选品器时中止目录与分页读取，迟到的响应不会改变筛选项或件数', async () => {
    const options = Promise.withResolvers()
    const page = Promise.withResolvers()
    readApplicantCatalogOptions.mockReturnValueOnce(options.promise)
    readApplicantGoods.mockReturnValueOnce(page.promise)
    const state = await picker([], false)
    scope.stop()
    expect(readApplicantCatalogOptions.mock.lastCall[1].aborted).toBe(true)
    expect(readApplicantGoods.mock.lastCall[1].aborted).toBe(true)

    options.resolve({
      brands: [{ id: '1', name: '测试品牌' }],
      series: [],
      models: [],
      configurations: [],
    })
    page.resolve({ items: [item(1)], total: 1 })
    await flushPromises()
    expect(state.brands.value).toEqual([])
    expect(state.rows.value).toEqual([])
    expect(state.total.value).toBe(0)
  })
})

describe('商品配置取消与重选', () => {
  it('全选期间新增在售配置时刷新选项，再次勾选可包含新增配置', async () => {
    const state = await picker([], false)
    state.changeModel('1')
    await flushPromises()
    rows.push(item(4, '24GB'))
    const normal = readApplicantCatalogOptions.getMockImplementation()
    readApplicantCatalogOptions.mockImplementation(async (params) => {
      const options = await normal(params)
      return {
        ...options,
        configurations: [...options.configurations, { spuId: '1', ram: '24GB', rom: '256GB' }],
      }
    })
    state.changeConfig(['ALL_CONFIGS'])
    await flushPromises()
    expect(state.selectionError.value).toContain('在售配置已变化')
    expect(state.configOptions.value.map(({ key }) => key)).toContain(key('24GB'))
    expect(state.selected.value.size).toBe(0)
    await state.selectConfigurations()
    expect([...state.selected.value.keys()]).toEqual(['1', '2', '3', '4'])
  })

  it('搜索时继续勾选整组，关闭选品器后停止读取后续配置页', async () => {
    const state = await picker([], false)
    const group = Promise.withResolvers()
    readApplicantGoods.mockReturnValueOnce(group.promise)
    state.changeConfig([key()])
    const groupSignal = readApplicantGoods.mock.lastCall[1]
    state.keyword.value = '颜色2'
    state.applySearch()
    await flushPromises()
    expect(groupSignal.aborted).toBe(false)
    expect(state.selecting.value).toBe(true)

    scope.stop()
    expect(groupSignal.aborted).toBe(true)
    group.resolve({ items: Array.from({ length: 100 }, (_, i) => item(i + 1)), total: 101 })
    await flushPromises()
    expect(
      readApplicantGoods.mock.calls.some(([{ size, page }]) => size === 100 && page === 2),
    ).toBe(false)
    expect(state.selected.value.size).toBe(0)
  })

  it('完整机型名可区分相同容量的两组商品，选择至尊版只加入其 spuId 下的 SKU', async () => {
    const models = [
      { id: '1', seriesId: '1', name: '一加Ace5' },
      { id: '2', seriesId: '1', name: '一加Ace5 至尊版' },
    ]
    rows = models.map((model) => ({ ...item(model.id), spuId: model.id, modelName: model.name }))
    readApplicantCatalogOptions.mockResolvedValue({
      brands: [{ id: '1', name: '一加手机' }],
      series: [{ id: '1', brandId: '1', name: 'Ace系列' }],
      models,
      configurations: models.map(({ id }) => ({ spuId: id, ram: '12GB', rom: '256GB' })),
    })
    const state = await picker([], false)
    state.openOptions('configurations', true)
    await flushPromises()
    expect(state.configOptions.value.slice(1).map(({ key, label }) => [key, label])).toEqual([
      ['1/12GB/256GB', '一加Ace5 · 12GB+256GB'],
      ['2/12GB/256GB', '一加Ace5 至尊版 · 12GB+256GB'],
    ])
    state.changeModel('2')
    state.changeConfig(['2/12GB/256GB'])
    await flushPromises()
    expect(
      [...state.selected.value.values()].map(({ id, spuId, model }) => [id, spuId, model]),
    ).toEqual([['2', '2', '一加Ace5 至尊版']])
  })

  it('取消已有配置时移除全部颜色，保留其他配置，再选回时恢复原有商品', async () => {
    const state = await picker()
    state.changeConfig([key('16GB')])
    await flushPromises()
    expect([...state.removed.value]).toEqual(['1', '2'])
    state.changeConfig([key(), key('16GB')])
    await flushPromises()
    expect([...state.removed.value]).toEqual([])
    expect([...state.selected.value.keys()]).toEqual([])
  })

  it('普通模式无法单独移除已有颜色，重新选择配置仍包含整组', async () => {
    const state = await picker()
    state.toggle(applicantGood(rows[0]), false)
    state.changeConfig([key('16GB')])
    state.changeConfig([key(), key('16GB')])
    await flushPromises()
    state.changeConfig(['ALL_CONFIGS'])
    await flushPromises()
    expect([...state.removed.value]).toEqual([])
  })

  it('跨页已有商品全部移除，清空全部配置也能提交移除意图', async () => {
    rows = Array.from({ length: 105 }, (_, index) => item(index + 1))
    const state = await picker()
    expect(state.rows.value).toHaveLength(20)
    state.changeConfig([])
    await flushPromises()
    expect(state.removed.value.size).toBe(105)
    expect(state.removed.value.has('105')).toBe(true)
  })

  it('普通模式无法去掉组内单件，整组移除后重选恢复全部商品', async () => {
    const state = await picker([], false)
    state.changeConfig([key()])
    await flushPromises()
    state.toggle(applicantGood(rows[0]), false)
    expect([...state.selected.value.keys()]).toEqual(['1', '2'])
    state.changeConfig([])
    await flushPromises()
    expect(state.selected.value.size).toBe(0)
    state.changeConfig([key()])
    await flushPromises()
    expect([...state.selected.value.keys()]).toEqual(['1', '2'])
    expect(state.removed.value.size).toBe(0)
  })
})
