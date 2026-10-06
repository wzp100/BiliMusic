import { createContext, useContext, useState, useCallback, useMemo, useRef, useEffect, type ReactNode } from 'react'
import type { Track, RepeatMode } from '@/types'
import { extractAudio, getVideoPageTracks } from '@/services/api'
import { getBiliMusicMetadataForTrack } from '@/services/biliMusic'
import { addRecentTrack, toggleFavoriteTrack, loadFavoriteTracks } from '@/utils/storage'
import { useAppSettings } from '@/hooks/useAppSettings'

interface PlayerState {
  currentTrack: Track | null
  isPlaying: boolean
  volume: number
  isMuted: boolean
  repeatMode: RepeatMode
  isShuffled: boolean
  queue: Track[]
  loadingAudio: boolean
}

interface PlayerActions {
  play: (track: Track) => void
  pause: () => void
  togglePlay: () => void
  next: () => void
  prev: () => void
  setVolume: (v: number) => void
  setIsMuted: (m: boolean) => void
  setRepeatMode: (m: RepeatMode) => void
  setIsShuffled: (s: boolean) => void
  addToQueue: (track: Track) => void
  addTracksToQueue: (tracks: Track[]) => void
  removeFromQueue: (trackId: string) => void
  removeMultipleFromQueue: (trackIds: string[]) => void
  moveInQueue: (fromIndex: number, toIndex: number) => void
  playNow: (track: Track) => void
  playNext: (track: Track) => void
  clearQueue: () => void
  toggleLike: (trackId: string) => void
  playAll: (tracks: Track[]) => void
  playFromQueue: (index: number) => void
}

interface PlayerProgress {
  progress: number
  duration: number
  setProgress: (p: number) => void
}

type PlayerContext = PlayerState & PlayerActions

interface PersistedPlayerState {
  currentTrack: Track | null
  queue: Track[]
  progress: number
  duration: number
  volume: number
  isMuted: boolean
  repeatMode: RepeatMode
  isShuffled: boolean
  wasPlaying: boolean
  currentIndex: number
}

const PlayerContext = createContext<PlayerContext | null>(null)
const PlayerProgressContext = createContext<PlayerProgress | null>(null)
const PLAYER_STATE_KEY = 'bilimusic_player_state'
const SILENT_AUDIO_URL = 'data:audio/wav;base64,UklGRiQAAABXQVZFZm10IBAAAAABAAEAESsAACJWAAACABAAZGF0YQAAAAA='

// B站音频直链带 deadline（Unix 秒，约 2 小时有效）。预取或持久化下来的链接过期后会 403，
// 必须丢弃并重新解析，否则恢复的队列 / 首页预取的曲目会静默播放失败。
function isAudioUrlFresh(url: string | undefined): boolean {
  if (!url || url.startsWith('data:') || url.startsWith('blob:')) return Boolean(url)
  try {
    const deadline = Number(new URL(url).searchParams.get('deadline'))
    if (!deadline) return true
    return deadline * 1000 - Date.now() > 60_000
  } catch {
    return true
  }
}

// 持久化时不保存音频直链：重启后必然过期，留着只会造成首次播放失败
function stripAudioUrl(track: Track): Track {
  if (!track.audioUrl) return track
  const { audioUrl: _url, ...rest } = track
  return rest
}

function isExpectedPlayInterruption(error: unknown): boolean {
  return error instanceof DOMException && error.name === 'AbortError'
}

function logAudioPlayError(error: unknown): void {
  if (isExpectedPlayInterruption(error)) return
  console.error('[BiliMusic] audio play failed', error)
}

function loadPersistedPlayerState(): PersistedPlayerState {
  const fallbackVolume = localStorage.getItem('bilimusic_volume')
  const fallback: PersistedPlayerState = {
    currentTrack: null,
    queue: [],
    progress: 0,
    duration: 0,
    volume: fallbackVolume ? parseInt(fallbackVolume) : 80,
    isMuted: false,
    repeatMode: 'none',
    isShuffled: false,
    wasPlaying: false,
    currentIndex: -1,
  }

  try {
    const raw = localStorage.getItem(PLAYER_STATE_KEY)
    if (!raw) return fallback
    const parsed = JSON.parse(raw) as Partial<PersistedPlayerState>
    const queue = Array.isArray(parsed.queue) ? parsed.queue : []
    return {
      ...fallback,
      ...parsed,
      currentTrack: parsed.currentTrack ? stripAudioUrl(parsed.currentTrack) : null,
      queue: queue.map(stripAudioUrl),
      progress: Math.max(0, Number(parsed.progress || 0)),
      duration: Math.max(0, Number(parsed.duration || 0)),
      volume: Math.min(100, Math.max(0, Number(parsed.volume ?? fallback.volume))),
      currentIndex: Number.isFinite(parsed.currentIndex) ? Number(parsed.currentIndex) : -1,
      repeatMode: parsed.repeatMode === 'one' || parsed.repeatMode === 'all' ? parsed.repeatMode : 'none',
    }
  } catch {
    return fallback
  }
}

