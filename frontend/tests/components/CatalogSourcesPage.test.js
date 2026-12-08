// @vitest-environment jsdom
import { flushPromises, mount } from '@vue/test-utils'
import { ElMessageBox } from 'element-plus'
import { afterEach, expect, it, vi } from 'vitest'
import { authSession } from '../../src/composables/useAuthSession'
import CatalogSourcesPage from '../../src/views/admin/catalog/CatalogSourcesPage.vue'

const jobsPath = '/api/admin/goods-sync/jobs'
const brandName = '一加手机'
let importPage

afterEach(() => {
  importPage?.unmount()
  importPage = null
  authSession.setLogin(null)
  vi.restoreAllMocks()
  vi.unstubAllGlobals()
})

async function openImport(
  status,
  {
    canClean = true,
    contentCount = 2,
    readCount = contentCount,
    brands = [brandName],
    syncMode = 'FULL',
    syncDate,
  } = {},
) {
  let job = status && {
    id: '9007199254740993',
    recordVersion: 5,
    brandName,
    status,
    syncMode,
    syncDate,
    readCount,
    contentCount,
    canResume: status === 'PAUSED',
  }
  const cancel = vi.fn((body) => {
    expect(body).toEqual({ recordVersion: 5 })
    job = { ...job, status: 'CANCELLED', recordVersion: 6, contentCount: 0 }
    return job
  })
  const start = vi.fn((body) => {
    job = {
      id: '9007199254740994',
      brandName: body.brandName,
      syncMode: body.mode,
      syncDate: body.date,
      status: 'QUEUED',
      recordVersion: 0,
      readCount: 0,
      contentCount: 0,
    }
    return job
  })
  const fetch = vi.fn(async (path, init) => {
    if (path === jobsPath && init.method !== 'POST') {
      return Response.json({ configured: true, jobs: job ? [job] : [] })
    }
    if (path === jobsPath && init.method === 'POST') {
      return Response.json(start(JSON.parse(init.body)))
    }
    if (job && path === jobsPath + '/' + job.id + '/cancel' && init.method === 'POST') {
      return Response.json(cancel(JSON.parse(init.body)))
    }
    if (path === '/api/admin/catalog/source-brands') {
      return Response.json({ brandNames: brands })
    }
    if (path.startsWith('/api/admin/source-goods?')) {
      return Response.json({ items: [], total: 0 })
    }
    throw new Error('意外请求 ' + path)
  })
  vi.stubGlobal('fetch', fetch)
  const permissions = canClean ? ['catalog.import', 'catalog.clean'] : ['catalog.import']
  authSession.setLogin({ user: { roleCodes: ['PURCHASE'], permissions } })
  const router = { push: vi.fn() }
  importPage = mount(CatalogSourcesPage, {
    props: { showImport: true },
    global: { mocks: { $router: router } },
  })
  await flushPromises()
  return { cancel, fetch, router, start }
}

function importButton(label) {
  return importPage.findAll('button').find((button) => button.text() === label)
}

async function clickImport(label) {
  expect(importButton(label), '可操作的按钮 ' + label).toBeDefined()
  await importButton(label).trigger('click')
  await flushPromises()
}

it('采购提交货品名称或货号后区分未匹配与空库，重置后清除关键词', async () => {
  const { fetch } = await openImport(null)
  await clickImport('取消')
  const input = importPage.get('.source-search input')
  for (const keyword of ['一加Turbo 6Xs 白里挑一 6+256', 'T6XS6256B']) {
    await input.setValue(keyword)
    await importPage.get('.source-filters').trigger('submit')
    await flushPromises()
    const [url] = fetch.mock.calls.findLast(([path]) => path.startsWith('/api/admin/source-goods?'))
    const params = new URLSearchParams(url.split('?')[1])
    expect(params.get('keyword')).toBe(keyword)
    expect(params.get('brandName')).toBe(brandName)
    expect(importPage.get('.source-table').text()).toContain('未找到匹配的商品')
  }
  await clickImport('重置')
  expect(input.element.value).toBe('')
  expect(importPage.get('.source-table').text()).toContain('暂无已入库商品')
})

