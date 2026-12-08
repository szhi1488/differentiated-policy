// @vitest-environment jsdom
import { flushPromises, mount } from '@vue/test-utils'
import { afterEach, expect, it, vi } from 'vitest'
import CatalogCenterPage from '../../src/views/admin/catalog/CatalogCenterPage.vue'
import { authSession } from '../../src/composables/useAuthSession'
import { roleSession } from '../fixtures/role-session'

const goodsPath = '/api/admin/catalog/goods'
const batchPath = goodsPath + '/status-batch'
const seriesId = '9007199254740993'
const brandName = '一加手机'
const manualSeries = {
  brandName: '手工维护品牌',
  seriesId: '17',
  seriesName: '手工系列',
  total: 3,
  active: 0,
}
const summary = {
  total: 40,
  active: 0,
  stopped: 0,
  brandNames: [brandName],
  series: [{ seriesId, brandName, seriesName: 'Ace系列', total: 40, active: 0 }],
  models: [
    { seriesId, spuId: '12', modelName: '一加Ace5', total: 15, active: 0 },
    { seriesId, spuId: '13', modelName: '一加Ace5 至尊版', total: 25, active: 0 },
  ],
}
let wrapper

afterEach(() => {
  wrapper?.unmount()
  authSession.setLogin(null)
  vi.unstubAllGlobals()
})

async function open(role, handlers = {}) {
  authSession.setLogin({ user: typeof role === 'string' ? roleSession(role) : role })
  const fetch = vi.fn(async (path, init) => {
    const url = new URL(path, 'http://localhost')
    const handler = handlers[(init.method || 'GET') + ' ' + url.pathname]
    if (handler) {
      const result =
        (init.method || 'GET') === 'GET'
          ? await handler(url.searchParams)
          : await handler(init.body ? JSON.parse(init.body) : null)
      return result instanceof Response ? result : Response.json(result)
    }
    if (url.pathname === goodsPath + '/summary') {
      return Response.json(summary)
    }
    if (url.pathname === goodsPath) {
      return Response.json({ total: 0, items: [] })
    }
    if (url.pathname.endsWith('/source-brands')) {
      return Response.json({ brandNames: [brandName] })
    }
    throw new Error('意外请求 ' + path)
  })
  vi.stubGlobal('fetch', fetch)
  wrapper = mount(CatalogCenterPage, {
    global: {
      stubs: {
        teleport: true,
        ElSelect: { name: 'ElSelect', props: ['modelValue'], template: '<div><slot /></div>' },
        ElOption: { name: 'ElOption', props: ['label', 'value'], template: '<span />' },
        ElTabs: { template: '<div><slot /></div>' },
        ElTabPane: { template: '<div><slot /></div>' },
        ElDropdown: { template: '<div><slot /></div>' },
        CatalogDictionaryPanel: true,
      },
    },
  })
  await flushPromises()
  return fetch
}

const button = (label) => wrapper.findAll('button').find((node) => node.text() === label)

async function click(label) {
  expect(button(label), '可操作的按钮 ' + label).toBeDefined()
  await button(label).trigger('click')
  await flushPromises()
}

function select(label) {
  const control = wrapper
    .findAllComponents({ name: 'ElSelect' })
    .find((entry) => entry.attributes('aria-label') === label)
  expect(control, '表单选择 ' + label).toBeDefined()
  return control
}

async function choose(label, value) {
  const control = select(label)
  control.vm.$emit('update:modelValue', value)
  control.vm.$emit('change', value)
  await flushPromises()
}

async function selectTree(title) {
  await wrapper.get(`[title="${title}"]`).trigger('click')
  await flushPromises()
}

function disabled(label) {
  return !button(label) || button(label).element.disabled
}