function shuffleArray<T>(arr: T[]): T[] {
  const a = [...arr]
  for (let i = a.length - 1; i > 0; i--) {
    const j = Math.floor(Math.random() * (i + 1));
    [a[i], a[j]] = [a[j], a[i]]
  }
  return a
}

function shouldIgnoreSpaceShortcut(target: EventTarget | null): boolean {
  if (!(target instanceof HTMLElement)) return false
  if (target.isContentEditable) return true
  const tagName = target.tagName.toLowerCase()
  if (['input', 'textarea', 'select', 'button'].includes(tagName)) return true
  const role = target.getAttribute('role')
  return Boolean(role && ['button', 'textbox', 'searchbox', 'slider', 'switch', 'combobox'].includes(role))
}

function getArtworkType(url: string): string | undefined {
  if (/\.webp($|\?)/i.test(url)) return 'image/webp'
  if (/\.png($|\?)/i.test(url)) return 'image/png'
  if (/\.(jpe?g)($|\?)/i.test(url)) return 'image/jpeg'
  return undefined
}

function setMediaSessionAction(action: MediaSessionAction, handler: MediaSessionActionHandler | null): void {
  try {
    navigator.mediaSession.setActionHandler(action, handler)
  } catch {
    // Some Chromium/Electron platform builds expose only part of the action set.
  }
}

function clearMediaSessionActions(actions: MediaSessionAction[]): void {
  actions.forEach(action => setMediaSessionAction(action, null))
}