it('未发起导入时可以取消填写，不创建或取消后台任务', async () => {
  const { fetch } = await openImport(null)
  await clickImport('取消')
  expect(importPage.getComponent({ name: 'ElDialog' }).props('modelValue')).toBe(false)
  expect(fetch.mock.calls.some(([, init]) => init.method === 'POST')).toBe(false)
  await clickImport('导入商品')
  expect(importButton('开始导入').element.disabled).toBe(false)
})

it.each(['QUEUED', 'RUNNING', 'PAUSED'])(
  '%s 任务在主页及进度中显示暂存数量，确认后丢弃本次暂存',
  async (status) => {
    const { cancel } = await openImport(status, {
      readCount: 5,
      syncMode: 'CREATED',
      syncDate: '2026-09-16',
    })
    const confirm = vi
      .spyOn(ElMessageBox, 'confirm')
      .mockRejectedValueOnce('cancel')
      .mockResolvedValueOnce('confirm')
    const close = importPage.findAll('button').find((button) => button.text().includes('关闭'))
    expect(close).toBeDefined()
    await close.trigger('click')
    await flushPromises()
    expect(importPage.getComponent({ name: 'ElDialog' }).props('modelValue')).toBe(false)
    expect(cancel).not.toHaveBeenCalled()
    expect(importPage.get('.source-progress-summary').text()).toMatch(/已暂存\s*2/)
    await clickImport('查看进度')
    const progress = importPage.get('.source-job').text()
    expect(progress).toContain(brandName)
    expect(progress).toMatch(/已暂存[^0-9]*2/)
    expect(importButton('去清洗')).toBeUndefined()
    expect(importButton('查看该日商品')).toBeUndefined()
    if (status !== 'PAUSED') {
      expect(progress).toMatch(/关闭.*后台.*继续/)
    }
    await clickImport('取消导入')
    const warning = confirm.mock.calls[0][0]
    expect(warning).toMatch(/暂存/)
    expect(warning).toMatch(/全部|所有|整批/)
    expect(warning).toMatch(/丢弃|撤销|清除|删除|作废/)
    expect(warning).toMatch(
      /(?:已有|原有|既有|已入库).*(?:保留|不受影响|不变|保持)|不影响.*(?:已有|原有|既有|已入库)/,
    )
    expect(cancel).not.toHaveBeenCalled()
    await clickImport('取消导入')
    expect(cancel).toHaveBeenCalledExactlyOnceWith({ recordVersion: 5 })
    expect(importButton('取消导入')).toBeUndefined()
    const result = importPage.get('.source-job').text()
    expect(result).toMatch(/本次(?:已)?入库[^0-9]*0/)
    expect(result).toMatch(/已读取原文[^0-9]*5/)
    expect(importButton('去清洗')).toBeUndefined()
    expect(importButton('查看该日商品')).toBeUndefined()
  },
)

it('切换到其他品牌时首页不显示该活动任务的进度入口', async () => {
  const { cancel } = await openImport('RUNNING', { brands: [brandName, 'OPPO手机'] })
  const close = importPage.findAll('button').find((button) => button.text().includes('关闭'))
  expect(close).toBeDefined()
  await close.trigger('click')
  await flushPromises()
  expect(importButton('查看进度')).toBeDefined()
  await importPage.get('[id="tab-OPPO手机"]').trigger('click')
  await flushPromises()
  expect(importButton('查看进度')).toBeUndefined()
  expect(cancel).not.toHaveBeenCalled()
})

it('取消回执丢失后读到同品牌的新任务，原任务的重试提示不出现在新进度上', async () => {
  const { fetch } = await openImport('RUNNING')
  const nextJob = {
    id: '9007199254740994',
    brandName,
    status: 'RUNNING',
    syncMode: 'FULL',
    readCount: 73,
    contentCount: 71,
    recordVersion: 1,
  }
  const lost = vi.fn(() => Promise.reject(new TypeError('连接中断')))
  const previous = fetch.getMockImplementation()
  fetch.mockImplementation((path, init) => {
    if (path === jobsPath + '/9007199254740993/cancel' && init.method === 'POST') {
      return lost()
    }
    if (path === jobsPath && init.method !== 'POST') {
      return Response.json({ configured: true, jobs: [nextJob] })
    }
    return previous(path, init)
  })
  vi.spyOn(ElMessageBox, 'confirm').mockResolvedValueOnce('confirm')
  await clickImport('取消导入')
  expect(lost).toHaveBeenCalledOnce()
  expect(importPage.get('.source-job').text()).toContain('73')
  expect(importPage.get('[role=dialog]').text()).not.toMatch(/核对任务状态后再试|重试取消/)
  expect(fetch.mock.calls.filter(([, init]) => init.method === 'POST')).toHaveLength(1)
})

