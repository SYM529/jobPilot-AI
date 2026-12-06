/**
 * Q-4 浏览器行为验证（E.22-A）——真实 Chrome，两个场景。
 *
 * 运行：node scripts/q4-browser-behavior.test.mjs
 * 依赖：本机已装 Chrome（Playwright 来自 playwright-cli 工具包，不新增项目依赖）
 *
 * <h2>场景 A：keepalive 决定"新 cookie 是否落地"</h2>
 * 复刻 Q-4 的真实时序：发起轮换后**立刻**跳转（等价于 goto 后紧接 reload）。
 * - `keepalive:false`：请求随文档卸载被取消，服务端可能已消费旧 token，但
 *   `Set-Cookie` 永远不会到达浏览器 → 下一个文档只能拿旧 cookie 再轮换 → 40901；
 * - `keepalive:true`：请求与响应在卸载后继续完成，新 cookie 正常写入 cookie jar。
 * 这是本次修复选择 keepalive 的直接依据（不是"减少概率"，而是消除丢 cookie 的窗口）。
 *
 * <h2>场景 B：navigator.locks 是否真的覆盖跨标签页</h2>
 * 同一浏览器上下文的两个标签页（同源），各自请求同名独占锁，在临界区内向测试服务器
 * 记录 enter/exit。断言：任何时刻只有一页在临界区，且 enter/exit 严格不交错。
 * 这一条用来证明"单文档 Promise 锁"之外，跨标签页确实被浏览器级锁覆盖。
 */
import assert from 'node:assert/strict'
import http from 'node:http'
import { createRequire } from 'node:module'

const require = createRequire(
  'C:/Users/22530/AppData/Roaming/npm/node_modules/@playwright/cli/package.json'
)
const { chromium } = require('playwright')

const PORT = 15201
const BASE = `http://127.0.0.1:${PORT}`
const LOCK_NAME = 'jobpilot:auth:rotate'

/** 测试服务器：/rotate、/mark、/page */
const marks = []
const rotateHits = []
const server = http.createServer((req, res) => {
  const url = new URL(req.url, BASE)
  if (url.pathname === '/rotate') {
    const keepalive = url.searchParams.get('keepalive') === '1'
    const tag = url.searchParams.get('tag') ?? ''
    rotateHits.push({ keepalive, tag })
    // 延迟 250ms 响应：确保文档已经跳走，模拟"响应晚于卸载"
    setTimeout(() => {
      res.writeHead(200, {
        'content-type': 'application/json',
        'set-cookie': `jp_refresh=${keepalive ? 'NEW' : 'NEW'}; Path=/; HttpOnly; SameSite=Strict`
      })
      res.end('{"code":0}')
    }, 250)
    return
  }
  if (url.pathname === '/mark') {
    marks.push({
      tag: url.searchParams.get('tag'),
      phase: url.searchParams.get('phase'),
      at: Date.now()
    })
    res.writeHead(204).end()
    return
  }
  res.writeHead(200, { 'content-type': 'text/html; charset=utf-8' })
  res.end(`<!doctype html><meta charset="utf-8"><title>q4</title>
<script>
  window.__runLocked = async (tag) => {
    await navigator.locks.request('${LOCK_NAME}', { mode: 'exclusive' }, async () => {
      await fetch('/mark?tag=' + tag + '&phase=enter', { cache: 'no-store' });
      await new Promise((r) => setTimeout(r, 300));
      await fetch('/mark?tag=' + tag + '&phase=exit', { cache: 'no-store' });
    });
    return true;
  };
</script>`)
})

await new Promise((resolve) => server.listen(PORT, '127.0.0.1', resolve))

const results = []
async function check(name, fn) {
  try {
    await fn()
    results.push({ name, ok: true })
    console.log(`[PASS] ${name}`)
  } catch (error) {
    results.push({ name, ok: false, error })
    console.log(`[FAIL] ${name}\n       ${String(error.message).split('\n')[0]}`)
  }
}

const browser = await chromium.launch({ channel: 'chrome', headless: true })

try {
  await check('A1. keepalive=false：跳转后 Set-Cookie 丢失（Q-4 的失败机理）', async () => {
    const context = await browser.newContext()
    const page = await context.newPage()
    await page.goto(`${BASE}/page`)
    await page.evaluate(() => {
      void fetch('/rotate?keepalive=0&tag=no-keepalive', {
        method: 'POST',
        cache: 'no-store'
      }).catch(() => {})
    })
    await page.goto(`${BASE}/page?after=1`) // 立刻跳转，等价于 goto 后紧接 reload
    await page.waitForTimeout(1200)
    const cookies = await context.cookies(BASE)
    const hit = rotateHits.filter((item) => item.tag === 'no-keepalive')
    await context.close()
    assert.equal(hit.length, 1, '服务器应收到 1 次轮换请求')
    assert.deepEqual(
      cookies.map((c) => c.name),
      [],
      'keepalive=false 时新 cookie 不应落地（这正是 Q-4 丢 token 的原因）'
    )
  })

  await check('A2. keepalive=true：跳转后 Set-Cookie 仍落地（修复依据）', async () => {
    const context = await browser.newContext()
    const page = await context.newPage()
    await page.goto(`${BASE}/page`)
    await page.evaluate(() => {
      void fetch('/rotate?keepalive=1&tag=keepalive', {
        method: 'POST',
        keepalive: true,
        cache: 'no-store'
      }).catch(() => {})
    })
    await page.goto(`${BASE}/page?after=1`)
    await page.waitForTimeout(1200)
    const cookies = await context.cookies(BASE)
    const hit = rotateHits.filter((item) => item.tag === 'keepalive')
    await context.close()
    assert.equal(hit.length, 1, '服务器应收到 1 次轮换请求')
    const refresh = cookies.find((c) => c.name === 'jp_refresh')
    assert.ok(refresh, 'keepalive=true 时新 cookie 必须落地')
    assert.equal(refresh.httpOnly, true)
  })

  await check('B1. navigator.locks 跨标签页互斥：临界区不交错', async () => {
    marks.length = 0
    const context = await browser.newContext()
    const pageA = await context.newPage()
    const pageB = await context.newPage()
    await pageA.goto(`${BASE}/page`)
    await pageB.goto(`${BASE}/page`)
    const support = await pageA.evaluate(() => typeof navigator.locks?.request === 'function')
    assert.equal(support, true, '当前 Chrome 必须支持 Web Locks')

    await Promise.all([
      pageA.evaluate(() => window.__runLocked('A')),
      pageB.evaluate(() => window.__runLocked('B'))
    ])
    await context.close()

    assert.equal(marks.length, 4, `期望 4 个标记，实际 ${marks.length}`)
    // 严格两两配对：enter 后必须紧跟同一 tag 的 exit
    for (let index = 0; index < marks.length; index += 2) {
      assert.equal(marks[index].phase, 'enter', `第 ${index} 个标记应为 enter`)
      assert.equal(marks[index + 1].phase, 'exit', `第 ${index + 1} 个标记应为 exit`)
      assert.equal(
        marks[index].tag,
        marks[index + 1].tag,
        'enter 与 exit 必须来自同一标签页（说明无交错）'
      )
    }
    assert.notEqual(marks[0].tag, marks[2].tag, '应有两个不同标签页依次进入临界区')
  })
} finally {
  await browser.close()
  server.close()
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
