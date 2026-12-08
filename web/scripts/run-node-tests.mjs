#!/usr/bin/env node
/**
 * 前端「纯 Node」回归脚本聚合入口（`npm test`）。
 *
 * <h2>收纳哪些脚本</h2>
 * 只跑**不需要浏览器**的脚本：它们读源码/临时目录、断言退出码，因此在 CI 的
 * ubuntu + 干净 Node 环境里也能跑。
 *
 * <h2>为什么不收 q4-* 与 e20n-e2e</h2>
 * `q4-browser-behavior.test.mjs`、`q4-unload-race.test.mjs`、`e20n-e2e.mjs`
 * 依赖**本机已装的 Chrome** 和 `playwright-cli` 工具包（路径写死在开发机上），
 * 还需要真实后端 + MySQL。它们是本地手工验证脚手架，不能进 CI；需要时手工执行，
 * 用法见各脚本头部注释。
 *
 * 用法：`npm test`（或直接 `node scripts/run-node-tests.mjs`）。
 * 任一脚本非零退出即整体失败，并逐条打印各自的 SUMMARY。
 */
import { spawnSync } from 'node:child_process'
import { fileURLToPath } from 'node:url'
import path from 'node:path'

const HERE = path.dirname(fileURLToPath(import.meta.url))
const WEB_ROOT = path.resolve(HERE, '..')

/** 需要 `--experimental-strip-types` 才能直接 import 源码里的 .ts（Node 22）。 */
const SUITES = [
  { file: 'check-routes.test.mjs', args: [] },
  { file: 'auth-copy.test.mjs', args: [] },
  { file: 'rotation-key.test.mjs', args: [] },
  { file: 'session-refresh.test.mjs', args: ['--experimental-strip-types'] },
]

const results = []

for (const suite of SUITES) {
  const target = path.join(HERE, suite.file)
  const proc = spawnSync(process.execPath, [...suite.args, target], {
    cwd: WEB_ROOT,
    encoding: 'utf8',
  })
  const output = `${proc.stdout ?? ''}${proc.stderr ?? ''}`.trimEnd()
  const summaryLine =
    output
      .split(/\r?\n/)
      .filter((line) => line.includes('SUMMARY'))
      .pop() ?? '(未输出 SUMMARY)'

  results.push({ file: suite.file, status: proc.status, signal: proc.signal, summaryLine, output })

  console.log(`\n=== ${suite.file} ===`)
  console.log(output)
  console.log(`=== ${suite.file} → ${proc.status === 0 ? 'PASS' : 'FAIL'} ===`)
}

const failed = results.filter((r) => r.status !== 0)
console.log('\n########## 汇总 ##########')
for (const r of results) {
  console.log(`${r.status === 0 ? '[PASS]' : '[FAIL]'} ${r.file}  ${r.summaryLine}`)
}

if (failed.length > 0) {
  console.error(`\n${failed.length} 个脚本失败：${failed.map((r) => r.file).join(', ')}`)
  process.exit(1)
}
console.log(`\n全部通过：${results.length} 个脚本`)
