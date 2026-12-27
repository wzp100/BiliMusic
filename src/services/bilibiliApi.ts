/**
 * biliMusic BiliBili API 服务层
 *
 * 已验证的 API 接口，通过浏览器 Cookie 认证访问 B 站接口
 */

function isBrowserDevProxyAvailable(): boolean {
  if (typeof window === 'undefined') return false
  if (window.electronAPI?.biliApi) return false
  return ['localhost', '127.0.0.1'].includes(window.location.hostname)
}

function isLocalDevServer(): boolean {
  if (typeof window === 'undefined') return false
  return ['localhost', '127.0.0.1'].includes(window.location.hostname)
}

function biliApiBase(): string {
  return isBrowserDevProxyAvailable() ? `${window.location.origin}/bili-api` : 'https://api.bilibili.com'
}

function biliPassportBase(): string {
  return isBrowserDevProxyAvailable() ? `${window.location.origin}/bili-passport` : 'https://passport.bilibili.com'
}

function mediaUrl(url: string): string {
  if (!url || !isLocalDevServer()) return url
  return `${window.location.origin}/bili-media?url=${encodeURIComponent(url)}`
}

function pageUrl(url: string): string {
  if (!url || !isBrowserDevProxyAvailable()) return url
  return `${window.location.origin}/bili-page?url=${encodeURIComponent(url)}`
}

const BILI_API = biliApiBase()
const BILI_PASSPORT = biliPassportBase()

// B站图片地址统一转 https：http:// 的 hdslb 图在渲染进程会加载失败
// （大量 https 连接建立后同主机 cleartext 请求冲突），// 协议相对地址同样补全
export function toHttpsUrl(url: string): string {
  if (!url) return ''
  if (url.startsWith('//')) return `https:${url}`
  if (url.startsWith('http://')) return `https://${url.slice(7)}`
  return url
}

interface BiliFetchOptions {
  credentials?: RequestCredentials
  params?: Record<string, string | number>
  referer?: string
}

async function biliFetch<T>(path: string, options: BiliFetchOptions = {}): Promise<T> {
  const { credentials = 'include', params, referer = 'https://www.bilibili.com' } = options
  const url = new URL(`${BILI_API}${path}`)
  if (params) {
    Object.entries(params).forEach(([k, v]) => url.searchParams.set(k, String(v)))
  }

  const resp = await fetch(url.toString(), {
    credentials,
    headers: {
      Referer: referer,
      ...(isBrowserDevProxyAvailable() ? { 'X-Bili-Referer': referer } : {}),
    },
  })

  const data = await parseBiliJson(resp, path)
  if (data.code !== 0) {
    throw new BiliApiError(data.code, data.message, path)
  }
  return data.data as T
}

async function parseBiliJson(resp: Response, path: string): Promise<any> {
  const text = await resp.text()
  try {
    return JSON.parse(text)
  } catch {
    throw new Error(`B站接口返回非 JSON：HTTP ${resp.status} ${path}`)
  }
}

class BiliApiError extends Error {
  code: number
  path: string
  constructor(code: number, message: string, path: string) {
    super(`BiliBili API Error [${code}]: ${message} (${path})`)
    this.code = code
    this.path = path
  }
}

// ===== WBI 签名 =====
//
// B 站部分接口（搜索等）要求 WBI 签名：在请求参数中追加 wts + w_rid。
// w_rid = md5(按字典序排序的 query + mixinKey)。mixinKey 由 nav 接口返回的
// img_key/sub_key 经固定置换表重排得到。渲染进程无 node crypto，故内联 MD5。

