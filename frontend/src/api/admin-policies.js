import { request, RequestError } from './request'
import { readPolicyReviewRound } from './policy-reviews'
import { notifySubsidyUpdate } from './subsidy-timeline'

const base = '/api/admin/policies'
const policyPath = (id) => `${base}/${encodeURIComponent(id)}`

export function listAdminPolicies(filters, signal) {
  const params = new URLSearchParams()
  for (const [key, value] of Object.entries(filters)) {
    if (value !== '' && value !== null && value !== undefined) {
      params.set(key, value)
    }
  }
  return request(`${base}?${params}`, { signal })
}

export async function readAdminPolicy(
  id,
  signal,
  submissionVersion,
  { includeClosedDetail = false } = {},
) {
  // 飞书链接与终审复核先读指定轮次。列表中的本轮已办记录仍可查看管理详情。
  let round
  if (submissionVersion !== undefined) {
    round = await readPolicyReviewRound(id, submissionVersion, signal)
    if (
      round.currentSubmissionVersion !== submissionVersion ||
      (!includeClosedDetail &&
        (round.reviewStage !== 'PURCHASE_REVIEW' || round.status !== 'PENDING'))
    ) {
      return { linkedRound: round }
    }
  }
  const { policy, snapshot, audit, timeHistory, executionClosure, canAmend, amendmentPeriod } =
    await request(policyPath(id), { signal })
  const detail = {
    policy,
    snapshot,
    audit,
    timeHistory,
    executionClosure,
    canAmend,
    amendmentPeriod,
  }
  if (
    detail.policy.id !== id ||
    detail.snapshot.id !== id ||
    detail.snapshot.submissionVersion !== detail.audit.submissionVersion ||
    detail.policy.submissionVersion !== detail.audit.submissionVersion
  ) {
    throw new Error('返回内容与所查申请或提交轮次不符，请重新读取政策。')
  }
  return round ? { ...detail, round: verifyCurrentRound(detail, round) } : detail
}

export function verifyCurrentRound(detail, round) {
  // 已结办的采购快照按所选轮次核对。兼岗用户可能通过初审记录看到更新的轮次。
  const closedPurchase =
    ['APPROVED', 'REJECTED'].includes(detail.policy.status) &&
    detail.policy.status === round.status &&
    round.currentSubmissionVersion > detail.policy.submissionVersion &&
    detail.policy.recordVersion === null &&
    round.recordVersion === null &&
    !detail.policy.reviewable &&
    !round.allowedActions?.length
  if (
    detail.policy.id !== round.id ||
    detail.audit.submissionVersion !== round.submissionVersion ||
    (round.currentSubmissionVersion !== detail.policy.submissionVersion && !closedPurchase) ||
    round.recordVersion !== detail.policy.recordVersion
  ) {
    throw new RequestError(
      '读取期间本轮审核状态已变化，请重新读取政策。',
      'business',
      409,
      'ROUND_RELOAD_REQUIRED',
    )
  }
  return round
}

export function listAdminPolicyAuditLogs(id, { page, pageSize }, signal) {
  const params = new URLSearchParams({ page, pageSize })
  return request(`${policyPath(id)}/audit-logs?${params}`, { signal })
}

const amendmentPath = (id) => policyPath(id) + '/amendments'
function postAmendment(id, suffix, body, signal, key) {
  return request(amendmentPath(id) + suffix, {
    method: 'POST',
    headers: { 'Content-Type': 'application/json', ...(key ? { 'Idempotency-Key': key } : {}) },
    body: JSON.stringify(body),
    signal,
  })
}
export function previewPolicyAmendment(id, body, signal) {
  return postAmendment(id, '/preview', body, signal)
}
export function confirmPolicyAmendmentRange(id, body, signal) {
  return postAmendment(id, '/confirm-range', body, signal)
}
export async function savePolicyAmendment(id, body, key, signal) {
  await postAmendment(id, '', body, signal, key)
  notifySubsidyUpdate()
}
export async function listPolicyAmendments(id, submissionVersion, page, pageSize, signal) {
  const params = new URLSearchParams({ submissionVersion, page, pageSize })
  const records = await request(amendmentPath(id) + '?' + params, { signal })
  if (records.items.some((row) => row.submissionVersion !== submissionVersion)) {
    throw new Error('修改记录与所查提交轮次不符，请重新读取。')
  }
  return records
}

export function previewPolicyReview(id, { recordVersion, submissionVersion }, signal) {
  const params = new URLSearchParams({ recordVersion, submissionVersion })
  return request(`${policyPath(id)}/override-preview?${params}`, { signal })
}

export async function closePolicyExecution(id, body, key, signal) {
  await request(`${policyPath(id)}/close-execution`, {
    method: 'POST',
    headers: { 'Content-Type': 'application/json', 'Idempotency-Key': key },
    body: JSON.stringify(body),
    signal,
  })
  notifySubsidyUpdate()
}

export async function readAdminPolicyAuditLog(id, logId, signal) {
  const detail = await request(`${policyPath(id)}/audit-logs/${encodeURIComponent(logId)}`, {
    signal,
  })
  if (
    detail.log.id !== logId ||
    detail.snapshot.id !== id ||
    detail.snapshot.submissionVersion !== detail.log.submissionVersion
  ) {
    throw new Error('返回内容与所查申请或历史轮次不符，请重新读取。')
  }
  return detail
}

export async function reviewAdminPolicy(id, body, signal) {
  const result = await request(`${policyPath(id)}/review`, {
    method: 'POST',
    headers: { 'Content-Type': 'application/json' },
    body: JSON.stringify(body),
    signal,
  })
  const expectedStatus = body.decision === 'APPROVE' ? 'APPROVED' : 'REJECTED'
  if (
    result?.id !== id ||
    result.submissionVersion !== body.submissionVersion ||
    result.recordVersion !== body.recordVersion + 1 ||
    result.status !== expectedStatus
  ) {
    throw new RequestError('未收到与本单、本轮及办理决定一致的终审回执。', 'parse')
  }
  if (body.decision === 'APPROVE') {
    notifySubsidyUpdate()
  }
  return result
}
