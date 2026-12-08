// @vitest-environment jsdom
import { effectScope } from 'vue'
import { afterEach, beforeEach, expect, it, vi } from 'vitest'
import {
  cancelGoodsJob,
  readGoodsJobs,
  readSourceGoods,
  startGoodsJob,
} from '../../src/api/catalog'
import { useSourceGoods } from '../../src/composables/useSourceGoods'

vi.mock('../../src/api/catalog', () => ({
  cancelGoodsJob: vi.fn(),
  readGoodsJobs: vi.fn(),
  readSourceGoods: vi.fn(),
  resumeGoodsJob: vi.fn(),
  startGoodsJob: vi.fn(),
}))

const brand = '一加手机'
const job = (status, canResume = false) => ({ id: '1', brandName: brand, status, canResume })
const overview = (...jobs) => ({ configured: true, jobs })
let scope

beforeEach(() => {
  vi.useFakeTimers()
  vi.resetAllMocks()
  scope = effectScope()
  readGoodsJobs.mockResolvedValue(overview())
  readSourceGoods.mockResolvedValue({ items: [], total: 0 })
})

afterEach(() => {
  scope.stop()
  vi.restoreAllMocks()
  vi.useRealTimers()
})

it('空闲不再读任务，开窗核对期间禁止发起导入，新发现的已完成任务会刷新商品', async () => {
  const source = scope.run(useSourceGoods)
  await vi.advanceTimersByTimeAsync(60_000)
  expect(readGoodsJobs).toHaveBeenCalledTimes(1)
  const pending = Promise.withResolvers()
  readGoodsJobs.mockReturnValueOnce(pending.promise)
  source.importOpen.value = true
  expect(source.jobsReady.value).toBe(false)
  await source.start(brand, { mode: 'FULL', date: null })
  expect(startGoodsJob).not.toHaveBeenCalled()
  pending.resolve(overview(job('SUCCEEDED')))
  await vi.advanceTimersByTimeAsync(60_000)
  expect(source.jobsReady.value).toBe(true)
  expect(readGoodsJobs).toHaveBeenCalledTimes(2)
  expect(readSourceGoods).toHaveBeenCalledTimes(2)
})

it('排队与运行时持续查询，读取故障后恢复，成功时刷新列表并停止', async () => {
  readGoodsJobs
    .mockResolvedValueOnce(overview(job('QUEUED')))
    .mockRejectedValueOnce(new Error('暂时无法读取进度'))
    .mockResolvedValueOnce(overview(job('RUNNING')))
    .mockResolvedValue(overview(job('SUCCEEDED')))
  const source = scope.run(useSourceGoods)
  await vi.advanceTimersByTimeAsync(3999)
  expect(readGoodsJobs).toHaveBeenCalledTimes(1)
  await vi.advanceTimersByTimeAsync(1)
  expect(source.jobsError.value).toBe('暂时无法读取进度')
  await vi.advanceTimersByTimeAsync(4000)
  expect(source.activeJob.value.status).toBe('RUNNING')
  expect(source.jobsError.value).toBe('')
  await vi.advanceTimersByTimeAsync(60_000)
  expect(readGoodsJobs).toHaveBeenCalledTimes(4)
  expect(readSourceGoods).toHaveBeenCalledTimes(2)
})

it('暂停任务仅在弹窗内等待冷却，允许续跑后停止自动查询', async () => {
  readGoodsJobs.mockResolvedValue(overview(job('PAUSED')))
  const source = scope.run(useSourceGoods)
  await vi.advanceTimersByTimeAsync(60_000)
  expect(readGoodsJobs).toHaveBeenCalledTimes(1)
  source.importOpen.value = true
  await vi.advanceTimersByTimeAsync(4000)
  expect(readGoodsJobs).toHaveBeenCalledTimes(3)
  source.importOpen.value = false
  await vi.advanceTimersByTimeAsync(60_000)
  expect(readGoodsJobs).toHaveBeenCalledTimes(3)
  source.importOpen.value = true
  await vi.advanceTimersByTimeAsync(0)
  readGoodsJobs.mockResolvedValue(overview(job('PAUSED', true)))
  await vi.advanceTimersByTimeAsync(60_000)
  expect(readGoodsJobs).toHaveBeenCalledTimes(5)
  expect(source.activeJob.value.canResume).toBe(true)
})

