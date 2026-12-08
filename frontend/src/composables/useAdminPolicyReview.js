import { computed, onScopeDispose, ref, shallowRef, watch } from 'vue'
import { previewPolicyReview, readAdminPolicy, reviewAdminPolicy } from '../api/admin-policies'
import { readReviewClosures, requestedCutoffs } from '../utils/policy-execution'
import { isWriteOutcomeUnknown } from '../utils/request-outcome'
import { useAdminPolicyRound } from './useAdminPolicyRound'
import { useLatestQuery } from './useLatestQuery'

const resubmissionNotices = new Map([
  [
    'POLICY_RECONFIRM_REQUIRED',
    {
      title: '需重新确认政策范围',
      description:
        '重叠时段可采用的政策组合已变化。请退回给运营，逐段确认执行哪些政策、是否叠加后重新提交。',
      applicantInstruction:
        '部分申报时段与其他政策重叠，仍有叠加选项需要确认。请打开原申请，逐段确认执行哪些政策、是否叠加，再重新提交。',
    },
  ],
  [
    'POLICY_NO_EFFECTIVE_PERIOD',
    {
      title: '本轮已无可生效时段',
      description: '请退回给运营按原申报时段补提。如有已过期的随单延期，请在重提前修改或移除。',
    },
  ],
])
const emptyDraft = () => ({ reason: '', error: null, writing: false, resubmission: null })
const roundKey = (id, version) => `${id}/${version}`
const needsRecheck = (error) =>
  Boolean(error && (isWriteOutcomeUnknown(error) || [401, 403, 404, 409].includes(error.status)))