it('确认修改自动核对件数，返回调整保留选择，再次确认使用最新版本', async () => {
  const check = vi
    .fn()
    .mockResolvedValueOnce({ matchedCount: 5, changeCount: 4, scopeVersion: 'a'.repeat(64) })
    .mockResolvedValueOnce({ matchedCount: 5, changeCount: 3, scopeVersion: 'b'.repeat(64) })
  const update = vi.fn(() => ({ changedCount: 3 }))
  await open('PURCHASE', {
    ['POST ' + batchPath + '/preview']: check,
    ['PUT ' + batchPath]: update,
  })
  await selectTree('Ace系列')
  await click('批量改状态')
  expect(button('预览影响')).toBeUndefined()
  await click('确认修改')
  const confirmation = () => wrapper.get('.catalog-status-confirmation')
  expect(confirmation().text()).toContain('4 件商品')
  expect(confirmation().text()).toContain('在售')
  expect(update).not.toHaveBeenCalled()
  await click('返回调整')
  expect(wrapper.find('.catalog-status-confirmation').exists()).toBe(false)
  expect(select('批量系列').props('modelValue')).toBe(seriesId)
  expect(update).not.toHaveBeenCalled()
  await click('确认修改')
  expect(confirmation().text()).toContain('3 件商品')
  expect(check).toHaveBeenCalledTimes(2)
  await click('确定修改')
  expect(update).toHaveBeenCalledExactlyOnceWith({
    ...check.mock.calls[1][0],
    expectedVersion: 'b'.repeat(64),
  })
})

it('在顶部筛选栏设置目标状态，收起后仍可发起二次确认', async () => {
  const update = vi.fn(() => ({ changedCount: 2 }))
  await open('PURCHASE', {
    ['POST ' + batchPath + '/preview']: () => ({
      matchedCount: 2,
      changeCount: 2,
      scopeVersion: 'a'.repeat(64),
    }),
    ['PUT ' + batchPath]: update,
  })
  await selectTree('Ace系列')
  await click('批量改状态')
  const panel = wrapper.get('.batch-filters')
  expect(panel.find('[aria-label="批量目标状态"]').exists()).toBe(true)
  await choose('批量目标状态', 3)
  const toggle = wrapper.get('button[aria-controls="catalog-batch-filters"]')
  await toggle.trigger('click')
  expect(toggle.attributes('aria-expanded')).toBe('false')
  expect(panel.element.style.display).toBe('none')
  expect(toggle.text()).toContain('已下架')
  await click('确认修改')
  expect(disabled('确定修改')).toBe(false)
  expect(wrapper.get('.catalog-status-confirmation').text()).toContain('已下架')
  await click('返回调整')
  await toggle.trigger('click')
  expect(toggle.attributes('aria-expanded')).toBe('true')
  expect(panel.element.style.display).not.toBe('none')
  expect(select('批量目标状态').props('modelValue')).toBe(3)
  await click('确认修改')
  await click('确定修改')
  expect(update.mock.calls[0][0].toStatus).toBe(3)
})

it('按指定商品逐件勾选，返回调整后按新选择提交', async () => {
  const rows = ['9007199254740993', '9007199254740994'].map((id, index) => ({
    id,
    brandName,
    goodsName: '测试商品' + index,
    sourceSkuId: 'SKU' + index,
    modelName: 'Ace5',
    colorName: '蓝色',
    ram: '16GB',
    rom: '256GB',
    status: 2,
    updatedAt: '2026-11-28 12:00:00',
  }))
  const preview = vi.fn(() => ({ matchedCount: 1, changeCount: 1, scopeVersion: 'a'.repeat(64) }))
  const update = vi.fn(() => ({ changedCount: 1 }))
  await open('PURCHASE', {
    ['GET ' + goodsPath]: () => ({ total: rows.length, items: rows }),
    ['POST ' + batchPath + '/preview']: preview,
    ['PUT ' + batchPath]: update,
  })
  await click('批量改状态')
  expect(wrapper.find('table[aria-label="批量状态商品明细"]').exists()).toBe(true)
  await wrapper.get('input[aria-label="选择商品 SKU0"]').setValue(true)
  await click('确认修改')
  expect(preview).toHaveBeenLastCalledWith({
    scopeType: 'GOODS',
    goodsIds: [rows[0].id],
    toStatus: 1,
  })
  await click('返回调整')
  await wrapper.get('input[aria-label="选择商品 SKU1"]').setValue(true)
  expect(disabled('确定修改')).toBe(true)
  await wrapper.get('input[aria-label="选择商品 SKU0"]').setValue(false)
  await click('确认修改')
  await click('确定修改')
  expect(update).toHaveBeenCalledExactlyOnceWith({
    scopeType: 'GOODS',
    goodsIds: [rows[1].id],
    toStatus: 1,
    expectedVersion: 'a'.repeat(64),
  })
})

