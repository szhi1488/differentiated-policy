import { computed, onScopeDispose, ref, shallowRef, watch } from 'vue'
import { readApplicantGoods } from '../api/catalog'
import { applicantGood } from '../utils/policy-draft'
import { catalogConfigLabel } from '../utils/catalog-dictionary'
import { policyConfigurationKey } from '../utils/policy-form'
import { useLatestQuery } from './useLatestQuery'
import { usePolicyGoodsOptions } from './usePolicyGoodsOptions'

const PAGE_SIZE = 20
const CONFIG_PAGE_SIZE = 100
const ALL_CONFIGS = 'ALL_CONFIGS'

export function usePolicyGoodsPicker(props) {
  const mode = ref('COMMON')
  const special = computed(() => mode.value === 'SPECIFIED')
  const initial = props.initialGoods.find((item) => item.brandId) ?? props.initialGoods[0]
  const brandId = ref(props.lockedScope?.brandId ?? initial?.brandId ?? '')
  const seriesId = ref(props.lockedScope?.seriesId ?? initial?.seriesId ?? '')
  const spuId = ref(initial?.spuId ?? '')
  const prefilledConfigs = new Set(props.existingGoods.map(policyConfigurationKey))
  const config = ref([...new Set(props.initialGoods.map(policyConfigurationKey))])
  const keyword = ref('')
  const search = ref('')
  const page = ref(1)
  const catalog = usePolicyGoodsOptions({
    brandId,
    seriesId,
    spuId,
    config,
    lockedScope: props.lockedScope,
    cache: props.optionsCache ?? new Map(),
  })
  const list = useLatestQuery()
  const total = ref(0)
  const rows = computed(() => list.data.value?.items ?? [])
  const filters = computed(() => ({ ...scope(), keyword: search.value }))
  const selectionError = ref('')
  const selecting = ref(false)
  const commonGoods = shallowRef(new Map())
  const specifiedGood = shallowRef(new Map())
  const selected = computed(() => (special.value ? specifiedGood.value : commonGoods.value))
  const removed = shallowRef(new Set())
  const added = computed(() => new Set(special.value ? props.specifiedIds : props.addedKeys))
  const isBlocked = (item) =>
    !special.value && props.blockedConfigurations.has(policyConfigurationKey(item))
  const models = computed(() => catalog.models.value ?? [])
  const modelNames = computed(() => new Map(models.value.map(({ id, name }) => [id, name])))
  const configs = computed(() =>
    (catalog.configurations.value ?? [])
      .filter((item) => spuId.value || modelNames.value.has(item.spuId))
      .map((item) => {
        const capacity = catalogConfigLabel(
          `${item.ram.replace(/GB$/, '')}+${item.rom.replace(/GB$/, '')}`,
        )
        const disabled = isBlocked(item)
        const label = spuId.value ? capacity : `${modelNames.value.get(item.spuId)} · ${capacity}`
        return {
          key: policyConfigurationKey(item),
          label: disabled ? `${label}（已在其他卡片）` : label,
          disabled,
        }
      }),
  )
  const configOptions = computed(() => [
    { key: ALL_CONFIGS, label: '全部配置', disabled: configs.value.every((item) => item.disabled) },
    ...configs.value,
  ])

  function scope() {
    return {
      brandId: brandId.value,
      seriesId: seriesId.value,
      spuId: spuId.value,
      configuration: config.value.includes(ALL_CONFIGS) ? [] : config.value,
    }
  }

  function selectedConfigKeys() {
    return new Set(
      config.value.includes(ALL_CONFIGS) ? configs.value.map(({ key }) => key) : config.value,
    )
  }

  // 指定模式的配置仅筛选列表，切回普通模式时恢复当前筛选范围内已选的整组。
  function changeMode(value) {
    if (props.editing || selecting.value || mode.value === value) {
      return
    }
    selectionError.value = ''
    mode.value = value
    if (!special.value) {
      reconcileConfig()
    }
    page.value = 1
  }
  let selectionRequest

  function loadPage() {
    return list.run(async (signal) => {
      const result = await readApplicantGoods(
        { ...filters.value, page: page.value, size: PAGE_SIZE },
        signal,
      )
      return { total: result.total, items: result.items.map(applicantGood) }
    })
  }

  function changeBrand(value) {
    if (props.lockedScope) {
      return
    }
    const currentSeries = catalog.series.value.find(({ id }) => id === seriesId.value)
    if (
      value &&
      ((brandId.value && value !== brandId.value) ||
        (currentSeries && currentSeries.brandId !== value))
    ) {
      seriesId.value = ''
      spuId.value = ''
    }
    brandId.value = value || ''
    reconcileConfig()
  }

  function changeSeries(value) {
    if (props.lockedScope) {
      return
    }
    const currentModel = models.value.find(({ id }) => id === spuId.value)
    if (value && currentModel && currentModel.seriesId !== value) {
      spuId.value = ''
    }
    seriesId.value = value || ''
    reconcileConfig()
  }

  function changeModel(value) {
    spuId.value = value || ''
    reconcileConfig()
  }

  function reconcileConfig() {
    if (special.value) {
      config.value = config.value.filter(
        (key) => key !== ALL_CONFIGS && (!spuId.value || key.startsWith(spuId.value + '/')),
      )
    } else {
      const chosen = [
        ...commonGoods.value.values(),
        ...props.existingGoods.filter((item) => !removed.value.has(item.id)),
      ]
      config.value = [
        ...new Set(
          chosen
            .filter(
              (item) =>
                (!brandId.value || item.brandId === brandId.value) &&
                (!seriesId.value || item.seriesId === seriesId.value) &&
                (!spuId.value || item.spuId === spuId.value),
            )
            .map(policyConfigurationKey),
        ),
      ]
    }
    page.value = 1
    if (selectionError.value) {
      void selectConfigurations()
    }
  }

  async function selectConfigurations() {
    if (special.value) {
      return
    }
    selectionRequest?.abort()
    selecting.value = false
    selectionError.value = ''
    const all = config.value.includes(ALL_CONFIGS)
    // 回填的配置用于定位已选商品。主动新增或重选配置时才自动勾选该配置的商品。
    const offered = selectedConfigKeys()
    const keys = new Set(
      [...offered].filter(
        (key) => !prefilledConfigs.has(key) && !props.blockedConfigurations.has(key),
      ),
    )
    if (!keys.size) {
      return
    }
    const filters = { ...scope(), configuration: all ? [] : [...keys] }
    const controller = new AbortController()
    selectionRequest = controller
    selecting.value = true
    const found = new Map()
    try {
      let expected
      for (let current = 1; ; current++) {
        const result = await readApplicantGoods(
          {
            ...filters,
            page: current,
            size: CONFIG_PAGE_SIZE,
          },
          controller.signal,
        )
        if (controller.signal.aborted) {
          return
        }
        expected ??= result.total
        if (expected !== result.total) {
          throw new Error('在售商品已更新，请重试勾选此配置。')
        }
        for (const item of result.items) {
          found.set(item.goodsId, applicantGood(item))
        }
        if (current * CONFIG_PAGE_SIZE >= expected) {
          break
        }
      }
      if (found.size !== expected) {
        throw new Error('在售商品已更新，请重试勾选此配置。')
      }
      const foundKeys = new Set([...found.values()].map(policyConfigurationKey))
      if (
        [...keys].some((key) => !foundKeys.has(key)) ||
        (all && [...foundKeys].some((key) => !offered.has(key)))
      ) {
        await catalog.refreshAfterCatalogChange()
        throw new Error('在售配置已变化，请核对选项后重新勾选。')
      }
      const next = new Map(commonGoods.value)
      const nextRemoved = new Set(removed.value)
      for (const item of props.existingGoods) {
        if (keys.has(policyConfigurationKey(item)) && !found.has(item.id)) {
          nextRemoved.add(item.id)
        }
      }
      for (const [id, item] of next) {
        if (keys.has(policyConfigurationKey(item)) && !found.has(id)) {
          next.delete(id)
        }
      }
      for (const [id, item] of found) {
        if (keys.has(policyConfigurationKey(item))) {
          if (added.value.has(id)) {
            nextRemoved.delete(id)
          } else {
            next.set(id, item)
          }
        }
      }
      const selectedScopes = new Set(
        [
          ...next.values(),
          ...props.existingGoods.filter((g) => !nextRemoved.has(g.id)),
          ...(props.lockedScope ? [props.lockedScope] : []),
        ].map((g) => [g.brandId, g.seriesId].join('/')),
      )
      if (selectedScopes.size > 1) {
        throw new Error('每张政策只能申报一个品牌下的一个系列，请缩小所选配置。')
      }
      commonGoods.value = next
      removed.value = nextRemoved
    } catch (error) {
      if (!controller.signal.aborted) {
        selectionError.value = error.message
      }
    } finally {
      if (selectionRequest === controller) {
        selecting.value = false
      }
    }
  }

  function reselectGroups() {
    for (const key of selectedConfigKeys()) {
      prefilledConfigs.delete(key)
    }
    return selectConfigurations()
  }

  function changeConfig(values) {
    const before = selectedConfigKeys()
    const wasAll = config.value.includes(ALL_CONFIGS)
    config.value =
      !wasAll && values.includes(ALL_CONFIGS)
        ? [ALL_CONFIGS]
        : values.filter((key) => key !== ALL_CONFIGS)
    page.value = 1
    if (!special.value) {
      const after = selectedConfigKeys()
      // 回填商品不在本次新增集合中，按完整卡片清理才能覆盖列表其他页。
      const nextRemoved = new Set(removed.value)
      for (const item of props.existingGoods) {
        const key = policyConfigurationKey(item)
        if (before.has(key) && !after.has(key)) {
          nextRemoved.add(item.id)
        }
      }
      removed.value = nextRemoved
      for (const key of prefilledConfigs) {
        if (before.has(key) && !after.has(key)) {
          prefilledConfigs.delete(key)
        }
      }
      commonGoods.value = new Map(
        [...commonGoods.value].filter(([, item]) => {
          const key = policyConfigurationKey(item)
          return !before.has(key) || after.has(key)
        }),
      )
      void selectConfigurations()
    }
  }

  function applySearch() {
    search.value = keyword.value.trim()
    page.value = 1
  }

  function toggle(item, checked) {
    if (special.value && checked && !added.value.has(item.id)) {
      if (
        props.lockedScope &&
        (item.brandId !== props.lockedScope.brandId || item.seriesId !== props.lockedScope.seriesId)
      ) {
        selectionError.value = '指定商品须与已选商品属于同一品牌、同一系列。'
        return
      }
      specifiedGood.value = new Map([[item.id, item]])
    }
  }

  watch(catalog.models, (items) => {
    if (items && spuId.value && !items.some(({ id }) => id === spuId.value)) {
      changeModel('')
    }
  })
  watch(catalog.configurations, (items) => {
    if (items && config.value.length && !config.value.includes(ALL_CONFIGS)) {
      const available = new Set(items.map(policyConfigurationKey))
      const valid = config.value.filter((key) => available.has(key))
      if (valid.length !== config.value.length) {
        config.value = valid
      }
    }
  })
  watch(filters, () => {
    total.value = 0
  })
  watch([filters, page], loadPage, { immediate: true })
  watch(list.data, (result) => {
    if (result) {
      total.value = result.total
      page.value = Math.min(page.value, Math.max(1, Math.ceil(result.total / PAGE_SIZE)))
    }
  })
  onScopeDispose(() => selectionRequest?.abort())

  return {
    mode,
    special,
    changeMode,
    brandId,
    seriesId,
    spuId,
    config,
    keyword,
    page,
    total,
    rows,
    brands: catalog.brands,
    series: catalog.series,
    models,
    configOptions,
    optionsLoading: catalog.loading,
    listBusy: list.loading,
    selecting,
    optionsError: catalog.error,
    listError: computed(() => list.error.value?.message ?? ''),
    selectionError,
    added,
    isBlocked,
    selected,
    removed,
    changeBrand,
    changeSeries,
    changeModel,
    changeConfig,
    toggle,
    applySearch,
    openOptions: catalog.openOptions,
    loadOptions: catalog.loadOptions,
    loadPage,
    selectConfigurations,
    reselectGroups,
    pageSize: PAGE_SIZE,
  }
}
