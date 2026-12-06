/**
 * R3f rotationKey 接入的静态回归测试。
 *
 * 运行：node scripts/rotation-key.test.mjs（任意工作目录均可）
 *
 * 锁住四件事：
 *   1. rotationKey 只存 localStorage（固定键、43 字符校验、try/catch 降级）；
 *   2. 登录保存、登出/会话失效清除；
 *   3. 轮换请求发送 X-Rotation-Id（且不进入 Authorization/URL）；
 *   4. Q4 竞态测试脚本已模拟服务端幂等回放（rotate-replay）。
 */
import assert from 'node:assert/strict'
import fs from 'node:fs'
import path from 'node:path'
import { fileURLToPath } from 'node:url'

const scriptDir = path.dirname(fileURLToPath(import.meta.url))
const webRoot = path.resolve(scriptDir, '..')
const srcRoot = path.join(webRoot, 'src')

const authSource = fs.readFileSync(path.join(srcRoot, 'api', 'auth.ts'), 'utf8')
const rotationSource = fs.readFileSync(path.join(srcRoot, 'api', 'rotationKey.ts'), 'utf8')
const coordinatorSource = fs.readFileSync(path.join(srcRoot, 'api', 'sessionRefresh.ts'), 'utf8')
const raceSource = fs.readFileSync(path.join(scriptDir, 'q4-unload-race.test.mjs'), 'utf8')
const routerSource = fs.readFileSync(path.join(srcRoot, 'router', 'index.ts'), 'utf8')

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

check('rotationKey 使用固定 localStorage 键与 43 字符校验', () => {
  assert.ok(rotationSource.includes("'jobpilot:rotation.key'"), '存储键被改动')
  assert.ok(rotationSource.includes('[A-Za-z0-9_-]{43}'), '43 字符校验缺失')
  assert.ok(rotationSource.includes('export function saveRotationKey'), 'saveRotationKey 缺失')
  assert.ok(rotationSource.includes('export function readRotationKey'), 'readRotationKey 缺失')
  assert.ok(rotationSource.includes('export function clearRotationKey'), 'clearRotationKey 缺失')
})

check('storage 访问全部 try/catch（禁用/配额满时降级为不带头）', () => {
  assert.ok(rotationSource.includes('function storage()'), 'storage 探测缺失')
  assert.ok(rotationSource.includes('catch {'), '缺少 try/catch 降级')
})

check('登录保存 rotationKey，未签发时清除旧值', () => {
  assert.ok(
    authSource.includes('saveRotationKey(payload.rotationKey, email)'),
    '登录未保存 rotationKey'
  )
})

check('轮换请求携带 X-Rotation-Id', () => {
  assert.ok(authSource.includes("headers['X-Rotation-Id'] = rotationKey"), '未发送 X-Rotation-Id')
  assert.ok(authSource.includes('readRotationKey()'), '未读取 rotationKey')
  assert.ok(!authSource.includes('Authorization: `Bearer ${rotationKey}'), 'rotationKey 不得放入 Authorization')
})

check('登出 / 全部登出 / 会话失效清除 rotationKey', () => {
  const count = (authSource.match(/clearRotationKey\(\)/g) ?? []).length
  assert.ok(count >= 3, `clearRotationKey 调用次数不足：${count}`)
  assert.ok(authSource.includes('error.code === 40103'), '40103 未清理')
  assert.ok(authSource.includes('error.code === 40104'), '40104 未清理')
})

check('协调器在最终失败时回调 onFailure', () => {
  assert.ok(coordinatorSource.includes('onFailure?:'), 'onFailure 依赖缺失')
  const count = (coordinatorSource.match(/deps\.onFailure\?\.\(/g) ?? []).length
  assert.ok(count >= 2, `onFailure 调用次数不足：${count}`)
})

check('Q4 竞态脚本模拟服务端幂等回放并发送请求头', () => {
  assert.ok(raceSource.includes("'X-Rotation-Id'"), '页面脚本未发送 X-Rotation-Id')
  assert.ok(raceSource.includes('rotate-replay'), '未模拟幂等回放')
  assert.ok(raceSource.includes('journal'), '缺少 journal 状态')
})

check('路由守卫注释明确 rotationKey 不是凭据', () => {
  assert.ok(!routerSource.includes('不从 localStorage 读取任何凭据'), '路由注释仍称不读取 localStorage')
  assert.ok(routerSource.includes('rotationKey'), '路由注释未提及 rotationKey')
})

const failed = results.filter((r) => !r.ok)
console.log(`\nSUMMARY total=${results.length} pass=${results.length - failed.length} fail=${failed.length}`)
if (failed.length > 0) {
  process.exit(1)
}
