/**
 * Vitest 全局测试环境补丁（P2-5）。
 *
 * jsdom 未实现部分浏览器 API（Element Plus 的表格/表单组件会用到），
 * 这里提供最小无副作用桩；不改变任何业务行为。
 */

class ResizeObserverStub {
  observe(): void {
    // no-op
  }

  unobserve(): void {
    // no-op
  }

  disconnect(): void {
    // no-op
  }
}

if (!('ResizeObserver' in globalThis)) {
  ;(globalThis as unknown as { ResizeObserver: typeof ResizeObserverStub }).ResizeObserver =
    ResizeObserverStub
}

if (typeof window !== 'undefined' && typeof window.matchMedia !== 'function') {
  window.matchMedia = ((query: string) => ({
    matches: false,
    media: query,
    onchange: null,
    addListener: () => {
      // no-op
    },
    removeListener: () => {
      // no-op
    },
    addEventListener: () => {
      // no-op
    },
    removeEventListener: () => {
      // no-op
    },
    dispatchEvent: () => false
  })) as unknown as typeof window.matchMedia
}

// jsdom 未实现 scrollTo（部分 Element Plus 弹层/表格滚动调用）
if (typeof Element !== 'undefined' && typeof Element.prototype.scrollTo !== 'function') {
  Element.prototype.scrollTo = () => {
    // no-op
  }
}