it.each([
  ['FULL', null],
  ['CREATED', '2026-09-16'],
])('%s 任务取消后重新导入仅回填原范围，用户再次开始才创建任务', async (syncMode, syncDate) => {
  const { start } = await openImport('RUNNING', {
    syncMode,
    syncDate,
    brands: ['OPPO手机', brandName],
  })
  vi.spyOn(ElMessageBox, 'confirm').mockResolvedValueOnce('confirm')
  await clickImport('取消导入')
  expect(importPage.find('.source-import-form').exists()).toBe(false)
  await clickImport('重新导入')
  expect(start).not.toHaveBeenCalled()
  const form = importPage.get('.source-import-form')
  expect(form.getComponent({ name: 'ElSelect' }).props('modelValue')).toBe(brandName)
  expect(form.get(`input[type=radio][value="${syncMode}"]`).element.checked).toBe(true)
  if (syncMode === 'CREATED') {
    expect(form.getComponent({ name: 'ElDatePicker' }).props('modelValue')).toBe(syncDate)
  }
  expect(importButton('重新导入')).toBeUndefined()
  await clickImport('开始导入')
  expect(start).toHaveBeenCalledExactlyOnceWith({
    brandName,
    mode: syncMode,
    date: syncDate,
    idempotencyKey: expect.any(String),
  })
})

it('按修改日的接口任务取消后不提供重新导入', async () => {
  await openImport('RUNNING', { syncMode: 'MODIFIED', syncDate: '2026-09-16' })
  vi.spyOn(ElMessageBox, 'confirm').mockResolvedValueOnce('confirm')
  await clickImport('取消导入')
  expect(importButton('重新导入')).toBeUndefined()
})

it('已成功入库的全量任务展示入库与读取数量，可跳转到对应品牌清洗', async () => {
  const { router } = await openImport('SUCCEEDED', { contentCount: 2, readCount: 5 })
  const result = importPage.get('.source-job').text()
  expect(result).toMatch(/本次(?:已)?入库[^0-9]*2/)
  expect(result).toMatch(/已读取原文[^0-9]*5/)
  expect(importPage.find('.source-import-form').exists()).toBe(true)
  expect(importButton('重新导入')).toBeUndefined()
  await clickImport('去清洗')
  expect(router.push).toHaveBeenCalledOnce()
  expect(router.push).toHaveBeenCalledWith({ name: 'catalog-cleaning', query: { brandName } })
})

it('再次打开已取消的建档日任务时可填写设置，未提供查看该日商品、去清洗或重复的重新导入入口', async () => {
  await openImport('CANCELLED', {
    syncMode: 'CREATED',
    syncDate: '2026-09-16',
    contentCount: 0,
  })
  expect(importPage.find('.source-import-form').exists()).toBe(true)
  expect(importButton('开始导入')).toBeDefined()
  expect(importButton('去清洗')).toBeUndefined()
  expect(importButton('查看该日商品')).toBeUndefined()
  expect(importButton('重新导入')).toBeUndefined()
})

it('从按建档日导入任务去清洗时保留已导入的日期', async () => {
  const date = '2026-09-16'
  const { router } = await openImport('SUCCEEDED', { syncMode: 'CREATED', syncDate: date })
  await clickImport('去清洗')
  expect(router.push).toHaveBeenCalledWith({
    name: 'catalog-cleaning',
    query: { brandName, createdDate: date },
  })
})

