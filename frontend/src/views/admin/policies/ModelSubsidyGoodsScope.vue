<script setup>
import { computed } from 'vue'

const props = defineProps({
  goods: { type: Array, required: true },
  platform: { type: String, required: true },
  quantity: { type: [String, Number], default: null },
})

const names = computed(
  () => props.goods.map((item) => item.color || '名称未填写').join('、') || '名称未填写',
)
</script>

<template>
  <p class="model-subsidy-specified">
    <span class="specified-name">
      指定商品
      <strong>{{ names }}</strong>
    </span>
    <span aria-hidden="true" class="specified-divider">·</span>
    <span class="specified-quantity">
      {{ platform }}申报数量 {{ quantity == null ? '未填写' : quantity + ' 台' }}
    </span>
  </p>
</template>

<style scoped>
.model-subsidy-specified {
  display: flex;
  align-items: baseline;
  gap: 5px;
  margin: 0;
  color: #455e78;
  font-size: 12px;
  line-height: 1.6;
}
.specified-name {
  min-width: 0;
  overflow-wrap: anywhere;
}
.specified-divider {
  color: #8493a7;
}
.specified-quantity {
  white-space: nowrap;
}
</style>
