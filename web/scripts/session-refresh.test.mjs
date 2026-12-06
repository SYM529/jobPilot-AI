/**
 * Q-4 会话恢复协调器测试（E.22-A）。
 *
 * 运行：node --experimental-strip-types scripts/session-refresh.test.mjs
 *      （Node ≥22 的类型剥离；不引入任何依赖，直接跑生产源码 src/api/sessionRefresh.ts）
 *
 * 覆盖（对应任务书"前端"测试要求）：
 *   1. 同一页面生命周期内两个恢复请求同时发生 → 只发一次轮换；
 *   2. 并发期间第三个调用复用同一在途 Promise；
 *   3. 恢复结束后在途状态清空，下次恢复重新发起；
 *   4. 40901 串行重试一次即成功；
 *   5. 连续 40901 → 只重试一次后失败（不无限重试）；
 *   6. 非并发错误（503）→ 不重试，直接失败；
 *   7. 两个"上下文"共享同一把锁（模拟两个标签页）→ 轮换严格串行，无重叠；
 *   8. 无锁能力时仍可用（单文档单飞去重）；
 *   9. 锁在整段（含 40901 重试）期间只获取/释放一次；
 *  10. onToken 仅在成功时调用，且带新令牌。
 */
import assert from 'node:assert/strict'

import { createRefreshCoordinator } from '../src/api/sessionRefresh.ts'

const results = []

function check(name, fn) {
  return Promise.resolve()
    .then(fn)
    .then(() => {
      results.push({ name, ok: true })
      console.log(`[PASS] ${name}`)
    })
    .catch((error) => {
      results.push({ name, ok: false, error })
      console.log(`[FAIL] ${name}\n       ${String(error.message).split('\n')[0]}`)
    })
}

const delay = (ms) => new Promise((resolve) => setTimeout(resolve, ms))

class ConflictError extends Error {
  constructor() {
    super('40901')
    this.code = 40901
  }
}

const isConflict = (error) => error instanceof Error && error.code === 40901

/** 简单的"轮换桩"：可编排成功/失败序列，并记录调用次数与并发度。 */
function rotateStub(plan) {
  const calls = { count: 0, maxConcurrent: 0, active: 0 }
  const queue = [...plan]
  const rotate = async () => {
    calls.count += 1
    calls.active += 1
    calls.maxConcurrent = Math.max(calls.maxConcurrent, calls.active)
    try {
      await delay(20)
      const step = queue.length > 0 ? queue.shift() : 'ok'
      if (step === 'conflict') throw new ConflictError()
      if (step === 'unavailable') throw Object.assign(new Error('503'), { code: 50301 })
      return { accessToken: `at-${calls.count}` }
    } finally {
      calls.active -= 1
    }
  }
  return { rotate, calls }
}

/** 假锁：串行执行 + 统计并发持有数与获取次数（形状对齐 navigator.locks）。 */
function fakeLockManager() {
  let tail = Promise.resolve()
  const stats = { acquired: 0, released: 0, holds: 0, maxConcurrent: 0 }
  return {
    stats,
    request(_name, _options, callback) {
      const run = tail.then(async () => {
        stats.acquired += 1
        stats.holds += 1
        stats.maxConcurrent = Math.max(stats.maxConcurrent, stats.holds)
        try {
          return await callback()
        } finally {
          stats.holds -= 1
          stats.released += 1
        }
      })
      tail = run.then(
        () => undefined,
        () => undefined
      )
      return run
    }
  }
}

await check('1. 同一文档两个并发恢复 → 只发一次轮换，两者都成功', async () => {
  const { rotate, calls } = rotateStub(['ok', 'ok'])
  const tokens = []
  const coordinator = createRefreshCoordinator({
    rotate,
    isConcurrentConflict: isConflict,
    onToken: (token) => tokens.push(token)
  })
  const [a, b] = await Promise.all([coordinator.refresh(), coordinator.refresh()])
  assert.equal(a, true)
  assert.equal(b, true)
  assert.equal(calls.count, 1, `rotate 应只调用 1 次，实际 ${calls.count}`)
  assert.deepEqual(tokens, ['at-1'])
})

await check('2. 并发期间第三个调用复用在途 Promise', async () => {
  const { rotate, calls } = rotateStub(['ok'])
  const coordinator = createRefreshCoordinator({ rotate, isConcurrentConflict: isConflict })
  const first = coordinator.refresh()
  const second = coordinator.refresh()
  const third = coordinator.refresh()
  assert.equal(coordinator.isRefreshing(), true)
  const settled = await Promise.all([first, second, third])
  assert.deepEqual(settled, [true, true, true])
  assert.equal(calls.count, 1)
  assert.equal(calls.maxConcurrent, 1)
})

