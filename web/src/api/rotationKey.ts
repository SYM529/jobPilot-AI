/**
 * rotationKey 的 localStorage 持久化（E.22-A-R3f，R3b §6）。
 *
 * <p><b>它不是凭据</b>：不参与认证、不能换取权限；泄漏它不能替代 refresh token。
 * 它只用于让服务端把「同一次逻辑轮换」识别为幂等重放（`X-Rotation-Id`）。
 *
 * <p><b>必须用 localStorage</b>（不是 sessionStorage）：同一原点的多个标签页共享，
 * 新标签页接管时才能命中服务端 journal。
 *
 * <p>所有读写都 try/catch：localStorage 被禁用/配额满/内容损坏时返回 null，
 * 调用方据此「不带头」，退化为既有 409 行为，绝不伪造成功、绝不中断登录。
 */

/** 存储键（契约固定）。 */
export const ROTATION_STORAGE_KEY = 'jobpilot:rotation.key'

/** 与 refresh token 同形态：32 字节 base64url 无填充 = 43 字符。 */
const ROTATION_KEY_PATTERN = /^[A-Za-z0-9_-]{43}$/

export interface StoredRotationKey {
  v: 1
  key: string
  email: string
  savedAt: number
}

function storage(): Storage | null {
  try {
    if (typeof window === 'undefined' || !window.localStorage) {
      return null
    }
    return window.localStorage
  } catch {
    return null
  }
}

/**
 * 登录成功后保存 rotationKey。
 *
 * @param rotationKey 服务端返回的 43 字符值；非法/缺失时调用 {@link clearRotationKey}
 * @param email       当前账号（仅用于诊断/账号切换识别，不参与认证）
 */
export function saveRotationKey(rotationKey: string | null | undefined, email: string): void {
  if (!rotationKey || !ROTATION_KEY_PATTERN.test(rotationKey)) {
    clearRotationKey()
    return
  }
  const record: StoredRotationKey = { v: 1, key: rotationKey, email, savedAt: Date.now() }
  try {
    storage()?.setItem(ROTATION_STORAGE_KEY, JSON.stringify(record))
  } catch {
    // 写入失败（隐私模式/配额）：不带头即可，不影响登录
  }
}

/**
 * 读取可用的 rotationKey；不存在/损坏/版本不符/格式非法一律返回 null。
 */
export function readRotationKey(): string | null {
  try {
    const raw = storage()?.getItem(ROTATION_STORAGE_KEY)
    if (!raw) {
      return null
    }
    const parsed = JSON.parse(raw) as Partial<StoredRotationKey> | null
    if (!parsed || parsed.v !== 1 || typeof parsed.key !== 'string') {
      return null
    }
    return ROTATION_KEY_PATTERN.test(parsed.key) ? parsed.key : null
  } catch {
    return null
  }
}

/** 登出 / 会话失效 / 切换账号时清除。 */
export function clearRotationKey(): void {
  try {
    storage()?.removeItem(ROTATION_STORAGE_KEY)
  } catch {
    // 忽略：清理失败也不影响后续流程（服务端不匹配时会安全退化）
  }
}