it('列表勾选带入弹窗，跨页选择和重新搜索仍保留已选商品', async () => {
  const row = (id) => ({
    id,
    brandName,
    goodsName: '商品 ' + id,
    skuId: id,
    ram: '16GB',
    rom: '512GB',
    status: 2,
    updatedAt: '2026-11-28 12:00:00',
  })
  let items = [row('5501')]
  const preview = vi.fn(() => ({ matchedCount: 2, changeCount: 2, scopeVersion: 'f'.repeat(64) }))
  const fetch = await open('PURCHASE', {
    ['GET ' + goodsPath]: () => ({ total: 11, items }),
    ['POST ' + batchPath + '/preview']: preview,
  })
  wrapper
    .findComponent({ name: 'ElTable' })
    .vm.$emit('selection-change', [
      { id: '5501', name: '已选商品', brand: brandName, status: 'pending', sku: '5501' },
    ])
  await click('批量改状态')
  expect(wrapper.get('input[aria-label="选择商品 5501"]').element.checked).toBe(true)
  items = [row('5511')]
  await click('下一页')
  await click('全选本页')
  items = []
  await wrapper.get('input[aria-label="搜索指定商品"]').setValue('新货号')
  await click('搜索')
  expect(
    fetch.mock.calls.some(([path]) => decodeURIComponent(path).includes('keyword=新货号')),
  ).toBe(true)
  await click('查看已选')
  expect(wrapper.findAll('.status-picker-row')).toHaveLength(2)
  await click('确认修改')
  expect(preview).toHaveBeenCalledExactlyOnceWith({
    scopeType: 'GOODS',
    goodsIds: ['5501', '5511'],
    toStatus: 1,
  })
})

it('在同一张表选整个系列后可剔除单件，变更清单后须重新确认', async () => {
  const goods = ['11', '12'].map((id) => ({
    id,
    brandName,
    goodsName: '商品' + id,
    sourceSkuId: id,
    ram: '8GB',
    rom: '256GB',
    status: 2,
    updatedAt: '2026-11-28 12:00:00',
  }))
  const preview = vi.fn(() => ({ matchedCount: 1, changeCount: 1, scopeVersion: 'd'.repeat(64) }))
  await open('PURCHASE', {
    ['GET ' + goodsPath]: () => ({ total: 2, items: goods }),
    ['POST ' + batchPath + '/preview']: preview,
  })
  await click('批量改状态')
  await choose('批量系列', seriesId)
  await click('选整个系列')
  const row = wrapper.get('input[aria-label="选择商品 12"]')
  expect(row.element.checked).toBe(true)
  await row.setValue(false)
  await click('确认修改')
  expect(preview).toHaveBeenCalledExactlyOnceWith({
    scopeType: 'SERIES',
    brandName,
    seriesId,
    fromStatus: 2,
    toStatus: 1,
    excludedGoodsIds: ['12'],
  })
  await click('返回调整')
  await row.setValue(true)
  expect(disabled('确定修改')).toBe(true)
})

it('加入全部匹配读取所有结果页，预览逐件绑定搜索命中的 ID', async () => {
  const rows = Array.from({ length: 101 }, (_, i) => ({
    id: String(30 + i),
    brandName,
    goodsName: '商品' + i,
    ram: '8GB',
    rom: '256GB',
    status: 2,
    updatedAt: '2026-11-28 12:00:00',
  }))
  const preview = vi.fn(() => ({
    matchedCount: 101,
    changeCount: 101,
    scopeVersion: 'a'.repeat(64),
  }))
  const read = vi.fn((query) => {
    const size = Number(query.get('size')),
      page = Number(query.get('page'))
    return { total: 101, items: rows.slice((page - 1) * size, page * size) }
  })
  await open('PURCHASE', {
    ['GET ' + goodsPath]: read,
    ['POST ' + batchPath + '/preview']: preview,
  })
  await click('批量改状态')
  await wrapper.get('input[aria-label="搜索指定商品"]').setValue('商品')
  await click('搜索')
  await click('加入全部匹配')
  await click('确认修改')
  expect(preview).toHaveBeenCalledExactlyOnceWith({
    scopeType: 'GOODS',
    goodsIds: rows.map((row) => row.id),
    toStatus: 1,
  })
})

