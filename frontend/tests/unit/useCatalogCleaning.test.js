// @vitest-environment jsdom
import { effectScope, nextTick } from 'vue'
import { flushPromises } from '@vue/test-utils'
import { beforeEach, expect, it, vi } from 'vitest'
import {
  readActiveCleaningJob,
  readCleaningJob,
  readCleaningJobs,
  readCleaningPreview,
  readCleaningResults,
  readCleaningSource,
  retryCleaningSource,
  reviewCleaningSource,
  startCleaningJob,
} from '../../src/api/catalog'
import { useCatalogCleaning } from '../../src/composables/useCatalogCleaning'

vi.mock('../../src/api/catalog', () => ({
  readActiveCleaningJob: vi.fn(),
  readCleaningJob: vi.fn(),
  readCleaningJobs: vi.fn(),
  readCleaningPreview: vi.fn(),
  readCleaningResults: vi.fn(),
  readCleaningSource: vi.fn(),
  retryCleaningSource: vi.fn(),
  reviewCleaningSource: vi.fn(),
  startCleaningJob: vi.fn(),
}))

beforeEach(() => {
  vi.resetAllMocks()
  vi.mocked(readActiveCleaningJob).mockResolvedValue(null)
  vi.mocked(readCleaningJobs).mockResolvedValue({ items: [], total: 0 })
  vi.mocked(readCleaningResults).mockResolvedValue({ items: [], total: 0, counts: {} })
  vi.mocked(readCleaningPreview).mockResolvedValue({ items: [], total: 1, eligible: 3 })
})

it.each([
  ['超时', { kind: 'timeout' }],
  ['服务端错误', { kind: 'business', status: 503, message: '服务暂不可用' }],
])('重试遇到%s时打开记录，空闲时停止轮询，切回页面后刷新', async (_, cause) => {
  vi.useFakeTimers()
  const scope = effectScope()
  const hidden = vi.spyOn(document, 'hidden', 'get').mockReturnValue(false)
  vi.mocked(retryCleaningSource).mockRejectedValueOnce(cause)
  try {
    const cleaning = scope.run(useCatalogCleaning)
    await vi.advanceTimersByTimeAsync(30000)
    expect(readActiveCleaningJob).toHaveBeenCalledTimes(1)

    cleaning.openStart()
    await vi.advanceTimersByTimeAsync(30000)
    expect(readActiveCleaningJob).toHaveBeenCalledTimes(2)
    cleaning.startOpen.value = false
    expect(await cleaning.retry({ id: '2', recordVersion: 1 })).toBe(false)
    expect(cleaning.historyOpen.value).toBe(true)
    expect(cleaning.actionError.value).toContain('提交结果待确认')
    await vi.advanceTimersByTimeAsync(30000)
    expect(readActiveCleaningJob).toHaveBeenCalledTimes(3)
    expect(readCleaningJobs).toHaveBeenCalledTimes(1)

    hidden.mockReturnValue(true)
    document.dispatchEvent(new Event('visibilitychange'))
    vi.mocked(readCleaningResults).mockResolvedValue({ items: [{ id: '12' }], total: 1 })
    hidden.mockReturnValue(false)
    document.dispatchEvent(new Event('visibilitychange'))
    await vi.advanceTimersByTimeAsync(30000)
    expect(readActiveCleaningJob).toHaveBeenCalledTimes(4)
    expect(cleaning.table.data.value.items).toEqual([{ id: '12' }])
    expect(readCleaningJobs).toHaveBeenCalledTimes(2)
  } finally {
    scope.stop()
    hidden.mockRestore()
    vi.useRealTimers()
  }
})

const sourceDetail = (status, recordVersion = 3, id = '71') => ({
  result: { id, status, recordVersion, suggestedAction: 'REVIEW' },
  candidate: {
    seriesName: 'Ace系列',
    modelName: '一加Ace5',
    spec: '12GB+256GB',
    colorName: '曜黑',
  },
  original: { goodsNo: 'ACE5' },
})

