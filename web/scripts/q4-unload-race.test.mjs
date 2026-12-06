/**
 * E.22-A-R1：文档卸载 × Web Lock × keepalive 的交错竞态验证（真实 Chrome）。
 *
 * 运行：node scripts/q4-unload-race.test.mjs
 * 依赖：本机 Chrome；Playwright 来自已装的 playwright-cli 工具包（不新增项目依赖）
 * 不连接真实后端/数据库，全部走本脚本内置的本地回环测试服务。
 *
 * <h2>要回答的问题</h2>
 * 文档 A 持锁 → 发起 keepalive 轮换 → A 卸载。浏览器的 Web Lock 在**文档销毁**时释放，
 * 而 keepalive 请求还在服务端执行（E.22-A 已证明其 Set-Cookie 会在卸载后落地）。
 * 因此可能出现：锁先释放 → 文档 B 拿到锁 → B 用**尚未更新的旧 cookie** 发第二次轮换 → 40901。
 *
 * <h2>测试如何做到"确定性"而不是靠 sleep 猜</h2>
 * - 服务端收到 A 的轮换后**挂起响应**，直到测试显式释放（`hold` 模式）；
 * - 测试用事件（服务器端单调序号 + 时间戳）判断先后：B 拿锁/发请求 vs A 的响应发出；
 * - 三组场景各自独立 context，跑 3 轮，逐轮打印事件时间线。
 *
 * <h2>判定</h2>
 * 若 B 在 A 响应落地前就拿到锁、且其请求携带旧 cookie 并收到 40901 → 竞态复现（FAIL）。
 */
import assert from 'node:assert/strict'
import http from 'node:http'
import { createRequire } from 'node:module'

const require = createRequire(
  'C:/Users/22530/AppData/Roaming/npm/node_modules/@playwright/cli/package.json'
)
const { chromium } = require('playwright')

const PORT = 15202
const BASE = `http://127.0.0.1:${PORT}`
const ROUNDS = 3

// ---------------------------------------------------------------- 测试服务状态
let seq = 0
let events = []            // { seq, at, kind, tag, detail }
let rotations = []         // { tag, cookieSeen, at, result }
let cookieState = 'old'
let oldConsumedAt = null   // 旧 token 被消费的时刻（A 的轮换提交）
let journal = null        // 服务端幂等流水：{ rotationKey, successor, at }
let heldResponder = null   // 挂起中的响应释放器
let holdMode = true        // true=挂起直到显式释放；false=按 responseDelayMs 返回
let responseDelayMs = 0

const now = () => Date.now()
function mark(kind, tag = '', detail = '') {
  events.push({ seq: ++seq, at: now(), kind, tag, detail })
}

