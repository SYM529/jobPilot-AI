import { existsSync, readFileSync } from 'node:fs'
import path from 'node:path'
import { fileURLToPath } from 'node:url'

const WEB_ROOT = path.resolve(path.dirname(fileURLToPath(import.meta.url)), '..')

let loaded = false

/**
 * 读取 web/.env.e2e.local（已 gitignore）补充 E2E_EMAIL / E2E_PASSWORD 等变量。
 * 只填补未设置的键，不覆盖外部环境变量；文件不存在时静默跳过。
 */
export function loadE2eEnv(): void {
  if (loaded) return
  loaded = true
  const file = path.join(WEB_ROOT, '.env.e2e.local')
  if (!existsSync(file)) return
  for (const line of readFileSync(file, 'utf8').split(/\r?\n/)) {
    const trimmed = line.trim()
    if (!trimmed || trimmed.startsWith('#') || !trimmed.includes('=')) continue
    const idx = trimmed.indexOf('=')
    const key = trimmed.slice(0, idx).trim()
    const value = trimmed.slice(idx + 1).trim()
    if (key && process.env[key] === undefined) {
      process.env[key] = value
    }
  }
}

/** E2E 登录账号：必须从环境变量或 web/.env.e2e.local 提供，缺省时明确报错。 */
export function requireCredentials(): { email: string; password: string } {
  loadE2eEnv()
  const email = process.env.E2E_EMAIL
  const password = process.env.E2E_PASSWORD
  if (!email || !password) {
    throw new Error(
      '缺少 E2E 账号：请设置 E2E_EMAIL / E2E_PASSWORD（环境变量，或写入 web/.env.e2e.local；模板见 web/.env.e2e.example）'
    )
  }
  return { email, password }
}
