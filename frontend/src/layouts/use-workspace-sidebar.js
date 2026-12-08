import { computed, onScopeDispose, ref, watch } from 'vue'

/** 桌面收起状态与手机临时菜单分开维护，切换尺寸时关闭遮罩。 */
export function useWorkspaceSidebar(breakpoint) {
  const media = window.matchMedia(`(max-width: ${breakpoint}px)`)
  const narrow = ref(media.matches)
  const collapsed = ref(false)
  const menuOpen = ref(false)
  const sidebar = ref(null)
  watch(
    menuOpen,
    (open, _, onCleanup) => {
      if (open) {
        const closeOnEscape = (event) => {
          if (event.key === 'Escape' && !event.defaultPrevented) {
            menuOpen.value = false
          }
        }
        window.addEventListener('keydown', closeOnEscape)
        onCleanup(() => window.removeEventListener('keydown', closeOnEscape))
      }
      const frame = requestAnimationFrame(() => {
        if (!narrow.value || menuOpen.value !== open || !sidebar.value?.isConnected) {
          return
        }
        if (!open) {
          document.querySelector(`[aria-controls="${sidebar.value.id}"]`)?.focus()
          return
        }
        const active = sidebar.value.querySelector('.workspace-nav-item.is-active')
        const target =
          active && active.checkVisibility?.() !== false
            ? active
            : sidebar.value.querySelector('.workspace-nav-group')
        target?.focus({ preventScroll: true })
      })
      onCleanup(() => cancelAnimationFrame(frame))
    },
    { flush: 'post' },
  )
  function resize(event) {
    narrow.value = event.matches
    menuOpen.value = false
  }
  media.addEventListener('change', resize)
  onScopeDispose(() => media.removeEventListener('change', resize))
  const expanded = computed(() => (narrow.value ? menuOpen.value : !collapsed.value))
  function toggle() {
    if (narrow.value) {
      menuOpen.value = !menuOpen.value
    } else {
      collapsed.value = !collapsed.value
    }
  }
  return { collapsed, menuOpen, expanded, sidebar, toggle }
}
