import { ipcMain, net, app, session } from 'electron'
import crypto from 'crypto'
import path from 'path'
import fs from 'fs/promises'

const BILI_API = 'https://api.bilibili.com'
const BILI_PASSPORT = 'https://passport.bilibili.com'
const BILI_REFERER = 'https://www.bilibili.com'

// ===== IPC Handlers =====

export function registerBiliApiHandlers() {
  // 搜索视频
  ipcMain.handle('bili:search', async (_event, keyword: string, page = 1, pageSize = 20) => {
    return fetchBiliApi(`/x/web-interface/search/type?search_type=video&keyword=${encodeURIComponent(keyword)}&page=${page}&pagesize=${pageSize}`)
  })

  // 视频详情
  ipcMain.handle('bili:videoDetail', async (_event, bvid: string) => {
    return fetchBiliApi(`/x/web-interface/view?bvid=${bvid}`)
  })

  // 音频流地址
  ipcMain.handle('bili:playUrl', async (_event, bvid: string, cid: number) => {
    return fetchBiliApi(`/x/player/playurl?bvid=${bvid}&cid=${cid}&qn=0&fnver=0&fnval=16&fourk=1`)
  })

  // 用户信息（登录状态）
  ipcMain.handle('bili:nav', async () => {
    return fetchBiliApi('/x/web-interface/nav')
  })

  // 热门视频
  ipcMain.handle('bili:popular', async (_event, ps = 10, pn = 1) => {
    return fetchBiliApi(`/x/web-interface/popular?ps=${ps}&pn=${pn}`)
  })

  // 推荐视频
  ipcMain.handle('bili:recommend', async (_event, ps = 10) => {
    return fetchBiliApi(`/x/web-interface/index/top/rcmd?ps=${ps}`)
  })

  // 收藏夹列表
  ipcMain.handle('bili:favorites', async (_event, mid: number) => {
    return fetchBiliApi(`/x/v3/fav/folder/created/list-all?up_mid=${mid}`)
  })

  // 添加视频到收藏夹
  ipcMain.handle('bili:favoriteResourceDeal', async (_event, rid: number, mediaId: number) => {
    if (!Number.isFinite(rid) || !Number.isFinite(mediaId)) {
      throw createBiliError(-1, '收藏参数无效', 'bili:favoriteResourceDeal')
    }
    const cookies = await session.defaultSession.cookies.get({ url: BILI_API })
    const biliJct = cookies.find(c => c.name === 'bili_jct')?.value || ''
    if (!biliJct) throw createBiliError(-101, '需要先登录 Bilibili', 'bili:favoriteResourceDeal')
    return postBiliApi('/x/v3/fav/resource/deal', {
      rid: String(rid),
      type: '2',
      add_media_ids: String(mediaId),
      del_media_ids: '',
      csrf: biliJct,
    })
  })

  // 下载音频文件到本地
  ipcMain.handle('bili:downloadAudio', async (_event, audioUrl: string, filename: string) => {
    const downloadDir = path.join(app.getPath('userData'), 'downloads')
    await fs.mkdir(downloadDir, { recursive: true })
    const filePath = path.join(downloadDir, filename)

    const response = await net.fetch(audioUrl, {
      headers: { Referer: BILI_REFERER },
    })

    if (!response.ok) throw new Error(`Download failed: ${response.status}`)

    const buffer = Buffer.from(await response.arrayBuffer())
    await fs.writeFile(filePath, buffer)

    return { filePath, size: buffer.length }
  })

  // 提取完整音频源（一键流程）
  ipcMain.handle('bili:extractAudio', async (_event, bvid: string) => {
    const detail = await fetchBiliApi(`/x/web-interface/view?bvid=${bvid}`)
    const playData = await fetchBiliApi(`/x/player/playurl?bvid=${bvid}&cid=${detail.cid}&qn=0&fnver=0&fnval=16&fourk=1`)

    const audioStreams = playData.dash?.audio || []
    if (!audioStreams.length) throw new Error('No audio stream available')

    const bestAudio = [...audioStreams].sort((a, b) => b.bandwidth - a.bandwidth)[0]

    return {
      bvid: detail.bvid,
      aid: detail.aid,
      cid: detail.cid,
      title: detail.title,
      artist: detail.owner?.name,
      coverUrl: detail.pic,
      duration: detail.duration,
      audioUrl: bestAudio.baseUrl,
      audioQuality: bestAudio.quality,
      audioMimeType: bestAudio.mimeType,
      bandwidth: bestAudio.bandwidth,
    }
  })

  // ===== 扫码登录 =====

  // 生成二维码
  ipcMain.handle('bili:qrGenerate', async () => {
    const url = `${BILI_PASSPORT}/x/passport-login/web/qrcode/generate`
    const response = await net.fetch(url, {
      headers: { Referer: `${BILI_PASSPORT}/login` },
    })
    const data = await response.json()

    if (data.code !== 0) {
      throw createBiliError(data.code, data.message, 'bili:qrGenerate')
    }

    return {
      url: data.data.url,
      qrcodeKey: data.data.qrcode_key,
    }
  })

  // 轮询二维码状态
  ipcMain.handle('bili:qrPoll', async (_event, qrcodeKey: string) => {
    const url = `${BILI_PASSPORT}/x/passport-login/web/qrcode/poll?qrcode_key=${qrcodeKey}`
    const response = await net.fetch(url, {
      headers: { Referer: `${BILI_PASSPORT}/login` },
      redirect: 'manual',
    })

    const httpStatus = response.status
    const setCookieHeaders = response.headers.getSetCookie?.() || []
    const isRedirect = httpStatus === 302 || httpStatus === 301

    if (isRedirect && setCookieHeaders.length > 0) {
      for (const cookieStr of setCookieHeaders) {
        try {
          await session.defaultSession.cookies.set({
            url: BILI_API,
            name: parseCookieName(cookieStr),
            value: parseCookieValue(cookieStr),
            domain: '.bilibili.com',
            path: '/',
            secure: true,
            httpOnly: true,
          })
        } catch {
        }
      }
      return {
        code: 0,
        status: 0,
        message: '登录成功',
        url: response.headers.get('Location') || '',
      }
    }

    const text = await response.text()
    let data: any
    try {
      data = JSON.parse(text)
    } catch {
      return { code: -1, status: -1, message: 'unknown', url: '' }
    }

    // B站 poll 响应：外层 code 表示 API 调用结果，
    // 内层 data.code 才是扫码状态（86101=未扫码, 86090=已扫码, 0=成功）
    return {
      code: data.data?.code ?? data.code,
      status: data.data?.code ?? data.code,
      message: data.data?.message || data.message,
      url: data.data?.url || '',
    }
  })

  // ===== 密码 / 短信登录 =====
  // 两种方式都需先过极验（geetest）人机验证：渲染层拿 captcha 参数弹出极验，
  // 用户完成后把 challenge/validate/seccode 交回，这里再提交登录或发短信。

  // 申请极验参数
  ipcMain.handle('bili:loginCaptcha', async () => {
    await ensureBuvid()
    const data = await passportRequest('/x/passport-login/captcha?source=main_web')
    return {
      token: String(data.token || ''),
      gt: String(data.geetest?.gt || ''),
      challenge: String(data.geetest?.challenge || ''),
    }
  })

  // 账号密码登录：密码需用 B站下发的 RSA 公钥加密（hash + 明文密码）
  ipcMain.handle('bili:passwordLogin', async (_event, username: string, password: string, captcha: LoginCaptchaResult) => {
    await ensureBuvid()
    const key = await passportRequest('/x/passport-login/web/key')
    const encrypted = crypto.publicEncrypt(
      { key: String(key.key), padding: crypto.constants.RSA_PKCS1_PADDING },
      Buffer.from(String(key.hash) + String(password)),
    ).toString('base64')
    const data = await passportRequest('/x/passport-login/web/login', {
      source: 'main-fe-header',
      username: String(username),
      password: encrypted,
      keep: '0',
      go_url: BILI_REFERER,
      ...captchaForm(captcha),
    })
    return loginOutcome(data)
  })

  // 短信登录：国家/地区区号列表
  ipcMain.handle('bili:smsCountries', async () => {
    const data = await passportRequest('/x/passport-login/web/country')
    return (Array.isArray(data.list) ? data.list : []).map((c: any) => ({
      code: String(c.country_code),
      name: String(c.cname),
    }))
  })

  // 发送短信验证码，返回后续登录所需的 captcha_key
  ipcMain.handle('bili:smsSend', async (_event, cid: string, tel: string, captcha: LoginCaptchaResult) => {
    await ensureBuvid()
    const data = await passportRequest('/x/passport-login/web/sms/send', {
      cid: String(cid),
      tel: String(tel),
      source: 'main_web',
      ...captchaForm(captcha),
    })
    return { captchaKey: String(data.captcha_key || '') }
  })

  // 短信验证码登录
  ipcMain.handle('bili:smsLogin', async (_event, cid: string, tel: string, code: string, captchaKey: string) => {
    const data = await passportRequest('/x/passport-login/web/login/sms', {
      cid: String(cid),
      tel: String(tel),
      code: String(code),
      source: 'main_web',
      captcha_key: String(captchaKey),
      keep: 'true',
      go_url: BILI_REFERER,
    })
    return loginOutcome(data)
  })

  // 获取当前 Cookie 中的登录状态
  ipcMain.handle('bili:getCookies', async () => {
    const cookies = await session.defaultSession.cookies.get({ domain: '.bilibili.com' })
    const sessdata = cookies.find(c => c.name === 'SESSDATA')
    const biliJct = cookies.find(c => c.name === 'bili_jct')
    const dedeUserId = cookies.find(c => c.name === 'DedeUserID')

    return {
      isLoggedIn: !!(sessdata && biliJct && dedeUserId),
      sessdata: sessdata?.value || '',
      biliJct: biliJct?.value || '',
      dedeUserId: dedeUserId?.value || '',
    }
  })

  // 退出登录（清除 Cookie）
  ipcMain.handle('bili:logout', async () => {
    await session.defaultSession.cookies.remove(BILI_API, 'SESSDATA')
    await session.defaultSession.cookies.remove(BILI_API, 'bili_jct')
    await session.defaultSession.cookies.remove(BILI_API, 'DedeUserID')
    await session.defaultSession.cookies.remove(BILI_API, 'DedeUserID__ckMd5')
    return { success: true }
  })
}