// 纯 JS MD5（ASCII 输入，hex 输出）— 已对照 node crypto 校验
function md5(str: string): string {
  const rol = (x: number, c: number): number => (x << c) | (x >>> (32 - c))
  const add = (x: number, y: number): number => {
    const x4 = x & 0x40000000, y4 = y & 0x40000000, x8 = x & 0x80000000, y8 = y & 0x80000000
    const r = (x & 0x3fffffff) + (y & 0x3fffffff)
    if (x4 & y4) return r ^ 0x80000000 ^ x8 ^ y8
    if (x4 | y4) return (r & 0x40000000) ? (r ^ 0xc0000000 ^ x8 ^ y8) : (r ^ 0x40000000 ^ x8 ^ y8)
    return r ^ x8 ^ y8
  }
  const F = (x: number, y: number, z: number): number => (x & y) | (~x & z)
  const G = (x: number, y: number, z: number): number => (x & z) | (y & ~z)
  const H = (x: number, y: number, z: number): number => x ^ y ^ z
  const I = (x: number, y: number, z: number): number => y ^ (x | ~z)
  const FF = (a: number, b: number, c: number, d: number, x: number, s: number, t: number): number => add(rol(add(a, add(add(F(b, c, d), x), t)), s), b)
  const GG = (a: number, b: number, c: number, d: number, x: number, s: number, t: number): number => add(rol(add(a, add(add(G(b, c, d), x), t)), s), b)
  const HH = (a: number, b: number, c: number, d: number, x: number, s: number, t: number): number => add(rol(add(a, add(add(H(b, c, d), x), t)), s), b)
  const II = (a: number, b: number, c: number, d: number, x: number, s: number, t: number): number => add(rol(add(a, add(add(I(b, c, d), x), t)), s), b)
  const toWords = (s: string): number[] => {
    const len = s.length
    const nWords = (((len + 8 - ((len + 8) % 64)) / 64) + 1) * 16
    const w = new Array(nWords - 1).fill(0)
    let b = 0
    while (b < len) { w[(b - (b % 4)) / 4] |= (s.charCodeAt(b) & 0xff) << ((b % 4) * 8); b++ }
    w[(b - (b % 4)) / 4] |= 0x80 << ((b % 4) * 8)
    w[nWords - 2] = len << 3
    w[nWords - 1] = len >>> 29
    return w
  }
  const toHex = (n: number): string => {
    let s = ''
    for (let i = 0; i <= 3; i++) { const byte = (n >>> (i * 8)) & 255; s += ('0' + byte.toString(16)).slice(-2) }
    return s
  }
  const x = toWords(str)
  let a = 0x67452301, b = 0xefcdab89, c = 0x98badcfe, d = 0x10325476
  for (let k = 0; k < x.length; k += 16) {
    const AA = a, BB = b, CC = c, DD = d
    a = FF(a, b, c, d, x[k], 7, 0xd76aa478); d = FF(d, a, b, c, x[k + 1], 12, 0xe8c7b756); c = FF(c, d, a, b, x[k + 2], 17, 0x242070db); b = FF(b, c, d, a, x[k + 3], 22, 0xc1bdceee)
    a = FF(a, b, c, d, x[k + 4], 7, 0xf57c0faf); d = FF(d, a, b, c, x[k + 5], 12, 0x4787c62a); c = FF(c, d, a, b, x[k + 6], 17, 0xa8304613); b = FF(b, c, d, a, x[k + 7], 22, 0xfd469501)
    a = FF(a, b, c, d, x[k + 8], 7, 0x698098d8); d = FF(d, a, b, c, x[k + 9], 12, 0x8b44f7af); c = FF(c, d, a, b, x[k + 10], 17, 0xffff5bb1); b = FF(b, c, d, a, x[k + 11], 22, 0x895cd7be)
    a = FF(a, b, c, d, x[k + 12], 7, 0x6b901122); d = FF(d, a, b, c, x[k + 13], 12, 0xfd987193); c = FF(c, d, a, b, x[k + 14], 17, 0xa679438e); b = FF(b, c, d, a, x[k + 15], 22, 0x49b40821)
    a = GG(a, b, c, d, x[k + 1], 5, 0xf61e2562); d = GG(d, a, b, c, x[k + 6], 9, 0xc040b340); c = GG(c, d, a, b, x[k + 11], 14, 0x265e5a51); b = GG(b, c, d, a, x[k], 20, 0xe9b6c7aa)
    a = GG(a, b, c, d, x[k + 5], 5, 0xd62f105d); d = GG(d, a, b, c, x[k + 10], 9, 0x02441453); c = GG(c, d, a, b, x[k + 15], 14, 0xd8a1e681); b = GG(b, c, d, a, x[k + 4], 20, 0xe7d3fbc8)
    a = GG(a, b, c, d, x[k + 9], 5, 0x21e1cde6); d = GG(d, a, b, c, x[k + 14], 9, 0xc33707d6); c = GG(c, d, a, b, x[k + 3], 14, 0xf4d50d87); b = GG(b, c, d, a, x[k + 8], 20, 0x455a14ed)
    a = GG(a, b, c, d, x[k + 13], 5, 0xa9e3e905); d = GG(d, a, b, c, x[k + 2], 9, 0xfcefa3f8); c = GG(c, d, a, b, x[k + 7], 14, 0x676f02d9); b = GG(b, c, d, a, x[k + 12], 20, 0x8d2a4c8a)
    a = HH(a, b, c, d, x[k + 5], 4, 0xfffa3942); d = HH(d, a, b, c, x[k + 8], 11, 0x8771f681); c = HH(c, d, a, b, x[k + 11], 16, 0x6d9d6122); b = HH(b, c, d, a, x[k + 14], 23, 0xfde5380c)
    a = HH(a, b, c, d, x[k + 1], 4, 0xa4beea44); d = HH(d, a, b, c, x[k + 4], 11, 0x4bdecfa9); c = HH(c, d, a, b, x[k + 7], 16, 0xf6bb4b60); b = HH(b, c, d, a, x[k + 10], 23, 0xbebfbc70)
    a = HH(a, b, c, d, x[k + 13], 4, 0x289b7ec6); d = HH(d, a, b, c, x[k], 11, 0xeaa127fa); c = HH(c, d, a, b, x[k + 3], 16, 0xd4ef3085); b = HH(b, c, d, a, x[k + 6], 23, 0x04881d05)
    a = HH(a, b, c, d, x[k + 9], 4, 0xd9d4d039); d = HH(d, a, b, c, x[k + 12], 11, 0xe6db99e5); c = HH(c, d, a, b, x[k + 15], 16, 0x1fa27cf8); b = HH(b, c, d, a, x[k + 2], 23, 0xc4ac5665)
    a = II(a, b, c, d, x[k], 6, 0xf4292244); d = II(d, a, b, c, x[k + 7], 10, 0x432aff97); c = II(c, d, a, b, x[k + 14], 15, 0xab9423a7); b = II(b, c, d, a, x[k + 5], 21, 0xfc93a039)
    a = II(a, b, c, d, x[k + 12], 6, 0x655b59c3); d = II(d, a, b, c, x[k + 3], 10, 0x8f0ccc92); c = II(c, d, a, b, x[k + 10], 15, 0xffeff47d); b = II(b, c, d, a, x[k + 1], 21, 0x85845dd1)
    a = II(a, b, c, d, x[k + 8], 6, 0x6fa87e4f); d = II(d, a, b, c, x[k + 15], 10, 0xfe2ce6e0); c = II(c, d, a, b, x[k + 6], 15, 0xa3014314); b = II(b, c, d, a, x[k + 13], 21, 0x4e0811a1)
    a = II(a, b, c, d, x[k + 4], 6, 0xf7537e82); d = II(d, a, b, c, x[k + 11], 10, 0xbd3af235); c = II(c, d, a, b, x[k + 2], 15, 0x2ad7d2bb); b = II(b, c, d, a, x[k + 9], 21, 0xeb86d391)
    a = add(a, AA); b = add(b, BB); c = add(c, CC); d = add(d, DD)
  }
  return (toHex(a) + toHex(b) + toHex(c) + toHex(d)).toLowerCase()
}