const server = http.createServer((req, res) => {
  const url = new URL(req.url, BASE)

  if (url.pathname === '/page') {
    const tag = url.searchParams.get('tag') ?? ''
    if (!req.headers.cookie?.includes('jp_refresh=')) {
      res.setHeader('set-cookie', 'jp_refresh=old; Path=/; HttpOnly; SameSite=Strict')
    }
    res.writeHead(200, { 'content-type': 'text/html; charset=utf-8', 'cache-control': 'no-store' })
    res.end(`<!doctype html><meta charset="utf-8"><title>race ${tag}</title>
<script>
  // 模拟"已登录文档"：rotationKey 存在 localStorage（同源标签页共享）
  try {
    if (!localStorage.getItem('jobpilot:rotation.key')) {
      localStorage.setItem('jobpilot:rotation.key', JSON.stringify({
        v: 1, key: 'RRRRRRRRRRRRRRRRRRRRRRRRRRRRRRRRRRRRRRRRRRR',
        email: 'race@test', savedAt: Date.now()
      }));
    }
  } catch (e) {}
  // 与生产实现同构：独占锁 > keepalive 轮换（带 X-Rotation-Id）> 释放
  window.__rotate = async (tag) => {
    const t0 = performance.now();
    let rotationKey = null;
    try { rotationKey = JSON.parse(localStorage.getItem('jobpilot:rotation.key')).key; } catch (e) {}
    const headers = rotationKey ? { 'X-Rotation-Id': rotationKey } : {};
    await navigator.locks.request('jobpilot:auth:rotate', { mode: 'exclusive' }, async () => {
      await fetch('/mark?kind=lock-acquired&tag=' + tag, { cache: 'no-store' });
      try {
        const response = await fetch('/rotate?tag=' + tag, {
          method: 'POST', keepalive: true, credentials: 'same-origin', cache: 'no-store',
          headers: headers
        });
        let code = '';
        try { code = String((await response.json()).code ?? ''); } catch {}
        await fetch('/mark?kind=rotate-result&tag=' + tag + '&detail=' + response.status + '/' + code,
          { cache: 'no-store' });
      } catch (error) {
        await fetch('/mark?kind=rotate-error&tag=' + tag + '&detail=' + error.name, { cache: 'no-store' });
      }
    });
    await fetch('/mark?kind=lock-released&tag=' + tag + '&detail=' + Math.round(performance.now() - t0),
      { cache: 'no-store' });
  };
</script>`)
    return
  }

  if (url.pathname === '/blank') {
    res.writeHead(200, { 'content-type': 'text/html; charset=utf-8' })
    res.end('<!doctype html><title>blank</title>blank')
    return
  }

  if (url.pathname === '/mark') {
    mark(url.searchParams.get('kind'), url.searchParams.get('tag'), url.searchParams.get('detail'))
    res.writeHead(204).end()
    return
  }

  if (url.pathname === '/rotate') {
    const tag = url.searchParams.get('tag') ?? ''
    const cookie = /jp_refresh=([^;]+)/.exec(req.headers.cookie ?? '')?.[1] ?? ''
    const rotationKey = req.headers['x-rotation-id'] ?? ''
    const entry = { tag, cookieSeen: cookie, rotationKey, at: now(), result: '' }
    rotations.push(entry)
    mark('rotate-request', tag, cookie)

    const respond = (status, payload, nextCookie) => {
      if (res.writableEnded) return
      const headers = { 'content-type': 'application/json' }
      if (nextCookie) headers['set-cookie'] = `jp_refresh=${nextCookie}; Path=/; HttpOnly; SameSite=Strict`
      entry.result = `${status}/${payload.code ?? ''}`
      mark('rotate-response', tag, `${status}/${cookie}->${nextCookie ?? '-'}`)
      res.writeHead(status, headers).end(JSON.stringify(payload))
    }

    // 旧 token 的语义：第一次使用 = 消费成功；已被消费（10s 窗口内）= 40901
    if (cookie === 'old') {
      if (oldConsumedAt === null) {
        oldConsumedAt = now()
        cookieState = 'new1'
        journal = { rotationKey, successor: 'new1', at: oldConsumedAt }
        if (holdMode) {
          mark('rotate-held', tag, 'pending-release')
          heldResponder = () => respond(200, { code: 0, data: { accessToken: 'at-1' } }, 'new1')
          return
        }
        if (responseDelayMs > 0) {
          mark('rotate-delayed', tag, String(responseDelayMs))
          setTimeout(() => respond(200, { code: 0, data: { accessToken: 'at-1' } }, 'new1'), responseDelayMs)
          return
        }
        respond(200, { code: 0, data: { accessToken: 'at-1' } }, 'new1')
        return
      }
      // E.22-A-R3f：同旧 cookie + 同 X-Rotation-Id（10s 内）→ 幂等回放同一后继
      if (journal && rotationKey && journal.rotationKey === rotationKey
          && now() - journal.at <= 10000) {
        mark('rotate-replay', tag, cookie + '->' + journal.successor)
        respond(200, { code: 0, data: { accessToken: 'at-replay' } }, journal.successor)
        return
      }
      respond(409, { code: 40901, message: '刷新冲突，请重试' })
      return
    }
    if (cookie === 'new1') {
      cookieState = 'new2'
      respond(200, { code: 0, data: { accessToken: 'at-2' } }, 'new2')
      return
    }
    respond(401, { code: 40103, message: '会话无效' })
    return
  }

  if (url.pathname === '/state') {
    res.writeHead(200, { 'content-type': 'application/json' })
    res.end(JSON.stringify({ events, rotations, cookieState, oldConsumedAt }))
    return
  }

  res.writeHead(404).end('not found')
})

await new Promise((resolve) => server.listen(PORT, '127.0.0.1', resolve))

const browser = await chromium.launch({ channel: 'chrome', headless: true })
const results = []

function resetState() {
  seq = 0
  events = []
  rotations = []
  cookieState = 'old'
  oldConsumedAt = null
  journal = null
  heldResponder = null
}

function eventOf(kind, tag) {
  return events.find((e) => e.kind === kind && e.tag === tag)
}

function fmt(entries) {
  return entries.map((e) => `#${e.seq} ${e.kind}(${e.tag || '-'}) ${e.detail || ''}`).join(' | ')
}

async function waitFor(predicate, label, timeoutMs = 5000) {
  const started = Date.now()
  while (Date.now() - started < timeoutMs) {
    if (predicate()) return true
    await new Promise((resolve) => setTimeout(resolve, 20))
  }
  throw new Error(`等待超时：${label}`)
}