// ===== Passport 登录辅助 =====

interface LoginCaptchaResult {
  token: string
  challenge: string
  validate: string
  seccode: string
}

function captchaForm(captcha: LoginCaptchaResult): Record<string, string> {
  return {
    token: String(captcha?.token || ''),
    challenge: String(captcha?.challenge || ''),
    validate: String(captcha?.validate || ''),
    seccode: String(captcha?.seccode || ''),
  }
}

// data.status：0 成功；非 0 多为风控（需手机号二次验证），附带验证页 url
function loginOutcome(data: any) {
  const status = Number(data?.status ?? 0)
  return {
    ok: status === 0,
    status,
    message: String(data?.message || ''),
    url: String(data?.url || ''),
  }
}

async function cookieHeaderFor(url: string) {
  const cookies = await session.defaultSession.cookies.get({ url })
  return cookies.map(c => `${c.name}=${c.value}`).join('; ')
}

// 把响应里的 Set-Cookie 写入 session，保留过期时间（否则会变成会话 Cookie，重启即丢失）
async function storeSetCookies(setCookies: string[]) {
  for (const raw of setCookies) {
    const [pair, ...attrs] = raw.split(';')
    const eq = pair.indexOf('=')
    if (eq <= 0) continue
    const cookie: Electron.CookiesSetDetails = {
      url: BILI_REFERER,
      name: pair.slice(0, eq).trim(),
      value: pair.slice(eq + 1).trim(),
      domain: '.bilibili.com',
      path: '/',
      secure: true,
    }
    for (const attr of attrs) {
      const [k, ...v] = attr.split('=')
      const name = k.trim().toLowerCase()
      const value = v.join('=').trim()
      if (name === 'httponly') cookie.httpOnly = true
      else if (name === 'path' && value) cookie.path = value
      else if (name === 'max-age' && Number.isFinite(Number(value))) cookie.expirationDate = Date.now() / 1000 + Number(value)
      else if (name === 'expires' && !cookie.expirationDate) {
        const ts = Date.parse(value)
        if (Number.isFinite(ts)) cookie.expirationDate = ts / 1000
      }
    }
    try {
      await session.defaultSession.cookies.set(cookie)
    } catch {
      // 单个 Cookie 写入失败不影响其余
    }
  }
}

