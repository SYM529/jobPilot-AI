/**
 * check-routes.mjs 的退出码与诊断信息测试（E.20-B）。
 *
 * 运行：node scripts/check-routes.test.mjs（任意工作目录均可）
 *
 * 设计原则：
 *   - **每个用例都断言真实进程退出码**（child_process.spawnSync 的 status），
 *     不靠 grep 日志文本冒充通过；
 *   - 负向用例在临时目录里搭最小 fixture（复制被测脚本 + 构造/缺失目标文件），
 *     不污染仓库；
 *   - 用例结束清理临时目录。
 *
 * 退出码契约（与被测脚本一致）：
 *   0 = 检查通过；1 = 检查不通过；2 = 无法完成检查（文件缺失/读取异常/结构无法识别）。
 */
import assert from 'node:assert/strict'
import { spawnSync } from 'node:child_process'
import fs from 'node:fs'
import os from 'node:os'
import path from 'node:path'
import { fileURLToPath } from 'node:url'

const scriptDir = path.dirname(fileURLToPath(import.meta.url))
const webRoot = path.resolve(scriptDir, '..')
const repoRoot = path.resolve(webRoot, '..')
const scriptPath = path.join(scriptDir, 'check-routes.mjs')

const results = []
let tempSeq = 0
const tempDirs = []

function run(cwd) {
  const result = spawnSync(process.execPath, [scriptPath], { cwd, encoding: 'utf8' })
  assert.notEqual(result.status, null, `进程未正常结束（signal=${result.signal}）`)
  return {
    code: result.status,
    out: result.stdout ?? '',
    err: result.stderr ?? ''
  }
}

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

/** 建一个临时 fixture：复制被测脚本到 <dir>/scripts/，按需写入 src 内容。 */
function fixture(name, files) {
  const dir = fs.mkdtempSync(path.join(os.tmpdir(), `e20b-${name}-${process.pid}-${tempSeq++}-`))
  tempDirs.push(dir)
  fs.mkdirSync(path.join(dir, 'scripts'), { recursive: true })
  fs.copyFileSync(scriptPath, path.join(dir, 'scripts', 'check-routes.mjs'))
  for (const [relative, content] of Object.entries(files)) {
    const target = path.join(dir, relative)
    if (content === null) {
      fs.mkdirSync(target, { recursive: true })
      continue
    }
    fs.mkdirSync(path.dirname(target), { recursive: true })
    fs.writeFileSync(target, content, 'utf8')
  }
  return dir
}

function runFixture(dir) {
  const result = spawnSync(process.execPath, [path.join(dir, 'scripts', 'check-routes.mjs')], {
    cwd: dir,
    encoding: 'utf8'
  })
  assert.notEqual(result.status, null, 'fixture 进程未正常结束')
  return { code: result.status, out: result.stdout ?? '', err: result.stderr ?? '' }
}

// ---------------------------------------------------------------------------
// 正向：三个工作目录都必须 exit 0（E.20-B 的核心修复点）
// ---------------------------------------------------------------------------

check('A 从 web/ 执行：exit 0 且输出 PASS', () => {
  const r = run(webRoot)
  assert.equal(r.code, 0, `期望退出码 0，实际 ${r.code}\n${r.err}`)
  assert.match(r.out, /PASS: 路由静态检查通过/)
})

check('B 从仓库根执行：不再 ENOENT，exit 0', () => {
  const r = run(repoRoot)
  assert.equal(r.code, 0, `期望退出码 0，实际 ${r.code}\n${r.err}`)
  assert.match(r.out, /PASS: 路由静态检查通过/)
  assert.doesNotMatch(r.err, /ENOENT/, '不应再出现 ENOENT')
})

check('C 从系统临时目录执行：路径由脚本自身推导，exit 0', () => {
  const r = run(os.tmpdir())
  assert.equal(r.code, 0, `期望退出码 0，实际 ${r.code}\n${r.err}`)
  assert.match(r.out, /PASS: 路由静态检查通过/)
})

// ---------------------------------------------------------------------------
// 负向：无法完成检查 → exit 2
// ---------------------------------------------------------------------------

check('D 目标文件缺失（无 src/）：exit 2 且指出缺失路径', () => {
  const dir = fixture('missing-src', {})
  const r = runFixture(dir)
  assert.equal(r.code, 2, `期望退出码 2，实际 ${r.code}`)
  assert.match(r.err, /ERROR:/)
  assert.match(r.err, /src[\\/]router[\\/]index\.ts/, '错误信息应指出缺失的具体文件')
  assert.doesNotMatch(r.out, /PASS/, '失败时不得输出 PASS')
})

