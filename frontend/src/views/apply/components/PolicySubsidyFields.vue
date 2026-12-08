<script setup>
import { PRICE_BASES } from '../../../constants/policy'

defineProps({
  subsidy: { type: Object, required: true },
  position: { type: Number, required: true },
  platformNames: { type: Array, required: true },
})
defineEmits(['update-subsidy', 'remove-subsidy'])

const subsidyFields = {
  FIXED: [['fixedAmount', '补贴金额', '元']],
  RATIO: [
    ['ratio', '补贴比例', '%'],
    ['maxAmount', '每台补贴上限', '元'],
  ],
}
</script>

<template>
  <div class="policy-subsidy">
    <div class="policy-subsidy-meta">
      <strong>方案 {{ position }}</strong>
      <div class="policy-subsidy-platforms" aria-label="方案适用平台">
        <el-tag v-for="name in platformNames" :key="name" size="small" effect="light">
          {{ name }}
        </el-tag>
        <span v-if="!platformNames.length">未分配平台</span>
      </div>
      <el-button
        v-if="position > 1"
        link
        type="danger"
        :aria-label="`删除方案 ${position}`"
        @click="$emit('remove-subsidy')"
      >
        删除
      </el-button>
    </div>
    <div
      class="policy-subsidy-fields"
      :class="{ 'policy-subsidy-fields--ratio': subsidy.mode === 'RATIO' }"
    >
      <el-form-item label="补贴方式" required>
        <el-select
          :model-value="subsidy.mode"
          :aria-label="`方案 ${position} 补贴方式`"
          @update:model-value="$emit('update-subsidy', 'mode', $event)"
        >
          <el-option value="FIXED" label="固定补贴金额" />
          <el-option value="RATIO" label="补贴比例" />
        </el-select>
      </el-form-item>
      <el-form-item
        v-for="[field, label, unit] in subsidyFields[subsidy.mode]"
        :key="field"
        :label="label"
        required
      >
        <el-input
          :model-value="subsidy[field]"
          :aria-label="`方案 ${position} ${label}`"
          inputmode="decimal"
          placeholder="0.00"
          @update:model-value="$emit('update-subsidy', field, $event)"
        >
          <template #append>{{ unit }}</template>
        </el-input>
      </el-form-item>
      <el-form-item v-if="subsidy.mode === 'RATIO'" label="计算基数" required>
        <el-select
          :model-value="subsidy.priceBase"
          :aria-label="`方案 ${position} 计算基数`"
          placeholder="请选择"
          @update:model-value="$emit('update-subsidy', 'priceBase', $event)"
        >
          <el-option
            v-for="[code, label] in PRICE_BASES"
            :key="code"
            :value="code"
            :label="label"
          />
        </el-select>
      </el-form-item>
    </div>
  </div>
</template>