it('管理员可在公司目录的各品牌发起批量改状态', async () => {
  await open('ADMIN', {
    ['GET ' + goodsPath + '/summary']: () => ({
      ...summary,
      brandNames: null,
      series: [...summary.series, manualSeries],
    }),
  })
  await click('批量改状态')
  expect(
    select('批量品牌')
      .findAllComponents({ name: 'ElOption' })
      .map((o) => o.props('value')),
  ).toEqual([brandName, manualSeries.brandName])
  expect(button('确认修改')).toBeDefined()
  expect(disabled('确认修改')).toBe(true)
})

it('采购可为负责的手工品牌预览并提交改状态，仅能查看单品', async () => {
  const version = 'a'.repeat(64)
  const preview = vi.fn(() => ({ matchedCount: 3, changeCount: 3, scopeVersion: version }))
  const update = vi.fn(() => ({ changedCount: 3 }))
  const fetch = await open('PURCHASE', {
    ['GET ' + goodsPath + '/summary']: () => ({
      ...summary,
      brandNames: [manualSeries.brandName],
      series: [manualSeries],
      models: [],
    }),
    'GET /api/admin/catalog/source-brands': () => ({ brandNames: [] }),
    ['GET ' + goodsPath]: () => ({
      total: 1,
      items: [
        {
          id: '1',
          status: 2,
          goodsName: '手工机型1',
          brandName: manualSeries.brandName,
          modelName: '手工机型1',
          ram: '12GB',
          rom: '256GB',
          updatedAt: '2026-11-28 12:00:00',
        },
      ],
    }),
    ['POST ' + batchPath + '/preview']: preview,
    ['PUT ' + batchPath]: update,
  })
  expect(button('查看')).toBeDefined()
  expect(button('编辑')).toBeUndefined()
  expect(button('删除')).toBeUndefined()
  expect(button('新增商品')).toBeUndefined()
  expect(wrapper.find('[label="数据字典"]').exists()).toBe(false)
  expect(fetch.mock.calls.some(([path]) => path.includes('/dictionary'))).toBe(false)
  await click('批量改状态')
  const brands = select('批量品牌')
  expect(brands.props('modelValue')).toBe(manualSeries.brandName)
  expect(brands.findAllComponents({ name: 'ElOption' }).map((o) => o.props('value'))).toEqual([
    manualSeries.brandName,
  ])
  await choose('批量系列', manualSeries.seriesId)
  await click('选整个系列')
  await click('确认修改')
  const scope = {
    scopeType: 'SERIES',
    brandName: manualSeries.brandName,
    seriesId: manualSeries.seriesId,
    fromStatus: 2,
    toStatus: 1,
  }
  expect(preview).toHaveBeenCalledExactlyOnceWith(scope)
  await click('确定修改')
  expect(update).toHaveBeenCalledExactlyOnceWith({ ...scope, expectedVersion: version })
})

it('采购没有负责品牌时无法发起批量修改', async () => {
  const fetch = await open('PURCHASE', {
    ['GET ' + goodsPath + '/summary']: () => ({
      total: 0,
      active: 0,
      stopped: 0,
      brandNames: [],
      series: [],
      models: [],
    }),
    'GET /api/admin/catalog/source-brands': () => ({ brandNames: [] }),
  })
  expect(disabled('批量改状态')).toBe(true)
  expect(button('确认修改')).toBeUndefined()
  expect(fetch.mock.calls.some(([path]) => path.startsWith(batchPath))).toBe(false)
})

it.each([
  ['只有导入权限的自定义岗位', { roleCodes: ['CUSTOM'], permissions: ['catalog.import'] }],
  ['没有导入权限的采购', { roleCodes: ['PURCHASE'], permissions: ['catalog.clean'] }],
])('%s 不能从商品中心打开批量修改', async (_, user) => {
  await open(user)
  expect(button('批量改状态')).toBeUndefined()
})

it('采购的负责品牌变化后旧预览失效，重新打开只可预览新的品牌', async () => {
  let current = summary
  const update = vi.fn(() => ({ changedCount: 3 }))
  const preview = vi.fn(() => ({ matchedCount: 3, changeCount: 3, scopeVersion: 'b'.repeat(64) }))
  await open('PURCHASE', {
    ['GET ' + goodsPath + '/summary']: () => current,
    ['POST ' + batchPath + '/preview']: preview,
    ['PUT ' + batchPath]: update,
  })
  await selectTree('Ace系列')
  await click('批量改状态')
  await click('确认修改')
  expect(disabled('确定修改')).toBe(false)
  current = { ...summary, brandNames: [manualSeries.brandName], series: [manualSeries], models: [] }
  window.dispatchEvent(new Event('focus'))
  await flushPromises()
  expect(disabled('确定修改')).toBe(true)
  if (button('取消')) {
    await click('取消')
  }
  await click('批量改状态')
  expect(select('批量品牌').props('modelValue')).toBe(manualSeries.brandName)
  await choose('批量系列', manualSeries.seriesId)
  await click('选整个系列')
  expect(disabled('确定修改')).toBe(true)
  expect(update).not.toHaveBeenCalled()
  await click('确认修改')
  expect(preview.mock.calls.map(([scope]) => scope.brandName)).toEqual([
    brandName,
    manualSeries.brandName,
  ])
})