it.each([
  ['QUEUED', 'RUNNING'],
  ['RUNNING', 'RUNNING'],
  ['PAUSED', 'PAUSED'],
])('确认期间从 %s 到 %s，使用已确认的版本取消同一次导入', async (before, status) => {
  const initial = { ...job(before), recordVersion: 1 }
  const updated = { ...initial, status, canResume: status === 'PAUSED' }
  const cancelled = { ...updated, status: 'CANCELLED', recordVersion: 2 }
  readGoodsJobs
    .mockResolvedValueOnce(overview(initial))
    .mockResolvedValueOnce(overview(updated))
    .mockResolvedValue(overview(cancelled))
  cancelGoodsJob.mockResolvedValue(cancelled)
  const source = scope.run(useSourceGoods)
  await vi.advanceTimersByTimeAsync(0)
  await source.refreshJobs()
  await source.cancel(initial)
  expect(cancelGoodsJob).toHaveBeenCalledExactlyOnceWith(initial, expect.any(AbortSignal))
  expect(source.latest.value[brand].status).toBe('CANCELLED')
})

it.each([
  ['1', 'SUCCEEDED', 2],
  ['2', 'RUNNING', 1],
  ['1', 'RUNNING', 2],
  ['1', 'PAUSED', 3],
])('确认期间任务或操作版本已变化，不提交旧确认（%s %s v%s）', async (id, status, recordVersion) => {
  const initial = { ...job('PAUSED'), recordVersion: 1 }
  readGoodsJobs
    .mockResolvedValueOnce(overview(initial))
    .mockResolvedValue(overview({ ...initial, id, status, recordVersion }))
  const source = scope.run(useSourceGoods)
  await vi.advanceTimersByTimeAsync(0)
  await source.refreshJobs()
  await source.cancel(initial)
  expect(cancelGoodsJob).not.toHaveBeenCalled()
  expect(source.actionError.value).toContain('未提交取消')
})

it('取消遇到版本冲突先重新读取，沿用原任务的新版本才能再试', async () => {
  const initial = { ...job('RUNNING'), recordVersion: 1 }
  const updated = { ...initial, recordVersion: 2 }
  const verify = Promise.withResolvers()
  readGoodsJobs
    .mockResolvedValueOnce(overview(initial))
    .mockReturnValueOnce(verify.promise)
    .mockResolvedValue(overview({ ...updated, status: 'CANCELLED' }))
  cancelGoodsJob
    .mockRejectedValueOnce(
      Object.assign(new Error('导入任务状态已变化'), {
        kind: 'business',
        status: 409,
        code: 'CATALOG_JOB_CHANGED',
      }),
    )
    .mockResolvedValueOnce({ ...updated, status: 'CANCELLED' })
  const source = scope.run(useSourceGoods)
  await vi.advanceTimersByTimeAsync(0)
  void source.cancel(initial)
  await vi.advanceTimersByTimeAsync(0)
  expect(source.actionError.value).toContain('变化')
  await source.cancel(initial)
  expect(cancelGoodsJob).toHaveBeenCalledTimes(1)
  verify.resolve(overview(updated))
  await vi.advanceTimersByTimeAsync(0)
  await source.cancel(source.activeJob.value)
  expect(cancelGoodsJob).toHaveBeenLastCalledWith(updated, expect.any(AbortSignal))
})

it('取消回执丢失时读取同一任务终态，确认取消后清除不确定提示且不重复写入', async () => {
  const initial = { ...job('RUNNING'), recordVersion: 2 }
  const verify = Promise.withResolvers()
  readGoodsJobs.mockResolvedValueOnce(overview(initial)).mockReturnValueOnce(verify.promise)
  cancelGoodsJob.mockRejectedValue(new Error('network error'))
  const source = scope.run(useSourceGoods)
  await vi.advanceTimersByTimeAsync(0)
  void source.cancel(initial)
  await vi.advanceTimersByTimeAsync(0)
  expect(source.actionError.value).toContain('无法确认')
  verify.resolve(overview({ ...initial, status: 'CANCELLED', readCount: 12, contentCount: 0 }))
  await vi.advanceTimersByTimeAsync(0)
  expect(source.actionError.value).toBe('')
  expect(source.latest.value[brand]).toMatchObject({ readCount: 12, contentCount: 0 })
  expect(cancelGoodsJob).toHaveBeenCalledTimes(1)
})

