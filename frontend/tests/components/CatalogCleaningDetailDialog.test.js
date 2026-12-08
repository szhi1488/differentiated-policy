// @vitest-environment jsdom
import { flushPromises, mount } from '@vue/test-utils'
import { afterEach, expect, it } from 'vitest'
import CatalogCleaningDetailDialog from '../../src/views/admin/catalog/CatalogCleaningDetailDialog.vue'

let wrapper
afterEach(() => wrapper?.unmount())

async function openReview(action, overrides = {}) {
  const candidate = {
    seriesName: 'Ace系列',
    modelName: '一加Ace5 至尊版',
    spec: '12GB+512GB',
    colorName: null,
    colorCandidates: ['雾蓝', '曜黑'],
    suggestedAction: action,
    ...overrides,
  }
  const detail = {
    original: {
      goodsField1: '一加Ace5 至尊版 12+512',
      goodsField4: 'Ace系列',
      cateName: '一加Ace5 至尊版',
      skuName: action === 'CORRECT_SOURCE' ? '8+256' : '12+512',
    },
    candidate,
    result: { ...candidate, id: '71', recordVersion: 3, status: 'REVIEW_REQUIRED' },
  }
  wrapper = mount(CatalogCleaningDetailDialog, {
    props: { open: true, detail },
    global: { stubs: { teleport: true } },
  })
  await flushPromises()
}

function button(label) {
  return wrapper.findAll('button').find((entry) => entry.text() === label)
}

it('采购确认颜色时，系列、机型及配置仅供核对，提交政策名和字段 4 对应的值', async () => {
  await openReview('REVIEW')
  const inputs = wrapper.findAll('input:not([readonly]):not([disabled])')
  expect(inputs.map((entry) => entry.attributes('aria-label'))).toEqual(['颜色'])
  expect(wrapper.text()).toContain('一加Ace5 至尊版')
  expect(wrapper.text()).toContain('Ace系列')
  expect(wrapper.text()).toContain('12GB+512GB')
  expect(button('审核通过').element.disabled).toBe(true)
  await inputs[0].setValue('曜黑')
  await button('审核通过').trigger('click')
  expect(wrapper.emitted('review')).toEqual([
    [
      {
        decision: 'APPROVE',
        target: {
          seriesName: 'Ace系列',
          modelName: '一加Ace5 至尊版',
          spec: '12GB+512GB',
          colorName: '曜黑',
        },
      },
    ],
  ])
})

it('重新读取同一来源时保留采购手输的颜色，切换来源时显示新候选颜色', async () => {
  await openReview('REVIEW', { colorName: '曜黑' })
  const detail = wrapper.props('detail')
  const input = () => wrapper.get('input[aria-label="颜色"]')
  const withColor = (id, colorName) => ({
    ...detail,
    result: { ...detail.result, id, colorName, recordVersion: 4 },
    candidate: { ...detail.candidate, colorName },
  })
  await input().setValue('冰蓝')
  await wrapper.setProps({ busy: true })
  expect(button('审核通过').element.disabled).toBe(true)
  expect(button('审核不通过').element.disabled).toBe(true)
  await wrapper.setProps({ busy: false, conflict: true, reviewError: '商品处理结果已变化' })
  expect(button('审核通过').element.disabled).toBe(true)
  expect(button('审核不通过').element.disabled).toBe(true)
  await button('重新读取候选').trigger('click')
  expect(wrapper.emitted('reload')).toHaveLength(1)
  await wrapper.setProps({ detail: null, loading: true })
  await wrapper.setProps({
    detail: withColor('71', '新版黑'),
    loading: false,
    conflict: false,
    reviewError: '',
  })
  expect(input().element.value).toBe('冰蓝')
  await button('审核通过').trigger('click')
  expect(wrapper.emitted('review')[0][0].target.colorName).toBe('冰蓝')

  await wrapper.setProps({ detail: withColor('72', '珍珠白') })
  expect(input().element.value).toBe('珍珠白')
  await wrapper.setProps({ detail: withColor('72', '玉白') })
  expect(input().element.value).toBe('玉白')
})

it('来源的待审候选缺失时只读', async () => {
  await openReview('REVIEW')
  await wrapper.setProps({ detail: { ...wrapper.props('detail'), candidate: null } })
  expect(button('审核通过')).toBeUndefined()
  expect(button('审核不通过')).toBeUndefined()
})

it.each([
  ['核对配置与政策名不同', {}],
  ['系列缺失', { seriesName: null }],
  ['政策名无法拆分', { modelName: null, spec: null }],
])('来源需要修正（%s）时，引导重新导入并允许排除', async (_, override) => {
  await openReview('CORRECT_SOURCE', { colorName: '曜黑', ...override })
  expect(button('审核通过').element.disabled).toBe(true)
  expect(wrapper.text()).toMatch(/吉客云.*重新导入/)
  expect(wrapper.find('input[aria-label="颜色"]').exists()).toBe(false)
  await button('审核不通过').trigger('click')
  expect(wrapper.emitted('review')).toEqual([[{ decision: 'EXCLUDE' }]])
})

it('待审详情标明吉客云修正，排除后以实际处理状态为准', async () => {
  await openReview('CORRECT_SOURCE')
  expect(wrapper.text()).toContain('待吉客云修正')
  const detail = wrapper.props('detail')
  await wrapper.setProps({
    detail: { ...detail, result: { ...detail.result, status: 'EXCLUDED' } },
  })
  expect(wrapper.text()).toContain('已排除')
  expect(wrapper.text()).not.toContain('待吉客云修正')
  expect(button('审核通过')).toBeUndefined()
  expect(button('审核不通过')).toBeUndefined()
})