// img_key + sub_key 的固定置换表
const MIXIN_KEY_ENC_TAB = [
  46, 47, 18, 2, 53, 8, 23, 32, 15, 50, 10, 31, 58, 3, 45, 35, 27, 43, 5, 49,
  33, 9, 42, 19, 29, 28, 14, 39, 12, 38, 41, 13, 37, 48, 7, 16, 24, 55, 40, 61,
  26, 17, 0, 1, 60, 51, 30, 4, 22, 25, 54, 21, 56, 59, 6, 63, 57, 62, 11, 36,
  20, 34, 44, 52,
]

function getMixinKey(orig: string): string {
  return MIXIN_KEY_ENC_TAB.map((n) => orig[n]).join('').slice(0, 32)
}

let wbiKeysCache: { imgKey: string; subKey: string; ts: number } | null = null

// 从 nav 接口取 wbi img_key/sub_key（每日轮换，缓存 6 小时）
async function getWbiKeys(): Promise<{ imgKey: string; subKey: string }> {
  if (wbiKeysCache && Date.now() - wbiKeysCache.ts < 6 * 3600 * 1000) {
    return { imgKey: wbiKeysCache.imgKey, subKey: wbiKeysCache.subKey }
  }
  // 不能用 biliFetch：未登录时 nav 返回 code -101 会抛错，但 wbi_img 仍有效
  const resp = await fetch(`${BILI_API}/x/web-interface/nav`, {
    credentials: 'include',
    headers: { Referer: 'https://www.bilibili.com' },
  })
  const json = await parseBiliJson(resp, '/x/web-interface/nav')
  const imgUrl: string = json?.data?.wbi_img?.img_url || ''
  const subUrl: string = json?.data?.wbi_img?.sub_url || ''
  const imgKey = imgUrl.slice(imgUrl.lastIndexOf('/') + 1).split('.')[0]
  const subKey = subUrl.slice(subUrl.lastIndexOf('/') + 1).split('.')[0]
  wbiKeysCache = { imgKey, subKey, ts: Date.now() }
  return { imgKey, subKey }
}

// 对参数做 WBI 签名，返回拼好的 query 字符串（含 wts、w_rid）
async function encodeWbi(params: Record<string, string | number>): Promise<string> {
  const { imgKey, subKey } = await getWbiKeys()
  const mixinKey = getMixinKey(imgKey + subKey)
  const signParams: Record<string, string | number> = { ...params, wts: Math.round(Date.now() / 1000) }
  const query = Object.keys(signParams)
    .sort()
    .map((k) => `${encodeURIComponent(k)}=${encodeURIComponent(String(signParams[k]).replace(/[!'()*]/g, ''))}`)
    .join('&')
  return `${query}&w_rid=${md5(query + mixinKey)}`
}

// ===== 用户信息 =====

export interface UserInfo {
  isLogin: boolean
  mid: number
  uname: string
  face: string
  vipType: number
  vipStatus: number
}

export async function getNavInfo(): Promise<UserInfo> {
  return biliFetch('/x/web-interface/nav')
}

// ===== 搜索 =====

export interface SearchResult {
  bvid: string
  aid: number
  title: string
  author: string
  play: number
  video_review: number
  duration: string
  pubdate: number
  pic: string
  tag: string
  description: string
}

export interface SearchResponse {
  seid: string
  page: number
  pagesize: number
  numResults: number
  numPages: number
  result: SearchResult[]
}