// B站多数接口（登录、推荐、排行榜）风控会校验设备指纹 Cookie（buvid3/buvid4），缺失时先向 B站申请。
// 新安装 / 未登录时没有这组 Cookie，首页推荐会直接 412，因此启动时也调用一次。
export async function ensureBuvid() {
  const existing = await session.defaultSession.cookies.get({ url: BILI_REFERER, name: 'buvid3' })
  if (existing.length) return
  try {
    const response = await net.fetch(`${BILI_API}/x/frontend/finger/spi`, { headers: { Referer: BILI_REFERER } })
    const data = await response.json()
    const expirationDate = Date.now() / 1000 + 365 * 24 * 3600
    const pairs: Array<[string, unknown]> = [['buvid3', data?.data?.b_3], ['buvid4', data?.data?.b_4]]
    for (const [name, value] of pairs) {
      if (!value) continue
      await session.defaultSession.cookies.set({
        url: BILI_REFERER, name, value: String(value), domain: '.bilibili.com', path: '/', secure: true, expirationDate,
      })
    }
  } catch {
    // 拿不到指纹也继续尝试登录，由接口返回具体错误
  }
}

// 请求 passport 接口（有 form 时为 POST），自动携带并回写 Cookie，code 非 0 抛出带 code 的错误
async function passportRequest(urlPath: string, form?: Record<string, string>): Promise<any> {
  const url = `${BILI_PASSPORT}${urlPath}`
  const headers: Record<string, string> = { Referer: `${BILI_PASSPORT}/login` }
  const cookieHeader = await cookieHeaderFor(url)
  if (cookieHeader) headers['Cookie'] = cookieHeader
  if (form) headers['Content-Type'] = 'application/x-www-form-urlencoded;charset=UTF-8'

  const response = await net.fetch(url, {
    method: form ? 'POST' : 'GET',
    headers,
    body: form ? new URLSearchParams(form).toString() : undefined,
  })
  await storeSetCookies(response.headers.getSetCookie?.() || [])
  const data = await response.json()
  if (data.code !== 0) {
    throw createBiliError(data.code, data.message, urlPath)
  }
  return data.data ?? {}
}

