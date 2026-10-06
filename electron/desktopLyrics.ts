import { app, BrowserWindow, ipcMain, screen } from 'electron'
import fs from 'fs'
import path from 'path'

/**
 * 桌面歌词窗口（主进程）
 *
 * 歌词数据与播放进度由主窗口渲染层推送（复用其歌词匹配与缓存），主进程只负责
 * 透明置顶窗口的生命周期、位置/锁定/字号的持久化，以及在两端之间转发消息。
 * 窗口内自行按 performance.now() 推算播放时间并定位当前行，IPC 只需低频同步进度。
 */

type PlayerCommand = 'toggle-play' | 'next' | 'prev'

interface DesktopLyricLine {
  time: number
  text: string
}

interface DesktopLyricsContent {
  hasTrack: boolean
  title: string
  artist: string
  synced: boolean
  instrumental: boolean
  lines: DesktopLyricLine[]
}

interface DesktopLyricsPlayback {
  time: number
  playing: boolean
}

interface DesktopLyricsPrefs {
  x?: number
  y?: number
  locked: boolean
  fontSize: number
}

interface UnlockRect {
  x: number
  y: number
  width: number
  height: number
}

interface DesktopLyricsOptions {
  getMainWindow: () => BrowserWindow | null
  sendPlayerCommand: (command: PlayerCommand) => void
  isHarmonyOS: boolean
}

const MIN_FONT_SIZE = 20
const MAX_FONT_SIZE = 56
const DEFAULT_FONT_SIZE = 32
const HOVER_POLL_MS = 120

let lyricsWindow: BrowserWindow | null = null
let options: DesktopLyricsOptions | null = null
let prefs: DesktopLyricsPrefs = { locked: false, fontSize: DEFAULT_FONT_SIZE }
let content: DesktopLyricsContent = {
  hasTrack: false,
  title: '',
  artist: '',
  synced: false,
  instrumental: false,
  lines: [],
}
let playback: DesktopLyricsPlayback = { time: 0, playing: false }
let unlockRect: UnlockRect | null = null
let hoverTimer: ReturnType<typeof setInterval> | null = null
let lastHover = false
let ignoringMouse = false
let savePrefsTimer: ReturnType<typeof setTimeout> | null = null

function prefsFile() {
  return path.join(app.getPath('userData'), 'desktop-lyrics.json')
}

function clampFontSize(value: unknown) {
  const size = Number(value)
  if (!Number.isFinite(size)) return DEFAULT_FONT_SIZE
  return Math.round(Math.min(MAX_FONT_SIZE, Math.max(MIN_FONT_SIZE, size)))
}

function loadPrefs(): DesktopLyricsPrefs {
  try {
    const parsed = JSON.parse(fs.readFileSync(prefsFile(), 'utf8'))
    return {
      x: Number.isFinite(parsed?.x) ? parsed.x : undefined,
      y: Number.isFinite(parsed?.y) ? parsed.y : undefined,
      locked: Boolean(parsed?.locked),
      fontSize: clampFontSize(parsed?.fontSize),
    }
  } catch {
    return { locked: false, fontSize: DEFAULT_FONT_SIZE }
  }
}

function savePrefs() {
  if (savePrefsTimer) clearTimeout(savePrefsTimer)
  savePrefsTimer = setTimeout(() => {
    savePrefsTimer = null
    try {
      fs.mkdirSync(path.dirname(prefsFile()), { recursive: true })
      fs.writeFileSync(prefsFile(), JSON.stringify(prefs, null, 2))
    } catch {
      // 持久化失败不影响歌词显示
    }
  }, 400)
}

// 窗口高度随字号变化：工具栏 + 当前行 + 下一行预告 + 内边距
function windowHeightFor(fontSize: number) {
  return Math.round(40 + fontSize * 1.4 + fontSize * 0.62 * 1.4 + 24)
}