it('采购提交时服务端拒绝旧品牌，重新读取分工后新品牌必须重新预览', async () => {
  let current = summary
  const readSummary = vi.fn(() => current)
  const preview = vi.fn(() => ({ matchedCount: 3, changeCount: 3, scopeVersion: 'c'.repeat(64) }))
  const update = vi.fn(() => {
    current = {
      ...summary,
      brandNames: [manualSeries.brandName],
      series: [manualSeries],
      models: [],
    }
    return Response.json({ message: '该品牌已不在当前负责范围。' }, { status: 403 })
  })
  await open('PURCHASE', {
    ['GET ' + goodsPath + '/summary']: readSummary,
    ['POST ' + batchPath + '/preview']: preview,
    ['PUT ' + batchPath]: update,
  })
  await selectTree('Ace系列')
  await click('批量改状态')
  await click('确认修改')
  expect(disabled('确定修改')).toBe(false)
  const before = readSummary.mock.calls.length
  await click('确定修改')
  expect(update).toHaveBeenCalledTimes(1)
  expect(readSummary.mock.calls.length).toBeGreaterThan(before)
  expect(disabled('确定修改')).toBe(true)
  if (button('取消')) {
    await click('取消')
  }
  await click('批量改状态')
  expect(select('批量品牌').props('modelValue')).toBe(manualSeries.brandName)
  await choose('批量系列', manualSeries.seriesId)
  await click('选整个系列')
  expect(disabled('确定修改')).toBe(true)
  expect(preview).toHaveBeenCalledTimes(1)
})

it('普通机型和至尊版按完整名称选取，预览跨页范围并凭服务端版本提交，刷新列表和统计', async () => {
  const version = 'a'.repeat(64)
  const preview = vi.fn(() => ({ matchedCount: 25, changeCount: 25, scopeVersion: version }))
  const update = vi.fn(() => ({ changedCount: 25 }))
  const fetch = await open('ADMIN', {
    ['POST ' + batchPath + '/preview']: preview,
    ['PUT ' + batchPath]: update,
  })
  await wrapper.get('[aria-label="商品关键词"]').setValue('只查这一页')
  const selectedModel = () => {
    const [url] = fetch.mock.calls.filter(([path]) => path.startsWith(goodsPath + '?')).at(-1)
    return new URL(url, 'http://localhost').searchParams.get('spuId')
  }
  await selectTree('Ace系列')
  await selectTree('一加Ace5')
  expect(selectedModel()).toBe('12')
  await selectTree('一加Ace5 至尊版')
  expect(selectedModel()).toBe('13')
  await click('批量改状态')
  expect(wrapper.find('table[aria-label="批量状态商品明细"]').exists()).toBe(true)
  const keyword = wrapper.get('input[aria-label="搜索指定商品"]')
  expect(keyword.element.value).toBe('只查这一页')
  await keyword.setValue('')
  await click('搜索')
  await click('选整个机型')
  expect(wrapper.get('[role=dialog]').text()).toContain('整个机型')
  const models = select('批量机型').findAllComponents({ name: 'ElOption' })
  expect(models.map((option) => option.props('value'))).toEqual(['一加Ace5', '一加Ace5 至尊版'])
  expect(wrapper.get('[role=dialog]').text()).not.toContain('全部版本')
  expect(disabled('确定修改')).toBe(true)
  await click('确认修改')
  const scope = {
    scopeType: 'MODEL',
    brandName,
    seriesId,
    modelName: '一加Ace5 至尊版',
    fromStatus: 2,
    toStatus: 1,
  }
  expect(preview).toHaveBeenCalledExactlyOnceWith(scope)
  expect(wrapper.get('.catalog-status-confirmation').text()).toContain('25 件商品')
  const counts = () =>
    [goodsPath, goodsPath + '/summary'].map(
      (name) =>
        fetch.mock.calls.filter(([path]) => new URL(path, 'http://localhost').pathname === name)
          .length,
    )
  const before = counts()
  await click('确定修改')
  expect(update).toHaveBeenCalledExactlyOnceWith({ ...scope, expectedVersion: version })
  expect(counts()[0]).toBeGreaterThan(before[0])
  expect(counts()[1]).toBeGreaterThan(before[1])
})

