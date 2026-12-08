import { computed, ref } from 'vue'
import {
  createPolicyDraft,
  deletePolicyDraft,
  readPolicy,
  previewPolicySubmission,
  previewPolicyAdjustments,
  savePolicyDraft,
  submitPolicy,
} from '../api/policies'
import { readPolicyReviewRound } from '../api/policy-reviews'
import { POLICY_STATUS_LABELS, policyIsEditable, policyStatusLabel } from '../constants/policy'
import { RequestError } from '../api/request'
import { ATTACHMENT_MAX_COUNT } from '../constants/attachments'
import { readSubmissionPreview, restoreInterruptedDecisions } from '../utils/policy-applicability'
import { createRequestId } from '../utils/request-id'
import {
  matchesSavedDraft,
  matchesSubmissionSnapshot,
  matchesSubmittedRound,
  policyDraft,
  prepareDraftInputs,
  restorePolicyForm,
} from '../utils/policy-draft'
import { isWriteOutcomeUnknown } from '../utils/request-outcome'
import { mergeDraftEdits } from '../utils/policy-draft-merge'

function readServerForm(detail) {
  try {
    return restorePolicyForm(detail)
  } catch {
    throw new RequestError('暂时无法读取完整的申请，请稍后重试。', 'parse')
  }
}

async function previewWithPreviousAdjustments(id, recordVersion, changes, signal) {
  if (!changes.length) {
    return { preview: await previewPolicySubmission(id, recordVersion, signal) }
  }
  let preview
  try {
    preview = await previewPolicyAdjustments(id, recordVersion, changes, signal)
  } catch (error) {
    if (
      signal.aborted ||
      ![
        'POLICY_ADJUSTMENT_CHANGED',
        'POLICY_VALIDATION_FAILED',
        'ATTACHMENT_INVALID',
        'ATTACHMENT_NOT_FOUND',
      ].includes(error.code)
    ) {
      throw error
    }
  }
  // 上轮延期可能已过新截止。本单仍可按原日期补交，保留原调整供运营核对或移除。
  if (!preview || preview.applicability.status === 'NO_EFFECTIVE_PERIOD') {
    return { preview: await previewPolicySubmission(id, recordVersion, signal), needsReview: true }
  }
  const options = preview.applicability.adjustmentOptions ?? []
  const needsReview = changes.some(
    ({ target }) =>
      !options.some(
        (option) =>
          option.target.policyId === target.policyId &&
          option.target.auditLogId === target.auditLogId &&
          option.target.previousEnd === target.previousEnd &&
          option.target.recordVersion === target.recordVersion,
      ),
  )
  return { preview, needsReview }
}

