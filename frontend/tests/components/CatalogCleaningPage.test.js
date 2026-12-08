// @vitest-environment jsdom
import { flushPromises, mount } from '@vue/test-utils'
import { ElMessageBox } from 'element-plus'
import { createMemoryHistory, RouterView } from 'vue-router'
import { afterEach, expect, it, vi } from 'vitest'
import { authSession } from '../../src/composables/useAuthSession'
import { createWorkspaceRouter } from '../../src/router'
import { roleSession } from '../fixtures/role-session'

let wrapper
afterEach(() => {
  wrapper?.unmount()
  authSession.setLogin(null)
  vi.unstubAllGlobals()
  vi.restoreAllMocks()
})

async function showCleaning({
  brand,
  createdDate,
  active = null,
  rows = [],
  canImport = true,
} = {}) {
  const user = roleSession('PURCHASE')
  if (!canImport) {
    user.permissions = ['catalog.clean']
  }
  authSession.setLogin({ user })
  const fetch = vi.fn(async (path) => {
    if (path.endsWith('/source-brands')) {
      return Response.json({ brandNames: ['一加手机', 'OPPO手机'] })
    }
    if (path.endsWith('/goods-sync/jobs')) {
      return Response.json({ configured: true, jobs: [] })
    }
    if (path.endsWith('/jobs/active')) {
      return active ? Response.json(active) : new Response(null, { status: 204 })
    }
    if (path.includes('/cleaning/preview?')) {
      return Response.json({ items: [], total: 8, eligible: 3 })
    }
    return Response.json({
      items: rows,
      total: rows.length,
      counts: { ALL: rows.length, PENDING: 0 },
    })
  })
  vi.stubGlobal('fetch', fetch)
  const router = createWorkspaceRouter(createMemoryHistory())
  await router.push({ name: 'catalog-cleaning', query: { brandName: brand, createdDate } })
  wrapper = mount(RouterView, { global: { plugins: [router] } })
  await flushPromises()
  return { fetch, router }
}

const button = (label, container = wrapper) =>
  container.findAll('button').find((item) => item.text() === label)
const openCleaning = () => wrapper.get('.cleaning-work-summary button').trigger('click')
const submitButton = () => button('开始清洗', wrapper.get('.cleaning-dialog-footer'))

it('离开清洗页后才确认旧弹框，不发起清洗任务', async () => {
  const { fetch, router } = await showCleaning({
    brand: '一加手机',
    createdDate: '2026-11-23',
    rows: [{ id: '9', status: 'PENDING' }],
  })
  let confirm
  const pending = new Promise((resolve) => {
    confirm = resolve
  })
  const dialog = vi.spyOn(ElMessageBox, 'confirm').mockReturnValue(pending)
  await openCleaning()
  await flushPromises()
  await submitButton().trigger('click')
  expect(dialog).toHaveBeenCalledTimes(1)
  await router.push({ name: 'catalog-sources' })
  await flushPromises()
  confirm('confirm')
  await flushPromises()
  expect(fetch.mock.calls.some(([, options]) => options.method === 'POST')).toBe(false)
})

it('按建档日导入后只查询该品牌当天的结果，预览沿用当天，同页切换日期后刷新范围', async () => {
  const { fetch, router } = await showCleaning({
    brand: '一加手机',
    createdDate: '2024-02-29',
    rows: [{ id: '9', status: 'PENDING' }],
  })
  const queries = (endpoint) =>
    fetch.mock.calls
      .filter(([path]) => path.includes(endpoint + '?'))
      .map(([path]) => new URL(path, 'http://localhost').searchParams)
  const initial = queries('/cleaning/results')
  expect(initial.length).toBeGreaterThan(0)
  expect(
    initial.every(
      (params) =>
        params.get('brandName') === '一加手机' && params.get('createdDate') === '2024-02-29',
    ),
  ).toBe(true)
  await openCleaning()
  await flushPromises()
  expect(queries('/cleaning/preview').at(-1).get('brandName')).toBe('一加手机')
  expect(queries('/cleaning/preview').at(-1).get('createdDate')).toBe('2024-02-29')
  for (const [brandName, createdDate, expected] of [
    ['一加手机', '2026-11-22', '2026-11-22'],
    ['一加手机', '2026-02-29', null],
    ['未分配品牌', '2026-11-23', null],
    ['一加手机', ['2026-11-23', '2026-11-24'], null],
  ]) {
    await router.push({ name: 'catalog-cleaning', query: { brandName, createdDate } })
    await flushPromises()
    expect(queries('/cleaning/results').at(-1).get('createdDate')).toBe(expected)
  }
  expect(fetch.mock.calls.some(([, options]) => options.method === 'POST')).toBe(false)
})

