<script setup lang="ts">
import { computed, onBeforeUnmount, onMounted, ref, watch } from 'vue'
import { useRoute, useRouter } from 'vue-router'
import { ElMessage } from 'element-plus'

import AppIcon from './components/AppIcon.vue'
import { useAppStore } from './stores/app'
import { useAuthStore } from './stores/auth'

/**
 * 应用外壳。
 *
 * 布局：品牌侧栏 + 吸顶顶栏 + 内容区。
 * - 登录 / 注册（meta.public）不套外壳，使用全屏分栏布局；
 * - 窄屏（< 768px）侧栏以抽屉方式展开，带遮罩，路由切换后自动收起；
 * - 侧栏选中态由 activeMenu 统一归一，详情页仍高亮所属工作区。
 */
const route = useRoute()
const router = useRouter()
const appStore = useAppStore()
const authStore = useAuthStore()

const NAV_ITEMS = [
  { path: '/', label: '工作台', icon: 'dashboard' },
  { path: '/jobs', label: '职位管理', icon: 'jobs' },
  { path: '/resumes', label: '简历管理', icon: 'resume' },
  { path: '/claims', label: '事实库', icon: 'claims' },
  { path: '/matches', label: '职位匹配', icon: 'matches' },
  { path: '/materials', label: '求职材料', icon: 'materials' },
  { path: '/applications', label: '申请跟踪', icon: 'applications' },
  { path: '/reviews', label: '人工复核', icon: 'reviews' },
  { path: '/profile', label: '个人资料', icon: 'profile' },
  { path: '/settings', label: '设置', icon: 'settings' }
] as const

const isNarrow = ref(false)
let mediaQuery: MediaQueryList | null = null

/** 公开页（登录 / 注册）不显示侧栏与顶栏。 */
const isPublicPage = computed(() => route.meta.public === true)

const activeMenu = computed(() => {
  const path = route.path
  if (path === '/dashboard') return '/'
  if (path.startsWith('/jobs')) return '/jobs'
  if (path.startsWith('/resumes')) return '/resumes'
  if (path.startsWith('/claims')) return '/claims'
  if (path.startsWith('/matches')) return '/matches'
  if (path === '/materials') return '/materials'
  if (path.startsWith('/applications')) return '/applications'
  if (path.startsWith('/reviews')) return '/reviews'
  if (path.startsWith('/profile')) return '/profile'
  if (path.startsWith('/settings')) return '/settings'
  return path
})

const pageTitle = computed(() =>
  typeof route.meta.title === 'string' ? route.meta.title : 'JobPilot AI'
)

const asideVisible = computed(() => !isNarrow.value || !appStore.sidebarCollapsed)

const showBackdrop = computed(() => isNarrow.value && !appStore.sidebarCollapsed)

const userInitial = computed(() => {
  const name = authStore.user?.displayName || authStore.user?.email || 'J'
  return name.trim().charAt(0).toUpperCase()
})

const userName = computed(() => authStore.user?.displayName || authStore.user?.email || '')

const loggingOut = ref(false)

async function handleLogout(): Promise<void> {
  if (loggingOut.value) return
  loggingOut.value = true
  try {
    await authStore.signOut()
  } catch {
    // 服务不可用时也清除本地显示状态，避免界面停在"已登录"
    authStore.clearSession()
    ElMessage.warning('退出登录请求未成功，已清除本地会话显示')
  } finally {
    loggingOut.value = false
    await router.push({ name: 'login' })
  }
}