function initialBounds() {
  const height = windowHeightFor(prefs.fontSize)
  const { workArea } = screen.getPrimaryDisplay()
  // 窗口不可手动缩放（透明窗口在部分平台缩放异常），宽度不持久化，避免缩放屏取整导致逐次漂移
  const width = Math.round(Math.min(1000, workArea.width - 80))
  if (prefs.x !== undefined && prefs.y !== undefined) {
    const center = { x: prefs.x + width / 2, y: prefs.y + height / 2 }
    // 保存的位置所在显示器已移除（如拔掉副屏）时回退到默认位置
    const visible = screen.getAllDisplays().some(({ workArea: area }) =>
      center.x >= area.x && center.x <= area.x + area.width && center.y >= area.y && center.y <= area.y + area.height)
    if (visible) return { x: Math.round(prefs.x), y: Math.round(prefs.y), width, height }
  }
  return {
    x: Math.round(workArea.x + (workArea.width - width) / 2),
    y: Math.round(workArea.y + workArea.height - height - 48),
    width,
    height,
  }
}

function setIgnoreMouse(ignore: boolean) {
  if (!lyricsWindow || ignoringMouse === ignore) return
  ignoringMouse = ignore
  lyricsWindow.setIgnoreMouseEvents(ignore)
}

// 透明窗口的拖拽区收不到 hover 事件，锁定后又要鼠标穿透，因此由主进程轮询光标位置：
// 判断悬停状态，并在锁定时仅让「解锁」按钮区域接收点击。
function pollHover() {
  if (!lyricsWindow || !lyricsWindow.isVisible()) return
  const point = screen.getCursorScreenPoint()
  const bounds = lyricsWindow.getBounds()
  const inside = point.x >= bounds.x && point.x < bounds.x + bounds.width
    && point.y >= bounds.y && point.y < bounds.y + bounds.height
  if (inside !== lastHover) {
    lastHover = inside
    lyricsWindow.webContents.send('desktop-lyrics:hover', inside)
  }
  if (!prefs.locked) {
    setIgnoreMouse(false)
    return
  }
  const overUnlock = inside && unlockRect !== null
    && point.x >= bounds.x + unlockRect.x && point.x < bounds.x + unlockRect.x + unlockRect.width
    && point.y >= bounds.y + unlockRect.y && point.y < bounds.y + unlockRect.y + unlockRect.height
  setIgnoreMouse(!overUnlock)
}

function sendPrefs() {
  lyricsWindow?.webContents.send('desktop-lyrics:prefs', { locked: prefs.locked, fontSize: prefs.fontSize })
}

function createLyricsWindow() {
  if (lyricsWindow) return lyricsWindow
  const bounds = initialBounds()
  lastHover = false
  ignoringMouse = false
  lyricsWindow = new BrowserWindow({
    ...bounds,
    show: false,
    frame: false,
    transparent: true,
    backgroundColor: '#00000000',
    hasShadow: false,
    resizable: false,
    minimizable: false,
    maximizable: false,
    fullscreenable: false,
    skipTaskbar: true,
    alwaysOnTop: true,
    webPreferences: {
      nodeIntegration: true,
      contextIsolation: false,
    },
  })
  lyricsWindow.setAlwaysOnTop(true, 'screen-saver')
  if (process.platform === 'darwin') lyricsWindow.setVisibleOnAllWorkspaces(true, { visibleOnFullScreen: true })
  lyricsWindow.loadURL(`data:text/html;charset=utf-8,${encodeURIComponent(getDesktopLyricsHtml())}`)
  lyricsWindow.once('ready-to-show', () => {
    lyricsWindow?.showInactive()
    if (prefs.locked) setIgnoreMouse(true)
  })
  lyricsWindow.on('moved', () => {
    if (!lyricsWindow) return
    const { x, y } = lyricsWindow.getBounds()
    prefs = { ...prefs, x, y }
    savePrefs()
  })
  lyricsWindow.on('closed', () => {
    lyricsWindow = null
    unlockRect = null
    if (hoverTimer) clearInterval(hoverTimer)
    hoverTimer = null
  })
  hoverTimer = setInterval(pollHover, HOVER_POLL_MS)
  return lyricsWindow
}

export function destroyDesktopLyricsWindow() {
  lyricsWindow?.destroy()
}

