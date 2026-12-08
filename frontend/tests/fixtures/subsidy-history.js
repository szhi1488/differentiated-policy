export const directory = {
  brands: [
    { id: '1', name: 'OPPO手机' },
    { id: '2', name: '一加手机' },
  ],
  series: [
    { id: '11', brandId: '1' },
    { id: '12', brandId: '2' },
  ],
  models: [
    { seriesId: '11', id: '9007199254740993', name: 'Find X8' },
    { seriesId: '12', id: '22', name: '一加 13' },
  ],
  configurations: [
    { spuId: '9007199254740993', ram: '16GB', rom: '1024GB' },
    { spuId: '22', ram: '12GB', rom: '256GB' },
  ],
}
const at = (time) => '2026-11-' + time + '+08:00'
const fixed = { subsidyMode: 'FIXED', fixedAmount: '0.10' }
const ratio = {
  subsidyMode: 'RATIO',
  ratio: '2.50',
  priceBase: 'POLICY_PRICE',
  maxSubsidyAmount: '120.00',
}
const common = (subsidy, goodsId = '51') => ({
  cardType: 'COMMON',
  products: [{ goodsId, colorName: '浮光白' }],
  subsidy,
  quantity: null,
})
const specified = (quantity) => ({
  cardType: 'SPECIFIED',
  products: [{ goodsId: '52', colorName: null, goodsName: null }],
  subsidy: ratio,
  quantity,
})
function policy(id, selections, extra = {}) {
  const through = extra.policyThrough ?? at('30T23:59:59')
  return {
    policyId: id,
    policyCode: 'ZC-' + id.padStart(6, '0'),
    auditLogId: '10' + id,
    submissionVersion: 1,
    policyFrom: at('01T00:00:00'),
    policyThrough: through,
    effectiveThrough: through,
    approvedAt: at('01T00:00:00'),
    verifyType: null,
    sceneTypes: [],
    estimated: null,
    matchesQuery: true,
    selections,
    ...extra,
  }
}
const segment = (start, end, adopted, excluded = []) => ({
  startAt: at(start),
  endAt: end && at(end),
  adoptedAuditLogIds: adopted.map((id) => '10' + id),
  excludedAuditLogIds: excluded.map((id) => '10' + id),
})

// 12 月 7 日零点开始，申报截止是次日零点，接口区间的右开边界晚一秒。
export function midnightPolicyHistory(perspective) {
  const policyFrom = '2026-12-07T00:00:00+08:00'
  const policyThrough = '2026-12-08T00:00:00+08:00'
  return {
    asOf: '2026-11-24T19:45:00+08:00',
    configurationGoodsCount: 1,
    configurationGoods: [{ goodsId: '51', colorName: '浮光白', goodsName: '浮光白手机' }],
    tracks: [
      {
        perspective,
        platformCode: 'PDD',
        goodsIds: ['51'],
        policies: [
          policy('13', [common(fixed)], {
            policyFrom,
            policyThrough,
            approvedAt: '2026-11-24T19:43:08+08:00',
          }),
        ],
        segments: [],
        plannedSegments: [
          {
            startAt: policyFrom,
            endAt: '2026-12-08T00:00:01+08:00',
            adoptedAuditLogIds: ['1013'],
            excludedAuditLogIds: [],
          },
        ],
      },
    ],
  }
}