export async function searchVideo(
  keyword: string,
  page = 1,
  pageSize = 20,
): Promise<SearchResponse> {
  // 搜索接口需 WBI 签名，且必须发送与签名完全一致的 query（不能经 URL 再编码）
  const query = await encodeWbi({
    search_type: 'video',
    keyword,
    page,
    page_size: pageSize,
  })
  const resp = await fetch(`${BILI_API}/x/web-interface/wbi/search/type?${query}`, {
    credentials: 'include',
    headers: { Referer: 'https://www.bilibili.com' },
  })
  const data = await parseBiliJson(resp, '/x/web-interface/wbi/search/type')
  if (data.code !== 0) {
    throw new BiliApiError(data.code, data.message, '/x/web-interface/wbi/search/type')
  }
  return data.data as SearchResponse
}

// ===== 搜索 UP主 =====

export interface UserSearchResult {
  type: string
  mid: number
  uname: string
  usign: string
  fans: number
  videos: number
  upic: string
  level: number
  is_live: number
  official_verify?: { type: number; desc: string }
}

export interface UserSearchResponse {
  numResults: number
  numPages: number
  result: UserSearchResult[]
}

// 搜索 UP主：同一 WBI 搜索接口，search_type=bili_user
export async function searchUser(
  keyword: string,
  page = 1,
  pageSize = 20,
): Promise<UserSearchResponse> {
  const query = await encodeWbi({
    search_type: 'bili_user',
    keyword,
    page,
    page_size: pageSize,
  })
  const resp = await fetch(`${BILI_API}/x/web-interface/wbi/search/type?${query}`, {
    credentials: 'include',
    headers: { Referer: 'https://www.bilibili.com' },
  })
  const data = await parseBiliJson(resp, '/x/web-interface/wbi/search/type')
  if (data.code !== 0) {
    throw new BiliApiError(data.code, data.message, '/x/web-interface/wbi/search/type')
  }
  return data.data as UserSearchResponse
}

// ===== UP主 投稿视频 =====

export interface SpaceVideo {
  bvid: string
  aid: number
  title: string
  pic: string
  length: string
  play: number
  created: number
  description: string
  author: string
}

export interface SpaceArcSearchData {
  list: { vlist: SpaceVideo[] }
  page: { pn: number; ps: number; count: number }
}

// UP主 投稿列表：/x/space/wbi/arc/search 同样需 WBI 签名
// 渲染进程（完整 Chromium 指纹 + Cookie）可绕过该接口的 -352 风控
export async function getUserVideos(
  mid: number,
  page = 1,
  pageSize = 30,
  order: 'pubdate' | 'click' = 'pubdate',
): Promise<SpaceArcSearchData> {
  const query = await encodeWbi({ mid, pn: page, ps: pageSize, order, platform: 'web' })
  const resp = await fetch(`${BILI_API}/x/space/wbi/arc/search?${query}`, {
    credentials: 'include',
    headers: { Referer: `https://space.bilibili.com/${mid}/video` },
  })
  const data = await parseBiliJson(resp, '/x/space/wbi/arc/search')
  if (data.code !== 0) {
    throw new BiliApiError(data.code, data.message, '/x/space/wbi/arc/search')
  }
  return data.data as SpaceArcSearchData
}

// ===== 视频详情 =====

export interface VideoOwner {
  mid: number
  name: string
  face: string
}

export interface VideoStat {
  view: number
  danmaku: number
  like: number
  coin: number
  favorite: number
  share: number
}

export interface VideoPage {
  cid: number
  page?: number
  part: string
  duration: number
}

export interface VideoDetail {
  bvid: string
  aid: number
  title: string
  desc: string
  pic: string
  owner: VideoOwner
  stat: VideoStat
  duration: number
  cid: number
  videos: number
  pages: VideoPage[]
  pubdate: number
}

export async function getVideoDetail(bvid: string): Promise<VideoDetail> {
  return biliFetch('/x/web-interface/view', { params: { bvid } })
}

// ===== 评论 =====

export interface ReplyMember {
  mid: string
  uname: string
  avatar: string
}

export interface ReplyContent {
  message: string
}

export interface ReplyItem {
  rpid: number
  ctime: number
  like: number
  rcount: number
  member: ReplyMember
  content: ReplyContent
}

export interface ReplyPage {
  num: number
  size: number
  count: number
  acount: number
}

export interface ReplyResponse {
  page?: ReplyPage
  replies?: ReplyItem[] | null
}

export async function getVideoComments(
  oid: number,
  page = 1,
  pageSize = 20,
): Promise<ReplyResponse> {
  return biliFetch('/x/v2/reply', {
    params: {
      type: 1,
      oid,
      pn: page,
      ps: pageSize,
      sort: 2,
    },
  })
}

// ===== 音频流 =====

export interface AudioStream {
  id: number
  quality: number
  bandwidth: number
  mimeType: string
  codecid: number
  baseUrl: string
  backupUrl: string[]
}

export interface VideoStream {
  id: number
  quality: number
  bandwidth: number
  mimeType: string
  codecid: number
  baseUrl: string
  backupUrl: string[]
  width: number
  height: number
}