it.each([
  ['导入权限未含清洗', 'SUCCEEDED', false, 2],
  ['任务尚在执行', 'RUNNING', true, 2],
  ['成功但没有已入库商品', 'SUCCEEDED', true, 0],
])('%s 时隐藏去清洗入口', async (_, status, canClean, contentCount) => {
  await openImport(status, { canClean, contentCount })
  expect(importButton('去清洗')).toBeUndefined()
})

it('按接口字段分别显示 SKU 和商品修改时间，并保留毫秒差异', async () => {
  const items = [
    {
      id: '1',
      createdDate: '2026-09-16',
      gmtModified: 1748428975000,
      goodsGmtModified: 1714359067000,
    },
    { id: '2', gmtModified: 1748428975001, goodsGmtModified: 1748428975012 },
    { id: '3', gmtModified: null, goodsGmtModified: 1714359067000 },
  ]
  vi.stubGlobal(
    'fetch',
    vi.fn(async (path) => {
      if (path === '/api/admin/catalog/source-brands') {
        return Response.json({ brandNames: ['OPPO手机'] })
      }
      const body = path.startsWith('/api/admin/source-goods?')
        ? { items, total: items.length }
        : { configured: true, jobs: [] }
      return Response.json(body)
    }),
  )
  const wrapper = mount(CatalogSourcesPage)
  try {
    await flushPromises()
    const fields = wrapper
      .findAll('.source-table thead th')
      .map((column) => column.element.querySelector('small')?.textContent)
    const skuTime = fields.indexOf('gmtModified')
    const goodsTime = fields.indexOf('goodsGmtModified')
    const times = wrapper.findAll('.source-table tbody tr').map((row) => {
      const cells = row.findAll('td')
      return [cells[skuTime].text(), cells[goodsTime].text()]
    })
    expect(times).toEqual([
      ['2025/5/28 18:42:55', '2024/4/29 10:51:07'],
      ['2025/5/28 18:42:55.001', '2025/5/28 18:42:55.012'],
      ['—', '2024/4/29 10:51:07'],
    ])
    expect(wrapper.get('.source-table tbody tr').text()).toContain('2026-09-16')
  } finally {
    wrapper.unmount()
    vi.unstubAllGlobals()
  }
})

it('从建档日任务查看该日商品，重置后恢复全部来源', async () => {
  const fetch = vi.fn(async (path) => {
    if (path === '/api/admin/catalog/source-brands') {
      return Response.json({ brandNames: ['OPPO手机', '一加手机'] })
    }
    if (path.startsWith('/api/admin/source-goods?')) {
      return Response.json({ items: [], total: 0 })
    }
    return Response.json({
      configured: true,
      jobs: [
        {
          id: '1',
          brandName: '一加手机',
          status: 'SUCCEEDED',
          syncMode: 'CREATED',
          syncDate: '2026-09-16',
          contentCount: 2,
        },
      ],
    })
  })
  vi.stubGlobal('fetch', fetch)
  const wrapper = mount(CatalogSourcesPage)
  try {
    await flushPromises()
    const button = (label) => wrapper.findAll('button').find((item) => item.text() === label)
    const listParams = () => {
      const path = fetch.mock.calls
        .filter(([url]) => url.startsWith('/api/admin/source-goods?'))
        .at(-1)[0]
      return new URLSearchParams(path.split('?')[1])
    }
    await wrapper.get('[id="tab-一加手机"]').trigger('click')
    await button('导入商品').trigger('click')
    await flushPromises()
    expect(fetch.mock.calls.filter(([path]) => path === '/api/admin/goods-sync/jobs')).toHaveLength(
      2,
    )
    expect(wrapper.get('.source-import-form').text()).toContain('一加手机')
    expect(wrapper.get('.source-job').text()).toContain('2026-09-16')
    await button('查看该日商品').trigger('click')
    await flushPromises()
    expect(listParams().get('createdDate')).toBe('2026-09-16')
    expect(listParams().get('brandName')).toBe('一加手机')
    expect(listParams().get('page')).toBe('1')
    await button('重置').trigger('click')
    await flushPromises()
    expect(listParams().has('createdDate')).toBe(false)
    expect(listParams().has('brandName')).toBe(false)
  } finally {
    wrapper.unmount()
    vi.unstubAllGlobals()
  }
})