export function usePolicyDraft(form, confirming, attachments, refreshPlatforms) {
  const record = ref(null)
  const loading = ref(false)
  const writing = ref('')
  const notice = ref('')
  const noticeType = ref('warning')
  const loadError = ref('')
  const conflict = ref(false)
  const saveWarning = ref('')
  const createNeedsCheck = ref(false)
  const busy = computed(
    () => loading.value || Boolean(writing.value) || Boolean(attachments?.attachmentsBusy.value),
  )
  const readOnly = computed(() => Boolean(record.value && !policyIsEditable(record.value.status)))
  const locked = computed(() => busy.value || readOnly.value || Boolean(loadError.value))
  const submissionPreview = ref(null)
  const lateReason = ref('')
  let finishConfirmation
  let operation
  let pendingCreate
  let pendingWrite
  const pendingDeletes = new Map()
  let interruptedConfirmation
  let savedForm = JSON.stringify(form.value)
  let savedLateReason = ''

  function markSaved() {
    savedForm = JSON.stringify(form.value)
  }

  function hasUnsavedChanges() {
    return (
      JSON.stringify(form.value) !== savedForm ||
      lateReason.value !== savedLateReason ||
      Boolean(pendingCreate) ||
      Boolean(pendingWrite) ||
      Boolean(interruptedConfirmation) ||
      Boolean(attachments?.attachmentsFailed.value)
    )
  }

  function show(message, type = 'warning') {
    notice.value = message
    noticeType.value = type
  }

  function reportPartialSave(skipped) {
    const notes = []
    if (saveWarning.value) {
      notes.push(saveWarning.value)
    }
    if (skipped.length) {
      notes.push(skipped.join('、') + '未保存，请修改后再保存。')
    }
    if (attachments?.attachmentsFailed.value) {
      notes.push('有文件上传失败，请重试或移除后再提交。')
    }
    if (notes.length) {
      show('已保存其余草稿内容。' + notes.join(''))
      return true
    }
    return false
  }

  function confirmSubmission(decisions = null) {
    finishConfirmation?.(decisions)
    finishConfirmation = undefined
    submissionPreview.value = null
  }

  function resetVerification() {
    conflict.value = false
    pendingWrite = undefined
  }

  function clear() {
    confirmSubmission()
    lateReason.value = ''
    operation?.abort()
    operation = undefined
    pendingCreate = undefined
    pendingDeletes.clear()
    createNeedsCheck.value = false
    interruptedConfirmation = undefined
    savedLateReason = ''
    record.value = null
    loading.value = false
    writing.value = ''
    loadError.value = ''
    saveWarning.value = ''
    resetVerification()
    show('')
  }

  function useServerContent(detail) {
    const restored = readServerForm(detail)
    lateReason.value = ['REJECTED', 'WITHDRAWN'].includes(detail.status)
      ? (detail.lateSubmission?.reason ?? '')
      : ''
    savedLateReason = lateReason.value
    form.value = restored
    attachments?.restore(restored.attachments)
    record.value = detail
    loadError.value = ''
    saveWarning.value = ''
    pendingCreate = undefined
    createNeedsCheck.value = false
    interruptedConfirmation = undefined
    resetVerification()
    markSaved()
  }

  async function recoverDraft(signal, retry = false) {
    const previous = record.value
    const detail = await readPolicy(previous.id, signal)
    if (signal.aborted) {
      return
    }
    if (
      detail?.id !== previous.id ||
      !Object.hasOwn(POLICY_STATUS_LABELS, detail.status) ||
      !Number.isInteger(detail.recordVersion) ||
      detail.recordVersion < previous.recordVersion ||
      !Number.isInteger(detail.submissionVersion) ||
      detail.submissionVersion < previous.submissionVersion
    ) {
      throw new Error('暂时无法读取这张申请，当前填写的内容已保留，请稍后重试。')
    }
    const restored = readServerForm(detail)
    if (pendingWrite?.phase === 'submit' && matchesSubmittedRound(detail, previous)) {
      const round = await readPolicyReviewRound(previous.id, detail.submissionVersion, signal)
      if (signal.aborted) {
        return
      }
      if (
        round.currentSubmissionVersion === detail.submissionVersion &&
        matchesSubmissionSnapshot(round.snapshot, pendingWrite)
      ) {
        if (
          JSON.stringify(form.value) !== pendingWrite.localForm ||
          lateReason.value !== pendingWrite.localReason ||
          attachments?.attachmentsFailed.value
        ) {
          show('这张申请已提交。页面上后来填写的内容已保留，可到「我的提交」查看审核进度。')
          return 'blocked'
        }
        record.value = detail
        interruptedConfirmation = undefined
        savedLateReason = lateReason.value
        resetVerification()
        show(`已核对，申请提交成功，${policyStatusLabel(detail)}。`, 'success')
        return 'submitted'
      }
      show('这张申请已在其他页面提交，当前填写的内容已保留。')
      return 'blocked'
    }
    if (pendingWrite?.phase === 'save' && matchesSavedDraft(detail, previous)) {
      // 草稿没有写入回执编号，须同时核对本轮版本和原请求所写的全部业务字段。
      const serverBody = policyDraft(restored)
      if (JSON.stringify(serverBody) === JSON.stringify(pendingWrite.body)) {
        record.value = detail
        savedForm = pendingWrite.form
        attachments?.markBound(restored.attachments)
        saveWarning.value = pendingWrite.warning
        resetVerification()
        return 'saved'
      }
    }
    if (!retry) {
      return
    }
    if (
      !policyIsEditable(detail.status) ||
      detail.status !== previous.status ||
      detail.submissionVersion !== previous.submissionVersion
    ) {
      show('这张申请已进入其他状态，当前填写的内容已保留。请到「我的提交」查看。')
      return 'blocked'
    }
    if (detail.recordVersion === previous.recordVersion) {
      resetVerification()
      return
    }
    const merged = mergeDraftEdits(JSON.parse(savedForm), form.value, restored)
    savedForm = JSON.stringify(restored)
    record.value = detail
    form.value = merged.display
    attachments?.reconcile(merged.display.attachments, restored.attachments)
    resetVerification()
    if (merged.conflicts.length) {
      const fields = merged.conflicts.filter((label) => label !== '附件文件')
      const hints = []
      if (fields.length) {
        hints.push(
          fields.join('、') +
            '在其他页面也有改动，本次未保存这里填写的值。如要采用当前输入，请再点「保存草稿」。',
        )
      }
      if (merged.conflicts.includes('附件文件')) {
        hints.push('附件合计超过 ' + ATTACHMENT_MAX_COUNT + ' 个，请移除多余文件后保存。')
      }
      saveWarning.value = hints.join('')
    }
    return merged
  }

  async function load(id, force = false, revisionRound, signal) {
    if (
      !id ||
      writing.value ||
      (!revisionRound && !force && record.value?.id === id && !loadError.value)
    ) {
      return false
    }
    operation?.abort()
    const controller = new AbortController()
    const cancel = () => controller.abort()
    if (signal?.aborted) {
      return false
    }
    signal?.addEventListener('abort', cancel, { once: true })
    operation = controller
    loading.value = true
    if (!revisionRound) {
      loadError.value = ''
    }
    show('')
    try {
      const detail = await readPolicy(id, controller.signal)
      if (!controller.signal.aborted) {
        if (detail?.id !== id) {
          throw new Error('未能读取原申请，请重新核对。')
        }
        if (revisionRound) {
          if (detail.submissionVersion !== revisionRound) {
            throw new Error('单据轮次已变更，此链接无法修改当前申请。')
          }
          if (detail.status !== 'REJECTED') {
            throw new Error('本轮已处理，当前没有退回修改任务。')
          }
          // 此处已核对当前归属、轮次及退回状态。服务端版本有变化时先保留本地输入。
          if (
            record.value?.id === id &&
            record.value.submissionVersion === revisionRound &&
            record.value.status === 'REJECTED'
          ) {
            const sameVersion = record.value.recordVersion === detail.recordVersion
            if (sameVersion || conflict.value || hasUnsavedChanges()) {
              if (!sameVersion) {
                conflict.value = true
              }
              loadError.value = ''
              return true
            }
          }
        }
        useServerContent(detail)
        return true
      }
    } catch (error) {
      if (!controller.signal.aborted) {
        if (revisionRound) {
          throw error
        }
        loadError.value = error.message
      }
    } finally {
      signal?.removeEventListener('abort', cancel)
      // 仅当前请求清理状态；取消也须复位，旧请求不得影响后续请求。
      if (operation === controller) {
        operation = undefined
        loading.value = false
      }
    }
    return false
  }

  async function storeDraft(body, snapshot, alreadySaved, signal) {
    if (!record.value) {
      pendingCreate ??= { key: createRequestId(), body, form: snapshot }
      const original = pendingCreate
      const created = await createPolicyDraft(original.body, original.key, signal)
      if (signal.aborted) {
        return
      }
      if (!matchesSavedDraft(created)) {
        throw new RequestError('首次保存响应缺少原草稿版本。', 'parse')
      }
      record.value = created
      savedForm = original.form
      pendingCreate = undefined
      createNeedsCheck.value = false
      alreadySaved = JSON.stringify(original.body) === JSON.stringify(body)
    }
    if (alreadySaved) {
      return
    }
    const current = record.value
    const saved = await savePolicyDraft(
      current.id,
      { ...body, recordVersion: current.recordVersion },
      signal,
    )
    if (signal.aborted) {
      return
    }
    if (!matchesSavedDraft(saved, current)) {
      throw new RequestError('保存响应缺少原草稿的新版本。', 'parse')
    }
    record.value = { ...saved, endAdjustments: current.endAdjustments }
  }

  async function persist(action) {
    if (
      locked.value ||
      confirming.value ||
      (conflict.value && !record.value) ||
      (action === 'submit' && (createNeedsCheck.value || saveWarning.value))
    ) {
      return
    }
    const controller = new AbortController()
    operation = controller
    writing.value = action
    show('')
    let phase = 'save'
    let sentDraft
    let sentSubmission
    try {
      let body
      let merged
      let skipped
      let retriedSave = false
      for (;;) {
        let receiptSaved = false
        if (conflict.value) {
          phase = 'read'
          const result = await recoverDraft(controller.signal, true)
          if (controller.signal.aborted || result === 'blocked') {
            return
          }
          if (result === 'submitted') {
            return action === 'submit' ? true : 'submitted'
          }
          merged = typeof result === 'object' ? result : null
          receiptSaved = result === 'saved'
          retriedSave = true
        }
        phase = 'save'
        const previous = record.value ? savedForm : pendingCreate?.form
        const baseline = previous ? JSON.parse(previous) : undefined
        const prepared = prepareDraftInputs(merged?.writable ?? form.value, baseline)
        const { writable } = prepared
        skipped = prepared.skipped
        body = policyDraft(writable)
        const snapshot = JSON.stringify(writable)
        const warning = merged?.conflicts.length ? saveWarning.value : ''
        const alreadySaved =
          (merged || receiptSaved) && JSON.stringify(policyDraft(baseline)) === JSON.stringify(body)
        sentDraft = { phase, body, form: snapshot, warning, skipped }
        try {
          await storeDraft(body, snapshot, alreadySaved, controller.signal)
        } catch (error) {
          const stale = ['POLICY_VERSION_CONFLICT', 'POLICY_STATE_CONFLICT'].includes(error.code)
          if (!record.value || !stale || retriedSave || controller.signal.aborted) {
            throw error
          }
          conflict.value = true
          continue
        }
        if (controller.signal.aborted) {
          return
        }
        savedForm = snapshot
        attachments?.markBound(writable.attachments)
        saveWarning.value = warning
        break
      }
      if (reportPartialSave(skipped)) {
        return
      }
      if (action === 'save') {
        return true
      }
      if (merged) {
        show('草稿已保存，其他页面的修改已合入。请确认当前表单后提交。')
        return
      }
      if (
        body.goodsForm.cards.some((card) =>
          card.subsidyPlans.some(
            (plan) => plan.subsidyMode === 'RATIO' && plan.maxSubsidyAmount === null,
          ),
        )
      ) {
        show('草稿已保存。请填写每台补贴上限。')
        return
      }
      if (form.value.channel === 'RETAIL' && typeof form.value.contentScene !== 'boolean') {
        show('草稿已保存。请选择是否为内容场。')
        return
      }
      let changed = false
      // 保存只返回版本摘要。退回或撤回后，重提使用上轮调整重新计算当前交叉时段。
      const submittedAdjustments = ['REJECTED', 'WITHDRAWN'].includes(record.value.status)
        ? (record.value.endAdjustments ?? [])
        : []
      let previousAdjustments = interruptedConfirmation?.endAdjustments ?? submittedAdjustments
      let retriedDirect = false
      let lateRetry = null
      let submitted
      while (true) {
        phase = 'preview'
        const { id, recordVersion } = record.value
        const { preview, needsReview } = await previewWithPreviousAdjustments(
          id,
          recordVersion,
          previousAdjustments,
          controller.signal,
        )
        if (controller.signal.aborted) {
          return
        }
        const scopePreview = readSubmissionPreview(
          interruptedConfirmation && !needsReview
            ? {
                ...preview,
                restoredDecisions: restoreInterruptedDecisions(interruptedConfirmation, preview),
              }
            : preview,
        )
        let confirmedApplicability = preview.applicability
        let lateSubmission = preview.lateSubmission
        // 仅发生迟交时，已经确认的选择仍绑定原预览编号，提交仍会由服务端重新核验。
        const keepChoices =
          lateRetry &&
          !needsReview &&
          lateSubmission?.required &&
          (lateRetry.confirmationToken
            ? lateRetry.confirmationToken === preview.confirmationToken
            : !scopePreview)
        const request = keepChoices ? { ...lateRetry } : { recordVersion }
        const options = preview.applicability.adjustmentOptions || []
        if (
          scopePreview ||
          previousAdjustments.length ||
          lateSubmission?.required ||
          (!changed && interruptedConfirmation)
        ) {
          const recalculate = async (changes) => {
            const adjusted = await previewPolicyAdjustments(
              id,
              recordVersion,
              changes,
              controller.signal,
            )
            const scopes = readSubmissionPreview(adjusted)
            confirmedApplicability = adjusted.applicability
            lateSubmission = adjusted.lateSubmission
            return {
              ...(scopes || { scopes: [], ranges: [] }),
              lateSubmission,
              confirmationToken: adjusted.confirmationToken,
              options: adjusted.applicability.adjustmentOptions || [],
            }
          }
          const decisions = await new Promise((resolve) => {
            finishConfirmation = resolve
            submissionPreview.value = {
              ...((!keepChoices && scopePreview) || { scopes: [], ranges: [] }),
              lateSubmission,
              changed: changed || needsReview || Boolean(lateRetry && !keepChoices),
              previousAdjustments: keepChoices ? [] : previousAdjustments,
              savedAdjustmentFileIds: [
                ...submittedAdjustments,
                ...(interruptedConfirmation?.endAdjustments ?? []),
              ].flatMap((change) => (change.attachmentInfo ?? []).map((file) => file.id)),
              adjustmentsNeedReview: Boolean(needsReview),
              confirmationToken: preview.confirmationToken,
              options: keepChoices || (!scopePreview && !previousAdjustments.length) ? [] : options,
              recalculate,
            }
          })
          if (controller.signal.aborted) {
            return
          }
          if (!decisions) {
            show('已返回编辑，表单和附件已保留。', 'info')
            return
          }
          retriedDirect = false
          if (!keepChoices) {
            previousAdjustments = decisions.endAdjustments ?? []
            if (Array.isArray(decisions)) {
              if (scopePreview) {
                request.confirmationToken = preview.confirmationToken
                request.decisions = decisions
              }
            } else {
              Object.assign(request, decisions)
            }
          }
          if (lateSubmission?.required) {
            request.lateReason = lateReason.value.trim()
          }
        } else if (changed) {
          // 新预览已无交集时仍可直提；范围连续变化时把控制权交回申请人。
          if (retriedDirect) {
            show('适用范围连续变化，表单和附件已保留。请再次提交以核对最新结果。')
            return
          }
          retriedDirect = true
        }
        phase = 'submit'
        sentSubmission = {
          phase,
          id,
          submissionVersion: record.value.submissionVersion + 1,
          request,
          body,
          previewSnapshot: preview.snapshot,
          localForm: savedForm,
          localReason: lateReason.value,
        }
        const confirmedInput = {
          applicability: confirmedApplicability,
          decisions: request.decisions ?? [],
          endAdjustments: request.endAdjustments ?? [],
        }
        try {
          submitted = await submitPolicy(id, request, controller.signal)
          if (
            !matchesSubmittedRound(submitted, record.value) ||
            submitted.status !== 'PENDING' ||
            submitted.recordVersion !== recordVersion + 1
          ) {
            throw new RequestError('提交响应缺少本轮待审核结果。', 'parse')
          }
          break
        } catch (error) {
          if (controller.signal.aborted) {
            return
          }
          interruptedConfirmation =
            confirmedInput.decisions.length || confirmedInput.endAdjustments.length
              ? confirmedInput
              : undefined
          if (isWriteOutcomeUnknown(error)) {
            throw error
          }
          if (
            !lateRetry &&
            [
              'POLICY_LATE_REASON_REQUIRED',
              'POLICY_LATE_REASON_INVALID',
              'POLICY_LATE_RECIPIENT_UNAVAILABLE',
            ].includes(error.code)
          ) {
            lateRetry = request
            continue
          }
          if (
            ![
              'POLICY_COVERAGE_CHANGED',
              'POLICY_CONFIRMATION_REQUIRED',
              'POLICY_ADJUSTMENT_CHANGED',
            ].includes(error.code)
          ) {
            throw error
          }
          changed = true
          lateRetry = null
        }
      }
      if (!controller.signal.aborted) {
        record.value = submitted
        interruptedConfirmation = undefined
        savedLateReason = lateReason.value
        show(
          submitted.reviewStage
            ? `申请已提交，${policyStatusLabel(submitted)}。`
            : '申请已提交，等待审核。',
          'success',
        )
        return true
      }
    } catch (error) {
      if (controller.signal.aborted) {
        return
      }
      if (error.code === 'POLICY_PLATFORM_FORBIDDEN') {
        void refreshPlatforms?.()
      }
      const unknown = (phase === 'submit' || phase === 'save') && isWriteOutcomeUnknown(error)
      if (
        error.status === 409 &&
        (['POLICY_VERSION_CONFLICT', 'POLICY_STATE_CONFLICT', 'POLICY_CREATE_CONFLICT'].includes(
          error.code,
        ) ||
          !error.code)
      ) {
        conflict.value = true
      }
      if (!record.value && !createNeedsCheck.value && !unknown && !conflict.value) {
        pendingCreate = undefined
      }
      if (unknown && record.value) {
        conflict.value = true
        pendingWrite = phase === 'submit' ? sentSubmission : sentDraft
        try {
          const result = await recoverDraft(controller.signal)
          if (controller.signal.aborted) {
            return
          }
          if (result === 'submitted') {
            return action === 'submit' ? true : 'submitted'
          }
          if (result === 'blocked') {
            return
          }
          if (result === 'saved') {
            if (reportPartialSave(sentDraft.skipped)) {
              return
            }
            if (JSON.stringify(form.value) !== savedForm) {
              show('已保存上次发出的草稿，页面上还有未保存的修改。')
              return
            }
            if (action === 'save') {
              return true
            }
            show('草稿已保存。请再次点「提交申请」继续。')
            return
          }
        } catch {
          if (controller.signal.aborted) {
            return
          }
        }
      } else if (unknown && pendingCreate) {
        createNeedsCheck.value = true
      }
      show(
        phase === 'preview'
          ? '草稿已保存。' + error.message
          : unknown
            ? record.value
              ? '暂时无法确认操作结果。当前填写的内容已保留，请稍后重试。'
              : '暂时无法确认草稿是否已保存，请再点一次「保存草稿」。'
            : conflict.value && !record.value
              ? `${error.message} 请到「我的提交」查看原申请。`
              : phase === 'save' && conflict.value
                ? '这张草稿正在其他页面修改。当前填写的内容已保留，请稍后再保存。'
                : phase === 'submit'
                  ? `草稿已保存。提交失败，${error.message}`
                  : error.message,
        'error',
      )
    } finally {
      if (operation === controller) {
        operation = undefined
        writing.value = ''
      }
    }
  }

  async function checkDeletion(id, error, signal) {
    try {
      const detail = await readPolicy(id, signal)
      if (
        detail?.id === id &&
        Object.hasOwn(POLICY_STATUS_LABELS, detail.status) &&
        Number.isInteger(detail.submissionVersion) &&
        Number.isInteger(detail.recordVersion)
      ) {
        return false
      }
    } catch (cause) {
      if (cause.status === 404 && cause.code === 'POLICY_NOT_FOUND') {
        return isWriteOutcomeUnknown(error)
      }
    }
    return null
  }

  async function deleteDraft(id, recordVersion) {
    if (busy.value || confirming.value) {
      return false
    }
    const controller = new AbortController()
    operation = controller
    writing.value = 'delete'
    try {
      let error = pendingDeletes.get(id)
      if (!error) {
        try {
          await deletePolicyDraft(id, recordVersion, controller.signal)
          return !controller.signal.aborted
        } catch (cause) {
          if (controller.signal.aborted) {
            return false
          }
          if (cause.status !== 409 && !isWriteOutcomeUnknown(cause)) {
            throw cause
          }
          error = cause
        }
      }
      const deleted = await checkDeletion(id, error, controller.signal)
      if (controller.signal.aborted) {
        return false
      }
      if (deleted === null) {
        pendingDeletes.set(id, error)
      } else {
        pendingDeletes.delete(id)
      }
      if (deleted) {
        return true
      }
      throw error
    } finally {
      if (operation === controller) {
        operation = undefined
        writing.value = ''
      }
    }
  }

  return {
    record,
    submissionPreview,
    lateReason,
    confirmSubmission,
    loading,
    busy,
    writing,
    readOnly,
    locked,
    loadError,
    conflict,
    saveWarning,
    createNeedsCheck,
    notice,
    noticeType,
    clear,
    load,
    markSaved,
    hasUnsavedChanges,
    saveDraft: () => persist('save'),
    deleteDraft,
    submit: () => persist('submit'),
  }
}