export const history = {
  configurationGoodsCount: 2,
  configurationGoods: [
    { goodsId: '51', colorName: '浮光白', goodsName: '浮光白手机' },
    { goodsId: '52', colorName: '曜石黑', goodsName: '曜石黑手机' },
  ],
  asOf: at('16T12:00:00'),
  tracks: [
    {
      perspective: 'RETAIL',
      platformCode: 'JD',
      goodsIds: ['51'],
      policies: [
        policy('1', [common(fixed)], { verifyType: 'SALES', sceneTypes: ['NATIONAL_SUB'] }),
        policy('2', [common(ratio)], {
          estimated: true,
          verifyType: 'SALES',
          sceneTypes: ['NATIONAL_SUB', 'LOCAL_SUB'],
        }),
        policy('3', [common(fixed)], { matchesQuery: false, policyThrough: at('02T23:59:59') }),
      ],
      segments: [
        segment('01T00:00:00', '03T00:00:00', ['1', '3'], ['2']),
        segment('03T00:00:00', '05T10:29:59', ['1'], ['2']),
        segment('05T10:30:00', '09T00:00:00', ['2'], ['1']),
        segment('09T00:00:00', null, ['1', '2']),
      ],
      plannedSegments: [
        segment('16T12:00:01', '20T00:00:00', ['1'], ['2']),
        segment('20T00:00:00', '25T00:00:00', ['1', '2']),
      ],
    },
    {
      perspective: 'BILLION',
      platformCode: 'PDD',
      goodsIds: ['52'],
      policies: [policy('4', [specified(0)]), policy('5', [specified(null)])],
      segments: [
        segment('01T00:00:00', '08T00:00:00', ['4', '5']),
        segment('08T00:00:00', null, ['4'], ['5']),
      ],
      plannedSegments: [segment('16T12:00:01', '30T00:00:00', ['4'], ['5'])],
    },
    {
      perspective: 'BILLION',
      platformCode: 'PDD',
      goodsIds: ['51'],
      policies: [policy('4', [common(fixed)])],
      segments: [segment('01T00:00:00', null, ['4'])],
      plannedSegments: [segment('16T12:00:01', '30T00:00:00', ['4'])],
    },
  ],
}

// 京东整组原单有三件商品。仅可可棕在中间时段换单，另外两件在接口中共用一条轨道。
export function retailGroupHistory(cardType = 'COMMON') {
  const brown = { goodsId: '61', colorName: '可可棕' }
  const others = [
    { goodsId: '62', colorName: '初雪白' },
    { goodsId: '63', colorName: '奇遇喵' },
  ]
  const groupPolicy = (products) =>
    policy('23', [{ ...common(fixed), products, wholeConfigurationGoodsCount: 3 }], {
      policyThrough: at('20T23:59:59'),
    })
  return {
    asOf: history.asOf,
    configurationGoodsCount: 3,
    configurationGoods: [brown, ...others].map((goods) => ({
      ...goods,
      goodsName: goods.colorName + '手机',
    })),
    tracks: [
      {
        perspective: 'RETAIL',
        platformCode: 'JD',
        goodsIds: ['61'],
        policies: [
          groupPolicy([brown]),
          policy(
            '24',
            [
              {
                ...common(ratio),
                cardType,
                products: [brown],
                quantity: cardType === 'SPECIFIED' ? 0 : null,
              },
            ],
            {
              policyFrom: at('15T00:00:00'),
              policyThrough: at('17T23:59:59'),
            },
          ),
        ],
        segments: [
          segment('01T00:00:00', '15T00:00:00', ['23']),
          segment('15T00:00:00', null, ['24'], ['23']),
        ],
        plannedSegments: [
          segment('16T12:00:01', '18T00:00:00', ['24'], ['23']),
          segment('18T00:00:00', '21T00:00:00', ['23']),
        ],
      },
      {
        perspective: 'RETAIL',
        platformCode: 'JD',
        goodsIds: others.map(({ goodsId }) => goodsId),
        policies: [groupPolicy(others)],
        segments: [segment('01T00:00:00', null, ['23'])],
        plannedSegments: [segment('16T12:00:01', '21T00:00:00', ['23'])],
      },
    ],
  }
}

// 百亿逐商品给出名单，可可棕先单用新单再叠加，另外两件始终用原单。
export function billionGroupHistory(cardType = 'COMMON') {
  const sample = retailGroupHistory(cardType)
  for (const track of sample.tracks) {
    track.perspective = 'BILLION'
    track.platformCode = 'PDD'
  }
  sample.tracks[0].plannedSegments = [
    segment('16T12:00:01', '17T00:00:00', ['24'], ['23']),
    segment('17T00:00:00', '18T00:00:00', ['23', '24']),
    segment('18T00:00:00', '21T00:00:00', ['23']),
  ]
  return sample
}