// ---------------------------------------------------------------- 场景 A：A 卸载时请求仍挂起
async function scenarioUnloadWhilePending(round) {
  resetState()
  holdMode = true
  const context = await browser.newContext()
  const pageA = await context.newPage()
  await pageA.goto(`${BASE}/page?tag=A`)

  // A 持锁并发起 keepalive 轮换；服务端挂起响应
  // 故意不等待：A 的 evaluate 会随卸载被销毁，这里显式吞掉该 rejection
  void pageA.evaluate(() => window.__rotate('A')).catch(() => {})
  await waitFor(() => rotations.some((r) => r.tag === 'A'), 'A 的轮换请求到达服务端')
  const requestA = rotations.find((r) => r.tag === 'A')
  assert.equal(requestA.cookieSeen, 'old', 'A 必须携带旧 cookie')
  assert.ok(!eventOf('rotate-response', 'A'), 'A 的响应此刻必须尚未发出')

  // A 卸载（真实导航），然后 B 立刻打开并尝试获取同一把锁
  await pageA.goto(`${BASE}/blank`)
  const pageB = await context.newPage()
  await pageB.goto(`${BASE}/page?tag=B`)
  const bResult = await pageB.evaluate(async () => {
    await window.__rotate('B')
    return 'done'
  })
  assert.equal(bResult, 'done')

  const bRequest = rotations.find((r) => r.tag === 'B')
  const bLock = eventOf('lock-acquired', 'B')
  const got409 = bRequest?.result?.startsWith('409') ?? false
  const replayHit = Boolean(eventOf('rotate-replay', 'B'))

  // 释放 A 的挂起响应，再等它的事件落地（判定必须在之后做，否则比较对象还不存在）
  if (heldResponder) {
    heldResponder()
    heldResponder = null
  }
  await waitFor(() => Boolean(eventOf('rotate-response', 'A')), 'A 的响应落地')
  const aResponse = eventOf('rotate-response', 'A')

  // 判定：B 拿锁的序号是否早于 A 响应落地的序号（早于 = 竞态），且 B 携带旧 cookie
  const raceHappened = Boolean(bLock && aResponse && bLock.seq < aResponse.seq && bRequest?.cookieSeen === 'old')
  await pageB.waitForTimeout(400)
  const cookies = await context.cookies(BASE)
  await context.close()

  const timeline = fmt(events)
  console.log(
    `  round ${round} [A 卸载时请求挂起] B.lock=${bLock?.seq ?? '-'} A.resp=${aResponse?.seq ?? '-'} ` +
      `B.cookie=${bRequest?.cookieSeen ?? '-'} B.result=${bRequest?.result ?? '-'} ` +
      `race=${raceHappened} 409=${got409} replay=${replayHit} cookie=${cookies.map((c) => c.value).join(',') || 'none'}`
  )
  console.log(`    时间线: ${timeline}`)
  return { raceHappened, got409, replayHit, bLockSeq: bLock?.seq ?? null, aRespSeq: aResponse?.seq ?? null, bCookie: bRequest?.cookieSeen, bResult: bRequest?.result, cookieAfter: cookies.map((c) => `${c.name}=${c.value}`) }
}

// ---------------------------------------------------------------- 场景 A2：不人工挂起，服务端 30ms 真实延迟
async function scenarioUnloadWithRealDelay(round) {
  resetState()
  holdMode = false
  responseDelayMs = 30
  const context = await browser.newContext()
  const pageA = await context.newPage()
  await pageA.goto(`${BASE}/page?tag=A`)
  void pageA.evaluate(() => window.__rotate('A')).catch(() => {})
  await waitFor(() => rotations.some((r) => r.tag === 'A'), 'A 的轮换请求到达服务端')
  await pageA.goto(`${BASE}/blank`)
  const pageB = await context.newPage()
  await pageB.goto(`${BASE}/page?tag=B`)
  await pageB.evaluate(() => window.__rotate('B'))
  await pageB.waitForTimeout(300)
  const bRequest = rotations.find((r) => r.tag === 'B')
  const bLock = eventOf('lock-acquired', 'B')
  const aResponse = eventOf('rotate-response', 'A')
  const cookies = await context.cookies(BASE)
  await context.close()
  const race = Boolean(bLock && aResponse && bLock.seq < aResponse.seq && bRequest?.cookieSeen === 'old')
  const failed = Boolean(bRequest?.result?.startsWith('409'))
  console.log(
    `  round ${round} [A 卸载 + 30ms 真实延迟] B.lock=${bLock?.seq ?? '-'} A.resp=${aResponse?.seq ?? '-'} ` +
      `B.cookie=${bRequest?.cookieSeen ?? '-'} B.result=${bRequest?.result ?? '-'} 409=${failed} cookie=${cookies.map((c) => c.value).join(',') || 'none'}`
  )
  return { race, failed, bCookie: bRequest?.cookieSeen, bResult: bRequest?.result }
}

