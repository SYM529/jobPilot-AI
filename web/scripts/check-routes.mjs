/**
 * E.18 前端路由静态检查（不依赖新包，只用 Node 内置模块）。
 *
 * 运行：node scripts/check-routes.mjs
 *       —— 从任意工作目录执行都可以（E.20-B：根目录由脚本自身位置推导，不依赖 cwd）
 *
 * 检查：
 *   1. 路由 path / name 是否完整且唯一；
 *   2. App.vue 导航入口是否都能解析到真实路由（含 alias 与动态段）；
 *   3. 视图内 router.push('/literal') 是否存在断链；
 *   4. catch-all 是否位于路由表末尾；
 *   5. 七个主要工作区是否都有路由与导航入口。
 *
 * 退出码契约（E.20-B，调用方必须按退出码判定，不得只看日志文本）：
 *   0 —— 全部检查通过；
 *   1 —— 检查执行完成但存在不通过项（业务判定失败）；
 *   2 —— 无法完成检查：目标文件缺失、读取异常、结构无法识别（环境/输入问题）。
 *
 * 真实浏览器点击、深链刷新渲染仍属 NOT_RUN——本脚本只做静态检查。
 */
import fs from 'node:fs'
import path from 'node:path'
import { fileURLToPath } from 'node:url'

const EXIT_OK = 0
const EXIT_CHECK_FAILED = 1
const EXIT_IO = 2

// 以脚本自身位置推导 web 项目根：<web>/scripts/check-routes.mjs → <web>
// 不读 process.cwd()，因此从仓库根、子目录或任意目录执行都能定位到同一批文件。
const scriptDir = path.dirname(fileURLToPath(import.meta.url))
const webRoot = path.resolve(scriptDir, '..')

/**
 * 读取必需文件；任何失败都必须终止进程并给出可定位的信息，
 * 绝不吞掉异常后继续（那会把"没检查"伪装成"检查通过"）。
 */
function readRequired(absolutePath, label) {
  if (!fs.existsSync(absolutePath)) {
    exitWith(
      EXIT_IO,
      `ERROR: ${label}不存在：${absolutePath}`,
      `      脚本推导出的项目根为 ${webRoot}`,
      '      请确认脚本位于 <web>/scripts/ 下，且项目结构完整。'
    )
  }
  try {
    return fs.readFileSync(absolutePath, 'utf8')
  } catch (error) {
    exitWith(
      EXIT_IO,
      `ERROR: ${label}读取失败：${absolutePath}`,
      `      原因：${error.code ?? error.message}`
    )
  }
}

/** 并列必需目录；失败同样按环境问题处理（退出码 2）。 */
function requireDirectory(absolutePath, label) {
  let stat
  try {
    stat = fs.statSync(absolutePath)
  } catch (error) {
    exitWith(EXIT_IO, `ERROR: ${label}无法访问：${absolutePath}`,
      `      原因：${error.code ?? error.message}`)
  }
  if (!stat.isDirectory()) {
    exitWith(EXIT_IO, `ERROR: ${label}不是目录：${absolutePath}`)
  }
}

/**
 * 终止信号：设置退出码后立刻中断执行流。
 *
 * 为什么不是 process.exit()：管道输出（CI / `| tee`）时立即退出可能截断尚未刷出的日志。
 * 为什么用抛出而不是 return：调用点大多在深层函数里，`return` 只退出当前层，
 * 后续代码仍会继续执行——那正是"出错后继续跑、最后误报成功"的成因。
 */
class ExitSignal extends Error {
  constructor() {
    super('exit')
    this.name = 'ExitSignal'
  }
}

/**
 * 打印信息并设置进程退出码，随后中断执行。
 *
 * @param {number} code 0=通过，1=检查不通过，2=无法完成检查
 */
function exitWith(code, ...lines) {
  for (const line of lines) {
    if (line === undefined) continue
    if (code === EXIT_OK) console.log(line)
    else console.error(line)
  }
  process.exitCode = code
  throw new ExitSignal()
}

/** 取两个标记之间的片段；标记缺失属于"结构无法识别"，而不是"检查不通过"。 */
function sliceBetween(source, startMarker, endMarker, label) {
  const start = source.indexOf(startMarker)
  const end = source.indexOf(endMarker)
  if (start < 0) {
    exitWith(EXIT_IO, `ERROR: ${label}结构无法识别：找不到 ${startMarker}`)
  }
  if (end < 0 || end <= start) {
    exitWith(EXIT_IO, `ERROR: ${label}结构无法识别：找不到 ${endMarker}（或位置在 ${startMarker} 之前）`)
  }
  return source.slice(start, end)
}