export interface PlayUrlData {
  quality: number
  format: string
  dash: {
    audio: AudioStream[]
    video: VideoStream[]
  }
}

/**
 * 获取视频播放地址（含音频流）
 *
 * fnval=16 请求 DASH 格式，可获得独立音频流
 * qn=0 请求最高画质
 */
export async function getPlayUrl(
  bvid: string,
  cid: number,
): Promise<PlayUrlData> {
  return biliFetch('/x/player/playurl', {
    params: {
      bvid,
      cid,
      qn: 0,
      fnver: 0,
      fnval: 16,
      fourk: 1,
    },
  })
}

/**
 * 获取最高品质的音频流 URL
 *
 * B 站音频流 ID 对照：
 * 30216: 64kbps MP3
 * 30232: 132kbps AAC
 * 30280: 192kbps AAC (高品质)
 * 30250: 杜比全景声
 * 30251: Hi-Res 无损 FLAC
 */
export function getBestAudioUrl(playData: PlayUrlData): string {
  const audioStreams = playData.dash.audio
  if (!audioStreams?.length) throw new Error('No audio stream available')

  // 按带宽降序排序，选择最高品质
  const sorted = [...audioStreams].sort((a, b) => b.bandwidth - a.bandwidth)
  return mediaUrl(sorted[0].baseUrl)
}

// ===== 热门/推荐 =====

export interface PopularVideo {
  bvid: string
  aid: number
  title: string
  pic: string
  owner: VideoOwner
  stat: VideoStat
  duration: number
  cid?: number
  pubdate?: number
}

export async function getPopularVideos(ps = 10, pn = 1): Promise<{ list: PopularVideo[] }> {
  return biliFetch('/x/web-interface/popular', { params: { ps, pn } })
}

export async function getRecommendedVideos(ps = 10): Promise<{ item: PopularVideo[] }> {
  return biliFetch('/x/web-interface/index/top/rcmd', { params: { ps } })
}

export const MUSIC_POPULAR_RANK_PAGE = 'https://www.bilibili.com/v/popular/rank/music'

let musicRankPageSourceReady: Promise<void> | null = null

async function fetchBiliPageText(url: string): Promise<string> {
  const resp = await fetch(pageUrl(url), {
    credentials: 'include',
    headers: {
      Referer: 'https://www.bilibili.com',
    },
  })
  if (!resp.ok) throw new Error(`B站页面读取失败：HTTP ${resp.status}`)
  return resp.text()
}

async function ensureMusicPopularRankPageSource(): Promise<void> {
  if (musicRankPageSourceReady) return musicRankPageSourceReady
  musicRankPageSourceReady = (async () => {
    const html = await fetchBiliPageText(MUSIC_POPULAR_RANK_PAGE)
    const scriptMatches = [...html.matchAll(/src="([^"]*popular[^"]*\.js)"/g)]
    const scriptUrl = scriptMatches
      .map((match) => match[1])
      .find((src) => src.includes('/popular.'))
      || scriptMatches[0]?.[1]
    if (!scriptUrl) throw new Error('B站音乐排行榜页面未找到榜单脚本')
    const absoluteScriptUrl = scriptUrl.startsWith('//')
      ? `https:${scriptUrl}`
      : scriptUrl.startsWith('http')
        ? scriptUrl
        : new URL(scriptUrl, MUSIC_POPULAR_RANK_PAGE).toString()
    const script = await fetchBiliPageText(absoluteScriptUrl)
    if (!script.includes('/x/web-interface/ranking/v2')) {
      throw new Error('B站音乐排行榜页面数据源已变化')
    }
  })().catch((error) => {
    musicRankPageSourceReady = null
    throw error
  })
  return musicRankPageSourceReady
}

export async function getMusicPopularRank(): Promise<{ note?: string; list?: PopularVideo[] }> {
  await ensureMusicPopularRankPageSource()
  return biliFetch('/x/web-interface/ranking/v2', {
    params: { rid: 1003, type: 'all', web_location: '333.934', _: Date.now() },
    referer: MUSIC_POPULAR_RANK_PAGE,
  })
}

// 音乐分区推荐流（bilibili.com/c/music 使用的接口），未登录可用，display_id 即页码。
// 旧的 /x/web-interface/dynamic/region?rid=3 已下线（-404），仅作兜底保留。
export async function getMusicRegionFeed(page = 1, pageSize = 20): Promise<{ archives?: any[] }> {
  return biliFetch('/x/web-interface/region/feed/rcmd', {
    params: {
      display_id: page,
      request_cnt: pageSize,
      from_region: 1003,
    },
  })
}

export async function getMusicChannelDynamic(page = 1, pageSize = 20): Promise<{ archives?: PopularVideo[] }> {
  return biliFetch('/x/web-interface/dynamic/region', {
    params: {
      rid: 3,
      pn: page,
      ps: pageSize,
    },
  })
}

// ===== 关注动态 =====

export interface DynamicArchiveModule {
  aid: string
  bvid: string
  cid?: string
  cover: string
  duration_text?: string
  title: string
  desc?: string
  stat?: {
    play?: string
    danmaku?: string
  }
}