function setFontSize(value: unknown) {
  const fontSize = clampFontSize(value)
  if (fontSize === prefs.fontSize) return
  prefs = { ...prefs, fontSize }
  if (lyricsWindow) {
    // 以窗口底边为锚点调整高度，避免贴底放置时向下溢出屏幕
    // 只改 y/height：整体 setBounds 在缩放屏上会因取整让宽度逐次漂移
    const bounds = lyricsWindow.getBounds()
    const height = windowHeightFor(fontSize)
    lyricsWindow.setBounds({ y: bounds.y + bounds.height - height, height })
    const next = lyricsWindow.getBounds()
    prefs = { ...prefs, x: next.x, y: next.y }
  }
  savePrefs()
  sendPrefs()
}

function sanitizeContent(raw: unknown): DesktopLyricsContent {
  const value = (raw && typeof raw === 'object' ? raw : {}) as Record<string, unknown>
  const lines = Array.isArray(value.lines)
    ? value.lines
      .slice(0, 3000)
      .map((line) => ({ time: Number((line as DesktopLyricLine)?.time), text: String((line as DesktopLyricLine)?.text ?? '') }))
      .filter((line) => Number.isFinite(line.time))
    : []
  return {
    hasTrack: Boolean(value.hasTrack),
    title: String(value.title || ''),
    artist: String(value.artist || ''),
    synced: Boolean(value.synced),
    instrumental: Boolean(value.instrumental),
    lines,
  }
}

export function registerDesktopLyricsHandlers(opts: DesktopLyricsOptions) {
  options = opts
  prefs = loadPrefs()

  ipcMain.on('desktop-lyrics:set-enabled', (_event, enabled: boolean) => {
    if (options?.isHarmonyOS) return
    if (enabled) createLyricsWindow()
    else destroyDesktopLyricsWindow()
  })
  ipcMain.on('desktop-lyrics:lyrics', (_event, raw: unknown) => {
    content = sanitizeContent(raw)
    lyricsWindow?.webContents.send('desktop-lyrics:lyrics', content)
  })
  ipcMain.on('desktop-lyrics:playback', (_event, raw: Partial<DesktopLyricsPlayback>) => {
    const time = Number(raw?.time)
    playback = { time: Number.isFinite(time) ? time : 0, playing: Boolean(raw?.playing) }
    lyricsWindow?.webContents.send('desktop-lyrics:playback', playback)
  })
  ipcMain.handle('desktop-lyrics:get-state', () => ({
    content,
    playback,
    prefs: { locked: prefs.locked, fontSize: prefs.fontSize },
  }))
  ipcMain.on('desktop-lyrics:command', (_event, command: PlayerCommand) => {
    if (command === 'toggle-play' || command === 'next' || command === 'prev') options?.sendPlayerCommand(command)
  })
  ipcMain.on('desktop-lyrics:set-locked', (_event, locked: boolean) => {
    prefs = { ...prefs, locked: Boolean(locked) }
    setIgnoreMouse(prefs.locked)
    savePrefs()
    sendPrefs()
  })
  // 按增量调整，连续点击时不依赖歌词窗口里可能尚未同步的字号
  ipcMain.on('desktop-lyrics:adjust-font-size', (_event, delta: number) => setFontSize(prefs.fontSize + (Number(delta) || 0)))
  ipcMain.on('desktop-lyrics:unlock-rect', (_event, rect: UnlockRect | null) => {
    unlockRect = rect && [rect.x, rect.y, rect.width, rect.height].every(Number.isFinite) ? rect : null
  })
  ipcMain.on('desktop-lyrics:close', () => {
    destroyDesktopLyricsWindow()
    options?.getMainWindow()?.webContents.send('desktop-lyrics:enabled-change', false)
  })
}