it.each([
  ['1', 'SUCCEEDED', false],
  ['2', 'CANCELLED', true],
])('取消回执丢失后，只可根据原任务的确定终态消除歧义（%s %s）', async (id, status, uncertain) => {
  const original = { ...job('RUNNING'), recordVersion: 2 }
  readGoodsJobs
    .mockResolvedValueOnce(overview(original))
    .mockResolvedValue(overview({ ...original, id, status }))
  cancelGoodsJob.mockRejectedValue(new Error('network error'))
  const source = scope.run(useSourceGoods)
  await vi.advanceTimersByTimeAsync(0)
  await source.cancel(original)
  await vi.advanceTimersByTimeAsync(0)
  expect(source.actionError.value.includes('无法确认')).toBe(uncertain)
  expect(cancelGoodsJob).toHaveBeenCalledTimes(1)
})

it.each(['重新导入', '从主页开始'])('创建回执丢失后取消任务，%s 使用新请求号', async (entry) => {
  const original = {
    ...job('RUNNING'),
    recordVersion: 2,
    syncMode: 'CREATED',
    syncDate: '2026-09-16',
  }
  const cancelled = { ...original, status: 'CANCELLED', recordVersion: 3 }
  readGoodsJobs
    .mockResolvedValueOnce(overview())
    .mockResolvedValueOnce(overview(original))
    .mockResolvedValue(overview(cancelled))
  startGoodsJob
    .mockRejectedValueOnce(new Error('transport'))
    .mockResolvedValueOnce({ ...original, id: '2' })
  cancelGoodsJob.mockResolvedValueOnce(cancelled)
  const source = scope.run(useSourceGoods)
  await vi.advanceTimersByTimeAsync(0)
  const range = { mode: 'CREATED', date: '2026-09-16' }
  await source.start(brand, range)
  await source.cancel(original)
  await vi.advanceTimersByTimeAsync(0)
  if (entry === '重新导入') {
    expect(source.prepareRestart(cancelled)).toEqual({ brandName: brand, ...range })
  }
  expect(startGoodsJob).toHaveBeenCalledTimes(1)
  await source.start(brand, range)
  expect(startGoodsJob).toHaveBeenCalledTimes(2)
  expect(startGoodsJob.mock.calls[1][0].idempotencyKey).not.toBe(
    startGoodsJob.mock.calls[0][0].idempotencyKey,
  )
})

it('新任务创建回执不明，重读仍是原来已取消的任务时沿用同一请求号', async () => {
  const previous = { ...job('CANCELLED'), syncMode: 'FULL', syncDate: null, contentCount: 0 }
  readGoodsJobs.mockResolvedValue(overview(previous))
  startGoodsJob
    .mockRejectedValueOnce(new Error('timeout'))
    .mockResolvedValueOnce({ ...previous, id: '2', status: 'QUEUED' })
  const source = scope.run(useSourceGoods)
  await vi.advanceTimersByTimeAsync(0)
  await source.start(brand, { mode: 'FULL', date: null })
  await source.start(brand, { mode: 'FULL', date: null })
  expect(startGoodsJob).toHaveBeenCalledTimes(2)
  expect(startGoodsJob.mock.calls[0][0].idempotencyKey).toBe(
    startGoodsJob.mock.calls[1][0].idempotencyKey,
  )
})

it('暂存任务暂停或取消不会刷新正式原文列表', async () => {
  const first = { ...job('RUNNING'), recordVersion: 2, contentCount: 4 }
  const paused = { ...first, status: 'PAUSED', recordVersion: 3 }
  const cancelled = { ...paused, status: 'CANCELLED', recordVersion: 4, contentCount: 0 }
  readGoodsJobs
    .mockResolvedValueOnce(overview(first))
    .mockResolvedValueOnce(overview(paused))
    .mockResolvedValue(overview(cancelled))
  cancelGoodsJob.mockResolvedValue(cancelled)
  const source = scope.run(useSourceGoods)
  await vi.advanceTimersByTimeAsync(0)
  await source.refreshJobs()
  await source.cancel(paused)
  await vi.advanceTimersByTimeAsync(0)
  expect(readSourceGoods).toHaveBeenCalledTimes(1)
})