export interface DynamicAuthorModule {
  mid: number
  name: string
  face: string
  pub_ts?: number
}

export interface DynamicItem {
  id_str: string
  type: string
  modules?: {
    module_author?: DynamicAuthorModule
    module_dynamic?: {
      major?: {
        type?: string
        archive?: DynamicArchiveModule
      }
    }
  }
}

export interface DynamicFeedData {
  items?: DynamicItem[]
  has_more?: boolean
  offset?: string
}

export async function getFollowingDynamicVideos(
  offset = '',
): Promise<DynamicFeedData> {
  return biliFetch('/x/polymer/web-dynamic/v1/feed/all', {
    params: {
      type: 'video',
      timezone_offset: -480,
      features: 'itemOpusStyle,listOnlyfans,opusBigCover,onlyfansVote,decorationCard',
      offset,
    },
  })
}

// ===== 官方观看历史 =====

export interface HistoryCursor {
  max?: number
  view_at?: number
  business?: string
}

export interface HistoryItem {
  title: string
  author_name: string
  author_mid: number
  cover: string
  duration: number
  progress: number
  view_at: number
  history?: {
    oid?: number
    bvid?: string
    business?: string
    page?: number
    cid?: number
  }
}

export interface HistoryCursorData {
  cursor?: HistoryCursor
  list?: HistoryItem[]
}

export async function getHistoryCursor(
  cursor: HistoryCursor = {},
  pageSize = 30,
): Promise<HistoryCursorData> {
  return biliFetch('/x/web-interface/history/cursor', {
    params: {
      max: cursor.max || 0,
      view_at: cursor.view_at || 0,
      business: cursor.business || '',
      ps: pageSize,
    },
  })
}

// ===== 官方字幕 =====

export interface PlayerSubtitleItem {
  id?: number
  lan: string
  lan_doc: string
  subtitle_url: string
}

export interface BiliSubtitleLine {
  from: number
  to: number
  content: string
}

export interface BiliSubtitleFile {
  body?: BiliSubtitleLine[]
}

export async function getVideoSubtitleList(
  bvid: string,
  cid: string | number,
): Promise<PlayerSubtitleItem[]> {
  const query = await encodeWbi({
    bvid,
    cid,
    isGaiaAvoided: 'false',
    web_location: 1315873,
  })
  const resp = await fetch(`${BILI_API}/x/player/wbi/v2?${query}`, {
    credentials: 'include',
    cache: 'no-store',
    headers: { Referer: `https://www.bilibili.com/video/${bvid}` },
  })
  const payload = await parseBiliJson(resp, '/x/player/wbi/v2')
  if (payload.code !== 0) {
    throw new BiliApiError(payload.code, payload.message, '/x/player/wbi/v2')
  }
  const data = payload.data as { subtitle?: { subtitles?: PlayerSubtitleItem[] } }
  return data.subtitle?.subtitles || []
}

export async function getSubtitleFile(subtitleUrl: string): Promise<BiliSubtitleFile> {
  const url = mediaUrl(toHttpsUrl(subtitleUrl))
  const resp = await fetch(url, {
    credentials: 'include',
    headers: { Referer: 'https://www.bilibili.com' },
  })
  const data = await parseBiliJson(resp, 'subtitle')
  return data as BiliSubtitleFile
}

// ===== 音乐中心 (music.bilibili.com/pc/music-center 同源数据) =====

// 综合榜每项的关联可播放稿件（顶层 bvid 是 music-metadata 伪 id，不可 view）
export interface MusicCenterRelatedArchive {
  aid: string
  bvid: string
  cid: string
  cover: string
  title: string
  duration?: number
}

// 音乐中心曲目（综合榜 / 新歌）
// 新歌：顶层 bvid 即可播放稿件；综合榜：需取 related_archive.bvid
export interface MusicCenterItem {
  music_id: string
  music_title: string
  author: string
  bvid: string
  aid: string
  cid: string
  cover: string
  album?: string
  score?: number
  total_vv?: number
  publish_time?: string
  related_archive?: MusicCenterRelatedArchive
}

// 综合热歌榜（无需 WBI / csrf）
export async function getMusicComprehensiveRank(ps = 30): Promise<MusicCenterItem[]> {
  const data = await biliFetch<{ list: MusicCenterItem[] }>(
    '/x/centralization/interface/music/comprehensive/web/rank',
    { params: { pn: 1, ps } },
  )
  return data.list || []
}

// 新歌速递
export async function getNewMusic(): Promise<MusicCenterItem[]> {
  const data = await biliFetch<{ list: MusicCenterItem[] }>('/x/centralization/interface/new/music')
  return data.list || []
}

// ===== 收藏夹 =====

export interface FavoriteFolder {
  id: number
  title: string
  media_count: number
  cover?: string
  intro?: string
  mtime?: number
}

export async function getFavoriteFolders(mid: number): Promise<{ count: number; list: FavoriteFolder[] }> {
  if (window.electronAPI?.biliApi) return window.electronAPI.biliApi.favorites(mid)
  return biliFetch('/x/v3/fav/folder/created/list-all', { params: { up_mid: mid } })
}

