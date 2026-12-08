// @vitest-environment jsdom
import { afterEach, expect, it, vi } from 'vitest'
import { reviewAdminPolicy } from '../../src/api/admin-policies'
import { applyPolicyTimeAdjustments, previewPolicyTimeAdjustments } from '../../src/api/policies'
import { SUBSIDY_UPDATE_KEY } from '../../src/api/subsidy-timeline'

afterEach(() => {
  vi.restoreAllMocks()
  vi.unstubAllGlobals()
})

it('独立调整和采购通过后通知其他查询页，预览、驳回及失败请求不发布', async () => {
  const set = vi.spyOn(Storage.prototype, 'setItem')
  const remove = vi.spyOn(Storage.prototype, 'removeItem')
  const fetch = vi.fn(async () => Response.json({}))
  vi.stubGlobal('fetch', fetch)
  const endAdjustments = [{ target: { policyId: '27', recordVersion: 3 }, reason: '促销提前结束' }]
  const adjust = () => applyPolicyTimeAdjustments({ endAdjustments }, 'adjust-27')
  const review = (decision) =>
    reviewAdminPolicy('30', { recordVersion: 3, submissionVersion: 2, decision })
  await previewPolicyTimeAdjustments(endAdjustments)
  const receipt = { id: '30', recordVersion: 4, submissionVersion: 2 }
  fetch.mockResolvedValueOnce(Response.json({ ...receipt, status: 'REJECTED' }))
  await review('REJECT')
  for (const write of [adjust, () => review('APPROVE')]) {
    fetch.mockResolvedValueOnce(Response.json({ message: '政策已变更' }, { status: 409 }))
    await expect(write()).rejects.toMatchObject({ status: 409 })
  }
  const amended = { id: '27', status: 'APPROVED', recordVersion: 4, submissionVersion: 1 }
  for (const invalid of [
    { ...amended, id: '28' },
    { ...amended, recordVersion: 3 },
    { ...amended, submissionVersion: 0 },
    { id: '27', status: 'APPROVED' },
  ]) {
    fetch.mockResolvedValueOnce(Response.json([invalid]))
    await expect(adjust()).rejects.toMatchObject({ kind: 'parse' })
  }
  fetch.mockResolvedValueOnce(
    Response.json({ ...receipt, status: 'APPROVED', submissionVersion: 3 }),
  )
  await expect(review('APPROVE')).rejects.toMatchObject({ kind: 'parse' })
  expect(set).not.toHaveBeenCalled()
  expect(remove).not.toHaveBeenCalled()

  fetch.mockResolvedValueOnce(Response.json([amended]))
  await adjust()
  expect(set.mock.calls).toEqual([[SUBSIDY_UPDATE_KEY, '1']])
  expect(remove.mock.calls).toEqual([[SUBSIDY_UPDATE_KEY]])
  fetch.mockResolvedValueOnce(Response.json({ ...receipt, status: 'APPROVED' }))
  await review('APPROVE')
  expect(set.mock.calls).toEqual([
    [SUBSIDY_UPDATE_KEY, '1'],
    [SUBSIDY_UPDATE_KEY, '1'],
  ])
  expect(remove.mock.calls).toEqual([[SUBSIDY_UPDATE_KEY], [SUBSIDY_UPDATE_KEY]])
})
