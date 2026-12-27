/**
 * 投稿日期（Unix 秒）→ 卡片上的短文本，规则与 B站一致：
 * 1 小时内「N分钟前」，当天「N小时前」，昨天「昨天」，今年「MM-DD」，往年「YYYY-MM-DD」。
 */
export function formatPubDate(seconds?: number, now = Date.now()): string {
  if (!seconds || !Number.isFinite(seconds) || seconds <= 0) return ''
  const date = new Date(seconds * 1000)
  const diff = now - date.getTime()
  const pad = (n: number) => String(n).padStart(2, '0')

  if (diff >= 0 && diff < 60 * 60 * 1000) return `${Math.max(1, Math.floor(diff / 60000))}分钟前`

  const today = new Date(now)
  today.setHours(0, 0, 0, 0)
  const startOfDate = new Date(date)
  startOfDate.setHours(0, 0, 0, 0)
  const dayDiff = Math.round((today.getTime() - startOfDate.getTime()) / 86400000)

  // 只有日期没有时间的数据（解析为当天 0 点）不给出精确到小时的说法
  const dateOnly = date.getHours() === 0 && date.getMinutes() === 0 && date.getSeconds() === 0
  if (dayDiff === 0 && diff >= 0) return dateOnly ? '今天' : `${Math.floor(diff / 3600000)}小时前`
  if (dayDiff === 1) return '昨天'
  if (date.getFullYear() === today.getFullYear()) return `${pad(date.getMonth() + 1)}-${pad(date.getDate())}`
  return `${date.getFullYear()}-${pad(date.getMonth() + 1)}-${pad(date.getDate())}`
}

/** 悬停提示用的完整日期时间 */
export function formatFullDate(seconds?: number): string {
  if (!seconds || !Number.isFinite(seconds) || seconds <= 0) return ''
  const d = new Date(seconds * 1000)
  const pad = (n: number) => String(n).padStart(2, '0')
  return `${d.getFullYear()}-${pad(d.getMonth() + 1)}-${pad(d.getDate())} ${pad(d.getHours())}:${pad(d.getMinutes())} 发布`
}

/**
 * B站音乐中心等接口给的日期是字符串，统一转成 Unix 秒：
 * - "2025-06-01" / "2025-6-1"（可带时间）→ 按本地时间解析
 * - "10-2"（只有月日，音乐中心新歌速递）→ 视为今年；若落在未来则视为去年
 * 不交给 Date.parse 猜测其它格式（"10-2" 会被解析成 2001 年）。
 */
export function parseDateToSeconds(value?: string | number, now = Date.now()): number | undefined {
  if (value === undefined || value === null || value === '') return undefined
  if (typeof value === 'number') return value > 1e12 ? Math.floor(value / 1000) : value
  const text = value.trim()
  if (/^\d{9,13}$/.test(text)) return parseDateToSeconds(Number(text), now)

  const full = text.match(/^(\d{4})-(\d{1,2})-(\d{1,2})(?:[ T](\d{1,2}):(\d{2})(?::(\d{2}))?)?$/)
  if (full) {
    const [, y, m, d, hh = '0', mm = '0', ss = '0'] = full
    const date = new Date(Number(y), Number(m) - 1, Number(d), Number(hh), Number(mm), Number(ss))
    return Number.isFinite(date.getTime()) ? Math.floor(date.getTime() / 1000) : undefined
  }

  const monthDay = text.match(/^(\d{1,2})-(\d{1,2})$/)
  if (monthDay) {
    const year = new Date(now).getFullYear()
    let date = new Date(year, Number(monthDay[1]) - 1, Number(monthDay[2]))
    if (date.getTime() - now > 86400000) date = new Date(year - 1, Number(monthDay[1]) - 1, Number(monthDay[2]))
    return Math.floor(date.getTime() / 1000)
  }
  return undefined
}
