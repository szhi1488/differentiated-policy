import { computed, onScopeDispose, ref, watch } from 'vue'
import {
  cancelGoodsJob,
  readGoodsJobs,
  readSourceGoods,
  resumeGoodsJob,
  startGoodsJob,
} from '../api/catalog'
import { createRequestId } from '../utils/request-id'
import { useLatestQuery } from './useLatestQuery'
import { useVisibleTaskPolling } from './useVisibleTaskPolling'

const isActive = (job) => ['QUEUED', 'RUNNING', 'PAUSED'].includes(job.status)
const startScopeKey = (brandName, mode, date) => JSON.stringify([brandName, mode, date])

export function restartScope(job) {
  if (job?.status !== 'CANCELLED') {
    return null
  }
  if (job.syncMode === 'FULL') {
    return { brandName: job.brandName, mode: 'FULL', date: null }
  }
  return job.syncMode === 'CREATED' && job.syncDate
    ? { brandName: job.brandName, mode: 'CREATED', date: job.syncDate }
    : null
}

export function useSourceGoods() {
  const brand = ref('all')
  const input = ref('')
  const keyword = ref('')
  const createdDateInput = ref(null)
  const createdDate = ref(null)
  const page = ref(1)
  const size = ref(20)
  const goods = useLatestQuery()
  const jobs = ref(null)
  const importOpen = ref(false)
  const jobsReady = ref(false)
  const configured = ref(false)
  const jobsError = ref('')
  const actionError = ref('')
  const actionErrorBrand = ref('')
  const actionErrorJobId = ref('')
  const action = ref('')
  const activeJob = computed(() => jobs.value?.find(isActive))
  const latest = computed(() =>
    Object.fromEntries((jobs.value ?? []).map((job) => [job.brandName, job])),
  )
  const requestKeys = new Map()
  let jobWrite
  let disposed = false

  function loadGoods() {
    return goods.run((signal) =>
      readSourceGoods(
        {
          brand: brand.value === 'all' ? '' : brand.value,
          keyword: keyword.value,
          createdDate: createdDate.value,
          page: page.value,
          size: size.value,
        },
        signal,
      ),
    )
  }

  watch([brand, keyword, createdDate, page, size], loadGoods, { immediate: true })

  function search() {
    const next = input.value.trim()
    const nextDate = createdDateInput.value || null
    if (page.value === 1 && keyword.value === next && createdDate.value === nextDate) {
      return loadGoods()
    }
    page.value = 1
    keyword.value = next
    createdDate.value = nextDate
  }

  function reset(defaultBrand = 'all') {
    brand.value = defaultBrand
    input.value = ''
    createdDateInput.value = null
    return search()
  }

  function selectBrand(value) {
    page.value = 1
    brand.value = value
  }

  function viewCreatedDate(job) {
    selectBrand(job.brandName)
    input.value = ''
    createdDateInput.value = job.syncDate
    return search()
  }

  function resize(value) {
    page.value = 1
    size.value = value
  }

  const { refresh: refreshJobs, stop: stopPolling } = useVisibleTaskPolling(readJobs, () => {
    const job = activeJob.value
    if (!job || action.value) {
      return 0
    }
    if (job.status === 'PAUSED' && (!importOpen.value || job.canResume)) {
      return 0
    }
    return 4000
  })

  watch(
    importOpen,
    (open) => {
      if (open) {
        void refreshJobs()
      }
    },
    { flush: 'sync' },
  )

  async function readJobs(signal, reason) {
    if (action.value) {
      return
    }
    if (reason !== 'poll') {
      jobsReady.value = false
    }
    try {
      const result = await readGoodsJobs(signal)
      if (signal.aborted) {
        return
      }
      const refreshTable =
        jobs.value !== null &&
        result.jobs.some((job) => {
          const previous = latest.value[job.brandName]
          return (
            job.status === 'SUCCEEDED' &&
            (previous?.id !== job.id || previous?.status !== job.status)
          )
        })
      configured.value = result.configured
      jobs.value = result.jobs
      if (
        actionErrorJobId.value &&
        result.jobs.some(
          (job) =>
            job.id === actionErrorJobId.value && ['CANCELLED', 'SUCCEEDED'].includes(job.status),
        )
      ) {
        actionError.value = ''
        actionErrorJobId.value = ''
      }
      jobsError.value = ''
      jobsReady.value = true
      if (refreshTable) {
        void loadGoods()
      }
    } catch (error) {
      if (!signal.aborted) {
        jobsError.value = error.message
        jobsReady.value = false
      }
    }
  }

  async function mutate(brandName, send, cancelId) {
    if (disposed || action.value) {
      return
    }
    stopPolling()
    action.value = brandName
    actionError.value = ''
    actionErrorBrand.value = brandName
    actionErrorJobId.value = cancelId ?? ''
    jobWrite = new AbortController()
    try {
      const result = await send(jobWrite.signal)
      if (disposed) {
        return
      }
      if (
        cancelId &&
        (result?.id !== cancelId || result.brandName !== brandName || result.status !== 'CANCELLED')
      ) {
        throw new Error('取消回执与任务不符')
      }
      jobs.value = [...jobs.value.filter((job) => job.brandName !== result.brandName), result]
      if (result.status === 'SUCCEEDED') {
        void loadGoods()
      }
    } catch (error) {
      if (!disposed) {
        actionError.value =
          error.kind === 'business' && error.status < 500
            ? error.message
            : '暂无法确认操作结果，请核对任务状态后再试。'
      }
    } finally {
      if (!disposed) {
        action.value = ''
        void refreshJobs()
      }
    }
  }

  function start(brandName, { mode, date }) {
    if (!jobsReady.value || !configured.value || activeJob.value || (mode !== 'FULL' && !date)) {
      return
    }
    const scopeKey = startScopeKey(brandName, mode, date)
    return mutate(brandName, async (signal) => {
      const previous = latest.value[brandName]
      let pending = requestKeys.get(scopeKey)
      const cancelled = restartScope(previous)
      // 重读仍是原任务时重放请求；同范围的新任务已经取消时，允许从主页重新发起。
      if (
        !pending ||
        (cancelled?.mode === mode && cancelled.date === date && previous.id !== pending.previousId)
      ) {
        pending = { key: createRequestId(), previousId: previous?.id }
        requestKeys.set(scopeKey, pending)
      }
      const result = await startGoodsJob(
        { brandName, idempotencyKey: pending.key, mode, date },
        signal,
      )
      requestKeys.delete(scopeKey)
      return result
    })
  }

  function prepareRestart(job) {
    const previous = latest.value[job.brandName]
    const scope = restartScope(previous)
    if (!scope || previous.id !== job.id) {
      return null
    }
    // 用户明确要另建任务，原创建请求即使曾丢失回执也不再重放。
    requestKeys.delete(startScopeKey(scope.brandName, scope.mode, scope.date))
    return scope
  }

  function resume(job) {
    if (!jobsReady.value || !configured.value || !job.canResume) {
      return
    }
    return mutate(job.brandName, (signal) => resumeGoodsJob(job, signal))
  }

  function cancel(job) {
    if (disposed || action.value) {
      return
    }
    const current = latest.value[job.brandName]
    if (
      !jobsReady.value ||
      current?.id !== job.id ||
      current.recordVersion !== job.recordVersion ||
      !isActive(current)
    ) {
      actionErrorBrand.value = job.brandName
      actionErrorJobId.value = job.id
      actionError.value = '未提交取消。请核对最新任务状态。'
      return
    }
    return mutate(job.brandName, (signal) => cancelGoodsJob(job, signal), job.id)
  }

  void refreshJobs()
  onScopeDispose(() => {
    disposed = true
    jobWrite?.abort()
  })

  return {
    brand,
    input,
    keyword,
    createdDateInput,
    createdDate,
    page,
    size,
    goods,
    latest,
    activeJob,
    importOpen,
    jobsReady,
    configured,
    jobsError,
    actionError,
    actionErrorBrand,
    actionErrorJobId,
    action,
    loadGoods,
    search,
    reset,
    selectBrand,
    viewCreatedDate,
    resize,
    refreshJobs,
    start,
    prepareRestart,
    resume,
    cancel,
  }
}