function syncNarrow(event: MediaQueryList | MediaQueryListEvent): void {
  isNarrow.value = event.matches
  if (event.matches) {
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
  <!-- 登录 / 注册：全屏独立布局 -->
  <router-view v-if="isPublicPage" />

  <!-- 应用外壳 -->
  <el-container v-else class="app-shell">
    <el-header class="app-header" height="64px">
      <div class="app-header-left">
        <el-button
          class="app-nav-toggle"
          text
          :aria-label="asideVisible ? '收起导航' : '展开导航'"
          @click="appStore.toggleSidebar()"
        >
          <AppIcon name="menu" :size="20" />
        </el-button>
        <div class="app-header-title">
          <span class="app-header-kicker">JobPilot AI</span>
          <span class="app-header-page">{{ pageTitle }}</span>
        </div>
      </div>

      <div class="app-header-right">
        <el-tag size="small" effect="plain" class="app-workflow-tag">
          人工操作 · 不自动投递
        </el-tag>
        <span v-if="appStore.lastRequestId" class="app-request-id">
          请求 ID：{{ appStore.lastRequestId }}
        </span>

        <div v-if="authStore.authenticated" class="app-user">
          <span class="app-avatar">{{ userInitial }}</span>
          <span class="app-user-name">{{ userName }}</span>
          <el-button
            text
            class="app-logout"
            :loading="loggingOut"
            aria-label="退出登录"
            @click="handleLogout"
          >
            <AppIcon name="logout" :size="18" />
          </el-button>
        </div>
        <el-button v-else type="primary" size="small" @click="router.push('/login')">
          登录
        </el-button>
      </div>
    </el-header>

    <div v-if="showBackdrop" class="app-backdrop" @click="appStore.setSidebarCollapsed(true)" />

    <el-container class="app-body">
      <el-aside v-if="asideVisible" class="app-aside" width="232px">
        <div class="app-brand">
          <div class="app-brand-mark">J</div>
          <div class="app-brand-text">
            <span class="app-brand-name">JobPilot AI</span>
            <span class="app-brand-sub">求职证据链工作台</span>
          </div>
        </div>

        <el-menu :default-active="activeMenu" router class="app-menu">
          <el-menu-item v-for="item in NAV_ITEMS" :key="item.path" :index="item.path">
            <span class="app-menu-icon"><AppIcon :name="item.icon" :size="18" /></span>
            <span>{{ item.label }}</span>
          </el-menu-item>
        </el-menu>

        <div class="app-aside-foot">
          <span class="app-foot-icon"><AppIcon name="shield" :size="16" /></span>
          <div>
            <p class="app-foot-title">人工确认后才会继续</p>
            <p class="app-foot-desc">不登录招聘平台，不自动投递</p>
          </div>
        </div>
      </el-aside>

      <el-main class="app-main">
        <div class="app-main-inner">
          <router-view />
        </div>
      </el-main>
    </el-container>
  </el-container>
</template>

<style scoped>
.app-shell {
  min-height: 100vh;
  background: var(--jp-canvas);
}

/* ---------- 顶栏 ---------- */
.app-header {
  position: sticky;
  top: 0;
  z-index: 1200;
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 16px;
  padding: 0 28px;
  background: rgba(255, 253, 249, 0.9);
  backdrop-filter: blur(12px);
  border-bottom: 1px solid var(--jp-border);
}

.app-header-left,
.app-header-right {
  display: flex;
  align-items: center;
  gap: 14px;
  min-width: 0;
}

.app-header-title {
  display: flex;
  flex-direction: column;
  line-height: 1.2;
  min-width: 0;
}

.app-header-kicker {
  font-size: 11px;
  font-weight: 600;
  letter-spacing: 0.08em;
  text-transform: uppercase;
  color: var(--jp-primary);
}

.app-header-page {
  display: block;
  margin: 2px 0 0;
  font-size: 16px;
  font-weight: 600;
  color: var(--jp-text);
  white-space: nowrap;
  overflow: hidden;
  text-overflow: ellipsis;
}

.app-nav-toggle {
  display: none;
  padding: 6px;
}

.app-request-id {
  font-size: 12px;
  color: var(--jp-text-muted);
  max-width: 280px;
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
}

.app-user {
  display: flex;
  align-items: center;
  gap: 8px;
  padding-left: 14px;
  border-left: 1px solid var(--jp-border);
}

.app-avatar {
  display: inline-flex;
  align-items: center;
  justify-content: center;
  width: 32px;
  height: 32px;
  border-radius: 50%;
  background: linear-gradient(135deg, #14b8a6, #0f766e);
  color: #ffffff;
  font-size: 14px;
  font-weight: 600;
}

.app-user-name {
  max-width: 140px;
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
  font-size: 13px;
  font-weight: 500;
  color: var(--jp-text);
}

.app-logout {
  color: var(--jp-text-muted);
}

.app-logout:hover {
  color: var(--jp-primary);
}

/* ---------- 侧栏 ---------- */
.app-body {
  align-items: stretch;
  min-height: calc(100vh - 64px);
}

.app-aside {
  position: sticky;
  top: 64px;
  display: flex;
  flex-direction: column;
  height: calc(100vh - 64px);
  padding: 18px 14px;
  overflow-y: auto;
  background: linear-gradient(180deg, #0a1f1c 0%, #0d2a26 58%, #0f3d37 100%);
  border-right: none;
}

.app-brand {
  display: flex;
  align-items: center;
  gap: 12px;
  padding: 4px 8px 18px;
  border-bottom: 1px solid rgba(255, 255, 255, 0.08);
}

.app-brand-mark {
  display: inline-flex;
  align-items: center;
  justify-content: center;
  width: 38px;
  height: 38px;
  border-radius: 12px;
  background: linear-gradient(135deg, #2dd4bf, #0f766e);
  color: #ffffff;
  font-size: 18px;
  font-weight: 700;
  box-shadow: 0 8px 18px rgba(15, 118, 110, 0.42);
}

.app-brand-text {
  display: flex;
  flex-direction: column;
  line-height: 1.25;
  min-width: 0;
}

.app-brand-name {
  font-size: 15px;
  font-weight: 700;
  color: #ffffff;
  letter-spacing: 0.01em;
}

.app-brand-sub {
  font-size: 11px;
  color: rgba(255, 255, 255, 0.45);
}

.app-menu {
  flex: 1;
  margin-top: 14px;
  border-right: none;
  background: transparent;
  --el-menu-bg-color: transparent;
  --el-menu-text-color: rgba(240, 238, 230, 0.72);
  --el-menu-hover-bg-color: rgba(255, 255, 255, 0.07);
  --el-menu-active-color: #ffffff;
  --el-menu-item-height: 44px;
}

.app-menu :deep(.el-menu-item) {
  margin: 3px 0;
  border-radius: 10px;
  font-size: 13.5px;
  transition: background-color 0.16s ease, color 0.16s ease;
}

.app-menu :deep(.el-menu-item.is-active) {
  background: linear-gradient(90deg, rgba(20, 184, 166, 0.88), rgba(15, 118, 110, 0.72));
  color: #ffffff;
  box-shadow: 0 8px 18px rgba(15, 118, 110, 0.3);
}

.app-menu-icon {
  display: inline-flex;
  margin-right: 10px;
  opacity: 0.9;
}

.app-aside-foot {
  display: flex;
  align-items: flex-start;
  gap: 10px;
  margin-top: 16px;
  padding: 12px;
  border-radius: 12px;
  background: rgba(255, 255, 255, 0.05);
  border: 1px solid rgba(255, 255, 255, 0.08);
}

.app-foot-icon {
  display: inline-flex;
  color: #5eead4;
  margin-top: 1px;
}

.app-foot-title {
  margin: 0;
  font-size: 11.5px;
  font-weight: 600;
  color: rgba(255, 255, 255, 0.82);
}

.app-foot-desc {
  margin: 2px 0 0;
  font-size: 11px;
  line-height: 1.5;
  color: rgba(255, 255, 255, 0.42);
}

/* ---------- 内容区 ---------- */
.app-main {
  padding: 28px 32px 52px;
  min-width: 0;
  background: transparent;
}

.app-main-inner {
  width: 100%;
  max-width: 1200px;
  margin: 0 auto;
}

.app-backdrop {
  position: fixed;
  inset: 64px 0 0 0;
  z-index: 1500;
  background: rgba(10, 31, 28, 0.42);
  backdrop-filter: blur(2px);
}

/* ---------- 窄屏 ---------- */
@media (max-width: 768px) {
  .app-header {
    padding: 0 14px;
  }

  .app-header-kicker {
    display: none;
  }

  .app-header-page {
    margin: 0;
    font-size: 15px;
  }

  .app-nav-toggle {
    display: inline-flex;
  }

  .app-request-id,
  .app-workflow-tag,
  .app-user-name {
    display: none;
  }

  .app-user {
    padding-left: 10px;
  }

  .app-aside {
    position: fixed;
    top: 64px;
    left: 0;
    bottom: 0;
    z-index: 2000;
    height: auto;
    width: 258px;
    box-shadow: 0 24px 60px rgba(10, 31, 28, 0.38);
  }

  .app-main {
    padding: 18px 14px 40px;
  }

  .app-main-inner {
    max-width: 100%;
  }
}
</style>
