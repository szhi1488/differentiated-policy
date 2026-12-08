import { onScopeDispose, ref, shallowRef } from 'vue'
import {
  applyPolicyTimeAdjustments,
  listPolicyTimeAdjustmentOptions,
  previewPolicyTimeAdjustments,
} from '../api/policies'
import { RequestError } from '../api/request'
import { readSubmissionPreview } from '../utils/policy-applicability'
import { createRequestId } from '../utils/request-id'
import { isWriteOutcomeUnknown } from '../utils/request-outcome'
import { useLatestQuery } from './useLatestQuery'

/** 从「我的提交」直接办理改期，确认时绑定本次预览、逐段选择和提交编号。 */
export function usePolicyTimeAdjustments(onApproved) {
  const candidates = useLatestQuery()
  const adjustmentOptions = shallowRef(null)
  const optionsError = ref('')
  const scopePreview = shallowRef(null)
  const applying = ref(false)
  const lifetime = new AbortController()
  let finishScope
  let approvalRequest
  let needsLatestOptions = false

  function closeScope(decisions) {
    scopePreview.value = null
    finishScope?.(decisions)
    finishScope = undefined
  }

  onScopeDispose(() => {
    lifetime.abort()
    closeScope(null)
  })

  async function loadOptions() {
    await candidates.run(async (signal) => {
      const result = await listPolicyTimeAdjustmentOptions(signal)
      if (!Array.isArray(result)) {
        throw new Error('未能读取可调整的政策，请重试。')
      }
      return result
    })
    if (lifetime.signal.aborted) {
      return
    }
    if (candidates.error.value) {
      throw candidates.error.value
    }
    // 已打开的编辑器只接收成功读取的候选，回读失败时保留每行输入及已上传的证明。
    adjustmentOptions.value = candidates.data.value
    needsLatestOptions = false
  }

  async function openAdjustment() {
    if (candidates.loading.value || adjustmentOptions.value) {
      return
    }
    approvalRequest = undefined
    optionsError.value = ''
    try {
      await loadOptions()
    } catch (cause) {
      if (!lifetime.signal.aborted) {
        optionsError.value = cause.message
      }
    }
  }

  async function refreshAfterConflict(cause) {
    approvalRequest = undefined
    needsLatestOptions = true
    try {
      await loadOptions()
    } catch {
      throw new RequestError(
        `${cause.message} 最新候选政策读取失败，请再次核对调整。`,
        'business',
        409,
        cause.code,
      )
    }
    throw cause
  }

  async function reviewAdjustments(changes) {
    approvalRequest = undefined
    if (needsLatestOptions) {
      await loadOptions()
      throw new Error('已重新读取候选政策，请核对截止时间及调整明细后再继续。')
    }
    try {
      const preview = await previewPolicyTimeAdjustments(changes, lifetime.signal)
      if (lifetime.signal.aborted) {
        return false
      }
      const coverage = readSubmissionPreview(preview)
      if (!preview.confirmationToken) {
        throw new Error('未收到本次调整的确认凭证，请重新核对。')
      }
      const decisions = coverage
        ? await new Promise((resolve) => {
            finishScope = resolve
            scopePreview.value = coverage
          })
        : []
      if (!decisions || lifetime.signal.aborted) {
        return false
      }
      approvalRequest = {
        body: { endAdjustments: changes, confirmationToken: preview.confirmationToken, decisions },
        key: createRequestId(),
      }
      return true
    } catch (cause) {
      if (cause.status === 409 && !lifetime.signal.aborted) {
        return refreshAfterConflict(cause)
      }
      throw cause
    }
  }

  async function applyAdjustments() {
    if (!approvalRequest || applying.value) {
      throw new Error('请先核对本次调整。')
    }
    const { body, key } = approvalRequest
    applying.value = true
    try {
      await applyPolicyTimeAdjustments(body, key, lifetime.signal)
    } catch (cause) {
      if (cause.status === 409 && !lifetime.signal.aborted) {
        return await refreshAfterConflict(cause)
      }
      if (isWriteOutcomeUnknown(cause)) {
        // 在确认窗重试沿用原请求；若返回修改，须先重新读取候选和版本。
        needsLatestOptions = true
        throw new Error('调整结果待核对。再次确认将使用同一个提交编号。')
      }
      throw cause
    } finally {
      applying.value = false
    }
    if (!lifetime.signal.aborted) {
      approvalRequest = undefined
      onApproved(body.endAdjustments.length)
    }
  }

  return {
    adjustmentOptions,
    loadingOptions: candidates.loading,
    optionsError,
    scopePreview,
    applying,
    openAdjustment,
    reviewAdjustments,
    closeScope,
    applyAdjustments,
  }
}