await check('3. 结束后在途状态清空，下次恢复重新发起', async () => {
  const { rotate, calls } = rotateStub(['ok', 'ok'])
  const coordinator = createRefreshCoordinator({ rotate, isConcurrentConflict: isConflict })
  await coordinator.refresh()
  assert.equal(coordinator.isRefreshing(), false)
  await coordinator.refresh()
  assert.equal(calls.count, 2)
})

await check('4. 40901 串行重试一次即成功', async () => {
  const { rotate, calls } = rotateStub(['conflict', 'ok'])
  const coordinator = createRefreshCoordinator({ rotate, isConcurrentConflict: isConflict })
  assert.equal(await coordinator.refresh(), true)
  assert.equal(calls.count, 2)
})

await check('5. 连续 40901 → 只重试一次后失败（不无限重试）', async () => {
  const { rotate, calls } = rotateStub(['conflict', 'conflict', 'conflict', 'conflict'])
  const coordinator = createRefreshCoordinator({ rotate, isConcurrentConflict: isConflict })
  assert.equal(await coordinator.refresh(), false)
  assert.equal(calls.count, 2, `最多两次，实际 ${calls.count}`)
})

await check('6. 非并发错误（503）→ 不重试，直接失败', async () => {
  const { rotate, calls } = rotateStub(['unavailable', 'ok'])
  const coordinator = createRefreshCoordinator({ rotate, isConcurrentConflict: isConflict })
  assert.equal(await coordinator.refresh(), false)
  assert.equal(calls.count, 1)
})

await check('7. 两个上下文共享同一把锁 → 轮换严格串行，无重叠', async () => {
  const { rotate, calls } = rotateStub(['ok', 'ok'])
  const locks = fakeLockManager()
  // 两个独立实例 = 两个标签页各自的模块实例；共享同一把浏览器级锁
  const tabA = createRefreshCoordinator({ rotate, isConcurrentConflict: isConflict, locks })
  const tabB = createRefreshCoordinator({ rotate, isConcurrentConflict: isConflict, locks })
  const [a, b] = await Promise.all([tabA.refresh(), tabB.refresh()])
  assert.equal(a, true)
  assert.equal(b, true)
  assert.equal(locks.stats.maxConcurrent, 1, '锁内不得并发')
  assert.equal(locks.stats.acquired, 2, '两个上下文各获取一次锁')
  assert.equal(calls.count, 2, '串行后各轮换一次（第二个用的是前者换来的新 cookie）')
  assert.equal(calls.maxConcurrent, 1, '轮换请求本身不得并发')
})

await check('8. 无锁能力 → 仍可用（单文档单飞去重）', async () => {
  const { rotate, calls } = rotateStub(['ok', 'ok'])
  const coordinator = createRefreshCoordinator({
    rotate,
    isConcurrentConflict: isConflict,
    locks: null
  })
  const [a, b] = await Promise.all([coordinator.refresh(), coordinator.refresh()])
  assert.deepEqual([a, b], [true, true])
  assert.equal(calls.count, 1)
})

await check('9. 锁在整段（含 40901 重试）期间只获取/释放一次', async () => {
  const { rotate, calls } = rotateStub(['conflict', 'ok'])
  const locks = fakeLockManager()
  const coordinator = createRefreshCoordinator({ rotate, isConcurrentConflict: isConflict, locks })
  assert.equal(await coordinator.refresh(), true)
  assert.equal(calls.count, 2)
  assert.equal(locks.stats.acquired, 1)
  assert.equal(locks.stats.released, 1)
  assert.equal(locks.stats.maxConcurrent, 1)
})

await check('10. onToken 仅在成功时调用，且携带新令牌', async () => {
  const tokens = []
  const failing = createRefreshCoordinator({
    rotate: rotateStub(['conflict', 'conflict']).rotate,
    isConcurrentConflict: isConflict,
    onToken: (token) => tokens.push(token)
  })
  assert.equal(await failing.refresh(), false)
  assert.deepEqual(tokens, [])

  const succeeding = createRefreshCoordinator({
    rotate: rotateStub(['ok']).rotate,
    isConcurrentConflict: isConflict,
    onToken: (token) => tokens.push(token)
  })
  assert.equal(await succeeding.refresh(), true)
  assert.deepEqual(tokens, ['at-1'])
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
