import { computed, readonly, ref } from 'vue'
import { ElMessage } from 'element-plus'
import 'element-plus/es/components/message/style/css'
import { getFeishuConfig, getLoginSession, logout as logoutApi } from '../api/feishu'
import { setUnauthorizedHandler } from '../api/request'
import { completeBrowserLogin, startBrowserLogin } from '../utils/feishu-browser-auth'
import { loginWithFeishu } from '../utils/feishu-auth'
import { isFeishuClient } from '../utils/feishu-sdk'

const logoutKey = 'policy.auth.signed-out'

function hasSavedLogout() {
  try {
    return window.localStorage.getItem(logoutKey) === '1'
  } catch {
    return false
  }
}

function rememberLogout(signedOut) {
  try {
    if (signedOut) {
      window.localStorage.setItem(logoutKey, '1')
    } else {
      window.localStorage.removeItem(logoutKey)
    }
  } catch {
    // 本地存储不可用时，本页仍按当前会话状态处理。
  }
}

/** 每个应用实例只有一个入口；测试可创建隔离实例，不在导入时请求。 */
export function createAuthSession() {
  const login = ref(null),
    status = ref('loading'),
    message = ref('正在通过飞书验证身份…')
  const revision = ref(0)
  let generation = 0,
    pending = null
  function setLogin(value, manualLogin = false) {
    if (
      login.value?.user?.id !== value?.user?.id ||
      login.value?.user?.tenantKey !== value?.user?.tenantKey ||
      JSON.stringify([...(login.value?.user?.permissions ?? [])].sort()) !==
        JSON.stringify([...(value?.user?.permissions ?? [])].sort()) ||
      JSON.stringify([...(login.value?.user?.roleCodes ?? [])].sort()) !==
        JSON.stringify([...(value?.user?.roleCodes ?? [])].sort())
    ) {
      revision.value++
    }
    login.value = value
    status.value = value ? 'ready' : 'browser'
    if (value && manualLogin) {
      rememberLogout(false)
    }
  }
  function clearSession(nextStatus, notice) {
    generation++
    pending = null
    setLogin(null)
    status.value = nextStatus
    message.value = notice
  }
  function invalidate() {
    clearSession('browser', '会话已失效，请重新登录。')
  }
  function showSignedOut() {
    clearSession('signed-out', '已退出登录。')
  }
  function syncLogout(event) {
    if (event.key === logoutKey && event.newValue === '1' && hasSavedLogout()) {
      showSignedOut()
    }
  }
  async function connect(startAuthorization = false, restoreTarget) {
    if (status.value === 'signing-out' || status.value === 'logout-error') {
      return
    }
    if (pending) {
      return pending
    }
    const wasSignedOut = status.value === 'signed-out'
    const current = ++generation
    if (!login.value) {
      status.value = 'loading'
      message.value = '正在通过飞书验证身份…'
    }
    const task = (async () => {
      try {
        const callback = await (login.value ? null : completeBrowserLogin(restoreTarget))
        const manualLogin = startAuthorization || Boolean(callback)
        // 其他标签页可能在请求期间退出。每次读取结果时都核对，仅主动登录可清除退出标记。
        const canContinue = () => {
          if (current !== generation) {
            return false
          }
          if (!manualLogin && (wasSignedOut || hasSavedLogout())) {
            showSignedOut()
            return false
          }
          return true
        }
        if (!canContinue()) {
          return
        }
        const restored = callback || (await getLoginSession())
        if (!canContinue()) {
          return
        }
        if (restored) {
          setLogin(restored, manualLogin)
          return
        }
        // 会话探测已确认过期，立即卸载旧工作台，再进入原有授权流程。
        setLogin(null)
        status.value = 'loading'
        const config = await getFeishuConfig()
        if (!canContinue()) {
          return
        }
        if (!config.sdkEnabled) {
          throw new Error('后端飞书应用凭证尚未配置，请完成本地配置后重启服务。')
        }
        if (!isFeishuClient()) {
          if (startAuthorization) {
            status.value = 'redirecting'
            message.value = '正在前往飞书授权页面…'
            await startBrowserLogin()
          } else {
            status.value = 'browser'
            message.value = ''
          }
          return
        }
        const result = await loginWithFeishu(config.appId)
        if (canContinue()) {
          setLogin(result, manualLogin)
        }
      } catch (error) {
        if (current !== generation) {
          return
        }
        if (login.value && error.status !== 403 && error.status !== 401) {
          // 返回前台遇到临时故障时保留正在编辑的表单；业务请求仍由服务端逐次授权。
          ElMessage.warning(error.message || '暂时无法核对账号角色，请稍后重试。')
          return
        }
        setLogin(null)
        status.value = 'error'
        message.value = error.message || '登录失败，请重试。'
      } finally {
        if (current === generation) {
          pending = null
        }
      }
    })()
    pending = task
    return task
  }
  async function logout() {
    if (status.value === 'signing-out') {
      return false
    }
    clearSession('signing-out', '正在退出登录…')
    const current = generation
    try {
      await logoutApi()
    } catch {
      if (current === generation) {
        clearSession('logout-error', '未能确认退出结果，请重试。')
      }
      return false
    }
    if (current !== generation) {
      return false
    }
    rememberLogout(true)
    showSignedOut()
    return true
  }
  return {
    login: readonly(login),
    user: computed(() => login.value?.user ?? null),
    status: readonly(status),
    message: readonly(message),
    revision: readonly(revision),
    setLogin,
    connect,
    invalidate,
    logout,
    syncLogout,
  }
}
export const authSession = createAuthSession()
setUnauthorizedHandler(() => {
  if (!['signing-out', 'logout-error', 'signed-out'].includes(authSession.status.value)) {
    authSession.invalidate()
  }
})
