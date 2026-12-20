/**
 * 统一的时间展示：后端 ISO 时间（UTC）→ 浏览器本地可读时间。
 *
 * <p>空值返回「—」；无法解析的字符串原样返回（不吞掉真实数据）。
 * 全站时间展示统一走本函数，避免同一份时间在不同页面出现 UTC / 本地两套口径。
 */
export function formatDateTime(value: string | null | undefined): string {
  if (!value) return '—'
  const date = new Date(value)
  return Number.isNaN(date.getTime()) ? value : date.toLocaleString()
}