function main() {
  const routerFile = path.join(webRoot, 'src', 'router', 'index.ts')
  const appFile = path.join(webRoot, 'src', 'App.vue')
  const viewsDir = path.join(webRoot, 'src', 'views')

  const routerSrc = readRequired(routerFile, '路由表文件')
  const appSrc = readRequired(appFile, '应用外壳 App.vue')
  requireDirectory(viewsDir, '视图目录')

  // 只取 routes 数组本身，避免把路由守卫里的 { name: 'login' } 误算成路由定义
  const routesBlock = sliceBetween(routerSrc, 'const routes', 'const router =', '路由表文件')

  const failures = []
  const routes = []
  for (const m of routesBlock.matchAll(/path:\s*'([^']+)'/g)) {
    routes.push({ path: m[1], index: m.index })
  }
  const names = [...routesBlock.matchAll(/name:\s*'([^']+)'/g)].map((m) => m[1])
  const aliases = [...routesBlock.matchAll(/alias:\s*'([^']+)'/g)].map((m) => m[1])
  const routePaths = routes.map((r) => r.path)
  const knownPaths = [...routePaths, ...aliases]

  function matchesRoute(target) {
    for (const candidate of knownPaths) {
      if (candidate === target) return true
      if (candidate.includes(':') || candidate.includes('(.*)')) {
        const pattern = candidate
          .replace(/\(.*\)\*/g, '.*')
          .replace(/:[A-Za-z0-9_]+(\([^)]*\))?\*?/g, '[^/]+')
        try {
          if (new RegExp('^' + pattern + '$').test(target)) return true
        } catch {
          // 不做花式正则，匹配失败即视为不命中
        }
      }
    }
    return false
  }

  function fail(message) {
    failures.push(message)
  }

  // 1. 路由表完整性
  if (routes.length === 0) fail('路由表为空')
  const duplicateNames = names.filter((n, i) => names.indexOf(n) !== i)
  if (duplicateNames.length > 0) fail(`重复的路由名称：${duplicateNames.join(', ')}`)

  // 2. catch-all 必须是最后一条路由
  const catchAll = routes.find((r) => r.path.includes(':pathMatch'))
  if (!catchAll) {
    fail('缺少 catch-all 路由')
  } else if (catchAll.index < routes[routes.length - 1].index) {
    fail('catch-all 路由不在最后')
  }

  // 3. 导航入口（App.vue NAV_ITEMS）
  const navBlock = sliceBetween(appSrc, 'const NAV_ITEMS', 'as const', '应用外壳 App.vue')
  const navPaths = [...navBlock.matchAll(/path:\s*'([^']+)'/g)].map((m) => m[1])
  for (const nav of navPaths) {
    if (!matchesRoute(nav)) fail(`导航入口断链：${nav}`)
  }

  // 4. 视图内字面量 router.push('/...')
  let viewFiles = []
  try {
    viewFiles = fs.readdirSync(viewsDir).filter((f) => f.endsWith('.vue'))
  } catch (error) {
    exitWith(EXIT_IO, `ERROR: 视图目录读取失败：${viewsDir}`,
      `      原因：${error.code ?? error.message}`)
  }
  for (const file of viewFiles) {
    const src = readRequired(path.join(viewsDir, file), `视图文件 ${file}`)
    for (const m of src.matchAll(/router\.push\(\s*'(\/[^']*)'/g)) {
      const target = m[1]
      if (target.startsWith('/login') || target.startsWith('/register')) continue
      if (!matchesRoute(target)) fail(`${file} 内 router.push 断链：${target}`)
    }
  }

  // 5. 七个主要工作区入口
  const required = [
    ['/', 'Dashboard'],
    ['/jobs', 'Jobs'],
    ['/resumes', 'Resumes'],
    ['/claims', 'Claims'],
    ['/matches', 'Matching'],
    ['/materials', 'Materials'],
    ['/applications', 'Applications']
  ]
  for (const [p, label] of required) {
    if (!navPaths.includes(p)) fail(`缺少 ${label} 导航入口（${p}）`)
    if (!matchesRoute(p)) fail(`${label} 路由不存在（${p}）`)
  }

  console.log(`routes=${routes.length} aliases=${aliases.length} nav=${navPaths.length}`)
  if (failures.length === 0) {
    console.log('PASS: 路由静态检查通过')
    exitWith(EXIT_OK)
  }
  exitWith(EXIT_CHECK_FAILED, `FAIL: ${failures.length} 项  (root=${webRoot})`,
    ...failures.map((f) => '  - ' + f))
}

// 未预期异常同样必须是非零退出：既不允许抛裸栈，也不允许静默成功。
try {
  main()
} catch (error) {
  if (error instanceof ExitSignal) {
    // 退出码与信息已在 exitWith 中设置，这里不再覆盖
  } else {
    console.error('ERROR: 路由检查异常终止（未预期错误）')
    console.error(`      ${error?.stack ?? error}`)
    process.exitCode = EXIT_IO
  }
}
