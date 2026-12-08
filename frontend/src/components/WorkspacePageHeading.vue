<script setup>
import AppIcon from './AppIcon.vue'

defineProps({
  title: { type: String, required: true },
  icon: { type: String, default: 'document' },
  headingId: { type: String, default: undefined },
})
</script>

<template>
  <div class="workspace-page-heading">
    <span class="workspace-page-heading-icon"><AppIcon :name="icon" :size="19" /></span>
    <h1 :id="headingId">{{ title }}</h1>
  </div>
</template>

<style scoped>
.workspace-page-heading {
  display: flex;
  align-items: center;
  gap: 10px;
  min-width: 0;
}
.workspace-page-heading-icon {
  display: grid;
  place-items: center;
  flex: none;
  width: 32px;
  height: 32px;
  border-radius: 5px;
  color: #245fc7;
  background: #edf2fa;
}
.workspace-page-heading h1 {
  min-width: 0;
  overflow-wrap: anywhere;
}
</style>