// ---------------------------------------------------------------- 场景 C1：A 正常完成后再卸载
async function scenarioCompletedThenUnload(round) {
  resetState()
  holdMode = false
  const context = await browser.newContext()
  const pageA = await context.newPage()
  await pageA.goto(`${BASE}/page?tag=A`)
  await pageA.evaluate(() => window.__rotate('A')) // 等 A 完成轮换
  const aDone = eventOf('rotate-response', 'A')
  assert.ok(aDone, 'A 的轮换必须已完成')

  await pageA.goto(`${BASE}/blank`)
  const pageB = await context.newPage()
  await pageB.goto(`${BASE}/page?tag=B`)
  await pageB.evaluate(() => window.__rotate('B'))

  const bRequest = rotations.find((r) => r.tag === 'B')
  const bLock = eventOf('lock-acquired', 'B')
  const cookies = await context.cookies(BASE)
  await context.close()
  console.log(
    `  round ${round} [A 先完成再卸载] B.lock=${bLock?.seq ?? '-'} A.resp=${aDone.seq} ` +
      `B.cookie=${bRequest?.cookieSeen ?? '-'} B.result=${bRequest?.result ?? '-'} cookie=${cookies.map((c) => c.value).join(',') || 'none'}`
  )
  return { bCookie: bRequest?.cookieSeen, bResult: bRequest?.result, cookieAfter: cookies.map((c) => `${c.name}=${c.value}`) }
}

const unloadRuns = []
const delayRuns = []
const completedRuns = []
try {
  for (let round = 1; round <= ROUNDS; round += 1) {
    console.log(`\n=== 场景 A（A 卸载时轮换仍挂起）第 ${round} 轮 ===`)
    unloadRuns.push(await scenarioUnloadWhilePending(round))
  }
  for (let round = 1; round <= ROUNDS; round += 1) {
    console.log(`\n=== 场景 A2（A 卸载 + 服务端 30ms 延迟，无人工挂起）第 ${round} 轮 ===`)
    delayRuns.push(await scenarioUnloadWithRealDelay(round))
  }
  for (let round = 1; round <= ROUNDS; round += 1) {
    console.log(`\n=== 场景 C1（对照：A 先完成再卸载）第 ${round} 轮 ===`)
    completedRuns.push(await scenarioCompletedThenUnload(round))
  }
} finally {
  await browser.close()
  server.close()
}

// ---------------------------------------------------------------- 汇总判定（R3f：幂等回放）
const races = unloadRuns.filter((r) => r.raceHappened)
const idempotentRuns = unloadRuns.filter(
  (r) => r.replayHit && !r.got409 && r.bResult?.startsWith('200')
)
const controlsOk = completedRuns.every((r) => r.bCookie === 'new1' && r.bResult?.startsWith('200'))
const delayOk = delayRuns.every((r) => r.bResult?.startsWith('200'))
const allRounds = unloadRuns.length === ROUNDS && completedRuns.length === ROUNDS

results.push({ name: 'A. 每轮均在 A 响应前捕获 B 拿锁', ok: races.length === ROUNDS, detail: `${races.length}/${ROUNDS}` })
results.push({
  name: 'B. B 用旧 cookie + 同 X-Rotation-Id 命中幂等，返回 200 同一后继',
  ok: idempotentRuns.length === ROUNDS,
  detail: `${idempotentRuns.length}/${ROUNDS}`
})
results.push({ name: 'C1. 对照：A 先完成后 B 用新 cookie 成功', ok: controlsOk, detail: JSON.stringify(completedRuns.map((r) => `${r.bCookie}/${r.bResult}`)) })
results.push({
  name: 'A2. 真实 30ms 延迟下 A 卸载：B 最终 200（幂等或先拿到新 cookie）',
  ok: delayOk,
  detail: delayRuns.map((r) => `race=${r.race} 409=${r.failed} cookie=${r.bCookie}/${r.bResult}`).join(' ; ')
})
results.push({ name: 'D. 完成全部轮次', ok: allRounds, detail: `${unloadRuns.length}+${delayRuns.length}+${completedRuns.length}` })

console.log('\n==================== 判定 ====================')
for (const item of results) {
  console.log(`[${item.ok ? 'PASS' : 'FAIL'}] ${item.name} -> ${item.detail}`)
}
const failed =
  idempotentRuns.length !== ROUNDS ||
  unloadRuns.some((r) => r.got409) ||
  !controlsOk ||
  !delayOk ||
  !allRounds
console.log(
  failed
    ? '\n结论：Q-4 未闭环——仍有旧 cookie 请求读到 409 或幂等回放未命中。'
    : '\n结论：Q-4 闭环——A 卸载后 B 用旧 cookie + 同一 X-Rotation-Id 命中幂等回放，拿到 200 与同一后继，无 40901。'
)
// 3 = 被测实现未闭环；1 = 脚本自身失败
process.exitCode = failed ? 3 : 0
