// @vitest-environment jsdom
import { mount } from '@vue/test-utils'
import { afterEach, expect, it, vi } from 'vitest'
import DelegationCutoffField from '../../src/views/admin/users/DelegationCutoffField.vue'

let wrapper
const date = () => wrapper.get('input[aria-label="截止日期"]')
const time = () => wrapper.get('input[aria-label="截止时刻"]')
const toggle = () => wrapper.get('button[aria-label="选择截止日期和时间"]')
const part = (label) => wrapper.get(`select[aria-label="选择${label}"]`)
const button = (text) => wrapper.findAll('button').find((item) => item.text() === text)
function open(modelValue = '') {
  wrapper = mount(DelegationCutoffField, {
    attachTo: document.body,
    props: {
      modelValue,
      'onUpdate:modelValue': (value) => wrapper.setProps({ modelValue: value }),
    },
  })
}
afterEach(() => {
  wrapper?.unmount()
  vi.useRealTimers()
})

it('手输两栏保留秒，缺项、无效日期或不完整时刻即时撤销上次有效值', async () => {
  open()
  await time().setValue('08:09:07')
  expect(wrapper.props('modelValue')).toBe('')
  await date().setValue('2028-02-29')
  expect(wrapper.props('modelValue')).toBe('2028-02-29T08:09:07')
  await time().setValue('08:09:')
  expect(wrapper.props('modelValue')).toBe('')
  expect(time().element.value).toBe('08:09:')
  expect(date().element.value).toBe('2028-02-29')
  await time().setValue('24:00:00')
  expect(wrapper.props('modelValue')).toBe('')
  await date().setValue('2027-02-29')
  await time().setValue('00:00:00')
  expect(wrapper.props('modelValue')).toBe('')
  await date().setValue('2027-03-01')
  expect(wrapper.props('modelValue')).toBe('2027-03-01T00:00:00')
  await date().setValue('')
  expect(wrapper.props('modelValue')).toBe('')
  expect(time().element.value).toBe('00:00:00')
})

it('快捷截止以点击时的北京时间划日，跨年后仍取所选当日最后一秒', async () => {
  vi.useFakeTimers({ toFake: ['Date'] })
  vi.setSystemTime(new Date('2026-12-31T15:59:59Z'))
  open()
  await button('今天结束').trigger('click')
  expect(wrapper.props('modelValue')).toBe('2026-12-31T23:59:59')
  await button('明天结束').trigger('click')
  expect(wrapper.props('modelValue')).toBe('2027-01-01T23:59:59')
  vi.setSystemTime(new Date('2026-12-31T16:00:01Z'))
  await button('明天结束').trigger('click')
  expect(date().element.value).toBe('2027-01-02')
  expect(time().element.value).toBe('23:59:59')
  expect(wrapper.props('modelValue')).toBe('2027-01-02T23:59:59')
})

it('在行内选择日期和时分秒时保留原值，Esc 取消，确认一次带入精确截止秒', async () => {
  open('2028-01-10T09:08:07')
  expect(wrapper.find('[role="grid"]').exists()).toBe(false)
  await toggle().trigger('click')
  const day = () =>
    wrapper
      .get('[role="grid"]')
      .findAll('td')
      .find((cell) => cell.text() === '17')
  await day().trigger('click')
  await part('小时').setValue('07')
  await part('分钟').setValue('05')
  expect(wrapper.props('modelValue')).toBe('2028-01-10T09:08:07')
  await day().trigger('keydown', { key: 'Escape' })
  expect(wrapper.find('[role="grid"]').exists()).toBe(false)
  expect(document.activeElement).toBe(toggle().element)
  await toggle().trigger('click')
  expect(part('小时').element.value).toBe('09')
  expect(part('分钟').element.value).toBe('08')
  await day().trigger('click')
  await part('秒钟').setValue('36')
  await button('使用所选时间').trigger('click')
  expect(wrapper.props('modelValue')).toBe('2028-01-17T09:08:36')
  expect(wrapper.emitted('calendar-open-change')).toEqual([[true], [false], [true], [false]])
})

it('面板使用北京今日作为标记和默认日期，空时刻显示到当日结束，确认前模型仍为空', async () => {
  vi.useFakeTimers({ toFake: ['Date'] })
  vi.setSystemTime(new Date('2026-12-01T16:00:01Z'))
  open()
  await toggle().trigger('click')
  expect(wrapper.get('[title="北京时间今天"]').text()).toBe('2')
  expect(part('小时').element.value).toBe('23')
  expect(part('分钟').element.value).toBe('59')
  expect(part('秒钟').element.value).toBe('59')
  expect(wrapper.props('modelValue')).toBe('')
  await button('使用所选时间').trigger('click')
  expect(wrapper.props('modelValue')).toBe('2026-12-02T23:59:59')
})

it('面板带入手输到一半的时刻，外层继续输入时收起并丢弃旧面板草稿', async () => {
  open('2026-12-13T08:09:10')
  await time().setValue('08:09:')
  await toggle().trigger('click')
  expect(part('小时').element.value).toBe('08')
  expect(part('分钟').element.value).toBe('09')
  expect(part('秒钟').element.value).toBe('')
  expect(button('使用所选时间').element.disabled).toBe(true)
  await part('小时').setValue('20')
  await time().setValue('08:09:11')
  expect(wrapper.props('modelValue')).toBe('2026-12-13T08:09:11')
  expect(wrapper.find('[role="grid"]').exists()).toBe(false)
})

it('外部重置能清空两栏，禁用中收起日历并锁定所有控件', async () => {
  open('2026-12-13T01:02:03')
  await wrapper.setProps({ modelValue: '' })
  expect(date().element.value).toBe('')
  expect(time().element.value).toBe('')
  await toggle().trigger('click')
  await wrapper.setProps({ disabled: true })
  expect(wrapper.find('[role="grid"]').exists()).toBe(false)
  expect(wrapper.emitted('calendar-open-change')).toEqual([[true], [false]])
  expect(wrapper.findAll('input,button').every((control) => control.element.disabled)).toBe(true)
})
