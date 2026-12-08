<script setup>
import {
  PLATFORM_LABELS,
  CHANNEL_LABELS,
  VERIFY_LABELS,
  SCENE_LABELS,
  SCENE_CODES,
} from '../../../constants/policy'
const props = defineProps({
  form: { type: Object, required: true },
  platforms: { type: Array, required: true },
  assigned: Array,
  platformError: Error,
  removedPlatforms: { type: Array, required: true },
  readOnly: Boolean,
})
const emit = defineEmits([
  'update-field',
  'switch-channel',
  'toggle-platform',
  'select-all',
  'retry-platforms',
])

function updateScenes(options) {
  // 仅在勾选控件中用 false 表示「无」，表单和草稿始终只保存实际场景编码。
  const choseNone = options.includes(false) && props.form.scenes?.length !== 0
  emit('update-field', 'scenes', choseNone ? [] : options.filter((code) => code !== false))
}
</script>
<template>
  <section class="form-section" aria-labelledby="basic-title">
    <h2 id="basic-title">
      <span></span>
      一、基础信息
    </h2>
    <div class="basic-grid" :class="{ 'billion-grid': form.channel === 'BILLION' }">
      <el-form-item label="渠道" required>
        <el-select
          :model-value="form.channel"
          aria-label="渠道"
          @update:model-value="$emit('switch-channel', $event)"
        >
          <el-option
            v-for="(label, code) in CHANNEL_LABELS"
            :key="code"
            :label="label"
            :value="code"
          />
        </el-select>
      </el-form-item>
      <el-form-item label="平台" class="platforms-field" required>
        <span v-if="readOnly">
          {{ form.platforms.map((code) => PLATFORM_LABELS[code]).join('、') || '未填写' }}
        </span>
        <div v-else class="platform-options" role="group" aria-label="平台">
          <el-check-tag
            v-for="[code, name] in platforms"
            :key="code"
            :checked="form.platforms.includes(code)"
            @change="$emit('toggle-platform', code)"
          >
            {{ name }}
          </el-check-tag>
          <el-button v-if="platforms.length" link type="primary" @click="$emit('select-all')">
            全部选择
          </el-button>
          <template v-if="platformError">
            <span>{{ platformError.message }}</span>
          </template>
          <span v-else-if="!assigned">正在读取提报平台…</span>
          <span v-else-if="removedPlatforms.length">
            部分平台的提报资格已变化，当前输入已保留。可移除下列平台，或在恢复资格后重新读取。
          </span>
          <span v-else-if="!assigned.length">
            当前没有可提报的平台，请联系管理员核对分工或替班安排。
          </span>
          <span v-else-if="!platforms.length">本渠道暂无可提报的平台，请切换渠道。</span>
          <el-button
            v-if="platformError || (assigned && (!assigned.length || removedPlatforms.length))"
            link
            type="primary"
            @click="$emit('retry-platforms')"
          >
            重新读取提报平台
          </el-button>
          <el-button
            v-for="code in removedPlatforms"
            :key="code"
            type="warning"
            plain
            size="small"
            @click="$emit('toggle-platform', code)"
          >
            移除{{ PLATFORM_LABELS[code] }}
          </el-button>
        </div>
      </el-form-item>
      <template v-if="form.channel === 'RETAIL'">
        <el-form-item label="核销类型" required>
          <el-radio-group
            :model-value="form.verifyType"
            @update:model-value="$emit('update-field', 'verifyType', $event)"
            aria-label="核销类型"
          >
            <el-radio v-for="(label, code) in VERIFY_LABELS" :key="code" :value="code">
              {{ label }}
            </el-radio>
          </el-radio-group>
        </el-form-item>
        <el-form-item label="涉及场景" required>
          <div class="policy-scene-options" role="group" aria-label="涉及场景">
            <el-checkbox
              :model-value="form.scenes?.length === SCENE_CODES.length"
              :indeterminate="form.scenes?.length > 0 && form.scenes.length < SCENE_CODES.length"
              @change="$emit('update-field', 'scenes', $event ? [...SCENE_CODES] : [])"
            >
              全部
            </el-checkbox>
            <el-checkbox-group
              :model-value="form.scenes?.length === 0 ? [false] : (form.scenes ?? [])"
              aria-label="具体场景"
              @update:model-value="updateScenes"
            >
              <el-checkbox v-for="(label, code) in SCENE_LABELS" :key="code" :value="code">
                {{ label }}
              </el-checkbox>
              <el-checkbox :value="false">无</el-checkbox>
            </el-checkbox-group>
          </div>
        </el-form-item>
        <el-form-item label="是否为预估政策" required>
          <el-radio-group
            :model-value="form.estimated"
            @update:model-value="$emit('update-field', 'estimated', $event)"
            aria-label="是否为预估政策"
          >
            <el-radio :value="true">是</el-radio>
            <el-radio :value="false">否</el-radio>
          </el-radio-group>
        </el-form-item>
        <el-form-item label="是否为内容场" required>
          <el-radio-group
            :model-value="form.contentScene"
            @update:model-value="$emit('update-field', 'contentScene', $event)"
            aria-label="是否为内容场"
          >
            <el-radio :value="true">是</el-radio>
            <el-radio :value="false">否</el-radio>
          </el-radio-group>
        </el-form-item>
      </template>
    </div>
  </section>
</template>