it.each([
  ['超时', { kind: 'timeout', message: '请求超时' }],
  ['断网', { kind: 'network', message: '连接中断' }],
  ['服务端错误', { kind: 'business', status: 502, message: '网关错误' }],
  ['回执解析失败', { kind: 'parse', message: '回执解析失败' }],
  ['另一来源的回执', null],
])('人工审核遇到%s时必须核对，回读已排除的来源后只读', async (_, cause) => {
  const scope = effectScope()
  const response = Promise.withResolvers()
  readCleaningSource
    .mockResolvedValueOnce(sourceDetail('REVIEW_REQUIRED'))
    .mockResolvedValueOnce(sourceDetail('EXCLUDED', 4))
  reviewCleaningSource.mockReturnValueOnce(response.promise)
  try {
    const cleaning = scope.run(useCatalogCleaning)
    cleaning.openDetail({ id: '71' })
    await flushPromises()
    const decision = { decision: 'EXCLUDE' }
    const saving = cleaning.review(decision)
    expect(cleaning.busy.value).toBe(true)
    expect(await cleaning.review(decision)).toBe(false)
    if (cause) {
      response.reject(cause)
    } else {
      response.resolve(sourceDetail('EXCLUDED', 4, '72'))
    }
    expect(await saving).toBe(false)
    expect(cleaning.reviewError.value).toContain('待核对')
    expect(cleaning.detailId.value).toBe('71')
    expect(await cleaning.review(decision)).toBe(false)
    readCleaningResults.mockResolvedValueOnce({
      items: [sourceDetail('EXCLUDED', 4).result],
      total: 1,
      counts: { EXCLUDED: 1 },
    })
    await cleaning.loadDetail()
    await flushPromises()
    expect(cleaning.detail.data.value.result.status).toBe('EXCLUDED')
    expect(cleaning.table.data.value.items[0].status).toBe('EXCLUDED')
    expect(await cleaning.review(decision)).toBe(false)
    expect(reviewCleaningSource).toHaveBeenCalledTimes(1)
  } finally {
    scope.stop()
  }
})

it('人工审核版本冲突后，回读失败继续锁定，回读成功后显式提交新版本', async () => {
  const scope = effectScope()
  readCleaningSource
    .mockResolvedValueOnce(sourceDetail('REVIEW_REQUIRED'))
    .mockRejectedValueOnce(new Error('读取来源失败'))
    .mockResolvedValueOnce(sourceDetail('REVIEW_REQUIRED', 5, '72'))
    .mockResolvedValueOnce(sourceDetail('REVIEW_REQUIRED', 5))
  reviewCleaningSource
    .mockRejectedValueOnce({ status: 409, message: '来源版本已更新' })
    .mockResolvedValueOnce(sourceDetail('MANUAL_PASSED', 6))
  const approval = {
    decision: 'APPROVE',
    target: { ...sourceDetail('REVIEW_REQUIRED').candidate, colorName: '冰蓝' },
  }
  try {
    const cleaning = scope.run(useCatalogCleaning)
    cleaning.openDetail({ id: '71' })
    await flushPromises()
    expect(await cleaning.review(approval)).toBe(false)
    expect(cleaning.reviewConflict.value).toBe(true)
    expect(await cleaning.review(approval)).toBe(false)
    await cleaning.loadDetail()
    expect(cleaning.detail.error.value.message).toBe('读取来源失败')
    expect(cleaning.reviewConflict.value).toBe(true)
    expect(await cleaning.review(approval)).toBe(false)

    await cleaning.loadDetail()
    expect(cleaning.detail.error.value).toBeTruthy()
    expect(cleaning.reviewConflict.value).toBe(true)
    expect(await cleaning.review(approval)).toBe(false)

    await cleaning.loadDetail()
    expect(reviewCleaningSource).toHaveBeenCalledTimes(1)
    expect(await cleaning.review(approval)).toBe(true)
    expect(reviewCleaningSource).toHaveBeenLastCalledWith(
      '71',
      { ...approval, recordVersion: 5 },
      expect.any(AbortSignal),
    )
    expect(cleaning.detailId.value).toBe('')
    expect(await cleaning.review(approval)).toBe(false)
    expect(reviewCleaningSource).toHaveBeenCalledTimes(2)
  } finally {
    scope.stop()
  }
})

it('运行时持续查询，隐藏时取消在途请求，切回读取终态后停止', async () => {
  vi.useFakeTimers()
  const scope = effectScope()
  const hidden = vi.spyOn(document, 'hidden', 'get').mockReturnValue(false)
  const job = { id: '19', status: 'RUNNING', processed: 2 }
  let finishOldRead
  vi.mocked(readActiveCleaningJob)
    .mockResolvedValueOnce(job)
    .mockImplementationOnce(() => new Promise((resolve) => (finishOldRead = resolve)))
  try {
    const cleaning = scope.run(useCatalogCleaning)
    await vi.advanceTimersByTimeAsync(2500)
    expect(cleaning.active.value).toEqual(job)
    expect(readActiveCleaningJob).toHaveBeenCalledTimes(2)
    const signal = vi.mocked(readActiveCleaningJob).mock.calls[1][0]
    hidden.mockReturnValue(true)
    document.dispatchEvent(new Event('visibilitychange'))
    expect(signal.aborted).toBe(true)
    await vi.advanceTimersByTimeAsync(30000)
    expect(readActiveCleaningJob).toHaveBeenCalledTimes(2)

    hidden.mockReturnValue(false)
    document.dispatchEvent(new Event('visibilitychange'))
    finishOldRead(job)
    await vi.advanceTimersByTimeAsync(30000)
    expect(cleaning.active.value).toBeNull()
    expect(readActiveCleaningJob).toHaveBeenCalledTimes(3)
  } finally {
    scope.stop()
    hidden.mockRestore()
    vi.useRealTimers()
  }
})

