import { createRouter, createWebHistory } from 'vue-router'
import type { RouteRecordRaw } from 'vue-router'
import { ElMessage } from 'element-plus'

import { useAuthStore } from '../stores/auth'

/**
 * 路由表（E.2-A2；E.2-C3 增加登录页与路由守卫）。
 *
 * 约定：
 * - 全部使用懒加载，避免首屏打进无关页面；
 * - 业务页面当前均为**占位页**，不渲染虚构数据；
 * - 末尾 catch-all 必须放在最后，否则会吞掉其它路由。
 */
const routes: RouteRecordRaw[] = [
  {
    path: '/',
    // E.11：工作台同时提供 /dashboard（产品文档口径），与 / 指向同一页面
    alias: '/dashboard',
    name: 'home',
    component: () => import('../views/HomeView.vue'),
    meta: { title: '工作台' }
  },
  {
    path: '/login',
    name: 'login',
    component: () => import('../views/LoginView.vue'),
    meta: { title: '登录', public: true }
  },
  {
    path: '/register',
    name: 'register',
    component: () => import('../views/RegisterView.vue'),
    meta: { title: '注册', public: true }
  },
  {
    path: '/profile',
    name: 'profile',
    component: () => import('../views/ProfileView.vue'),
    meta: { title: '个人资料', requiresAuth: true }
  },
  {
    path: '/resumes',
    name: 'resumes',
    component: () => import('../views/ResumesView.vue'),
    // E.3-A：简历是敏感数据，页面需要登录（真正的安全边界仍在后端守卫）
    meta: { title: '简历管理', requiresAuth: true }
  },
  {
    // E.12：简历详情（版本历史、版本证据、匹配入口）。与 /resumes 共用同一组件，
    // 避免出现两套互不一致的列表/版本实现。
    path: '/resumes/:resumeId',
    name: 'resume-detail',
    component: () => import('../views/ResumesView.vue'),
    meta: { title: '简历详情', requiresAuth: true }
  },
  {
    path: '/jobs',
    name: 'jobs',
    component: () => import('../views/JobsView.vue'),
    // E.3-B：职位数据属于用户私有数据，页面需要登录（真正边界仍在后端守卫）
    meta: { title: '职位管理', requiresAuth: true }
  },
  {
    // E.11 / E11-4、E11-5：职位详情（含最近匹配与"生成求职材料"入口）
    path: '/jobs/:jobId',
    name: 'job-detail',
    component: () => import('../views/JobDetailView.vue'),
    meta: { title: '职位详情', requiresAuth: true }
  },
  {
    path: '/matches',
    name: 'matches',
    component: () => import('../views/MatchesView.vue'),
    // E.4-A：匹配会读取简历与职位（均为私有数据），页面需要登录；真正边界仍在后端
    meta: { title: '简历匹配', requiresAuth: true }
  },
  {
    path: '/claims',
    name: 'claims',
    component: () => import('../views/ClaimsView.vue'),
    // E.4-D：事实库是敏感个人数据，页面需要登录；真正边界仍在后端守卫
    meta: { title: '事实库', requiresAuth: true }
  },
  {
    path: '/applications',
    // 申请与材料工作区：材料版本/审批状态与投递进展（用户自述）同一页面。
    // /materials 保留为别名，仅兼容旧链接/旧书签（侧边栏已合并为单一入口）；
    // 职位详情、匹配结果、申请列表三处入口都走 by-job 幂等链路（/applications/by-job/{jobId}）。
    alias: '/materials',
    name: 'applications',
    component: () => import('../views/ApplicationsView.vue'),
    // E.6-A：申请记录属于个人数据，页面需要登录；真正边界仍在后端守卫
    meta: { title: '申请与材料', requiresAuth: true }
  },
  {
    path: '/applications/:applicationId',
    name: 'application-detail',
    component: () => import('../views/ApplicationDetailView.vue'),
    meta: { title: '申请详情', requiresAuth: true }
  },
  {
    // E.20-H：人工复核任务列表（从事实影响面发起的任务在此汇总）
    path: '/reviews',
    name: 'reviews',
    component: () => import('../views/ReviewListView.vue'),
    meta: { title: '人工复核', requiresAuth: true }
  },
  {
    // E.20-H：复核任务详情（支持任务 ID 深链；taskId 无效时页面内报错，不静默跳列表）
    path: '/reviews/:taskId',
    name: 'review-detail',
    component: () => import('../views/ReviewDetailView.vue'),
    meta: { title: '复核详情', requiresAuth: true }
  },
  {
    path: '/settings',
    name: 'settings',
    component: () => import('../views/SettingsView.vue'),
    // BYOK 需要登录身份；加入 requiresAuth 让路由守卫恢复会话，
    // 避免已登录用户直接刷新设置页时内存态丢失、顶栏误显示「登录」。
    meta: { title: '设置', requiresAuth: true }
  },
  {
    path: '/:pathMatch(.*)*',
    name: 'not-found',
    component: () => import('../views/NotFoundView.vue'),
    meta: { title: '页面不存在' }
  }
]