export function useAdminPolicyReview({ reloadList, onReviewed }) {
  const detailOpen = ref(false)
  const selectedId = ref('')
  const reviewTarget = ref(null)
  const detailQuery = useLatestQuery()
  const { data: detail, loading: detailBusy, error: detailError } = detailQuery
  const { round, roundBusy, roundError, loadRound } = useAdminPolicyRound(detail)
  const selectedPolicy = computed(() => detail.value?.policy)
  const roundChanged = computed(() => {
    const target = reviewTarget.value
    const policy = selectedPolicy.value
    return Boolean(
      target && policy && (policy.id !== target.id || policy.submissionVersion !== target.version),
    )
  })
  const canReview = computed(() =>
    Boolean(
      reviewTarget.value?.active &&
      !roundChanged.value &&
      selectedPolicy.value?.status === 'PENDING' &&
      Number.isInteger(selectedPolicy.value.recordVersion) &&
      selectedPolicy.value.reviewable &&
      round.value?.status === 'PENDING' &&
      round.value.reviewStage === 'PURCHASE_REVIEW' &&
      round.value.allowedActions?.includes('APPROVE') &&
      round.value.allowedActions?.includes('REJECT'),
    ),
  )
  const reviewDraft = ref(emptyDraft())
  // 已发送或需要复核的决定按单、轮保留，关闭确认框、切换详情都不能绕过复核。
  const pendingRounds = new Map()
  const reviewBusy = computed(() => reviewDraft.value.writing)
  const reviewMessage = computed(() => {
    const error = reviewDraft.value.error
    if (!error) {
      return ''
    }
    return isWriteOutcomeUnknown(error) ? `终审结果待核对。${error.message}` : error.message
  })
  const reviewNeedsReload = computed(() => needsRecheck(reviewDraft.value.error))
  const confirmationOpen = ref(false)
  const reviewConfirmation = shallowRef(null)
  const reviewPreview = useLatestQuery()
  const { data: approvalPreview, error: previewError, loading: previewBusy } = reviewPreview
  const previewRequired = computed(() => Boolean(reviewConfirmation.value?.cutoffs.size))
  const previewBlocked = computed(() => previewRequired.value && !approvalPreview.value)
  const isRejection = computed(() => reviewConfirmation.value?.decision === 'REJECT')
  const blockedApproval = computed(() =>
    isRejection.value ? null : reviewDraft.value.resubmission,
  )
  const rejectionInstruction = computed(() => reviewDraft.value.resubmission?.applicantInstruction)
  const rejectionRemark = computed(() => {
    const note = reviewDraft.value.reason
    return rejectionInstruction.value
      ? [rejectionInstruction.value, note.trim()].filter(Boolean).join('\n')
      : note
  })
  const rejectionLength = computed(() => Array.from(rejectionRemark.value.trim()).length)
  const rejectionError = computed(() =>
    isRejection.value && rejectionLength.value > 512
      ? '驳回说明合计最多 512 字，请精简后再确认。'
      : '',
  )
  const lifetime = new AbortController()
  onScopeDispose(() => lifetime.abort())

  watch(
    confirmationOpen,
    (open) => {
      if (!open) {
        reviewPreview.clear()
      }
    },
    { flush: 'sync' },
  )
  watch(detailOpen, (open) => {
    if (!open) {
      confirmationOpen.value = false
    }
  })
  watch([detail, round], ([latest, verified]) => {
    if (
      latest &&
      reviewTarget.value?.active &&
      !canReview.value &&
      (latest.linkedRound || roundChanged.value || !latest.policy.reviewable || verified)
    ) {
      confirmationOpen.value = false
      reviewTarget.value.active = false
    }
    if (
      confirmationOpen.value &&
      latest?.policy &&
      latest.policy.recordVersion !== reviewConfirmation.value.policy.recordVersion
    ) {
      confirmationOpen.value = false
    }
  })

  function showDetail(row, mode = 'view') {
    selectedId.value = row.id
    reviewTarget.value =
      mode === 'view'
        ? null
        : { id: row.id, version: row.submissionVersion, active: true, linked: mode === 'link' }
    reviewDraft.value =
      (reviewTarget.value && pendingRounds.get(roundKey(row.id, row.submissionVersion))) ||
      emptyDraft()
    confirmationOpen.value = false
    detailOpen.value = true
    void loadDetail()
  }

  function closeLinkedReview() {
    if (reviewTarget.value?.linked) {
      detailOpen.value = false
      confirmationOpen.value = false
      reviewTarget.value = null
      detailQuery.clear()
    }
  }

  async function loadDetail({ pinRound = false, acknowledge = false } = {}) {
    const target = reviewTarget.value
    const draft = reviewDraft.value
    if (target && (pinRound || needsRecheck(draft.error))) {
      target.pinned = true
    }
    const pinned = target?.linked || target?.pinned
    let readSignal
    await detailQuery.run((signal) => {
      readSignal = signal
      return readAdminPolicy(selectedId.value, signal, pinned ? target.version : undefined, {
        includeClosedDetail: !target?.linked,
      })
    })
    const verified = detail.value?.linkedRound ?? detail.value?.round
    if (
      !verified ||
      readSignal?.aborted ||
      draft !== reviewDraft.value ||
      !needsRecheck(draft.error)
    ) {
      return
    }
    // 普通刷新可以发现本轮已结办。仍可办理时，只有用户明确核对成功才能解除写入限制。
    if (
      ['APPROVED', 'REJECTED', 'WITHDRAWN'].includes(verified.status) ||
      (acknowledge && canReview.value)
    ) {
      draft.error = null
      pendingRounds.delete(roundKey(target.id, target.version))
    }
  }

  function reloadReview() {
    if (reviewBusy.value) {
      return
    }
    confirmationOpen.value = false
    void loadDetail({ pinRound: true, acknowledge: true })
    void reloadList()
  }

  function openReviewConfirmation(decision) {
    if (
      !detailOpen.value ||
      !canReview.value ||
      reviewBusy.value ||
      reviewNeedsReload.value ||
      (decision === 'APPROVE' && reviewDraft.value.resubmission)
    ) {
      return
    }
    reviewPreview.clear()
    const cutoffs = decision === 'APPROVE' ? requestedCutoffs(detail.value.snapshot) : new Map()
    reviewConfirmation.value = { decision, policy: selectedPolicy.value, cutoffs }
    confirmationOpen.value = true
    if (cutoffs.size) {
      void readApprovalPreview()
    }
  }

  async function readApprovalPreview() {
    const target = reviewConfirmation.value
    const { policy, cutoffs } = target
    await reviewPreview.run(async (signal) => {
      const result = await previewPolicyReview(policy.id, policy, signal)
      return readReviewClosures(result, cutoffs)
    })
    if (confirmationOpen.value && reviewConfirmation.value === target) {
      const code =
        approvalPreview.value?.resubmissionCode ??
        (previewError.value?.status === 409 && previewError.value.code)
      reviewDraft.value.resubmission = resubmissionNotices.get(code) ?? null
    }
  }

  async function submitReview() {
    if (
      !confirmationOpen.value ||
      !detailOpen.value ||
      reviewBusy.value ||
      reviewNeedsReload.value ||
      previewBlocked.value ||
      blockedApproval.value ||
      rejectionError.value ||
      !canReview.value
    ) {
      return
    }
    const { decision, policy } = reviewConfirmation.value
    const draft = reviewDraft.value
    const key = roundKey(policy.id, policy.submissionVersion)
    draft.writing = true
    draft.error = null
    pendingRounds.set(key, draft)
    try {
      await reviewAdminPolicy(
        policy.id,
        {
          recordVersion: policy.recordVersion,
          submissionVersion: policy.submissionVersion,
          decision,
          reviewRemark: decision === 'REJECT' ? rejectionRemark.value : null,
          ...(decision === 'APPROVE' && approvalPreview.value?.closureConfirmationToken
            ? { closureConfirmationToken: approvalPreview.value.closureConfirmationToken }
            : {}),
        },
        lifetime.signal,
      )
      if (lifetime.signal.aborted) {
        return
      }
      onReviewed(decision)
      void reloadList()
      if (reviewDraft.value === draft && detailOpen.value) {
        confirmationOpen.value = false
        reviewTarget.value.active = false
        await loadDetail({ pinRound: true })
      }
    } catch (error) {
      if (lifetime.signal.aborted) {
        return
      }
      const notice =
        decision === 'APPROVE' && error.status === 409 && resubmissionNotices.get(error.code)
      if (notice) {
        draft.resubmission = notice
      } else {
        draft.error = error
      }
      if (error.status === 409 || isWriteOutcomeUnknown(error)) {
        void reloadList()
        if (reviewDraft.value === draft && detailOpen.value) {
          await loadDetail({ pinRound: true })
          if (notice && reviewDraft.value === draft && detailError.value) {
            confirmationOpen.value = false
          }
        }
      }
    } finally {
      draft.writing = false
      if (!needsRecheck(draft.error)) {
        pendingRounds.delete(key)
      }
    }
  }

  return {
    detailOpen,
    selectedId,
    selectedPolicy,
    detail,
    detailBusy,
    detailError,
    round,
    roundBusy,
    roundError,
    loadRound,
    showDetail,
    loadDetail,
    closeLinkedReview,
    reviewTarget,
    reviewDraft,
    roundChanged,
    canReview,
    confirmationOpen,
    reviewConfirmation,
    isRejection,
    blockedApproval,
    rejectionInstruction,
    rejectionLength,
    rejectionError,
    reviewBusy,
    reviewMessage,
    reviewNeedsReload,
    approvalPreview,
    previewError,
    previewBusy,
    previewRequired,
    previewBlocked,
    openReviewConfirmation,
    readApprovalPreview,
    submitReview,
    reloadReview,
  }
}
