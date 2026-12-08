import { EXECUTION_ACTION_LABELS } from '../constants/policy'
import { policyTime } from './policy-adapter'
import { timelineLastSecond } from './subsidy-timeline'

const nonblank = (value) => typeof value === 'string' && Boolean(value.trim())
const policyCodes = (codes) => Array.isArray(codes) && codes.every(nonblank)

export function completeClosureImpacts(impacts) {
  return (
    Array.isArray(impacts) &&
    impacts.every(
      (impact) =>
        impact &&
        nonblank(impact.platformCode) &&
        nonblank(impact.scopeLabel) &&
        policyTime(impact.from) &&
        policyTime(impact.through) &&
        policyCodes(impact.beforePolicyCodes) &&
        policyCodes(impact.afterPolicyCodes),
    )
  )
}

export function requestedCutoffs(snapshot) {
  return new Map(
    (snapshot.consent?.endAdjustments ?? [])
      .filter((item) => policyTime(item.endTime) < policyTime(item.target.previousEnd))
      .map((item) => [item.target.policyId, policyTime(item.endTime)]),
  )
}

export function readReviewClosures(preview, cutoffs) {
  if (preview?.requiresResubmission === true || preview?.nextAction === 'REJECT_FOR_RESUBMISSION') {
    return {
      resubmissionCode:
        preview.applicability?.status === 'NO_EFFECTIVE_PERIOD'
          ? 'POLICY_NO_EFFECTIVE_PERIOD'
          : 'POLICY_RECONFIRM_REQUIRED',
    }
  }
  if (preview?.requiresResubmission !== false) {
    throw new Error('未收到本轮预览结果，请重新核对。')
  }
  const { executionClosures = [], closureConfirmationToken } = preview
  if (
    !Array.isArray(executionClosures) ||
    !executionClosures.every(
      (closure) =>
        closure &&
        cutoffs.has(closure.policyId) &&
        nonblank(closure.policyCode) &&
        nonblank(closure.reason) &&
        Object.hasOwn(EXECUTION_ACTION_LABELS, closure.action) &&
        policyTime(closure.effectiveAt) &&
        completeClosureImpacts(closure.impacts),
    )
  ) {
    throw new Error('原单的执行影响不完整，请重新核对。')
  }
  const closures = executionClosures.map((closure) => {
    const requestedEnd = cutoffs.get(closure.policyId)
    if (
      closure.action === 'TERMINATE' &&
      timelineLastSecond(policyTime(closure.effectiveAt)) !== requestedEnd
    ) {
      throw new Error('原单停止执行的首秒与申请截止不符，请重新核对。')
    }
    return { ...closure, requestedEnd }
  })
  if (executionClosures.length && !nonblank(closureConfirmationToken)) {
    throw new Error('未收到随单执行的确认凭证，请重新核对。')
  }
  return {
    executionClosures: closures,
    closureConfirmationToken: executionClosures.length ? closureConfirmationToken : null,
  }
}