export interface FavoriteMediaUpper {
  mid: number
  name: string
  face: string
}

export interface FavoriteMedia {
  id: number
  type: number
  title: string
  cover: string
  intro: string
  page: number
  duration: number
  upper?: FavoriteMediaUpper
  bvid?: string
  bv_id?: string
  cnt_info?: {
    collect?: number
    play?: number
    danmaku?: number
  }
  // 投稿时间 / 收藏时间（Unix 秒）
  pubtime?: number
  ctime?: number
  fav_time?: number
}

export interface FavoriteMediaList {
  info?: FavoriteFolder
  medias?: FavoriteMedia[]
  has_more?: boolean
}

export async function getFavoriteFolderMedias(
  mediaId: number,
  page = 1,
  pageSize = 40,
): Promise<FavoriteMediaList> {
  return biliFetch('/x/v3/fav/resource/list', {
    params: {
      media_id: mediaId,
      pn: page,
      ps: pageSize,
      keyword: '',
      order: 'mtime',
      type: 0,
      tid: 0,
      platform: 'web',
    },
  })
}

export async function addVideoToFavoriteFolder(rid: number, mediaId: number): Promise<void> {
  if (window.electronAPI?.biliApi) {
    await window.electronAPI.biliApi.favoriteResourceDeal(rid, mediaId)
    return
  }
  throw new Error('当前环境暂不支持写入 B站收藏夹，请在桌面端登录后重试。')
}

// ===== 完整流程：搜索 → 详情 → 音频 =====

export interface TrackSource {
  bvid: string
  aid: number
  cid: number
  title: string
  artist: string
  coverUrl: string
  duration: number
  audioUrl: string
  audioQuality: number
  audioMimeType: string
}

/**
 * 一键从 B 站视频提取音频源
 *
 * 流程：搜索关键词 → 获取视频详情 → 获取音频流 → 返回 TrackSource
 */
export async function extractAudioFromSearch(
  keyword: string,
  index = 0,
): Promise<TrackSource> {
  const searchResult = await searchVideo(keyword, 1, 10)
  if (!searchResult.result?.length) {
    throw new Error(`未找到相关视频: ${keyword}`)
  }

  const video = searchResult.result[index]
  return extractAudioFromVideo(video.bvid)
}

/**
 * 从指定 BV 号提取音频源
 *
 * fallback：音乐中心曲目的顶层 avid+cid。部分曲目的 bvid 稿件已不存在
 * （/x/web-interface/view 返回 -404），但其音乐原生流可经 avid+cid 直取。
 */
export async function extractAudioFromVideo(
  bvid: string,
  fallback?: { aid?: string | number; cid?: string | number },
): Promise<TrackSource> {
  try {
    const detail = await getVideoDetail(bvid)
    const playCid = fallback?.cid || detail.cid
    let playData: PlayUrlData
    try {
      playData = await getPlayUrl(bvid, Number(playCid))
    } catch {
      playData = await biliFetch<PlayUrlData>('/x/player/playurl', {
        params: { avid: detail.aid, cid: playCid, qn: 0, fnver: 0, fnval: 16, fourk: 1 },
      })
    }
    const audioUrl = getBestAudioUrl(playData)

    const bestAudio = [...playData.dash.audio].sort((a, b) => b.bandwidth - a.bandwidth)[0]

    return {
      bvid: detail.bvid,
      aid: detail.aid,
      cid: Number(playCid) || detail.cid,
      title: detail.title,
      artist: detail.owner.name,
      coverUrl: toHttpsUrl(detail.pic),
      duration: detail.duration,
      audioUrl,
      audioQuality: bestAudio.quality,
      audioMimeType: bestAudio.mimeType,
    }
  } catch (e) {
    if (fallback?.aid && fallback?.cid) {
      return extractAudioByAvidCid(fallback.aid, fallback.cid, bvid)
    }
    throw e
  }
}

/**
 * 用 avid + cid 直取音频流（bvid 稿件 -404 时的回退）
 *
 * 不经 view 接口，故 title/artist/cover 留空，由调用方保留已有展示信息。
 */
async function extractAudioByAvidCid(
  aid: string | number,
  cid: string | number,
  bvid = '',
): Promise<TrackSource> {
  const playData = await biliFetch<PlayUrlData>('/x/player/playurl', {
    params: { avid: aid, cid, qn: 0, fnver: 0, fnval: 16, fourk: 1 },
  })
  const audioStreams = playData.dash?.audio
  if (!audioStreams?.length) throw new Error('No audio stream available')
  const bestAudio = [...audioStreams].sort((a, b) => b.bandwidth - a.bandwidth)[0]

  return {
    bvid,
    aid: Number(aid) || 0,
    cid: Number(cid) || 0,
    title: '',
    artist: '',
    coverUrl: '',
    duration: 0,
    audioUrl: mediaUrl(bestAudio.baseUrl),
    audioQuality: bestAudio.quality,
    audioMimeType: bestAudio.mimeType,
  }
}

// ===== 扫码登录 =====

