<script setup>
import { computed } from 'vue'
import AppIcon from '../../components/AppIcon.vue'
import { useFeishuQrLogin } from '../../composables/useFeishuQrLogin'

const props = defineProps({
  client: Boolean,
  status: { type: String, required: true },
  message: { type: String, default: '' },
})
const emit = defineEmits(['authorize', 'retry-logout'])

const { host, status: qrStatus, message: qrMessage, requesting, show, reset } = useFeishuQrLogin()
const sessionBusy = computed(() => ['loading', 'redirecting', 'signing-out'].includes(props.status))
const busy = computed(() => sessionBusy.value || qrStatus.value === 'redirecting')
const qrAction = computed(() => (qrStatus.value === 'idle' ? '显示飞书二维码' : '刷新二维码'))

function authorize() {
  reset()
  emit('authorize')
}
</script>

<template>
  <main class="login-shell">
    <header class="login-header">
      <AppIcon name="workspace-brand" :size="23" />
      <strong>电商运营平台</strong>
    </header>

    <div class="login-layout">
      <section class="login-card" aria-labelledby="login-title">
        <div class="login-icon"><AppIcon name="shield" :size="27" /></div>
        <h1 id="login-title">差异化政策管理</h1>
        <p class="login-description">
          {{ client ? '使用当前飞书账号进入工作台' : '使用企业飞书账号登录工作台' }}
        </p>

        <div class="login-actions">
          <p
            v-if="message && qrStatus === 'idle'"
            class="login-status"
            :class="{ 'login-status--error': status === 'error' || status === 'logout-error' }"
            role="status"
          >
            {{ message }}
          </p>

          <el-button v-if="status === 'logout-error'" type="primary" @click="emit('retry-logout')">
            重试退出
          </el-button>
          <template v-else-if="!client && !sessionBusy">
            <div v-if="qrStatus !== 'idle'" class="login-qr">
              <div
                v-show="qrStatus === 'loading' || qrStatus === 'waiting'"
                id="feishu-qr-container"
                ref="host"
                class="login-qr-frame"
              ></div>
              <p class="login-status" role="status">{{ qrMessage }}</p>
            </div>
            <el-button
              type="primary"
              :loading="qrStatus === 'loading'"
              :disabled="busy"
              @click="show"
            >
              {{ qrAction }}
            </el-button>
            <el-button :disabled="busy || requesting" @click="authorize">
              飞书网页授权登录
            </el-button>
          </template>
          <el-button v-else type="primary" :loading="busy" @click="authorize">
            {{ busy ? '请稍候' : '重新验证飞书身份' }}
          </el-button>
        </div>

        <p class="login-help">登录遇到问题？请联系应用管理员</p>
      </section>
    </div>
  </main>
</template>

<style scoped>
.login-shell {
  min-height: 100vh;
  min-height: 100dvh;
  display: grid;
  grid-template-rows: auto 1fr;
  background: var(--erp-subtle);
}
.login-header {
  display: flex;
  align-items: center;
  gap: 10px;
  height: 54px;
  padding-inline: clamp(16px, 4vw, 56px);
  color: #fff;
  background: #172b43;
}
.login-header strong {
  font-size: 15px;
}
.login-layout {
  display: grid;
  place-items: center;
  padding: 24px 12px;
}
.login-card {
  width: min(420px, 100%);
  padding: 32px;
  border: 1px solid var(--erp-border);
  border-radius: var(--erp-panel-radius);
  background: white;
  text-align: center;
}
.login-icon {
  display: grid;
  place-items: center;
  width: 44px;
  height: 44px;
  margin: 0 auto 16px;
  border-radius: 6px;
  background: #edf2fa;
  color: var(--erp-primary);
}
.login-card h1 {
  color: #142745;
  font-size: 24px;
  line-height: 1.35;
}
.login-description {
  margin-top: 10px;
  color: #52647f;
  font-size: 14px;
}
.login-actions {
  display: grid;
  gap: 12px;
  margin: 28px 0 0;
}
.login-actions .el-button {
  width: 100%;
  min-height: 40px;
  margin: 0;
  border-radius: 4px;
  font-size: 14px;
  font-weight: 600;
}
.login-actions .el-button--primary {
  --el-button-bg-color: var(--erp-primary);
  --el-button-border-color: var(--erp-primary);
  --el-button-hover-bg-color: #1b56cd;
  --el-button-hover-border-color: #1b56cd;
}
.login-status {
  padding: 10px 12px;
  border-radius: 8px;
  background: #f2f6ff;
  color: #425c80;
  line-height: 1.6;
  overflow-wrap: anywhere;
}
.login-status--error {
  background: #fff2ee;
  color: #9b3c27;
}
.login-qr-frame {
  display: grid;
  justify-content: center;
}
.login-qr-frame :deep(iframe) {
  display: block;
  border: 0;
}
.login-help {
  margin-top: 24px;
  color: #586c87;
  font-size: 12px;
  line-height: 1.6;
}
@media (max-width: 480px) {
  .login-card {
    padding: 24px 12px;
  }
}
</style>
