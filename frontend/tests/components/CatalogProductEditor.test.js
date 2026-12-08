// @vitest-environment jsdom
import { flushPromises, mount } from '@vue/test-utils'
import { expect, it, vi } from 'vitest'
import CatalogProductEditor from '../../src/views/admin/catalog/CatalogProductEditor.vue'
import { CATALOG_SALES_STATES } from '../../src/constants/catalog'

it('手工商品分别保存完整机型和财经政策名原文', async () => {
  const saveProduct = vi.fn()
  const product = {
    goodsName: 'Ace5 商品',
    model: '一加Ace5',
    brandId: 'brand-1',
    seriesId: 'series-2',
    colorId: 'color-3',
    config: '12+256',
    status: 'pending',
  }
  const wrapper = mount(CatalogProductEditor, {
    props: { product, saveProduct, entries: [], statuses: CATALOG_SALES_STATES },
    global: { stubs: { teleport: true, ElSelect: true } },
  })
  try {
    await flushPromises()
    const form = wrapper.getComponent({ name: 'ElForm' })
    expect(form.findAll('label').map((label) => label.text())).not.toContain('版本')
    const model = form
      .findAllComponents({ name: 'ElFormItem' })
      .find((item) => item.props('prop') === 'model')
    await model.get('input').setValue('一加Ace5 至尊版')
    const policyName = form
      .findAllComponents({ name: 'ElFormItem' })
      .find((item) => item.props('prop') === 'policyName')
    await policyName.get('input').setValue(' 一加Ace5 至尊版 12+256Ａ ')
    await form.trigger('submit')
    await flushPromises()
    expect(saveProduct).toHaveBeenCalledExactlyOnceWith({
      name: 'Ace5 商品',
      policyName: ' 一加Ace5 至尊版 12+256Ａ ',
      brandId: '1',
      seriesId: '2',
      modelName: '一加Ace5 至尊版',
      ram: '12GB',
      rom: '256GB',
      colorId: '3',
      status: 2,
    })
  } finally {
    wrapper.unmount()
  }
})
