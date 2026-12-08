import { ATTACHMENT_MAX_COUNT } from '../constants/attachments'
import { changeChannel, policyConfigurationKey } from './policy-form'

const retailFields = {
  verifyType: '核销类型',
  scenes: '涉及场景',
  estimated: '是否为预估政策',
  contentScene: '是否为内容场',
}

const targetKey = (goods) => `${goods.id}/${policyConfigurationKey(goods)}`

// 名称、在售状态等取自当前目录，用户编辑的是目标商品及其补贴和平台分配。
function cardFields(card) {
  return [
    card.key,
    card.id,
    card.followsOrderPlatforms,
    card.goods.map(targetKey),
    card.subsidies.map(({ key, mode, fixedAmount, maxAmount, ratio, priceBase }) => [
      key,
      mode,
      fixedAmount,
      maxAmount,
      ratio,
      priceBase,
    ]),
    Object.keys(card.platforms)
      .sort()
      .map((code) => {
        const { subsidyKey, quantity } = card.platforms[code]
        return [
          code,
          subsidyKey,
          typeof quantity === 'string' ? quantity.replace(/^0+(?=\d+$)/, '') : quantity,
        ]
      }),
  ]
}

function isBlankRemark(value) {
  // Java String.isBlank() 接受分隔控制符，三种不换行空格和 BOM 均作为正文保存。
  return Array.from(value).every(
    (char) =>
      (char >= '\u001c' && char <= '\u001f') ||
      (char.trim() === '' && !'\u00a0\u2007\u202f\ufeff'.includes(char)),
  )
}

function comparableField(form, field) {
  const value = form[field]
  if (field === 'cards') {
    return value.map(cardFields)
  }
  if ((field === 'scenes' || field === 'platforms') && Array.isArray(value)) {
    return [...value].sort()
  }
  if (field === 'links') {
    return value.trim()
  }
  if (field === 'remark' && isBlankRemark(value)) {
    return ''
  }
  return value
}

function refreshCatalog(cards, latestCards) {
  const goods = new Map(
    latestCards.flatMap((card) => card.goods.map((item) => [targetKey(item), item])),
  )
  return cards.map((card) => ({
    ...card,
    goods: card.goods.map((item) => goods.get(targetKey(item)) ?? item),
  }))
}

function mergeAttachments(base, local, latest) {
  const ids = (files) => new Set(files.map((file) => file.id))
  const original = ids(base)
  const retained = ids(local)
  const saved = ids(latest)
  return [
    ...latest.filter(({ id }) => !original.has(id) || retained.has(id)),
    ...local.filter(({ id }) => !original.has(id) && !saved.has(id)),
  ]
}

/** 对照上次保存的表单，只将双方无争议的修改写回当前草稿。 */
export function mergeDraftEdits(base, local, latest) {
  const display = { ...latest }
  const writable = { ...latest }
  const conflicts = []

  function mergeGroup(label, fields, baseline = base) {
    const values = (form) => JSON.stringify(fields.map((field) => comparableField(form, field)))
    const mine = values(local)
    const theirs = values(latest)
    if (mine === theirs) {
      return
    }
    const original = values(baseline)
    if (mine === original) {
      return
    }
    const conflict = theirs !== original
    if (conflict) {
      conflicts.push(label)
    }
    for (const field of fields) {
      const value = field === 'cards' ? refreshCatalog(local.cards, latest.cards) : local[field]
      display[field] = value
      if (!conflict) {
        writable[field] = value
      }
    }
  }

  const scopeFields = ['platforms', 'cards']
  if (local.channel !== latest.channel) {
    mergeGroup('渠道及渠道设置', ['channel', ...scopeFields, ...Object.keys(retailFields)])
  } else {
    const baseline = { ...base }
    if (baseline.channel !== local.channel) {
      changeChannel(baseline, local.channel)
    }
    mergeGroup('平台与商品卡', scopeFields, baseline)
    for (const [field, label] of Object.entries(retailFields)) {
      mergeGroup(label, [field], baseline)
    }
  }
  mergeGroup('政策时间', ['startTime', 'endTime'])
  mergeGroup('特别备注', ['remark'])
  mergeGroup('附件链接', ['links'])

  display.attachments = mergeAttachments(base.attachments, local.attachments, latest.attachments)
  if (display.attachments.length > ATTACHMENT_MAX_COUNT) {
    conflicts.push('附件文件')
  } else {
    writable.attachments = display.attachments
  }

  // 页面仍可继续编辑，两份表单都须与输入及彼此的嵌套数据断开引用。
  return JSON.parse(JSON.stringify({ display, writable, conflicts }))
}
