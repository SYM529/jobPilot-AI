<script setup lang="ts">
import { computed, onBeforeUnmount, onMounted, ref, watch } from 'vue'
import { useRoute } from 'vue-router'

import { useAppStore } from './stores/app'

/**
 * 应用外壳（E.2-A2）。
 *
 * 布局：顶部导航 + 侧边导航 + 主内容。
 * 响应式：窄屏（< 768px）默认隐藏侧栏，由顶栏按钮以抽屉方式展开；
 * 是否展开由 store 的 `sidebarCollapsed` 统一控制，避免两处状态打架。
 */
const route = useRoute()
const appStore = useAppStore()

/**
 * 全局导航（E.2-A2；E.17 产品整合）。
 *
 * 顺序对齐求职工作流：工作台 → 职位 → 简历 → 事实 → 匹配 → 材料 → 申请跟踪；
 * 个人资料与设置是辅助入口，放在工作流之后，不打断主流程。
 */
const NAV_ITEMS = [
  { path: '/', label: '工作台' },
  { path: '/jobs', label: '职位管理' },
  { path: '/resumes', label: '简历管理' },
  { path: '/claims', label: '事实库' },
  { path: '/matches', label: '职位匹配' },
  { path: '/materials', label: '求职材料' },
  { path: '/applications', label: '申请跟踪' },
  { path: '/reviews', label: '人工复核' },
  { path: '/profile', label: '个人资料' },
  { path: '/settings', label: '设置' }
] as const

const isNarrow = ref(false)
let mediaQuery: MediaQueryList | null = null

/**
 * 侧栏选中态（E.17）：按工作区前缀归一，详情页（/jobs/5、/resumes/2、
 * /applications/3）仍高亮其所属工作区，不用精确 path 导致"进入详情后菜单全灭"。
 * /materials 是 /applications 的别名但入口语义不同（材料准备 vs 投递跟踪），
 * 按实际 path 分别高亮，不混为一谈。
 */
const activeMenu = computed(() => {
  const path = route.path
  if (path === '/dashboard') return '/'
  if (path.startsWith('/jobs')) return '/jobs'
  if (path.startsWith('/resumes')) return '/resumes'
  if (path.startsWith('/claims')) return '/claims'
  if (path.startsWith('/matches')) return '/matches'
  if (path === '/materials') return '/materials'
  if (path.startsWith('/applications')) return '/applications'
  if (path.startsWith('/profile')) return '/profile'
  if (path.startsWith('/settings')) return '/settings'
  return path
})
const asideVisible = computed(() => !isNarrow.value || !appStore.sidebarCollapsed)

function syncNarrow(event: MediaQueryList | MediaQueryListEvent): void {
  isNarrow.value = event.matches
  if (event.matches) {
    // 进入窄屏时默认收起，避免遮挡内容
    appStore.setSidebarCollapsed(true)
  }
}

onMounted(() => {
  mediaQuery = window.matchMedia('(max-width: 768px)')
  syncNarrow(mediaQuery)
  mediaQuery.addEventListener('change', syncNarrow)
})

onBeforeUnmount(() => {
  mediaQuery?.removeEventListener('change', syncNarrow)
})

// 路由切换后，窄屏下自动收起侧栏
watch(
  () => route.fullPath,
  () => {
    if (isNarrow.value) {
      appStore.setSidebarCollapsed(true)
    }
  }
)
</script>

<template>
  <el-container class="app-shell">
    <el-header class="app-header" height="56px">
      <div class="app-header-left">
        <el-button
          class="app-nav-toggle"
          text
          :aria-label="asideVisible ? '收起导航' : '展开导航'"
          @click="appStore.toggleSidebar()"
        >
          <span class="app-nav-toggle-icon">☰</span>
        </el-button>
        <span class="app-brand">JobPilot AI</span>
      </div>
      <div class="app-header-right">
        <el-tag size="small" type="info" effect="plain" class="app-workflow-tag">
          人工操作 · 不自动投递
        </el-tag>
        <span class="app-request-id" v-if="appStore.lastRequestId">
          请求 ID：{{ appStore.lastRequestId }}
        </span>
      </div>
    </el-header>

    <el-container class="app-body">
      <el-aside v-if="asideVisible" class="app-aside" width="200px">
        <el-menu :default-active="activeMenu" router class="app-menu">
          <el-menu-item v-for="item in NAV_ITEMS" :key="item.path" :index="item.path">
            {{ item.label }}
          </el-menu-item>
        </el-menu>
      </el-aside>

      <el-main class="app-main">
        <router-view />
      </el-main>
    </el-container>
  </el-container>
</template>

<style scoped>
.app-shell {
  min-height: 100vh;
}

.app-header {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 12px;
  border-bottom: 1px solid var(--el-border-color);
  background-color: var(--el-bg-color);
}

.app-header-left,
.app-header-right {
  display: flex;
  align-items: center;
  gap: 12px;
  min-width: 0;
}

.app-brand {
  font-size: 18px;
  font-weight: 600;
  white-space: nowrap;
}

.app-nav-toggle-icon {
  font-size: 18px;
  line-height: 1;
}

.app-request-id {
  font-size: 12px;
  color: var(--el-text-color-secondary);
  max-width: 320px;
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
}

.app-body {
  align-items: stretch;
}

.app-aside {
  border-right: 1px solid var(--el-border-color);
  background-color: var(--el-bg-color);
}

.app-menu {
  border-right: none;
}

.app-main {
  padding: 20px;
  min-width: 0;
}

@media (max-width: 768px) {
  .app-aside {
    position: fixed;
    top: 56px;
    left: 0;
    bottom: 0;
    z-index: 2000;
    box-shadow: var(--el-box-shadow-light);
  }

  .app-main {
    padding: 16px 12px;
  }

  .app-request-id {
    display: none;
  }

  .app-workflow-tag {
    display: none;
  }
}
</style>
