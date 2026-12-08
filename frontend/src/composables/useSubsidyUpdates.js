import { onMounted, onScopeDispose } from 'vue'
import { SUBSIDY_UPDATE_KEY } from '../api/subsidy-timeline'

// 收到其他标签页的变动信号后，沿本页原有的权限和查询条件重读。
export function useSubsidyUpdates(refresh) {
  function onStorage(event) {
    if (event.key === SUBSIDY_UPDATE_KEY && event.newValue) {
      void refresh()
    }
  }
  onMounted(() => window.addEventListener('storage', onStorage))
  onScopeDispose(() => window.removeEventListener('storage', onStorage))
}
