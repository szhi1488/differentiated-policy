import { ATTACHMENT_MAX_COUNT } from '../constants/attachments'
import { PLATFORM_LABELS } from '../constants/policy'
import { decimalText, policyApiTime, policyTime, stringId } from './policy-adapter'
import { createForm, createSubsidy } from './policy-form'

export function applicantGood(item) {
  return {
    id: stringId(item.goodsId),
    key: item.goodsId,
    brandId: stringId(item.brandId),
    seriesId: stringId(item.seriesId),
    spuId: stringId(item.spuId),
    ram: item.ram,
    rom: item.rom,
    config: `${item.ram.replace(/GB$/, '')}+${item.rom.replace(/GB$/, '')}`,
    brand: item.brandName,
    series: item.seriesName,
    model: item.modelName,
    name: item.goodsName,
    color: item.colorName,
    status: item.onSale ? 'active' : 'inactive',
  }
}

function quantityValue(value) {
  if (value === '' || value === null || value === undefined) {
    return null
  }
  if (!/^\d+$/.test(value) || Number(value) > 2147483647) {
    throw new TypeError('数量须为可保存的非负整数。')
  }
  return Number(value)
}

const amountFields = {
  FIXED: [['fixedAmount', '固定补贴金额', 8]],
  RATIO: [
    ['ratio', '补贴比例', 3],
    ['maxAmount', '每台补贴上限', 8],
  ],
}

function validAttachmentHost(host) {
  if (host.startsWith('[')) {
    const address = host.replace(/%[\da-z_.]+(?=\]$)/i, '')
    return Boolean(new URL(`http://${address}`).hostname)
  }
  const labels = host.replace(/\.$/, '').split('.')
  if (labels.length > 1 && !/^[a-z]/i.test(labels.at(-1))) {
    return (
      !host.endsWith('.') &&
      labels.length === 4 &&
      labels.every((label) => /^\d+$/.test(label) && Number(label) <= 255)
    )
  }
  return labels.every((label) => /^[a-z\d](?:[a-z\d-]*[a-z\d])?$/i.test(label))
}