it('自己的任务结束时若详情暂时失败，继续核对终态并刷新结果', async () => {
  vi.useFakeTimers()
  const scope = effectScope()
  const job = { id: '18', status: 'RUNNING', processed: 0 }
  const completed = { ...job, status: 'COMPLETED', processed: 3 }
  vi.mocked(startCleaningJob).mockResolvedValue(job)
  vi.mocked(readCleaningJob)
    .mockRejectedValueOnce(new Error('暂时无法读取任务'))
    .mockResolvedValueOnce(completed)
  try {
    const cleaning = scope.run(useCatalogCleaning)
    cleaning.openStart()
    Object.assign(cleaning.scope, { brandName: '一加手机', dateMode: 'ALL' })
    await vi.advanceTimersByTimeAsync(0)
    expect(await cleaning.start(cleaning.confirmedScope())).toBe(true)
    await vi.advanceTimersByTimeAsync(0)
    expect(cleaning.progressError.value).toBe('暂时无法读取任务')
    expect(cleaning.submittedJob.value).toEqual(job)
    vi.mocked(readCleaningResults).mockClear()
    vi.mocked(readActiveCleaningJob).mockClear()
    await vi.advanceTimersByTimeAsync(30000)
    expect(cleaning.submittedJob.value).toEqual(completed)
    expect(cleaning.progressError.value).toBe('')
    expect(readCleaningResults).toHaveBeenCalledTimes(1)
    expect(readActiveCleaningJob).toHaveBeenCalledTimes(1)
  } finally {
    scope.stop()
    vi.useRealTimers()
  }
})

it('默认跨品牌查询，未知建档日和已通过页签使用同一范围', async () => {
  const scope = effectScope()
  try {
    const cleaning = scope.run(useCatalogCleaning)
    expect(readCleaningResults).toHaveBeenCalledWith(
      expect.objectContaining({ brandName: '', unknownDate: false, status: '' }),
      expect.any(AbortSignal),
    )
    Object.assign(cleaning.filters, { brandName: 'OPPO手机', dateMode: 'UNKNOWN', keyword: ' A5 ' })
    cleaning.search()
    cleaning.selectTab('PASSED')
    await nextTick()
    expect(readCleaningResults).toHaveBeenLastCalledWith(
      expect.objectContaining({
        brandName: 'OPPO手机',
        unknownDate: true,
        keyword: 'A5',
        status: 'PASSED',
      }),
      expect.any(AbortSignal),
    )
  } finally {
    scope.stop()
  }
})

it('清洗预览关键词只筛表，确认后按品牌和日期提交', async () => {
  const scope = effectScope()
  const completed = { id: '1', status: 'COMPLETED' }
  vi.mocked(startCleaningJob).mockResolvedValue(completed)
  try {
    const cleaning = scope.run(useCatalogCleaning)
    cleaning.openStart()
    cleaning.scope.brandName = '一加手机'
    cleaning.scope.dateMode = 'DATE'
    await nextTick()
    expect(cleaning.confirmedScope()).toBeNull()
    expect(startCleaningJob).not.toHaveBeenCalled()

    cleaning.scope.createdDate = '2026-11-12'
    cleaning.previewSearch.value = ' 搜索项 '
    cleaning.searchPreview()
    await vi.waitFor(() => expect(cleaning.preview.data.value?.eligible).toBe(3))
    expect(readCleaningPreview).toHaveBeenLastCalledWith(
      expect.objectContaining({
        brandName: '一加手机',
        createdDate: '2026-11-12',
        keyword: '搜索项',
      }),
      expect.any(AbortSignal),
    )
    const request = cleaning.confirmedScope()
    expect(await cleaning.start({ ...request, expectedTotal: 99 })).toBe(false)
    expect(await cleaning.start(request)).toBe(true)
    expect(startCleaningJob).toHaveBeenCalledWith(
      {
        brandName: '一加手机',
        createdDate: '2026-11-12',
        includeReviews: false,
        expectedTotal: 3,
        requestKey: expect.any(String),
      },
      expect.any(AbortSignal),
    )
    expect(cleaning.submittedJob.value).toEqual(completed)
  } finally {
    scope.stop()
  }
})
