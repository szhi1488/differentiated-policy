import { computed, onScopeDispose, reactive, ref, watch } from 'vue'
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
} from '../api/catalog'
import { RequestError } from '../api/request'
import { createRequestId } from '../utils/request-id'
import { isWriteOutcomeUnknown } from '../utils/request-outcome'
import { useLatestQuery } from './useLatestQuery'
import { useVisibleTaskPolling } from './useVisibleTaskPolling'

const emptyFilters = { brandName: '', dateMode: 'ALL', createdDate: null, keyword: '' }
const previewDefaults = {
  brandName: '',
  dateMode: 'DATE',
  createdDate: null,
  includeReviews: false,
}

export function useCatalogCleaning({ waitForScope = false } = {}) {
  const filters = reactive({ ...emptyFilters })
  const applied = ref(waitForScope ? null : { ...emptyFilters })
  const tab = ref('')
  const page = ref(1)
  const size = ref(20)
  const table = useLatestQuery()
  const total = computed(() => table.data.value?.total ?? 0)

  const startOpen = ref(false)
  const scope = reactive({ ...previewDefaults })
  const preview = useLatestQuery()
  const previewPage = ref(1)
  const previewSize = 10
  const previewSearch = ref('')
  const previewKeyword = ref('')
  const previewReady = computed(() =>
    Boolean(scope.brandName && (scope.dateMode === 'ALL' || scope.createdDate)),
  )
  const submittedJob = ref(null)
  const action = ref('')
  const actionError = ref('')
  const busy = computed(() => Boolean(action.value))

  const historyOpen = ref(false)
  const history = useLatestQuery()
  const historyPage = ref(1)
  const historySize = 10
  const active = ref(null)
  const progressError = ref('')
  const detailId = ref('')
  const detail = useLatestQuery()
  const reviewError = ref('')
  const reviewNeedsReload = ref(false)
  let write
  let disposed = false
  let startRequest
  let retryRequest
  const { refresh: pollProgress } = useVisibleTaskPolling(readProgress, () =>
    active.value || submittedJob.value?.status === 'RUNNING' ? 2500 : 0,
  )

  function loadResults() {
    if (!applied.value) {
      return
    }
    const { brandName, dateMode, createdDate, keyword } = applied.value
    return table.run((signal) =>
      readCleaningResults(
        {
          brandName,
          createdDate: dateMode === 'DATE' ? createdDate : null,
          unknownDate: dateMode === 'UNKNOWN',
          keyword,
          status: tab.value,
          page: page.value,
          size: size.value,
        },
        signal,
      ),
    )
  }

  watch([applied, tab, page, size], loadResults, { immediate: true })
  watch(table.data, (result) => {
    if (result) {
      page.value = Math.min(page.value, Math.max(1, Math.ceil(result.total / size.value)))
    }
  })

  function search() {
    if (filters.dateMode === 'DATE' && !filters.createdDate) {
      return
    }
    page.value = 1
    applied.value = { ...filters, keyword: filters.keyword.trim() }
  }

  function reset(defaultBrand = '', createdDate = null) {
    Object.assign(filters, emptyFilters, {
      brandName: defaultBrand,
      dateMode: createdDate ? 'DATE' : 'ALL',
      createdDate,
    })
    tab.value = ''
    search()
  }

  function selectTab(value) {
    tab.value = value
    page.value = 1
  }

  function resize(value) {
    page.value = 1
    size.value = value
  }

  function openStart() {
    if (busy.value || !applied.value) {
      return
    }
    Object.assign(scope, previewDefaults, {
      brandName: applied.value.brandName,
      createdDate: applied.value.dateMode === 'DATE' ? applied.value.createdDate : null,
    })
    previewSearch.value = ''
    previewKeyword.value = ''
    previewPage.value = 1
    submittedJob.value = null
    actionError.value = ''
    startOpen.value = true
    void pollProgress('dialog')
  }

  function loadPreview() {
    if (!startOpen.value || !previewReady.value || submittedJob.value) {
      return preview.run(async () => null)
    }
    return preview.run((signal) =>
      readCleaningPreview(
        {
          brandName: scope.brandName,
          createdDate: scope.dateMode === 'DATE' ? scope.createdDate : null,
          includeReviews: scope.includeReviews,
          keyword: previewKeyword.value,
          page: previewPage.value,
          size: previewSize,
        },
        signal,
      ),
    )
  }

  watch(
    () => [scope.brandName, scope.dateMode, scope.createdDate, scope.includeReviews],
    () => {
      previewPage.value = 1
    },
    { flush: 'sync' },
  )
  watch([scope, previewKeyword, previewPage, startOpen], loadPreview)
  watch(preview.data, (result) => {
    if (result) {
      previewPage.value = Math.min(
        previewPage.value,
        Math.max(1, Math.ceil(result.total / previewSize)),
      )
    }
  })

  function searchPreview() {
    previewPage.value = 1
    previewKeyword.value = previewSearch.value.trim()
  }

  function loadHistory() {
    if (historyOpen.value) {
      return history.run((signal) => readCleaningJobs(historyPage.value, historySize, signal))
    }
  }

  watch([historyOpen, historyPage], loadHistory)

  async function readProgress(signal, reason) {
    try {
      const previous = active.value
      const current = await readActiveCleaningJob(signal)
      if (signal.aborted) {
        return
      }
      const shown = submittedJob.value
      if (shown?.status === 'RUNNING') {
        const next = current?.id === shown.id ? current : await readCleaningJob(shown.id, signal)
        if (signal.aborted) {
          return
        }
        submittedJob.value = next
      }
      active.value = current
      if (
        reason === 'visible' ||
        reason === 'dialog' ||
        previous?.id !== current?.id ||
        previous?.processed !== current?.processed
      ) {
        void loadResults()
        // 打开清洗记录时，弹窗已按当前页单独读取历史。
        if (reason !== 'dialog') {
          void loadHistory()
        }
      }
      progressError.value = ''
    } catch (error) {
      if (!signal.aborted) {
        progressError.value = error.message
      }
    }
  }

  function confirmedScope() {
    const expectedTotal = preview.data.value?.eligible ?? 0
    if (
      !startOpen.value ||
      !previewReady.value ||
      submittedJob.value ||
      active.value ||
      preview.loading.value ||
      busy.value ||
      !expectedTotal
    ) {
      return null
    }
    return {
      brandName: scope.brandName,
      createdDate: scope.dateMode === 'DATE' ? scope.createdDate : null,
      includeReviews: scope.includeReviews,
      expectedTotal,
    }
  }

  async function start(confirmed) {
    const current = confirmedScope()
    if (!current || JSON.stringify(current) !== JSON.stringify(confirmed)) {
      return false
    }
    const identity = JSON.stringify(current)
    if (startRequest?.identity !== identity) {
      startRequest = { identity, key: createRequestId() }
    }
    return runWrite(
      'start',
      async (signal) => {
        const job = await startCleaningJob({ ...current, requestKey: startRequest.key }, signal)
        if (disposed) {
          return
        }
        startRequest = null
        submittedJob.value = job
        track(job)
      },
      (error) => {
        if (error.code === 'CATALOG_CLEAN_SCOPE_CHANGED') {
          startRequest = null
          void loadPreview()
        }
      },
    )
  }

  async function retry(row) {
    const identity = row.id + ':' + row.recordVersion
    if (retryRequest?.identity !== identity) {
      retryRequest = { identity, key: createRequestId() }
    }
    return runWrite(row.id, async (signal) => {
      const job = await retryCleaningSource(
        {
          id: row.id,
          recordVersion: row.recordVersion,
          requestKey: retryRequest.key,
        },
        signal,
      )
      if (disposed) {
        return
      }
      retryRequest = null
      historyOpen.value = true
      track(job)
    })
  }

  function track(job) {
    active.value = job.status === 'RUNNING' ? job : null
    void loadResults()
    void loadHistory()
    void pollProgress()
  }

  function loadDetail() {
    const id = detailId.value
    if (!id || action.value === 'review') {
      return
    }
    return detail.run(async (signal) => {
      const current = await readCleaningSource(id, signal)
      const row = current?.result
      if (row?.id !== id || !row.status || !Number.isInteger(row.recordVersion)) {
        throw new Error('来源商品详情不完整，请重新读取。')
      }
      return current
    })
  }

  watch(detail.data, (current) => {
    if (current?.result.id === detailId.value) {
      if (reviewNeedsReload.value) {
        void loadResults()
      }
      reviewError.value = ''
      reviewNeedsReload.value = false
    }
  })

  function openDetail(row) {
    if (action.value === 'review') {
      return
    }
    detailId.value = row.id
    void loadDetail()
  }

  async function review(body) {
    const row = detail.data.value?.result
    if (
      busy.value ||
      reviewNeedsReload.value ||
      row?.id !== detailId.value ||
      row?.status !== 'REVIEW_REQUIRED' ||
      !detail.data.value.candidate
    ) {
      return false
    }
    reviewError.value = ''
    return runWrite(
      'review',
      async (signal) => {
        const saved = await reviewCleaningSource(
          row.id,
          { ...body, recordVersion: row.recordVersion },
          signal,
        )
        if (disposed) {
          return
        }
        const status = body.decision === 'APPROVE' ? 'MANUAL_PASSED' : 'EXCLUDED'
        if (saved?.result?.id !== row.id || saved.result.status !== status) {
          throw new RequestError('未收到本次审核的处理结果。', 'parse')
        }
        if (detailId.value === row.id) {
          detailId.value = ''
        }
        void loadResults()
      },
      (error) => {
        if (detailId.value === row.id) {
          const unknown = isWriteOutcomeUnknown(error)
          reviewError.value = unknown ? `审核结果待核对。${error.message}` : error.message
          reviewNeedsReload.value = unknown || [401, 403, 404, 409].includes(error.status)
        }
      },
    )
  }

  async function runWrite(name, operation, onError) {
    if (disposed || busy.value) {
      return false
    }
    write = new AbortController()
    action.value = name
    actionError.value = ''
    try {
      await operation(write.signal)
      return !disposed
    } catch (error) {
      if (!disposed && error.kind !== 'cancelled') {
        onError?.(error)
        if (name !== 'review') {
          const uncertain = isWriteOutcomeUnknown(error)
          actionError.value = uncertain ? '提交结果待确认，请核对任务是否已受理。' : error.message
          if (uncertain) {
            historyOpen.value = true
          }
          void pollProgress(uncertain ? 'dialog' : undefined)
        }
      }
      return false
    } finally {
      if (!disposed) {
        action.value = ''
      }
    }
  }

  onScopeDispose(() => {
    disposed = true
    write?.abort()
  })

  void pollProgress()

  return {
    filters,
    applied,
    tab,
    page,
    size,
    total,
    table,
    loadResults,
    search,
    reset,
    selectTab,
    resize,
    startOpen,
    scope,
    preview,
    previewPage,
    previewSize,
    previewSearch,
    previewReady,
    submittedJob,
    openStart,
    loadPreview,
    searchPreview,
    confirmedScope,
    start,
    historyOpen,
    history,
    historyPage,
    historySize,
    loadHistory,
    active,
    progressError,
    action,
    actionError,
    busy,
    retry,
    detailId,
    detail,
    openDetail,
    loadDetail,
    review,
    reviewError,
    reviewConflict: reviewNeedsReload,
  }
}