it('默认按建档日期清洗，选定日期后才查询待清洗数', async () => {
  const { fetch, router } = await showCleaning({
    brand: '一加手机',
    rows: [{ id: '3', status: 'PENDING', goodsName: '待识别商品' }],
  })
  const lastQuery = (endpoint) => {
    const path = fetch.mock.calls.filter(([url]) => url.includes(endpoint + '?')).at(-1)?.[0]
    return new URL(path, 'http://localhost').searchParams
  }
  expect(lastQuery('/cleaning/results').get('brandName')).toBe('一加手机')
  await openCleaning()
  await flushPromises()
  const form = wrapper.get('.cleaning-scope-form')
  expect(form.find('[aria-label="清洗建档日期"]').exists()).toBe(true)
  const datePicker = form.getComponent({ name: 'ElDatePicker' })
  expect(datePicker.props('modelValue')).toBeNull()
  expect(submitButton().element.disabled).toBe(true)
  expect(fetch.mock.calls.some(([url]) => url.includes('/cleaning/preview?'))).toBe(false)
  datePicker.vm.$emit('update:modelValue', '2026-11-23')
  await flushPromises()
  expect(lastQuery('/cleaning/preview').get('brandName')).toBe('一加手机')
  expect(lastQuery('/cleaning/preview').get('createdDate')).toBe('2026-11-23')
  expect(wrapper.text()).toContain('本次待清洗 3 条')
  expect(submitButton().element.disabled).toBe(false)
  await router.push({ name: 'catalog-cleaning', query: { brandName: '无权限品牌' } })
  await flushPromises()
  expect(lastQuery('/cleaning/results').get('brandName')).toBeFalsy()
  expect(fetch.mock.calls.some(([, options]) => options.method === 'POST')).toBe(false)
})

it('首页展示正在运行的任务和两类待处理入口', async () => {
  const { fetch } = await showCleaning({
    active: {
      id: '5',
      status: 'RUNNING',
      brandName: '一加手机',
      total: 10,
      processed: 4,
      progress: 40,
      resultCounts: { REVIEW_REQUIRED: 2 },
    },
    rows: [
      {
        id: '1',
        goodsName: '来源错误',
        status: 'REVIEW_REQUIRED',
        suggestedAction: 'CORRECT_SOURCE',
      },
      { id: '2', goodsName: '颜色待核对', status: 'REVIEW_REQUIRED', suggestedAction: 'REVIEW' },
    ],
  })
  expect(wrapper.get('[aria-label="清洗进度"]').text()).toContain('已处理 4 / 10 条')
  expect(button('查看差异')).toBeDefined()
  expect(button('审核')).toBeDefined()
  await button('查看该品牌待处理商品').trigger('click')
  await flushPromises()
  const path = fetch.mock.calls.filter(([url]) => url.includes('/cleaning/results?')).at(-1)[0]
  const params = new URL(path, 'http://localhost').searchParams
  expect(params.get('brandName')).toBe('一加手机')
  expect(params.get('status')).toBe('REVIEW_REQUIRED')
})

it.each([true, false])('首次空库按导入权限提供操作（%s）', async (canImport) => {
  const { router } = await showCleaning({ canImport })
  expect(wrapper.text()).toContain('还没有源商品')
  expect(Boolean(button('去导入商品'))).toBe(canImport)
  if (canImport) {
    await button('去导入商品').trigger('click')
    await vi.waitFor(() =>
      expect(router.currentRoute.value).toMatchObject({
        name: 'catalog-sources',
        query: { import: '1' },
      }),
    )
  }
})
