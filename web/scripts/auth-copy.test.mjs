/**
 * 登录 / 注册页文案的静态回归测试（E.21-A1）。
 *
 * 运行：node scripts/auth-copy.test.mjs（任意工作目录均可）
 *
 * 背景：E.20-N 实测注册 / 登录均返回 201，但两个页面的卡片头部仍写着
 * 「当前环境尚未部署数据库…会得到 503（服务不可用）」—— 与真实行为不符，
 * 会误导用户以为功能尚未上线。本测试锁住三件事：
 *
 *   1. 过时断言（"尚未部署…" / "503（服务不可用）"）不再出现在任何页面；
 *   2. 必要的"服务不可用"运行期提示仍然保留（不能把失败提示一起删掉）；
 *   3. 表单校验、请求入口、API 契约关键词未被顺手改动。
 *
 * 只读文件、不启动浏览器、不引入依赖；退出码 0 = 全部通过，1 = 有失败。
 */
import assert from 'node:assert/strict'
import fs from 'node:fs'
import path from 'node:path'
import { fileURLToPath } from 'node:url'

const scriptDir = path.dirname(fileURLToPath(import.meta.url))
const webRoot = path.resolve(scriptDir, '..')
const srcRoot = path.join(webRoot, 'src')

const LOGIN = path.join(srcRoot, 'views', 'LoginView.vue')
const REGISTER = path.join(srcRoot, 'views', 'RegisterView.vue')

const loginSource = fs.readFileSync(LOGIN, 'utf8')
const registerSource = fs.readFileSync(REGISTER, 'utf8')

const results = []

function check(name, fn) {
  try {
    fn()
    results.push({ name, ok: true })
    console.log(`[PASS] ${name}`)
  } catch (error) {
    results.push({ name, ok: false, error })
    console.log(`[FAIL] ${name}\n       ${String(error.message).split('\n')[0]}`)
  }
}

/** 递归收集 src 下所有源文件文本（用于全站残留扫描）。 */
function collectSources(dir) {
  const files = []
  for (const entry of fs.readdirSync(dir, { withFileTypes: true })) {
    const full = path.join(dir, entry.name)
    if (entry.isDirectory()) {
      files.push(...collectSources(full))
    } else if (/\.(vue|ts|js|mjs)$/.test(entry.name)) {
      files.push(full)
    }
  }
  return files
}

// ---------------------------------------------------------------- 1. 过时文案必须消失
check('LoginView 不再声称"尚未部署数据库 / 登录会得到 503"', () => {
  assert.ok(!loginSource.includes('尚未部署'), '仍存在"尚未部署"字样')
  assert.ok(!loginSource.includes('503（服务不可用）'), '仍存在"503（服务不可用）"字样')
})

check('RegisterView 不再声称"尚未部署数据库 / 注册会得到 503"', () => {
  assert.ok(!registerSource.includes('尚未部署'), '仍存在"尚未部署"字样')
  assert.ok(!registerSource.includes('503（服务不可用）'), '仍存在"503（服务不可用）"字样')
})

check('src 全量源码中不再出现"尚未部署数据库"', () => {
  const offenders = collectSources(srcRoot)
    .filter((file) => fs.readFileSync(file, 'utf8').includes('尚未部署数据库'))
    .map((file) => path.relative(webRoot, file))
  assert.deepEqual(offenders, [], `残留文件：${offenders.join(', ')}`)
})

// ---------------------------------------------------------------- 2. 替换后的文案存在且不过度承诺
check('两页头部提示替换为"服务就绪 / 暂不可用时单独提示"的表述', () => {
  assert.ok(
    loginSource.includes('登录需要后端认证服务就绪'),
    'LoginView 缺少新的头部提示'
  )
  assert.ok(
    registerSource.includes('注册需要后端数据库服务就绪'),
    'RegisterView 缺少新的头部提示'
  )
  for (const source of [loginSource, registerSource]) {
    assert.ok(!source.includes('始终可用'), '不得承诺服务始终可用')
    assert.ok(!source.includes('永久可用'), '不得承诺服务永久可用')
    assert.ok(!source.includes('不会失败'), '不得承诺请求不会失败')
  }
})

