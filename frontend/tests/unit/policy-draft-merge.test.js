import { reactive } from 'vue'
import { describe, expect, it } from 'vitest'
import { mergeDraftEdits } from '../../src/utils/policy-draft-merge'
import { changeChannel, createForm, createPolicyModel } from '../../src/utils/policy-form'

function formWithCard() {
  const form = createForm()
  const card = createPolicyModel()
  const goods = {
    id: '810',
    key: '810',
    brandId: '3',
    seriesId: '42',
    spuId: '81',
    ram: '12GB',
    rom: '256GB',
    name: '星海蓝 12+256',
    status: 'active',
  }
  card.id = goods.id
  card.goods = [goods]
  card.subsidies[0].fixedAmount = '15.00'
  card.platforms.JD = { subsidyKey: card.subsidies[0].key, quantity: '6' }
  form.platforms = ['JD']
  form.cards = [card]
  return form
}

const file = (id, originalName = `${id}.pdf`) => ({ type: 'FILE', id, originalName })

describe('同一份可编辑草稿的并发修改', () => {
  it('分别保存特别备注、链接、核销、预估和内容场', () => {
    const base = { ...createForm(), contentScene: true }
    const local = { ...base, remark: '销售组说明', verifyType: 'ACTIVATION', contentScene: false }
    const latest = { ...base, links: 'https://example.com/rules', estimated: true }
    const { display, writable, conflicts } = mergeDraftEdits(base, local, latest)

    expect(conflicts).toEqual([])
    expect(writable).toMatchObject({
      remark: '销售组说明',
      verifyType: 'ACTIVATION',
      contentScene: false,
      links: 'https://example.com/rules',
      estimated: true,
    })
    expect(display).toEqual(writable)
  })

  it('同一备注修改不一致，页面保留输入，自动保存只写入无争议的编辑', () => {
    const base = { ...createForm(), remark: '原备注' }
    const local = { ...base, remark: '本页意见', links: 'https://example.com/proof' }
    const latest = { ...base, remark: '另一页意见', estimated: true }
    const { display, writable, conflicts } = mergeDraftEdits(base, local, latest)

    expect(conflicts).toEqual(['特别备注'])
    expect(display).toMatchObject({ remark: '本页意见', estimated: true, links: local.links })
    expect(writable).toMatchObject({ remark: '另一页意见', estimated: true, links: local.links })
  })

  it.each([' \t\n　', '\u001c\u001d\u001e\u001f'])(
    '服务端将空白备注 %j 存为空值后仍可保存本页新备注',
    (remark) => {
      const base = { ...createForm(), remark }
      const local = { ...base, remark: '  有效备注  ' }
      const latest = { ...base, remark: '', estimated: true }
      const { display, writable, conflicts } = mergeDraftEdits(base, local, latest)

      expect(conflicts).toEqual([])
      expect(writable).toMatchObject({ remark: '  有效备注  ', estimated: true })
      expect(display).toEqual(writable)
    },
  )

  it('服务端保留不换行空格，两边分别清空和替换原备注时仍识别冲突', () => {
    const base = { ...createForm(), remark: '\u00a0' }
    const local = { ...base, remark: '有效备注' }
    const latest = { ...base, remark: '' }
    const { display, writable, conflicts } = mergeDraftEdits(base, local, latest)

    expect(conflicts).toEqual(['特别备注'])
    expect(display.remark).toBe('有效备注')
    expect(writable.remark).toBe('')
  })

  it('双方都删除原链接时保留一致的结果', () => {
    const base = { ...createForm(), links: 'https://example.com/old' }
    const local = { ...base, links: '' }
    const latest = { ...base, links: '', estimated: true }

    expect(mergeDraftEdits(base, local, latest)).toEqual({
      display: latest,
      writable: latest,
      conflicts: [],
    })
  })

  it('服务端重排已选场景时仍可保存本地清空场景的操作', () => {
    const base = { ...createForm(), scenes: ['LOCAL_SUB', 'NATIONAL_SUB'] }
    const local = { ...base, scenes: [] }
    const latest = { ...base, scenes: ['NATIONAL_SUB', 'LOCAL_SUB'] }
    const { display, writable, conflicts } = mergeDraftEdits(base, local, latest)

    expect(conflicts).toEqual([])
    expect(writable.scenes).toEqual([])
    expect(display.scenes).toEqual([])
  })

  it('读回时链接已去首尾空格、数量已去前导零，仍可保存本页对链接和商品的修改', () => {
    const base = formWithCard()
    base.links = '  https://example.com/old  '
    base.cards[0].platforms.JD.quantity = '006'
    const local = structuredClone(base)
    local.links = 'https://example.com/new'
    local.cards[0].subsidies[0].fixedAmount = '30.00'
    const latest = structuredClone(base)
    latest.links = 'https://example.com/old'
    latest.cards[0].platforms.JD.quantity = '6'
    const { display, writable, conflicts } = mergeDraftEdits(base, local, latest)

    expect(conflicts).toEqual([])
    expect(writable.links).toBe('https://example.com/new')
    expect(writable.cards[0].subsidies[0].fixedAmount).toBe('30.00')
    expect(display).toEqual(writable)
  })

  it.each([true, false])(
    '一方切换渠道，另一方修改原渠道核销时完整保留各自设置（本页切换 %s）',
    (localSwitch) => {
      const base = formWithCard()
      const switched = structuredClone(base)
      changeChannel(switched, 'BILLION')
      switched.platforms = ['PDD']
      const retail = { ...base, verifyType: 'ACTIVATION' }
      const local = localSwitch ? switched : retail
      const latest = localSwitch ? retail : switched
      const { display, writable, conflicts } = mergeDraftEdits(base, local, latest)

      expect(conflicts).toEqual(['渠道及渠道设置'])
      expect(display).toEqual(local)
      expect(writable).toEqual(latest)
    },
  )

  it('另一页面只改备注时可保存本页切换后的渠道和平台', () => {
    const base = formWithCard()
    const local = structuredClone(base)
    changeChannel(local, 'BILLION')
    local.platforms = ['TAOBAO']
    const latest = { ...base, remark: '仍适用于新渠道' }
    const { display, writable, conflicts } = mergeDraftEdits(base, local, latest)

    expect(conflicts).toEqual([])
    expect(writable).toEqual({ ...local, remark: '仍适用于新渠道' })
    expect(display).toEqual(writable)
  })

  it('两边切换到相同渠道后可分别保存渠道的独立选项', () => {
    const base = createForm()
    changeChannel(base, 'BILLION')
    const retail = structuredClone(base)
    changeChannel(retail, 'RETAIL')
    const local = { ...retail, verifyType: 'ACTIVATION' }
    const latest = { ...retail, estimated: true }
    const { display, writable, conflicts } = mergeDraftEdits(base, local, latest)

    expect(conflicts).toEqual([])
    expect(writable).toMatchObject({ channel: 'RETAIL', verifyType: 'ACTIVATION', estimated: true })
    expect(display).toEqual(writable)
  })

  it('移除平台与修改该平台的商品数量不能拼接成一张卡', () => {
    const base = formWithCard()
    const local = structuredClone(base)
    local.cards[0].platforms.JD.quantity = '9'
    const latest = structuredClone(base)
    latest.platforms = []
    latest.cards[0].platforms = {}
    const { display, writable, conflicts } = mergeDraftEdits(base, local, latest)

    expect(conflicts).toEqual(['平台与商品卡'])
    expect(display.platforms).toEqual(['JD'])
    expect(display.cards[0].platforms.JD.quantity).toBe('9')
    expect(writable.platforms).toEqual([])
    expect(writable.cards[0].platforms).toEqual({})
  })

  it('两边改动时间范围时不拼接起止秒', () => {
    const base = {
      ...createForm(),
      startTime: '2026-12-01T00:00:00',
      endTime: '2026-12-20T23:59:59',
    }
    const local = { ...base, startTime: '2026-12-15T00:00:00' }
    const latest = { ...base, endTime: '2026-12-10T23:59:59' }
    const { display, writable, conflicts } = mergeDraftEdits(base, local, latest)

    expect(conflicts).toEqual(['政策时间'])
    expect(display).toEqual(local)
    expect(writable).toEqual(latest)
  })

  it('回读商品目录的新名称和在售状态，不妨碍保存已改的补贴', () => {
    const base = formWithCard()
    const local = reactive(structuredClone(base))
    local.cards[0].subsidies[0].fixedAmount = '45.00'
    const latest = structuredClone(base)
    Object.assign(latest.cards[0].goods[0], { name: '新版目录名称', status: 'inactive' })
    const { display, writable, conflicts } = mergeDraftEdits(base, local, latest)

    expect(conflicts).toEqual([])
    expect(display.cards[0].goods[0]).toMatchObject({ name: '新版目录名称', status: 'inactive' })
    expect(writable.cards[0].subsidies[0].fixedAmount).toBe('45.00')
    expect(display).toEqual(writable)
    display.cards[0].subsidies[0].fixedAmount = '60.00'
    expect(writable.cards[0].subsidies[0].fixedAmount).toBe('45.00')
    expect(local.cards[0].subsidies[0].fixedAmount).toBe('45.00')
    expect(latest.cards[0].subsidies[0].fixedAmount).toBe('15.00')
  })

  it('忽略本页商品目录展示字段变化，接收另一页面编辑的卡片', () => {
    const base = formWithCard()
    const local = structuredClone(base)
    local.cards[0].goods[0].status = 'inactive'
    const latest = structuredClone(base)
    latest.cards[0].platforms.JD.quantity = '0'
    const { display, writable, conflicts } = mergeDraftEdits(base, local, latest)

    expect(conflicts).toEqual([])
    expect(display).toEqual(latest)
    expect(writable).toEqual(latest)
  })

  it('按文件标识合并双方的新增和移除，共同新增的引用只保留一份', () => {
    const base = { ...createForm(), attachments: [file('a'), file('b'), file('c')] }
    const local = { ...base, attachments: [file('b'), file('c'), file('本页'), file('共同')] }
    const latest = {
      ...base,
      attachments: [file('a'), file('c'), file('另一页'), file('共同', '正式名称.pdf')],
    }
    const { display, writable, conflicts } = mergeDraftEdits(base, local, latest)

    expect(conflicts).toEqual([])
    expect(writable.attachments).toEqual([
      file('c'),
      file('另一页'),
      file('共同', '正式名称.pdf'),
      file('本页'),
    ])
    expect(display.attachments).toEqual(writable.attachments)
  })

  it('两边新增附件合计超过十个时展示全部引用，可保存其他字段', () => {
    const base = {
      ...createForm(),
      attachments: Array.from({ length: 9 }, (_, n) => file(String(n))),
    }
    const local = { ...base, attachments: [...base.attachments, file('本页')], remark: '补报' }
    const latest = { ...base, attachments: [...base.attachments, file('另一页')] }
    const { display, writable, conflicts } = mergeDraftEdits(base, local, latest)

    expect(conflicts).toEqual(['附件文件'])
    expect(display.attachments).toEqual([...base.attachments, file('另一页'), file('本页')])
    expect(writable.attachments).toEqual(latest.attachments)
    expect(writable.remark).toBe('补报')
  })
})