export function PlayerProvider({ children }: { children: ReactNode }) {
  const { settings } = useAppSettings()
  const restoredRef = useRef(loadPersistedPlayerState())
  const [currentTrack, setCurrentTrack] = useState<Track | null>(() => restoredRef.current.currentTrack)
  const [isPlaying, setIsPlaying] = useState(false)
  const [progress, setProgress] = useState(() => restoredRef.current.progress)
  const [duration, setDuration] = useState(() => restoredRef.current.duration)
  const [volume, setVolumeState] = useState(() => restoredRef.current.volume)
  const [isMuted, setIsMuted] = useState(() => restoredRef.current.isMuted)
  const [repeatMode, setRepeatMode] = useState<RepeatMode>(() => restoredRef.current.repeatMode)
  const [isShuffled, setIsShuffled] = useState(() => restoredRef.current.isShuffled)
  const [queue, setQueue] = useState<Track[]>(() => restoredRef.current.queue)
  const [loadingAudio, setLoadingAudio] = useState(false)
  const [toast, setToast] = useState<string | null>(null)
  const [reloadNonce, setReloadNonce] = useState(0)
  const audioRetryIdRef = useRef<string | null>(null)

  const audioRef = useRef<HTMLAudioElement | null>(null)
  const shuffledQueueRef = useRef<Track[]>([])
  const currentIndexRef = useRef(restoredRef.current.currentIndex)
  const shouldAutoplayRef = useRef(false)
  const toastTimerRef = useRef<ReturnType<typeof setTimeout> | undefined>(undefined)
  const progressRef = useRef(progress)
  const durationRef = useRef(duration)
  const currentTrackRef = useRef<Track | null>(currentTrack)
  const shuffledQueueOrderKeyRef = useRef('')
  const queueOrderKey = useMemo(() => queue.map(track => track.id).join('\u0001'), [queue])

  const showToast = useCallback((msg: string) => {
    setToast(msg)
    if (toastTimerRef.current) clearTimeout(toastTimerRef.current)
    toastTimerRef.current = setTimeout(() => setToast(null), 2000)
  }, [])

  const unlockAudioForGesture = useCallback((useMainElement = false) => {
    if (useMainElement && audioRef.current) {
      const audio = audioRef.current
      const muted = audio.muted
      audio.muted = true
      audio.src = SILENT_AUDIO_URL
      audio.currentTime = 0
      audio.play()
        .then(() => {
          if (audio.src === SILENT_AUDIO_URL) {
            audio.pause()
            audio.removeAttribute('src')
            audio.load()
            audio.muted = muted
          }
        })
        .catch(() => {
          if (audio.src === SILENT_AUDIO_URL) audio.muted = muted
        })
      return
    }

    const audio = new Audio(SILENT_AUDIO_URL)
    audio.muted = true
    audio.volume = 0
    audio.play()
      .then(() => {
        audio.pause()
        audio.src = ''
      })
      .catch(() => {})
  }, [])

  const applyAudioOutputState = useCallback((audio: HTMLAudioElement) => {
    audio.volume = Math.min(1, Math.max(0, volume / 100))
    audio.muted = isMuted
  }, [isMuted, volume])

  const playResolvedAudio = useCallback((track: Track): boolean => {
    const audio = audioRef.current
    if (!audio || !track.audioUrl || !isAudioUrlFresh(track.audioUrl)) return false
    applyAudioOutputState(audio)
    audio.src = track.audioUrl
    audio.currentTime = 0
    audio.load()
    setDuration(track.duration || 0)
    setLoadingAudio(false)
    audio.play()
      .then(() => setIsPlaying(true))
      .catch((error) => {
        logAudioPlayError(error)
        setIsPlaying(false)
      })
    return true
  }, [applyAudioOutputState])

  // 初始化 audio 元素
  useEffect(() => {
    const audio = new Audio()
    audio.volume = volume / 100
    audioRef.current = audio

    const onTimeUpdate = () => setProgress(audio.currentTime)
    const onDuration = () => setDuration(audio.duration || 0)
    const onEnded = () => { /* handled in playTrack */ }
    const onError = () => {
      const src = audio.getAttribute('src') || ''
      // 清空 src / 静音解锁音频触发的 error 不是真实的播放失败
      if (!src || src === SILENT_AUDIO_URL) return
      const track = currentTrackRef.current
      // 直链失效（403 / 过期）时对同一首曲目重新解析一次，仍失败再停止
      if (track && audioRetryIdRef.current !== track.id) {
        audioRetryIdRef.current = track.id
        console.warn('[BiliMusic] audio source failed, re-resolving once', audio.error)
        setCurrentTrack(prev => prev && prev.id === track.id ? stripAudioUrl(prev) : prev)
        setQueue(prev => prev.map(t => t.id === track.id ? stripAudioUrl(t) : t))
        setReloadNonce(n => n + 1)
        return
      }
      console.error('[BiliMusic] audio element error', audio.error)
      setLoadingAudio(false)
      setIsPlaying(false)
      setDuration(0)
    }

    // 成功出声后允许同一首曲目再次触发一次失效重试
    const onPlaying = () => { audioRetryIdRef.current = null }

    audio.addEventListener('playing', onPlaying)
    audio.addEventListener('timeupdate', onTimeUpdate)
    audio.addEventListener('loadedmetadata', onDuration)
    audio.addEventListener('ended', onEnded)
    audio.addEventListener('error', onError)

    return () => {
      audio.removeEventListener('playing', onPlaying)
      audio.removeEventListener('timeupdate', onTimeUpdate)
      audio.removeEventListener('loadedmetadata', onDuration)
      audio.removeEventListener('ended', onEnded)
      audio.removeEventListener('error', onError)
      audio.pause()
      audio.src = ''
    }
  }, [])

  // volume 同步到 audio
  useEffect(() => {
    if (audioRef.current) {
      audioRef.current.volume = volume / 100
      audioRef.current.muted = isMuted
    }
    localStorage.setItem('bilimusic_volume', String(volume))
  }, [volume, isMuted])

  useEffect(() => {
    progressRef.current = progress
  }, [progress])

  useEffect(() => {
    durationRef.current = duration
  }, [duration])

  useEffect(() => {
    currentTrackRef.current = currentTrack
  }, [currentTrack])

  const handleTrackEnd = useCallback(() => {
    const displayQueue = isShuffled ? shuffledQueueRef.current : queue
    if (!settings.autoPlay && repeatMode !== 'one') {
      setIsPlaying(false)
      return
    }
    if (displayQueue.length === 0) {
      setIsPlaying(false)
      return
    }

    switch (repeatMode) {
      case 'one':
        if (audioRef.current) {
          audioRef.current.currentTime = 0
          shouldAutoplayRef.current = true
          audioRef.current.play().catch(() => {})
        }
        return
      case 'all': {
        const nextIdx = currentIndexRef.current + 1 >= displayQueue.length
          ? 0 : currentIndexRef.current + 1
        currentIndexRef.current = nextIdx
        shouldAutoplayRef.current = true
        setCurrentTrack(displayQueue[nextIdx])
        setProgress(0)
        setDuration(displayQueue[nextIdx].duration || 0)
        setIsPlaying(true)
        return
      }
      default: {
        const nextIdx = currentIndexRef.current + 1
        if (nextIdx >= displayQueue.length) {
          setIsPlaying(false)
          return
        }
        currentIndexRef.current = nextIdx
        shouldAutoplayRef.current = true
        setCurrentTrack(displayQueue[nextIdx])
        setProgress(0)
        setDuration(displayQueue[nextIdx].duration || 0)
        setIsPlaying(true)
      }
    }
  }, [isShuffled, queue, repeatMode, settings.autoPlay])

  // 当 currentTrack 变化时加载并播放音频
  useEffect(() => {
    if (!currentTrack || !audioRef.current) return

    let cancelled = false
    const audio = audioRef.current

    async function loadAndPlay() {
      setLoadingAudio(true)
      try {
        const fallback = currentTrack!.aid && currentTrack!.cid
          ? { aid: currentTrack!.aid, cid: currentTrack!.cid }
          : undefined
        const source = currentTrack!.audioUrl && isAudioUrlFresh(currentTrack!.audioUrl)
          ? {
            audioUrl: currentTrack!.audioUrl,
            duration: currentTrack!.duration,
            coverUrl: currentTrack!.coverUrl,
          }
          : await extractAudio(currentTrack!.bvid || currentTrack!.id, fallback)
        if (cancelled) return
        if (audio.src !== source.audioUrl) {
          audio.src = source.audioUrl
          audio.currentTime = 0
          audio.load()
        }
        applyAudioOutputState(audio)
        setDuration(source.duration || currentTrack!.duration || audio.duration || 0)
        if (shouldAutoplayRef.current) {
          if (audio.paused) {
            audio.play()
              .then(() => setIsPlaying(true))
              .catch((error) => {
                logAudioPlayError(error)
                setIsPlaying(false)
              })
          } else {
            setIsPlaying(true)
          }
        } else {
          audio.pause()
          setIsPlaying(false)
        }

        // 更新封面（提取到的可能更高清）
        if (source.coverUrl) {
          setCurrentTrack(prev => prev ? { ...prev, coverUrl: source.coverUrl } : null)
        }
        // 记录最近播放
        addRecentTrack({ ...currentTrack!, coverUrl: source.coverUrl || currentTrack!.coverUrl })
      } catch (error) {
        if (!cancelled) {
          // 降级：直接用原始信息触发 play（无音频源，标记为不可播放）
          console.error('[BiliMusic] audio load failed', error)
          setDuration(0)
          setIsPlaying(false)
        }
      } finally {
        if (!cancelled) setLoadingAudio(false)
      }
    }

    loadAndPlay()
    return () => { cancelled = true }
    // reloadNonce：音频加载出错时强制重新解析直链
    // eslint-disable-next-line react-hooks/exhaustive-deps
  }, [applyAudioOutputState, currentTrack?.id, currentTrack?.bvid, reloadNonce])

  // ended 事件
  useEffect(() => {
    if (!audioRef.current) return
    const handler = () => handleTrackEnd()
    audioRef.current.addEventListener('ended', handler)
    return () => audioRef.current?.removeEventListener('ended', handler)
  }, [handleTrackEnd])

  const play = useCallback((track: Track) => {
    unlockAudioForGesture(!isAudioUrlFresh(track.audioUrl))
    playResolvedAudio(track)
    shouldAutoplayRef.current = true
    setCurrentTrack(track)
    setProgress(0)
    setDuration(track.duration || 0)
    const displayQueue = isShuffled ? shuffledQueueRef.current : queue
    const idx = displayQueue.findIndex(t => t.id === track.id)
    currentIndexRef.current = idx >= 0 ? idx : 0
  }, [isShuffled, queue, unlockAudioForGesture, playResolvedAudio])

  const hydrateAlbumQueue = useCallback(async (track: Track): Promise<Track | null> => {
    try {
      const pages = await getVideoPageTracks(track)
      if (pages.length <= 1) return null
      const targetIndex = Math.max(0, pages.findIndex(page => (
        page.cid && track.cid && String(page.cid) === String(track.cid)
      )))
      const target = pages[targetIndex] || pages[0]
      setQueue(pages)
      currentIndexRef.current = targetIndex
      setCurrentTrack(prev => {
        if (!prev) return target
        if ((prev.bvid || prev.id) !== (track.bvid || track.id)) return prev
        return target
      })
      setDuration(target.duration || 0)
      return target
    } catch {
      // 多 P 详情只作为队列增强，失败时保持原单曲播放。
      return null
    }
  }, [])

  const pause = useCallback(() => {
    shouldAutoplayRef.current = false
    audioRef.current?.pause()
    setIsPlaying(false)
  }, [])

  const togglePlay = useCallback(() => {
    if (!currentTrack) return
    if (isPlaying) {
      shouldAutoplayRef.current = false
      audioRef.current?.pause()
      setIsPlaying(false)
    } else {
      shouldAutoplayRef.current = true
      audioRef.current?.play().then(() => setIsPlaying(true)).catch(() => {})
    }
  }, [currentTrack, isPlaying])

  const next = useCallback(() => {
    const displayQueue = isShuffled ? shuffledQueueRef.current : queue
    if (displayQueue.length === 0) return
    const nextIdx = currentIndexRef.current + 1 >= displayQueue.length
      ? 0 : currentIndexRef.current + 1
    currentIndexRef.current = nextIdx
    shouldAutoplayRef.current = true
    unlockAudioForGesture(!isAudioUrlFresh(displayQueue[nextIdx].audioUrl))
    playResolvedAudio(displayQueue[nextIdx])
    setCurrentTrack(displayQueue[nextIdx])
    setProgress(0)
    setDuration(displayQueue[nextIdx].duration || 0)
    setIsPlaying(true)
  }, [isShuffled, queue, unlockAudioForGesture, playResolvedAudio])

  const prev = useCallback(() => {
    const displayQueue = isShuffled ? shuffledQueueRef.current : queue
    if (displayQueue.length === 0) return
    const prevIdx = currentIndexRef.current - 1 < 0
      ? displayQueue.length - 1 : currentIndexRef.current - 1
    currentIndexRef.current = prevIdx
    shouldAutoplayRef.current = true
    unlockAudioForGesture(!isAudioUrlFresh(displayQueue[prevIdx].audioUrl))
    playResolvedAudio(displayQueue[prevIdx])
    setCurrentTrack(displayQueue[prevIdx])
    setProgress(0)
    setDuration(displayQueue[prevIdx].duration || 0)
    setIsPlaying(true)
  }, [isShuffled, queue, unlockAudioForGesture, playResolvedAudio])

  const handleSetProgress = useCallback((p: number) => {
    if (audioRef.current) {
      audioRef.current.currentTime = p
    }
    setProgress(p)
  }, [])

  const handleSetVolume = useCallback((v: number) => {
    setVolumeState(v)
  }, [])

  const addToQueue = useCallback((track: Track) => {
    const exists = queue.some(t => t.id === track.id)
    setQueue(prev => {
      if (prev.some(t => t.id === track.id)) return prev
      const newQueue = [...prev, track]
      if (!currentTrack) {
        shouldAutoplayRef.current = true
        setCurrentTrack(track)
        setProgress(0)
        setDuration(track.duration || 0)
        currentIndexRef.current = 0
      }
      return newQueue
    })
    showToast(exists ? '已在队列中' : '已加入队列')
  }, [queue, currentTrack, showToast])

  const addTracksToQueue = useCallback((tracks: Track[]) => {
    setQueue(prev => {
      const existingIds = new Set(prev.map(t => t.id))
      const newTracks = tracks.filter(t => !existingIds.has(t.id))
      const newQueue = [...prev, ...newTracks]
      if (!currentTrack && newQueue.length > 0) {
        shouldAutoplayRef.current = true
        setCurrentTrack(newQueue[0])
        setProgress(0)
        setDuration(newQueue[0].duration || 0)
        currentIndexRef.current = 0
      }
      return newQueue
    })
  }, [currentTrack])

  // 队列变更后把 currentIndexRef 重新对齐到当前曲目（避免 next/prev 错位）
  const resyncIndex = useCallback((nextQueue: Track[]) => {
    const curId = currentTrack?.id
    if (curId) currentIndexRef.current = nextQueue.findIndex(t => t.id === curId)
  }, [currentTrack])

  const removeFromQueue = useCallback((trackId: string) => {
    setQueue(prev => {
      const next = prev.filter(t => t.id !== trackId)
      resyncIndex(next)
      return next
    })
  }, [resyncIndex])

  const removeMultipleFromQueue = useCallback((trackIds: string[]) => {
    const idSet = new Set(trackIds)
    setQueue(prev => {
      const next = prev.filter(t => !idSet.has(t.id))
      resyncIndex(next)
      return next
    })
  }, [resyncIndex])

  // 调整顺序：把 fromIndex 的曲目移动到 toIndex
  const moveInQueue = useCallback((fromIndex: number, toIndex: number) => {
    setQueue(prev => {
      if (
        fromIndex === toIndex ||
        fromIndex < 0 || fromIndex >= prev.length ||
        toIndex < 0 || toIndex >= prev.length
      ) return prev
      const next = [...prev]
      const [moved] = next.splice(fromIndex, 1)
      next.splice(toIndex, 0, moved)
      resyncIndex(next)
      return next
    })
  }, [resyncIndex])

  const enrichWithBiliMusicMetadata = useCallback((track: Track) => {
    void getBiliMusicMetadataForTrack(track).then((metadata) => {
      if (!metadata) return
      const matchesExactTrack = (candidate: Track | null) => {
        if (!candidate) return false
        if (candidate.id === track.id) return true
        return Boolean(candidate.bvid === track.bvid && candidate.cid && track.cid && String(candidate.cid) === String(track.cid))
      }
      setCurrentTrack(prev => {
        if (!prev) return prev
        if (matchesExactTrack(prev)) return { ...prev, ...metadata }
        if (!track.cid && prev.bvid === track.bvid) return { ...prev, ...metadata }
        return prev
      })
      setQueue(prev => prev.map(t => matchesExactTrack(t) ? { ...t, ...metadata } : t))
    }).catch(() => {
      // 音乐中心不是所有视频都有条目，匹配失败时保留视频元数据。
    })
  }, [])

  useEffect(() => {
    if (currentTrack) enrichWithBiliMusicMetadata(currentTrack)
  }, [currentTrack?.cid, currentTrack?.id, enrichWithBiliMusicMetadata])

  // 立即播放：把曲目置于队列首位并播放（点击歌曲的默认行为）
  const playNow = useCallback((track: Track) => {
    unlockAudioForGesture(!isAudioUrlFresh(track.audioUrl))
    playResolvedAudio(track)
    shouldAutoplayRef.current = true
    setQueue(prev => [track, ...prev.filter(t => t.id !== track.id)])
    setCurrentTrack(track)
    setProgress(0)
    setDuration(track.duration || 0)
    currentIndexRef.current = 0
    setIsPlaying(true)
    void hydrateAlbumQueue(track)
  }, [hydrateAlbumQueue, unlockAudioForGesture, playResolvedAudio])

  // 下一首播放：把曲目插入到当前曲目之后（不在队列则新增；无播放则等同立即播放）
  const playNext = useCallback((track: Track) => {
    if (!currentTrack) { playNow(track); return }
    setQueue(prev => {
      const without = prev.filter(t => t.id !== track.id)
      const curIdx = without.findIndex(t => t.id === currentTrack.id)
      const insertAt = curIdx >= 0 ? curIdx + 1 : without.length
      const next = [...without.slice(0, insertAt), track, ...without.slice(insertAt)]
      resyncIndex(next)
      return next
    })
    showToast('已设为下一首播放')
  }, [currentTrack, resyncIndex, showToast, playNow])

  const clearQueue = useCallback(() => {
    shouldAutoplayRef.current = false
    setQueue([])
    setCurrentTrack(null)
    setIsPlaying(false)
    setProgress(0)
    setDuration(0)
    if (audioRef.current) {
      audioRef.current.pause()
      audioRef.current.src = ''
    }
  }, [])

  const toggleLike = useCallback((trackId: string) => {
    const track = queue.find(t => t.id === trackId) || currentTrack
    if (track) {
      toggleFavoriteTrack(track)
    }
    setCurrentTrack(prev => prev && prev.id === trackId ? { ...prev, isLiked: !prev.isLiked } : prev)
    setQueue(prev => prev.map(t => t.id === trackId ? { ...t, isLiked: !t.isLiked } : t))
  }, [queue, currentTrack])

  const playAll = useCallback((tracks: Track[]) => {
    if (tracks.length === 0) return
    const favs = loadFavoriteTracks()
    const favIds = new Set(favs.map(t => t.id))
    const synced = tracks.map(t => ({ ...t, isLiked: favIds.has(t.id) }))
    setQueue(synced)
    shouldAutoplayRef.current = true
    unlockAudioForGesture(!isAudioUrlFresh(synced[0].audioUrl))
    playResolvedAudio(synced[0])
    setCurrentTrack(synced[0])
    currentIndexRef.current = 0
    setProgress(0)
    setDuration(synced[0].duration || 0)
    setIsPlaying(true)
  }, [unlockAudioForGesture, playResolvedAudio])

  const playFromQueue = useCallback((index: number) => {
    const displayQueue = isShuffled ? shuffledQueueRef.current : queue
    if (index < 0 || index >= displayQueue.length) return
    currentIndexRef.current = index
    shouldAutoplayRef.current = true
    unlockAudioForGesture(!isAudioUrlFresh(displayQueue[index].audioUrl))
    playResolvedAudio(displayQueue[index])
    setCurrentTrack(displayQueue[index])
    setProgress(0)
    setDuration(displayQueue[index].duration || 0)
    setIsPlaying(true)
  }, [isShuffled, queue, unlockAudioForGesture, playResolvedAudio])

  // 更新 shuffledQueueRef：队列成员变化时才重新洗牌，元数据补全只同步对象内容。
  useEffect(() => {
    if (!isShuffled) {
      shuffledQueueRef.current = queue
      shuffledQueueOrderKeyRef.current = ''
      return
    }

    if (shuffledQueueOrderKeyRef.current !== queueOrderKey || shuffledQueueRef.current.length === 0) {
      const currentId = currentTrackRef.current?.id
      const shuffled = shuffleArray(queue)
      if (currentId) {
        const index = shuffled.findIndex(track => track.id === currentId)
        if (index > 0) {
          const [current] = shuffled.splice(index, 1)
          shuffled.unshift(current)
        }
      }
      shuffledQueueRef.current = shuffled
      shuffledQueueOrderKeyRef.current = queueOrderKey
      return
    }

    const latestById = new Map(queue.map(track => [track.id, track]))
    shuffledQueueRef.current = shuffledQueueRef.current
      .map(track => latestById.get(track.id) || track)
      .filter(track => latestById.has(track.id))
  }, [isShuffled, queue, queueOrderKey])

  useEffect(() => {
    if (!currentTrack) {
      currentIndexRef.current = -1
      return
    }
    const displayQueue = isShuffled ? shuffledQueueRef.current : queue
    const index = displayQueue.findIndex(track => track.id === currentTrack.id)
    currentIndexRef.current = index >= 0 ? index : 0
  }, [currentTrack?.id, isShuffled, queue])

  // 播放状态持久化：进度每秒变化约 4 次，整队列 JSON 写入成本高，进度只节流保存；
  // 其余状态变化立即保存，窗口关闭 / 隐藏时再补存一次最新进度。
  const persistSnapshotRef = useRef<() => void>(() => {})
  const lastPersistRef = useRef(0)
  persistSnapshotRef.current = () => {
    try {
      const state: PersistedPlayerState = {
        currentTrack: currentTrack ? stripAudioUrl(currentTrack) : null,
        queue: queue.map(stripAudioUrl),
        progress: progressRef.current,
        duration,
        volume,
        isMuted,
        repeatMode,
        isShuffled,
        wasPlaying: false,
        currentIndex: currentIndexRef.current,
      }
      localStorage.setItem(PLAYER_STATE_KEY, JSON.stringify(state))
      lastPersistRef.current = Date.now()
    } catch {
      // ignore persistence failures
    }
  }

  useEffect(() => {
    persistSnapshotRef.current()
  }, [currentTrack, duration, isMuted, isShuffled, queue, repeatMode, volume])

  useEffect(() => {
    if (Date.now() - lastPersistRef.current >= 5000) persistSnapshotRef.current()
  }, [progress])

  useEffect(() => {
    const flush = () => persistSnapshotRef.current()
    const onVisibility = () => { if (document.visibilityState === 'hidden') flush() }
    window.addEventListener('pagehide', flush)
    window.addEventListener('beforeunload', flush)
    document.addEventListener('visibilitychange', onVisibility)
    return () => {
      window.removeEventListener('pagehide', flush)
      window.removeEventListener('beforeunload', flush)
      document.removeEventListener('visibilitychange', onVisibility)
    }
  }, [])

  useEffect(() => {
    const pushTrayState = () => window.electronAPI?.updateTrayPlayerState?.({
      hasTrack: Boolean(currentTrack),
      title: currentTrack?.title || '未在播放',
      artist: currentTrack?.artist || '搜索并播放音乐',
      albumTitle: currentTrack?.albumTitle || '',
      coverUrl: currentTrack?.coverUrl || '',
      isPlaying,
      queueLength: queue.length,
      theme: document.documentElement.getAttribute('data-theme') === 'light' ? 'light' : 'dark',
    })
    pushTrayState()
    // 主题切换时重新推送，使托盘面板跟随浅色/深色
    const observer = new MutationObserver(pushTrayState)
    observer.observe(document.documentElement, { attributes: true, attributeFilter: ['data-theme'] })
    return () => observer.disconnect()
  }, [currentTrack?.albumTitle, currentTrack?.artist, currentTrack?.coverUrl, currentTrack?.id, currentTrack?.title, isPlaying, queue.length])

  useEffect(() => {
    return window.electronAPI?.onTrayPlayerCommand?.((command) => {
      if (command === 'toggle-play') togglePlay()
      if (command === 'next') next()
      if (command === 'prev') prev()
    })
  }, [next, prev, togglePlay])

  useEffect(() => {
    const handleKeyDown = (event: KeyboardEvent) => {
      if (event.repeat || event.code !== 'Space' || shouldIgnoreSpaceShortcut(event.target)) return
      event.preventDefault()
      togglePlay()
    }
    window.addEventListener('keydown', handleKeyDown)
    return () => window.removeEventListener('keydown', handleKeyDown)
  }, [togglePlay])

  useEffect(() => {
    if (!('mediaSession' in navigator)) return

    setMediaSessionAction('play', () => {
      if (!isPlaying) togglePlay()
    })
    setMediaSessionAction('pause', () => {
      if (isPlaying) togglePlay()
    })
    setMediaSessionAction('stop', pause)
    setMediaSessionAction('nexttrack', next)
    setMediaSessionAction('previoustrack', prev)
    setMediaSessionAction('seekbackward', (details) => {
      const step = details.seekOffset || 10
      handleSetProgress(Math.max(0, progressRef.current - step))
    })
    setMediaSessionAction('seekforward', (details) => {
      const step = details.seekOffset || 10
      const nextProgress = durationRef.current > 0
        ? Math.min(durationRef.current, progressRef.current + step)
        : progressRef.current + step
      handleSetProgress(nextProgress)
    })
    setMediaSessionAction('seekto', (details) => {
      if (typeof details.seekTime === 'number') handleSetProgress(Math.max(0, details.seekTime))
    })

    return () => clearMediaSessionActions([
      'play',
      'pause',
      'stop',
      'nexttrack',
      'previoustrack',
      'seekbackward',
      'seekforward',
      'seekto',
    ])
  }, [handleSetProgress, isPlaying, next, pause, prev, togglePlay])

  useEffect(() => {
    if (!('mediaSession' in navigator) || typeof MediaMetadata === 'undefined') return

    if (!currentTrack) {
      navigator.mediaSession.metadata = null
      navigator.mediaSession.playbackState = 'none'
      return
    }

    const artwork = currentTrack.coverUrl
      ? [{ src: currentTrack.coverUrl, sizes: '512x512', type: getArtworkType(currentTrack.coverUrl) }]
      : undefined

    navigator.mediaSession.metadata = new MediaMetadata({
      title: currentTrack.title || '未命名歌曲',
      artist: currentTrack.artist || 'BiliMusic',
      album: currentTrack.albumTitle || 'BiliMusic',
      artwork,
    })
  }, [currentTrack?.albumTitle, currentTrack?.artist, currentTrack?.coverUrl, currentTrack?.id, currentTrack?.title])

  useEffect(() => {
    if (!('mediaSession' in navigator)) return
    navigator.mediaSession.playbackState = currentTrack ? (isPlaying ? 'playing' : 'paused') : 'none'
  }, [currentTrack, isPlaying])

  useEffect(() => {
    if (!('mediaSession' in navigator) || !currentTrack || duration <= 0) return
    try {
      navigator.mediaSession.setPositionState({
        duration,
        playbackRate: 1,
        position: Math.min(Math.max(progress, 0), duration),
      })
    } catch {
      // Invalid transient durations/progress values should not affect playback.
    }
  }, [currentTrack, duration, progress])

  // 稳定的播放器值：进度（高频）不在其中，故进度跳动不会改变此引用，
  // usePlayer() 的消费者（列表行等）不会因每秒 4 次的进度更新而重渲染。
  const value = useMemo<PlayerContext>(() => ({
    currentTrack,
    isPlaying,
    volume,
    isMuted,
    repeatMode,
    isShuffled,
    queue,
    loadingAudio,
    play,
    pause,
    togglePlay,
    next,
    prev,
    setVolume: handleSetVolume,
    setIsMuted,
    setRepeatMode,
    setIsShuffled,
    addToQueue,
    addTracksToQueue,
    removeFromQueue,
    removeMultipleFromQueue,
    moveInQueue,
    playNow,
    playNext,
    clearQueue,
    toggleLike,
    playAll,
    playFromQueue,
  }), [
    currentTrack, isPlaying, volume, isMuted, repeatMode, isShuffled, queue, loadingAudio,
    play, pause, togglePlay, next, prev, handleSetVolume, setIsMuted, setRepeatMode, setIsShuffled,
    addToQueue, addTracksToQueue, removeFromQueue, removeMultipleFromQueue, moveInQueue,
    playNow, playNext, clearQueue, toggleLike, playAll, playFromQueue,
  ])

  // 进度高频更新（timeupdate ~4Hz）独立成 context，仅 PlayerBar/NowPlaying 订阅
  const progressValue = useMemo<PlayerProgress>(() => ({
    progress,
    duration,
    setProgress: handleSetProgress,
  }), [progress, duration, handleSetProgress])

  return (
    <PlayerContext.Provider value={value}>
      <PlayerProgressContext.Provider value={progressValue}>
      {children}
      {toast && (
        <div
          style={{
            position: 'fixed',
            left: '50%',
            bottom: 96,
            transform: 'translateX(-50%)',
            zIndex: 80,
            padding: '8px 18px',
            borderRadius: 'var(--radius-full)',
            background: 'var(--glass-bg-heavy)',
            backdropFilter: 'blur(20px)',
            WebkitBackdropFilter: 'blur(20px)',
            border: '1px solid var(--glass-border)',
            boxShadow: 'var(--shadow-lg)',
            color: 'var(--color-foreground)',
            fontSize: 13,
            fontFamily: 'var(--font-body)',
            pointerEvents: 'none',
            whiteSpace: 'nowrap',
          } as React.CSSProperties}
        >
          {toast}
        </div>
      )}
      </PlayerProgressContext.Provider>
    </PlayerContext.Provider>
  )
}

export function usePlayer(): PlayerContext {
  const ctx = useContext(PlayerContext)
  if (!ctx) throw new Error('usePlayer must be used within PlayerProvider')
  return ctx
}

export function usePlayerProgress(): PlayerProgress {
  const ctx = useContext(PlayerProgressContext)
  if (!ctx) throw new Error('usePlayerProgress must be used within PlayerProvider')
  return ctx
}
