import { expect, it } from 'vitest'
import { subsidyChanges, subsidyText } from '../../src/utils/policy-coverage'
it('固定补贴只展示和比较固定金额，保留分位精度', () => {
  const fixed = (fixedAmount) => ({
    subsidyMode: 'FIXED',
    fixedAmount,
  })
  expect(subsidyText(fixed('0.10'))).toBe('固定补贴 · 0.10 元')
  expect(subsidyChanges(fixed('0.10'), fixed('0.30'))).toEqual(['固定金额：增加 0.20 元'])
  expect(subsidyChanges(fixed('1'), fixed('1.00'))).toEqual(['固定金额：不变'])
  expect(subsidyChanges(fixed('99999999.99'), fixed('0.00'))).toEqual([
    '固定金额：减少 99999999.99 元',
  ])
})

it('同基数比例按百分点比较，换方式或换基数不推算金额', () => {
  const ratio = {
    subsidyMode: 'RATIO',
    ratio: '10.10',
    priceBase: 'RETAIL_PRICE',
    maxSubsidyAmount: '300.00',
  }
  expect(subsidyChanges(ratio, { ...ratio, ratio: '10.30' })).toEqual([
    '补贴比例：增加 0.20 个百分点',
    '每台补贴上限：不变',
  ])
  expect(subsidyChanges(ratio, { ...ratio, priceBase: 'POLICY_PRICE' })).toEqual([
    '计算基数变更，比例不直接比较',
    '每台补贴上限：不变',
  ])
  expect(subsidyChanges(ratio, { subsidyMode: 'FIXED', fixedAmount: '10.00' })).toEqual([
    '补贴方式变更，金额与比例不直接比较',
  ])
  expect(subsidyChanges(null, ratio)).toEqual(['未找到完整补贴方案，请核对整单内容'])
})

it('逐段显示每台补贴上限，换基数后仍按元精确比较上限', () => {
  const ratio = {
    subsidyMode: 'RATIO',
    ratio: '7.50',
    priceBase: 'HAND_PRICE',
    maxSubsidyAmount: '200.01',
  }
  const zeroCap = { ...ratio, maxSubsidyAmount: '0.00' }
  expect(subsidyText(zeroCap)).toBe('比例补贴 · 7.50% · 到手价 · 每台补贴上限 0.00 元')
  expect(subsidyChanges(ratio, zeroCap)).toEqual(['补贴比例：不变', '每台补贴上限：减少 200.01 元'])
  expect(
    subsidyChanges(ratio, { ...ratio, priceBase: 'POLICY_PRICE', maxSubsidyAmount: '200.21' }),
  ).toEqual(['计算基数变更，比例不直接比较', '每台补贴上限：增加 0.20 元'])
})