// 两张整组政策申报同一配置。指定单加入后，破风和极夜黑有不同的逐单选择。
export function goodsDecisionHistory(withSpecified = true) {
  const startAt = '2026-12-06T00:00:00+08:00'
  const through = '2026-12-12T00:00:00+08:00'
  const endAt = '2026-12-12T00:00:01+08:00'
  const approvedAt = '2026-12-02T10:00:00+08:00'
  const goods = [
    { goodsId: '178', colorName: '破风' },
    { goodsId: '185', colorName: '极夜黑' },
  ]
  const tracks = goods.map((product, index) => {
    const specifiedHere = withSpecified && index === 0
    const group = { ...common(ratio), products: [product], wholeConfigurationGoodsCount: 2 }
    const terms = {
      approvedAt,
      policyFrom: startAt,
      policyThrough: through,
      verifyType: 'SALES',
      sceneTypes: ['NATIONAL_SUB', 'LOCAL_SUB'],
    }
    const policies = [
      policy(
        '6',
        [{ ...group, subsidy: { ...ratio, ratio: '10.00', maxSubsidyAmount: '1000.00' } }],
        { ...terms, estimated: true },
      ),
      policy(
        '4',
        [
          {
            ...group,
            subsidy: {
              ...ratio,
              ratio: '10.00',
              priceBase: 'LOCAL_ACTUAL',
              maxSubsidyAmount: '200.00',
            },
          },
        ],
        {
          ...terms,
          policyThrough: '2026-12-14T00:00:00+08:00',
          sceneTypes: [...terms.sceneTypes, 'SELF_SUB'],
        },
      ),
    ]
    if (specifiedHere) {
      policies.push(
        policy(
          '7',
          [
            {
              cardType: 'SPECIFIED',
              products: [product],
              subsidy: { ...ratio, ratio: '20.00', maxSubsidyAmount: '1000.00' },
              quantity: 20,
            },
          ],
          terms,
        ),
      )
    }
    return {
      perspective: 'RETAIL',
      platformCode: 'JD',
      goodsIds: [product.goodsId],
      policies,
      segments: [],
      plannedSegments: [
        {
          startAt,
          endAt,
          adoptedAuditLogIds: specifiedHere ? ['106'] : ['106', '104'],
          excludedAuditLogIds: specifiedHere ? ['107', '104'] : [],
        },
        {
          startAt: endAt,
          endAt: '2026-12-14T00:00:01+08:00',
          adoptedAuditLogIds: ['104'],
          excludedAuditLogIds: [],
        },
      ],
    }
  })
  return {
    asOf: '2026-12-03T10:00:00+08:00',
    configurationGoodsCount: 2,
    configurationGoods: goods.map((item) => ({ ...item, goodsName: item.colorName + '手机' })),
    tracks,
  }
}

export function specifiedGoodsDecisionHistory() {
  const sample = goodsDecisionHistory()
  const original = sample.tracks[0].policies.find((plan) => plan.policyCode === 'ZC-000007')
  for (const [index, track] of sample.tracks.entries()) {
    const policy = structuredClone(original)
    if (index === 1) {
      policy.selections[0] = {
        cardType: 'SPECIFIED',
        products: [{ goodsId: '185', colorName: '极夜黑' }],
        subsidy: { subsidyMode: 'FIXED', fixedAmount: '30.00' },
        quantity: 5,
      }
    }
    track.policies = [policy]
    const period = track.plannedSegments[0]
    track.plannedSegments = [
      {
        ...period,
        adoptedAuditLogIds: index ? ['107'] : [],
        excludedAuditLogIds: index ? [] : ['107'],
      },
    ]
  }
  return sample
}

// 指定破风的单在 10 日零点截止，另外两单分别在 12 日和 14 日零点截止。
export function splitPeriodHistory() {
  const sample = goodsDecisionHistory()
  const wind = sample.tracks[0]
  const specified = wind.policies.find((plan) => plan.policyCode === 'ZC-000007')
  specified.effectiveThrough = specified.policyThrough = '2026-12-10T00:00:00+08:00'
  const [first, last] = wind.plannedSegments
  const change = '2026-12-10T00:00:01+08:00'
  wind.plannedSegments = [
    { ...first, endAt: change },
    { ...first, startAt: change, adoptedAuditLogIds: ['106', '104'], excludedAuditLogIds: [] },
    last,
  ]
  return sample
}