it('修改筛选及并发冲突均使确认失效，保留范围且无变更时不能提交', async () => {
  const preview = vi
    .fn()
    .mockResolvedValueOnce({ matchedCount: 3, changeCount: 3, scopeVersion: 'a'.repeat(64) })
    .mockResolvedValueOnce({ matchedCount: 3, changeCount: 2, scopeVersion: 'b'.repeat(64) })
    .mockResolvedValueOnce({ matchedCount: 2, changeCount: 0, scopeVersion: 'c'.repeat(64) })
  const update = vi.fn(() =>
    Response.json(
      { code: 'CATALOG_GOODS_BATCH_CHANGED', message: '范围内商品已变化，请重新预览。' },
      { status: 409 },
    ),
  )
  await open('ADMIN', {
    ['POST ' + batchPath + '/preview']: preview,
    ['PUT ' + batchPath]: update,
  })
  await selectTree('Ace系列')
  await click('批量改状态')
  await click('确认修改')
  expect(preview.mock.calls[0][0]).toEqual({
    scopeType: 'SERIES',
    seriesId,
    brandName,
    fromStatus: 2,
    toStatus: 1,
  })
  const all = select('批量当前状态')
    .findAllComponents({ name: 'ElOption' })
    .find((item) => /全部/.test(item.props('label')))
  expect(all).toBeDefined()
  await click('返回调整')
  await choose('批量当前状态', all.props('value'))
  await choose('批量目标状态', 3)
  expect(disabled('确定修改')).toBe(true)
  await click('确认修改')
  const scope = preview.mock.calls[1][0]
  expect(scope).toMatchObject({ scopeType: 'SERIES', brandName, seriesId, toStatus: 3 })
  expect(scope.fromStatus ?? null).toBeNull()
  expect(scope.modelName).toBeUndefined()
  await click('确定修改')
  expect(update).toHaveBeenCalledExactlyOnceWith({ ...scope, expectedVersion: 'b'.repeat(64) })
  expect(disabled('确定修改')).toBe(true)
  expect(wrapper.text()).toContain('核对选择后再次点击「确认修改」')
  expect(select('批量目标状态').props('modelValue')).toBe(3)
  await click('确认修改')
  expect(preview.mock.calls[2][0]).toEqual(scope)
  expect(wrapper.text()).toContain('所选商品均已处于目标状态，无需修改')
  expect(disabled('确定修改')).toBe(true)
  expect(update).toHaveBeenCalledTimes(1)
})

it('切换范围后迟到的预览不能提交，同一确认连点只写一次', async () => {
  const old = Promise.withResolvers()
  const write = Promise.withResolvers()
  const current = 'd'.repeat(64)
  const preview = vi.fn().mockReturnValueOnce(old.promise).mockResolvedValueOnce({
    matchedCount: 4,
    changeCount: 4,
    scopeVersion: current,
  })
  const update = vi.fn(() => write.promise)
  await open('ADMIN', {
    ['POST ' + batchPath + '/preview']: preview,
    ['PUT ' + batchPath]: update,
  })
  await selectTree('Ace系列')
  await click('批量改状态')
  await click('确认修改')
  await choose('批量目标状态', 4)
  old.resolve({ matchedCount: 3, changeCount: 3, scopeVersion: 'e'.repeat(64) })
  await flushPromises()
  expect(disabled('确定修改')).toBe(true)
  await click('确认修改')
  const confirm = button('确定修改')
  await Promise.all([confirm.trigger('click'), confirm.trigger('click')])
  expect(update).toHaveBeenCalledExactlyOnceWith({
    scopeType: 'SERIES',
    seriesId,
    brandName,
    fromStatus: 2,
    toStatus: 4,
    expectedVersion: current,
  })
  write.resolve({ changedCount: 4 })
  await flushPromises()
})