function validateAttachmentLink(value) {
  const link = value.trim()
  if (!link) {
    return
  }
  // 浏览器会自行补全主机、转义部分字符，保存时需按原文核对完整的 URI。
  const parts =
    /^https?:\/\/(\[[\da-z:.%_]+\]|[\da-z.-]+)(?::(\d*))?((?:\/[^?#]*)?(?:\?[^#]*)?(?:#[^#]*)?)$/i.exec(
      link,
    )
  if (
    !parts ||
    !validAttachmentHost(parts[1]) ||
    Number(parts[2]) > 2147483647 ||
    /[[\]]/.test(parts[3].split(/[?#]/, 1)[0]) ||
    /[\p{Cc}\s\\{}|<>"^`]|%(?![\da-f]{2})/iu.test(parts[3])
  ) {
    throw new TypeError('请填写不含登录信息的 HTTP 或 HTTPS 附件链接。')
  }
}

function draftTime(value) {
  const time = policyApiTime(value)
  if (time && time < '1000-01-01T00:00:00+08:00') {
    throw new TypeError('政策时间超出可保存的范围。')
  }
  return time
}

/** 保留页面原输入，只把尚未写完的字段替换为相同位置上次已保存的值。 */
export function prepareDraftInputs(form, previous) {
  const writable = JSON.parse(JSON.stringify(form))
  const skipped = []
  function check(row, saved, field, label, validate) {
    try {
      validate(row[field])
    } catch (error) {
      if (!(error instanceof TypeError)) {
        throw error
      }
      row[field] = saved?.[field] ?? ''
      skipped.push(label)
    }
  }

  const savedCards = new Map(
    previous?.channel === form.channel ? previous.cards.map((card) => [card.key, card]) : [],
  )
  for (const [cardIndex, card] of writable.cards.entries()) {
    const candidate = savedCards.get(card.key)
    const savedCard = candidate?.id === card.id ? candidate : undefined
    const cardLabel = `商品卡 ${cardIndex + 1}`
    const savedPlans = new Map(savedCard?.subsidies.map((plan) => [plan.key, plan]))
    for (const [planIndex, plan] of card.subsidies.entries()) {
      const savedPlan = savedPlans.get(plan.key)
      const samePlan = savedPlan?.mode === plan.mode ? savedPlan : undefined
      for (const [field, label, digits] of amountFields[plan.mode] ?? []) {
        check(plan, samePlan, field, `${cardLabel} 方案 ${planIndex + 1} ${label}`, (value) =>
          decimalText(value, label, digits),
        )
      }
    }
    if (card.id !== undefined) {
      for (const [code, entry] of Object.entries(card.platforms)) {
        const label = `${cardLabel} ${PLATFORM_LABELS[code] ?? code}数量`
        check(entry, savedCard?.platforms[code], 'quantity', label, quantityValue)
      }
    }
  }
  check(writable, previous, 'links', '附件链接', validateAttachmentLink)
  if (writable.attachments.length > ATTACHMENT_MAX_COUNT) {
    writable.attachments = (previous?.attachments ?? []).map((file) => ({ ...file }))
    skipped.push(`附件文件（最多 ${ATTACHMENT_MAX_COUNT} 个，请移除多余文件）`)
  }
  check(writable, previous, 'startTime', '政策开始时间', draftTime)
  check(writable, previous, 'endTime', '政策到期时间', draftTime)
  const start = policyApiTime(writable.startTime)
  const end = policyApiTime(writable.endTime)
  if (start && end && start >= end) {
    writable.startTime = previous?.startTime ?? ''
    writable.endTime = previous?.endTime ?? ''
    skipped.push('政策起止时间（开始须早于到期）')
  }
  return { writable, skipped }
}

function writePlan({ key, mode, fixedAmount, maxAmount, ratio, priceBase }) {
  if (mode === 'FIXED') {
    return { key, subsidyMode: mode, fixedAmount: decimalText(fixedAmount, '固定补贴金额') }
  }
  if (mode !== 'RATIO') {
    throw new TypeError('请选择补贴方式。')
  }
  return {
    key,
    subsidyMode: mode,
    ratio: decimalText(ratio, '补贴比例', 3),
    priceBase: priceBase || null,
    maxSubsidyAmount: decimalText(maxAmount, '每台补贴上限'),
  }
}

function writeCard(model) {
  const special = model.id !== undefined
  return {
    key: model.key,
    cardType: special ? 'SPECIFIED' : 'COMMON',
    followsOrderPlatforms: model.followsOrderPlatforms,
    targets: model.goods.map(({ id, spuId, ram, rom }) => ({
      goodsId: stringId(id),
      spuId: stringId(spuId),
      ram,
      rom,
    })),
    subsidyPlans: model.subsidies.map(writePlan),
    platformAssignments: Object.entries(model.platforms).map(([platformCode, entry]) => ({
      platformCode,
      planKey: entry.subsidyKey,
      quantity: special ? quantityValue(entry.quantity) : null,
    })),
  }
}

export function policyDraft(form, recordVersion) {
  const retail = form.channel === 'RETAIL'
  const link = form.links.trim()
  return {
    recordVersion,
    perspective: form.channel,
    selectedPlatforms: [...form.platforms],
    verifyType: retail ? form.verifyType : null,
    sceneTypes: retail && Array.isArray(form.scenes) ? [...form.scenes] : null,
    estimated: retail ? form.estimated : null,
    contentScene: retail ? form.contentScene : null,
    startTime: policyApiTime(form.startTime),
    endTime: policyApiTime(form.endTime),
    specialRemark: form.remark || null,
    attachmentInfo: [
      ...(link ? [{ type: 'LINK', url: link }] : []),
      ...(form.attachments ?? []).map(({ id, originalName }) => ({
        type: 'FILE',
        id,
        originalName,
      })),
    ],
    goodsForm: { cards: form.cards.map(writeCard) },
  }
}

export function matchesSavedDraft(result, previous) {
  if (!previous) {
    return (
      typeof result?.id === 'string' &&
      Boolean(result.id) &&
      result.status === 'DRAFT' &&
      result.submissionVersion === 0 &&
      result.recordVersion === 1
    )
  }
  return (
    result?.id === previous.id &&
    result.status === previous.status &&
    result.submissionVersion === previous.submissionVersion &&
    result.recordVersion === previous.recordVersion + 1
  )
}

export function matchesSubmittedRound(result, previous) {
  return (
    result?.id === previous.id &&
    ['PENDING', 'APPROVED', 'REJECTED', 'WITHDRAWN'].includes(result.status) &&
    result.submissionVersion === previous.submissionVersion + 1 &&
    Number.isInteger(result.recordVersion) &&
    result.recordVersion > previous.recordVersion
  )
}

// 快照里的分段与调整由服务端排序，只比较用户实际确认的字段。
function decisionFields({ scope, through, selectedPolicyIds }) {
  return [
    scope.perspective,
    scope.platformCode,
    scope.goodsId,
    scope.spuId,
    scope.ram,
    scope.rom,
    policyTime(through),
    [...selectedPolicyIds].sort(),
  ]
}

function adjustmentFields({ target, endTime, reason, attachmentInfo = [] }) {
  return [
    target.policyId,
    target.auditLogId,
    target.recordVersion,
    policyTime(target.previousEnd),
    policyTime(endTime),
    reason.trim(),
    attachmentInfo.map((file) => file.id).sort(),
  ]
}

function sameEntries(first, second, fields) {
  if (!Array.isArray(first) || !Array.isArray(second) || first.length !== second.length) {
    return false
  }
  const keys = (rows) => rows.map((row) => JSON.stringify(fields(row))).sort()
  const actual = keys(first)
  return keys(second).every((entry, index) => actual[index] === entry)
}

export function matchesSubmissionSnapshot(snapshot, pending) {
  if (
    !snapshot ||
    snapshot.id !== pending.id ||
    snapshot.submissionVersion !== pending.submissionVersion
  ) {
    return false
  }
  const { request } = pending
  if (
    (snapshot.lateSubmission?.reason ?? '') !== (request.lateReason ?? '') ||
    !sameEntries(snapshot.consent?.decisions, request.decisions ?? [], decisionFields) ||
    !sameEntries(
      snapshot.consent.endAdjustments ?? [],
      request.endAdjustments ?? [],
      adjustmentFields,
    )
  ) {
    return false
  }
  const frozen = policyDraft(restorePolicyForm(snapshot))
  // 预览和提交都按同一草稿版本核对；金额、时间等沿用服务端冻结的规范写法。
  const expected = pending.previewSnapshot
    ? policyDraft(restorePolicyForm(pending.previewSnapshot))
    : pending.body
  return JSON.stringify(frozen) === JSON.stringify(expected)
}

export function restorePolicyForm(detail) {
  const source = detail.form
  const goods = new Map(detail.goods.map((item) => [item.goodsId, item]))
  const form = {
    ...createForm(),
    channel: source.perspective,
    platforms: [...source.selectedPlatforms],
    verifyType: source.verifyType,
    scenes:
      source.perspective === 'RETAIL' && Array.isArray(source.sceneTypes)
        ? [...source.sceneTypes]
        : null,
    estimated: source.estimated,
    contentScene: source.contentScene ?? null,
    startTime: policyTime(source.startTime),
    endTime: policyTime(source.endTime),
    remark: source.specialRemark ?? '',
    links: source.attachmentInfo.find((item) => item.type === 'LINK')?.url ?? '',
    attachments: source.attachmentInfo
      .filter((item) => item.type === 'FILE')
      .map(({ id, originalName }) => ({ type: 'FILE', id, originalName })),
  }
  for (const card of source.goodsForm.cards) {
    if (!card.targets?.length) {
      continue
    }
    const special = card.cardType === 'SPECIFIED'
    const model = {
      key: card.key,
      followsOrderPlatforms: card.followsOrderPlatforms,
      goods: card.targets.map((target) => {
        const item = goods.get(target.goodsId)
        const matches =
          item && item.spuId === target.spuId && item.ram === target.ram && item.rom === target.rom
        if (matches) {
          return applicantGood(item)
        }
        return applicantGood({
          ...target,
          modelName: `商品 ${target.goodsId}`,
          goodsName: `商品 ${target.goodsId}（配置已变更或已删除）`,
        })
      }),
      subsidies: (card.subsidyPlans ?? []).map((plan) => ({
        key: plan.key,
        mode: plan.subsidyMode,
        fixedAmount: plan.fixedAmount ?? '',
        maxAmount: plan.maxSubsidyAmount ?? '',
        ratio: plan.ratio ?? '',
        priceBase: plan.priceBase ?? '',
      })),
      platforms: Object.fromEntries(
        (card.platformAssignments ?? []).map((entry) => [
          entry.platformCode,
          {
            subsidyKey: entry.planKey,
            ...(special
              ? {
                  quantity:
                    entry.quantity === null || entry.quantity === undefined
                      ? ''
                      : String(entry.quantity),
                }
              : {}),
          },
        ]),
      ),
    }
    if (!model.subsidies.length) {
      model.subsidies.push(createSubsidy())
    }
    if (special) {
      model.id = model.goods[0].id
    }
    form.cards.push(model)
  }
  return form
}
