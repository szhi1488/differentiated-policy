import { computed, watch } from 'vue'
import { readApplicantCatalogOptions } from '../api/catalog'
import { useLatestQuery } from './useLatestQuery'

// 同一申请按层级及全部上级条件复用成功的目录响应。商品分页始终单独实时读取。
function useOptionLevel(field, parents, needed, cache) {
  const filters = computed(() => ({
    level: field.toUpperCase(),
    ...Object.fromEntries(Object.entries(parents).map(([name, id]) => [name, id.value])),
  }))
  const query = useLatestQuery()

  function load() {
    const params = filters.value
    const key = JSON.stringify(params)
    return query.run(async (signal) => {
      if (cache.has(key)) {
        return cache.get(key)
      }
      const response = await readApplicantCatalogOptions(params, signal)
      const items = response[field]
      if (!signal.aborted) {
        cache.set(key, items)
      }
      return items
    })
  }

  function open() {
    if (query.data.value === null && !query.loading.value) {
      return load()
    }
  }

  watch(
    [filters, needed],
    ([params, want], [previous]) => {
      if (params !== previous) {
        query.clear()
      }
      if (want) {
        void open()
      }
    },
    { immediate: true },
  )

  return { ...query, open, load, retry: () => (query.error.value || query.loading.value) && load() }
}

export function usePolicyGoodsOptions({ brandId, seriesId, spuId, config, lockedScope, cache }) {
  const needsConfigNames = () => !spuId.value && config.value.length > 0
  const brands = useOptionLevel('brands', {}, () => !lockedScope, cache)
  const series = useOptionLevel(
    'series',
    { brandId },
    () => !lockedScope && !!(brandId.value || seriesId.value),
    cache,
  )
  const models = useOptionLevel(
    'models',
    { brandId, seriesId },
    () => !!(seriesId.value || spuId.value) || needsConfigNames(),
    cache,
  )
  const configurations = useOptionLevel(
    'configurations',
    { brandId, seriesId, spuId },
    () => !!(spuId.value || config.value.length),
    cache,
  )
  const levels = { brands, series, models, configurations }
  const queries = Object.values(levels)

  function openOptions(field, visible) {
    if (visible) {
      levels[field].open()
      if (field === 'configurations' && !spuId.value) {
        models.open()
      }
    }
  }

  function refreshAfterCatalogChange() {
    cache.clear()
    return Promise.all(
      queries
        .filter(({ data, loading }) => data.value !== null || loading.value)
        .map((query) => query.load()),
    )
  }

  return {
    brands: computed(() =>
      lockedScope
        ? [{ id: lockedScope.brandId, name: lockedScope.brand }]
        : (brands.data.value ?? []),
    ),
    series: computed(() =>
      lockedScope
        ? [{ id: lockedScope.seriesId, brandId: lockedScope.brandId, name: lockedScope.series }]
        : (series.data.value ?? []),
    ),
    models: models.data,
    configurations: configurations.data,
    loading: computed(() => ({
      brands: brands.loading.value,
      series: series.loading.value,
      models: models.loading.value,
      configurations: configurations.loading.value || (!spuId.value && models.loading.value),
    })),
    error: computed(() => queries.find(({ error }) => error.value)?.error.value.message ?? ''),
    openOptions,
    refreshAfterCatalogChange,
    loadOptions: () => Promise.all(queries.map((query) => query.retry())),
  }
}
