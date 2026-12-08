import { catalogConfigLabel } from '../../../utils/catalog-dictionary'
import { policyConfigurationKey } from '../../../utils/policy-form'

export function snapshotProduct(target, goodsById) {
  const item = goodsById.get(target.goodsId)
  return {
    id: target.goodsId,
    configurationKey: policyConfigurationKey(target),
    model: item?.modelName || item?.goodsName || `商品 ${target.goodsId}`,
    config: catalogConfigLabel(
      [target.ram, target.rom].map((size) => size.replace(/GB$/, '')).join('+'),
    ),
    color: item?.colorName || '—',
  }
}

// 按提交时的机型 ID、运行内存和存储容量归组，保留每件商品的编号及原顺序。
export function groupSnapshotProducts(products) {
  const groups = new Map()
  for (const product of products) {
    const { configurationKey, model, config } = product
    if (!groups.has(configurationKey)) {
      groups.set(configurationKey, { key: configurationKey, model, config, products: [] })
    }
    groups.get(configurationKey).products.push(product)
  }
  return [...groups.values()]
}
