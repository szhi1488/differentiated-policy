import { request, RequestError } from './request'
import { notifySubsidyUpdate } from './subsidy-timeline'

const path = '/api/policies'
const itemPath = (id) => `${path}/${encodeURIComponent(id)}`
const logsPath = (id) => `${itemPath(id)}/audit-logs`

function write(url, method, body, headers, signal) {
  return request(url, {
    method,
    headers: { 'Content-Type': 'application/json', ...headers },
    body: JSON.stringify(body),
    signal,
  })
}

export function createPolicyDraft(body, key, signal) {
  return write(`${path}/drafts`, 'POST', body, { 'Idempotency-Key': key }, signal)
}

export function savePolicyDraft(id, body, signal) {
  return write(`${itemPath(id)}/draft`, 'PUT', body, {}, signal)
}

export function deletePolicyDraft(id, recordVersion, signal) {
  const params = new URLSearchParams({ recordVersion })
  return request(`${itemPath(id)}/draft?${params}`, { method: 'DELETE', signal })
}

export function listPolicyTimeAdjustmentOptions(signal) {
  return request(path + '/time-adjustments/options', { signal })
}

export function previewPolicyTimeAdjustments(endAdjustments, signal) {
  return write(path + '/time-adjustments/preview', 'POST', { endAdjustments }, {}, signal)
}

export async function applyPolicyTimeAdjustments(body, key, signal) {
  const result = await write(
    path + '/time-adjustments',
    'POST',
    body,
    { 'Idempotency-Key': key },
    signal,
  )
  if (
    !Array.isArray(result) ||
    result.length !== body.endAdjustments.length ||
    !body.endAdjustments.every(({ target }) =>
      result.some(
        (row) =>
          row?.id === target.policyId &&
          row.status === 'APPROVED' &&
          row.recordVersion === target.recordVersion + 1 &&
          Number.isInteger(row.submissionVersion) &&
          row.submissionVersion > 0,
      ),
    )
  ) {
    throw new RequestError('调整回执不完整。', 'parse')
  }
  notifySubsidyUpdate()
  return result
}

export function previewPolicySubmission(id, recordVersion, signal) {
  const params = new URLSearchParams({ recordVersion })
  return request(itemPath(id) + '/submission-preview?' + params, { signal })
}

export function previewPolicyAdjustments(id, recordVersion, endAdjustments, signal) {
  return write(
    itemPath(id) + '/submission-preview',
    'POST',
    { recordVersion, endAdjustments },
    {},
    signal,
  )
}

export function submitPolicy(id, body, signal) {
  return write(`${itemPath(id)}/submit`, 'POST', body, {}, signal)
}

export function withdrawPolicy(id, body, signal) {
  return write(`${itemPath(id)}/withdraw`, 'POST', body, {}, signal)
}

export function readPolicy(id, signal) {
  return request(itemPath(id), { signal })
}

function listPolicies(scope, { page, pageSize, status, perspective, platformCode }, signal) {
  const params = new URLSearchParams({ page, pageSize })
  for (const [key, value] of Object.entries({ status, perspective, platformCode })) {
    if (value) {
      params.set(key, value)
    }
  }
  return request(`${path}/${scope}?${params}`, { signal })
}

export function listPolicyAuditLogs(id, { page, pageSize }, signal) {
  const params = new URLSearchParams({ page, pageSize })
  return request(`${logsPath(id)}?${params}`, { signal })
}

export function readAssignedPlatforms(signal) {
  return request(path + '/platforms', { signal })
}

export const listMyPolicies = (filters, signal) => listPolicies('mine', filters, signal)
export const listSharedPolicies = (filters, signal) => listPolicies('shared', filters, signal)
export const readSharedPolicy = (id, signal) =>
  request(path + '/shared/' + encodeURIComponent(id), { signal })
export const readMemberPlatforms = (signal) => request(path + '/platforms?usage=READ', { signal })
export const readSharedPolicyPlatforms = (signal) =>
  request(path + '/platforms?usage=SHARED', { signal })
export const sharedPolicyAttachmentUrl = (id, version, fileId) =>
  path +
  '/shared/' +
  encodeURIComponent(id) +
  '/attachments/' +
  encodeURIComponent(fileId) +
  '/content?' +
  new URLSearchParams({ submissionVersion: version })