const router = createRouter({
  history: createWebHistory(),
  routes
})

/**
 * 路由守卫（E.2-C3）。
 *
 * <p><b>安全边界声明</b>：前端守卫只是<b>用户体验</b>措施（把未登录用户引导到登录页），
 * <b>不是</b>安全边界——真正的安全边界在后端（受保护端点的拦截器 + `CurrentUserProvider`，
 * 未认证一律 401 / 认证未配置 503，绝不匿名放行）。任何"绕过前端守卫直接调 API"的请求
 * 都由后端拒绝，这与提示词 §四.3 的要求一致。
 *
 * <p>恢复会话使用 HttpOnly refresh cookie（A-3 轮换）。localStorage 仅保存 rotationKey
 * （服务端幂等提示，<b>不是凭据</b>，不能换取任何权限），不参与身份判定。
 */
router.beforeEach(async (to) => {
  if (!to.meta.requiresAuth) {
    return true
  }
  const auth = useAuthStore()
  if (auth.authenticated) {
    return true
  }
  // 尝试用 refresh cookie 恢复会话（内存 access token 在刷新页面后必然丢失）
  try {
    const restored = await auth.restoreSession()
    if (restored) {
      return true
    }
  } catch {
    // 恢复过程异常按未登录处理；绝不让异常冒泡导致导航中断
    // （表现就是点击菜单“没反应/打不开”）
  }
  return { name: 'login', query: { redirect: to.fullPath } }
})

router.afterEach((to) => {
  const title = typeof to.meta.title === 'string' ? to.meta.title : null
  document.title = title ? `${title} · JobPilot AI` : 'JobPilot AI'
})

/**
 * 懒加载 chunk 失效兜底（前端重新构建/发布后的常见问题）。
 *
 * <p>构建产物的 chunk 文件名带哈希；重建后旧文件被替换。仍停留在旧页面的用户
 * 点击其它路由时，浏览器会去取已不存在的旧 chunk，报
 * {@code Failed to fetch dynamically imported module}，表现为"只有当前页能点、
 * 其它菜单点不开"。确认是 chunk 加载失败时整页跳转一次，获取新的 index.html 与
 * chunk 清单；用 sessionStorage 在 60 秒内只自动恢复一次，避免异常情况下循环刷新。
 */
const CHUNK_RELOAD_KEY = 'jobpilot:chunk-reload-at'

router.onError((error, to) => {
  const message = error instanceof Error ? error.message : String(error)
  if (/dynamically imported module|Importing a module script failed/i.test(message)) {
    try {
      const last = Number(window.sessionStorage.getItem(CHUNK_RELOAD_KEY) ?? '0')
      if (Date.now() - last < 60_000) {
        return
      }
      window.sessionStorage.setItem(CHUNK_RELOAD_KEY, String(Date.now()))
    } catch {
      // sessionStorage 不可用时仍尝试恢复一次
    }
    window.location.assign(to.fullPath)
    return
  }
  // 其它导航错误可见化：不再表现为“点了没反应”
  ElMessage.error(`页面打开失败：${message || '未知错误'}`)
})

export default router