check('头部提示的展示结构（login-note / register-note）保留', () => {
  assert.ok(loginSource.includes('class="login-note"'), 'LoginView 丢失 login-note 容器')
  assert.ok(registerSource.includes('class="register-note"'), 'RegisterView 丢失 register-note 容器')
})

// ---------------------------------------------------------------- 3. 必要提示与流程未被误删
check('登录页保留 503 / 401 运行期提示与真实登录入口', () => {
  assert.ok(loginSource.includes('认证服务暂时不可用'), '503 提示被误删')
  assert.ok(loginSource.includes('邮箱或密码错误'), '401 提示被误删')
  assert.ok(loginSource.includes('await auth.signIn('), '登录调用被改动')
  assert.ok(loginSource.includes('classifyFailure('), '错误分类逻辑被改动')
})

check('注册页保留 503 / 40902 / 校验提示与真实注册入口', () => {
  assert.ok(registerSource.includes('服务暂时不可用，请稍后重试'), '503 提示被误删')
  assert.ok(registerSource.includes('该邮箱已被注册'), '40902 提示被误删')
  assert.ok(registerSource.includes('密码长度必须在 12~128 字符之间'), '密码校验被改动')
  assert.ok(registerSource.includes('await register('), '注册调用被改动')
})

// E.21-A2：真实 503 路径的补充说明不得臆测成因（"未配置密钥 / 数据库未部署"），
// 只陈述"当前暂不可用、与输入无关、稍后重试"，与主提示语义一致。
check('登录页 503 补充说明不再臆测成因，且语义与主提示一致', () => {
  assert.ok(!loginSource.includes('未配置密钥'), '仍含"未配置密钥"成因判断')
  assert.ok(!loginSource.includes('数据库未部署'), '仍含"数据库未部署"成因判断')
  assert.ok(!loginSource.includes('这通常意味着'), '仍保留"通常意味着"式原因推断')
  assert.ok(
    loginSource.includes('认证服务当前暂不可用，与你的输入无关；请稍后重试。'),
    '503 补充说明文案不符预期'
  )
  // 主提示（错误分类里赋值的文案）不得被本阶段改动
  assert.ok(
    loginSource.includes('认证服务暂时不可用，请稍后重试（这不是密码错误）'),
    '503 主提示被改动'
  )
})

// E.21-A3：注册页真实 503 路径的补充说明同样不得臆测成因（"后端数据库未部署"），
// 只陈述"当前暂不可用、与输入无关、稍后重试"，与主提示语义一致。
check('注册页 503 补充说明不再臆测成因，且语义与主提示一致', () => {
  assert.ok(!registerSource.includes('数据库未部署'), '仍含"数据库未部署"成因判断')
  assert.ok(!registerSource.includes('这通常意味着'), '仍保留"通常意味着"式原因推断')
  assert.ok(
    registerSource.includes('注册服务当前暂不可用，与你的输入无关；请稍后重试。'),
    '503 补充说明文案不符预期'
  )
  // 主提示（错误分类里赋值的文案）不得被本阶段改动
  assert.ok(
    registerSource.includes("errorMessage.value = '服务暂时不可用，请稍后重试'"),
    '503 主提示被改动'
  )
})

check('API 契约常量未被改动（/auth/sessions、/users）', () => {
  const authApi = fs.readFileSync(path.join(srcRoot, 'api', 'auth.ts'), 'utf8')
  assert.ok(authApi.includes("url: '/auth/sessions'"), '登录端点被改动')
  assert.ok(authApi.includes("url: '/users'"), '注册端点被改动')
  // E.22-A：轮换改用 fetch(keepalive) 以便页面卸载时仍能拿到新 cookie，
  // 端点路径本身不变，因此这里断言「路径」而不是 axios 的 url 属性写法。
  assert.ok(
    authApi.includes('/auth/sessions/rotations'),
    '轮换端点被改动'
  )
})

const failed = results.filter((r) => !r.ok)
console.log(`\nSUMMARY total=${results.length} pass=${results.length - failed.length} fail=${failed.length}`)
if (failed.length > 0) {
  for (const f of failed) {
    console.error(`\n--- ${f.name} ---\n${f.error?.stack ?? f.error}`)
  }
  process.exitCode = 1
} else {
  process.exitCode = 0
}