// ===== BiliBili API Fetch Helper =====

async function fetchBiliApi(urlPath: string): Promise<any> {
  const url = `${BILI_API}${urlPath}`
  // 从 session 中获取 Cookie，确保 API 请求携带登录态
  const cookies = await session.defaultSession.cookies.get({ url: BILI_API })
  const cookieHeader = cookies.map(c => `${c.name}=${c.value}`).join('; ')

  const headers: Record<string, string> = {
    Referer: BILI_REFERER,
    Origin: 'https://www.bilibili.com',
  }
  if (cookieHeader) {
    headers['Cookie'] = cookieHeader
  }

  const response = await net.fetch(url, { headers })
  const data = await response.json()

  if (data.code !== 0) {
    throw createBiliError(data.code, data.message, urlPath)
  }

  return data.data
}

// ===== Cookie 解析辅助 =====

function parseCookieName(setCookie: string): string {
  const pair = setCookie.split(';')[0]
  return pair.split('=')[0].trim()
}

function parseCookieValue(setCookie: string): string {
  const pair = setCookie.split(';')[0]
  return pair.split('=').slice(1).join('=').trim()
}

async function postBiliApi(urlPath: string, body: Record<string, string>): Promise<any> {
  const url = `${BILI_API}${urlPath}`
  const cookies = await session.defaultSession.cookies.get({ url: BILI_API })
  const cookieHeader = cookies.map(c => `${c.name}=${c.value}`).join('; ')
  const form = new URLSearchParams(body)

  const headers: Record<string, string> = {
    Referer: BILI_REFERER,
    Origin: 'https://www.bilibili.com',
    'Content-Type': 'application/x-www-form-urlencoded;charset=UTF-8',
  }
  if (cookieHeader) {
    headers['Cookie'] = cookieHeader
  }

  const response = await net.fetch(url, {
    method: 'POST',
    headers,
    body: form.toString(),
  })
  const data = await response.json()

  if (data.code !== 0) {
    throw createBiliError(data.code, data.message, urlPath)
  }

  return data.data
}

function createBiliError(code: number, message: string, path?: string): Error & { code?: number; path?: string } {
  const error = new Error(message || `Bilibili API error: ${code}`) as Error & { code?: number; path?: string }
  error.code = code
  if (path) error.path = path
  return error
}
