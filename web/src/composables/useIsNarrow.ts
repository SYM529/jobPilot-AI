import { onBeforeUnmount, onMounted, ref, type Ref } from 'vue'

/** 与 App 外壳一致的窄屏断点（≤768px）。 */
const NARROW_QUERY = '(max-width: 768px)'

/**
 * 响应式窄屏判定（供 el-descriptions 等按屏宽减少列数，避免手机端标签被挤成竖排）。
 *
 * <p>非浏览器环境（如 jsdom 单测没有 matchMedia）安全回退为 false（按桌面端渲染）。
 */
export function useIsNarrow(): Ref<boolean> {
  const isNarrow = ref(false)
  let query: MediaQueryList | null = null
  const sync = (event: MediaQueryListEvent): void => {
    isNarrow.value = event.matches
  }

  onMounted(() => {
    if (typeof window.matchMedia !== 'function') return
    query = window.matchMedia(NARROW_QUERY)
    isNarrow.value = query.matches
    query.addEventListener('change', sync)
  })

  onBeforeUnmount(() => {
    query?.removeEventListener('change', sync)
  })

  return isNarrow
}