check('E 输入结构无法识别（router 缺 const routes）：exit 2', () => {
  const dir = fixture('invalid-router', {
    'src/router/index.ts': 'export const router = createRouter({})\n',
    'src/App.vue': "const NAV_ITEMS = [{ path: '/' }] as const\n",
    'src/views': null
  })
  const r = runFixture(dir)
  assert.equal(r.code, 2, `期望退出码 2，实际 ${r.code}`)
  assert.match(r.err, /结构无法识别/)
  assert.doesNotMatch(r.out, /PASS/)
})

check('F 视图目录缺失（有 router/App 但无 src/views）：exit 2', () => {
  const dir = fixture('missing-views', {
    'src/router/index.ts': [
      'const routes = [',
      "  { path: '/', name: 'home' },",
      "  { path: '/:pathMatch(.*)*', name: 'notfound' }",
      ']',
      'const router = createRouter({ routes })'
    ].join('\n'),
    'src/App.vue': "const NAV_ITEMS = [{ path: '/' }] as const\n"
  })
  const r = runFixture(dir)
  assert.equal(r.code, 2, `期望退出码 2，实际 ${r.code}`)
  assert.match(r.err, /视图目录/)
  assert.doesNotMatch(r.out, /PASS/)
})

// ---------------------------------------------------------------------------
// 负向：检查执行完成但存在不通过项 → exit 1（与"环境坏了"区分开）
// ---------------------------------------------------------------------------

check('G 缺少必需导航入口：exit 1（不是 0，也不是 2）', () => {
  // 说明：这里刻意不用"导航断链"作为失败场景。既有 matchesRoute 会把 catch-all
  // `/:pathMatch(.*)*` 归一为 `/[^/]+.*`，任何路径都能命中，因此"断链"分支实际上
  // 永远不触发（E.20-B 发现，属既有规则盲区，按任务约束不改判定标准）。
  // 这里改用确实可触发的判定：NAV_ITEMS 里缺少 /materials。
  const dir = fixture('missing-nav', {
    'src/router/index.ts': [
      'const routes = [',
      "  { path: '/', name: 'home' },",
      "  { path: '/jobs', name: 'jobs' },",
      "  { path: '/resumes', name: 'resumes' },",
      "  { path: '/claims', name: 'claims' },",
      "  { path: '/matches', name: 'matches' },",
      "  { path: '/materials', name: 'materials' },",
      "  { path: '/applications', name: 'applications' },",
      "  { path: '/:pathMatch(.*)*', name: 'notfound' }",
      ']',
      'const router = createRouter({ routes })'
    ].join('\n'),
    'src/App.vue': [
      'const NAV_ITEMS = [',
      "  { path: '/' },",
      "  { path: '/jobs' },",
      "  { path: '/resumes' },",
      "  { path: '/claims' },",
      "  { path: '/matches' },",
      "  { path: '/applications' }",
      '] as const'
    ].join('\n'),
    'src/views': null
  })
  const r = runFixture(dir)
  assert.equal(r.code, 1, `期望退出码 1，实际 ${r.code}`)
  assert.match(r.err, /缺少 Materials 导航入口/)
  assert.doesNotMatch(r.out, /PASS/, '检查不通过时不得输出 PASS')
})

check('H catch-all 不在最后：exit 1', () => {
  const dir = fixture('catchall-order', {
    'src/router/index.ts': [
      'const routes = [',
      "  { path: '/:pathMatch(.*)*', name: 'notfound' },",
      "  { path: '/', name: 'home' },",
      "  { path: '/jobs', name: 'jobs' },",
      "  { path: '/resumes', name: 'resumes' },",
      "  { path: '/claims', name: 'claims' },",
      "  { path: '/matches', name: 'matches' },",
      "  { path: '/materials', name: 'materials' },",
      "  { path: '/applications', name: 'applications' }",
      ']',
      'const router = createRouter({ routes })'
    ].join('\n'),
    'src/App.vue': [
      'const NAV_ITEMS = [',
      "  { path: '/' }, { path: '/jobs' }, { path: '/resumes' }, { path: '/claims' },",
      "  { path: '/matches' }, { path: '/materials' }, { path: '/applications' }",
      '] as const'
    ].join('\n'),
    'src/views': null
  })
  const r = runFixture(dir)
  assert.equal(r.code, 1, `期望退出码 1，实际 ${r.code}`)
  assert.match(r.err, /catch-all 路由不在最后/)
})

// ---------------------------------------------------------------------------
// 汇总
// ---------------------------------------------------------------------------

for (const dir of tempDirs) {
  try {
    fs.rmSync(dir, { recursive: true, force: true })
  } catch {
    // 清理失败不影响判定（临时目录由系统回收）
  }
}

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