export interface QrCodeData {
  url: string
  qrcodeKey: string
}

export interface QrPollResult {
  code: number
  status: number
  message: string
  url: string
}

/**
 * 生成扫码登录二维码
 */
export async function generateQrCode(): Promise<QrCodeData> {
  const resp = await fetch(`${BILI_PASSPORT}/x/passport-login/web/qrcode/generate`, {
    credentials: 'include',
    headers: { Referer: 'https://passport.bilibili.com/login' },
  })
  const data = await parseBiliJson(resp, 'qrGenerate')
  if (data.code !== 0) {
    throw new BiliApiError(data.code, data.message, 'qrGenerate')
  }
  return {
    url: data.data.url,
    qrcodeKey: data.data.qrcode_key,
  }
}

/**
 * 轮询二维码扫描状态
 *
 * status:
 * 86100 = 未扫码
 * 86090 = 已扫码未确认
 * 0     = 登录成功
 */
export async function pollQrCode(qrcodeKey: string): Promise<QrPollResult> {
  const resp = await fetch(
    `${BILI_PASSPORT}/x/passport-login/web/qrcode/poll?qrcode_key=${qrcodeKey}`,
    {
      credentials: 'include',
      headers: { Referer: 'https://passport.bilibili.com/login' },
    },
  )
  const data = await parseBiliJson(resp, 'qrPoll')
  // 外层 code 是 API 结果，内层 data.code 才是扫码状态
  return {
    code: data.data?.code ?? data.code,
    status: data.data?.code ?? data.code,
    message: data.data?.message || data.message,
    url: data.data?.url || '',
  }
}

// ===== 密码 / 短信登录（安卓 / 浏览器环境；Electron 走主进程） =====

export interface LoginCaptchaParams {
  token: string
  gt: string
  challenge: string
}

export interface LoginCaptchaResult {
  token: string
  challenge: string
  validate: string
  seccode: string
}

export interface LoginOutcome {
  ok: boolean
  status: number
  message: string
  url: string
}

async function passportRequest(path: string, form?: Record<string, string>): Promise<any> {
  const resp = await fetch(`${BILI_PASSPORT}${path}`, {
    method: form ? 'POST' : 'GET',
    credentials: 'include',
    headers: {
      Referer: 'https://passport.bilibili.com/login',
      ...(form ? { 'Content-Type': 'application/x-www-form-urlencoded;charset=UTF-8' } : {}),
    },
    body: form ? new URLSearchParams(form).toString() : undefined,
  })
  const data = await parseBiliJson(resp, path)
  if (data.code !== 0) {
    // 登录相关提示直接展示 B站原文（已是中文），不拼接调试信息
    const error = new BiliApiError(data.code, data.message, path)
    error.message = data.message || `登录失败（${data.code}）`
    throw error
  }
  return data.data ?? {}
}

function toLoginOutcome(data: any): LoginOutcome {
  const status = Number(data?.status ?? 0)
  return { ok: status === 0, status, message: String(data?.message || ''), url: String(data?.url || '') }
}

function captchaForm(captcha: LoginCaptchaResult): Record<string, string> {
  return { token: captcha.token, challenge: captcha.challenge, validate: captcha.validate, seccode: captcha.seccode }
}

export async function getLoginCaptcha(): Promise<LoginCaptchaParams> {
  const data = await passportRequest('/x/passport-login/captcha?source=main_web')
  return { token: data.token || '', gt: data.geetest?.gt || '', challenge: data.geetest?.challenge || '' }
}

export async function passwordLogin(username: string, password: string, captcha: LoginCaptchaResult): Promise<LoginOutcome> {
  const key = await passportRequest('/x/passport-login/web/key')
  const { rsaEncryptPkcs1 } = await import('@/utils/rsa')
  const data = await passportRequest('/x/passport-login/web/login', {
    source: 'main-fe-header',
    username,
    password: rsaEncryptPkcs1(key.key, key.hash + password),
    keep: '0',
    go_url: 'https://www.bilibili.com',
    ...captchaForm(captcha),
  })
  return toLoginOutcome(data)
}

export async function getSmsCountries(): Promise<Array<{ code: string; name: string }>> {
  const data = await passportRequest('/x/passport-login/web/country')
  return (Array.isArray(data.list) ? data.list : []).map((c: any) => ({ code: String(c.country_code), name: String(c.cname) }))
}

export async function sendSmsCode(cid: string, tel: string, captcha: LoginCaptchaResult): Promise<{ captchaKey: string }> {
  const data = await passportRequest('/x/passport-login/web/sms/send', {
    cid,
    tel,
    source: 'main_web',
    ...captchaForm(captcha),
  })
  return { captchaKey: data.captcha_key || '' }
}

export async function smsLogin(cid: string, tel: string, code: string, captchaKey: string): Promise<LoginOutcome> {
  const data = await passportRequest('/x/passport-login/web/login/sms', {
    cid,
    tel,
    code,
    source: 'main_web',
    captcha_key: captchaKey,
    keep: 'true',
    go_url: 'https://www.bilibili.com',
  })
  return toLoginOutcome(data)
}