function getDesktopLyricsHtml() {
  return `<!doctype html>
<html>
<head>
  <meta charset="UTF-8" />
  <style>
    :root { --fs: ${DEFAULT_FONT_SIZE}px; --p: 0%; --accent: #ff375f; }
    * { box-sizing: border-box; user-select: none; }
    html, body {
      width: 100%;
      height: 100%;
      margin: 0;
      overflow: hidden;
      background: transparent;
      font-family: -apple-system, BlinkMacSystemFont, "SF Pro Display", "PingFang SC", "Microsoft YaHei", sans-serif;
    }
    .stage {
      position: fixed;
      inset: 0;
      display: flex;
      flex-direction: column;
      align-items: center;
      justify-content: flex-end;
      padding: 40px 20px 14px;
      border-radius: 18px;
      background: transparent;
      transition: background .2s ease;
    }
    body:not(.locked) .stage { -webkit-app-region: drag; cursor: move; }
    body.hover:not(.locked) .stage { background: rgba(14, 14, 16, .42); }
    .toolbar {
      position: absolute;
      top: 6px;
      left: 50%;
      transform: translateX(-50%);
      display: flex;
      gap: 4px;
      padding: 3px;
      border-radius: 999px;
      background: rgba(14, 14, 16, .55);
      opacity: 0;
      pointer-events: none;
      transition: opacity .18s ease;
    }
    body.hover:not(.locked) .toolbar { opacity: 1; pointer-events: auto; }
    .toolbar button, #unlock {
      -webkit-app-region: no-drag;
      height: 26px;
      min-width: 30px;
      padding: 0 8px;
      border: 0;
      border-radius: 999px;
      color: #fff;
      background: transparent;
      cursor: pointer;
      font: 700 13px/1 system-ui, sans-serif;
    }
    .toolbar button:hover, #unlock:hover { background: rgba(255, 255, 255, .16); }
    .toolbar .sep { width: 1px; margin: 5px 2px; background: rgba(255, 255, 255, .18); }
    #unlock {
      position: absolute;
      top: 6px;
      left: 50%;
      transform: translateX(-50%);
      display: none;
      background: rgba(14, 14, 16, .55);
    }
    body.locked.hover #unlock { display: block; }
    .line {
      max-width: 100%;
      white-space: nowrap;
      overflow: hidden;
      text-overflow: ellipsis;
      text-align: center;
      line-height: 1.4;
      filter: drop-shadow(0 1px 1px rgba(0, 0, 0, .7)) drop-shadow(0 2px 8px rgba(0, 0, 0, .45));
    }
    #cur {
      font-size: var(--fs);
      font-weight: 820;
      color: transparent;
      background: linear-gradient(90deg, var(--accent) 0 var(--p), #fff var(--p) 100%);
      -webkit-background-clip: text;
      background-clip: text;
    }
    #next {
      font-size: calc(var(--fs) * .62);
      font-weight: 700;
      color: rgba(255, 255, 255, .72);
    }
    .enter { animation: enter .32s cubic-bezier(.22, 1, .36, 1); }
    @keyframes enter { from { opacity: 0; transform: translateY(8px); } to { opacity: 1; transform: none; } }
  </style>
</head>
<body>
  <div class="stage">
    <div class="toolbar">
      <button id="prev" title="上一首">⏮</button>
      <button id="play" title="播放/暂停">▶</button>
      <button id="nextTrack" title="下一首">⏭</button>
      <span class="sep"></span>
      <button id="smaller" title="缩小字号">A−</button>
      <button id="bigger" title="放大字号">A+</button>
      <button id="lock" title="锁定（鼠标穿透）">🔒</button>
      <button id="close" title="关闭桌面歌词">✕</button>
    </div>
    <button id="unlock" title="解锁桌面歌词">🔓 解锁</button>
    <div id="cur" class="line">BiliMusic</div>
    <div id="next" class="line"></div>
  </div>
  <script>
    const { ipcRenderer } = require('electron')
    const $ = (id) => document.getElementById(id)
    let content = { hasTrack: false, title: '', artist: '', synced: false, instrumental: false, lines: [] }
    let playback = { time: 0, playing: false }
    let playbackStamp = performance.now()
    let prefs = { locked: false, fontSize: ${DEFAULT_FONT_SIZE} }
    let shownKey = ''
    let rafId = 0

    function now() {
      return playback.playing ? playback.time + (performance.now() - playbackStamp) / 1000 : playback.time
    }

    // 二分：返回最后一个 time <= t 的下标
    function activeIndex(lines, t) {
      let lo = 0, hi = lines.length - 1, res = -1
      while (lo <= hi) {
        const mid = (lo + hi) >> 1
        if (lines[mid].time <= t) { res = mid; lo = mid + 1 } else { hi = mid - 1 }
      }
      return res
    }

    function setLines(cur, next, progress, key) {
      document.documentElement.style.setProperty('--p', (progress * 100).toFixed(2) + '%')
      if (key === shownKey) return
      shownKey = key
      $('cur').textContent = cur
      $('next').textContent = next
      $('cur').classList.remove('enter')
      void $('cur').offsetWidth
      $('cur').classList.add('enter')
    }

    function render() {
      const fallbackTitle = content.title || 'BiliMusic'
      const fallbackSub = content.artist || ''
      if (!content.hasTrack) return setLines('BiliMusic', '', 0, 'idle')
      if (content.instrumental && !content.lines.length) return setLines('纯音乐，请欣赏', fallbackTitle, 0, 'inst:' + fallbackTitle)
      if (!content.synced || !content.lines.length) return setLines(fallbackTitle, fallbackSub, 0, 'meta:' + fallbackTitle + fallbackSub)
      const lines = content.lines
      const t = now()
      const i = activeIndex(lines, t)
      if (i < 0) return setLines(fallbackTitle, lines[0].text || '', 0, 'pre:' + fallbackTitle)
      const line = lines[i]
      const following = lines[i + 1]
      const duration = following ? Math.max(0.2, following.time - line.time) : 5
      const progress = Math.min(1, Math.max(0, (t - line.time) / duration))
      setLines(line.text || '♪', following ? following.text : '', progress, 'line:' + i + ':' + line.text)
    }

    function tick() {
      render()
      rafId = playback.playing ? requestAnimationFrame(tick) : 0
    }

    function schedule() {
      if (!rafId) rafId = requestAnimationFrame(tick)
    }

    function applyPrefs(next) {
      prefs = next || prefs
      document.documentElement.style.setProperty('--fs', prefs.fontSize + 'px')
      document.body.classList.toggle('locked', Boolean(prefs.locked))
      reportUnlockRect()
    }

    function reportUnlockRect() {
      const el = $('unlock')
      const wasHidden = getComputedStyle(el).display === 'none'
      if (wasHidden) { el.style.visibility = 'hidden'; el.style.display = 'block' }
      const r = el.getBoundingClientRect()
      if (wasHidden) { el.style.display = ''; el.style.visibility = '' }
      ipcRenderer.send('desktop-lyrics:unlock-rect', { x: r.left, y: r.top, width: r.width, height: r.height })
    }

    function applyPlayback(next) {
      playback = next || playback
      playbackStamp = performance.now()
      $('play').textContent = playback.playing ? '⏸' : '▶'
      schedule()
    }

    function applyContent(next) {
      content = next || content
      shownKey = ''
      schedule()
    }

    ipcRenderer.on('desktop-lyrics:lyrics', (_e, next) => applyContent(next))
    ipcRenderer.on('desktop-lyrics:playback', (_e, next) => applyPlayback(next))
    ipcRenderer.on('desktop-lyrics:prefs', (_e, next) => applyPrefs(next))
    ipcRenderer.on('desktop-lyrics:hover', (_e, hover) => document.body.classList.toggle('hover', Boolean(hover)))
    ipcRenderer.invoke('desktop-lyrics:get-state').then((state) => {
      applyPrefs(state.prefs)
      applyContent(state.content)
      applyPlayback(state.playback)
    })
    window.addEventListener('resize', reportUnlockRect)

    $('prev').onclick = () => ipcRenderer.send('desktop-lyrics:command', 'prev')
    $('play').onclick = () => ipcRenderer.send('desktop-lyrics:command', 'toggle-play')
    $('nextTrack').onclick = () => ipcRenderer.send('desktop-lyrics:command', 'next')
    $('smaller').onclick = () => ipcRenderer.send('desktop-lyrics:adjust-font-size', -2)
    $('bigger').onclick = () => ipcRenderer.send('desktop-lyrics:adjust-font-size', 2)
    $('lock').onclick = () => ipcRenderer.send('desktop-lyrics:set-locked', true)
    $('unlock').onclick = () => ipcRenderer.send('desktop-lyrics:set-locked', false)
    $('close').onclick = () => ipcRenderer.send('desktop-lyrics:close')
  </script>
</body>
</html>`
}
