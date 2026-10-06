import { useEffect } from 'react'
import { usePlayer, usePlayerProgress } from '@/contexts/PlayerContext'
import { useAppSettings } from '@/hooks/useAppSettings'
import { useLyrics } from '@/hooks/useLyrics'

/**
 * 桌面歌词数据桥：复用主窗口的歌词匹配与缓存，把歌词和播放进度推给主进程的桌面歌词窗口。
 * 不渲染任何内容；非 Electron（或鸿蒙）环境下 desktopLyrics 不存在，整体不生效。
 */
export default function DesktopLyricsBridge() {
  const api = window.electronAPI?.desktopLyrics
  const { currentTrack, isPlaying } = usePlayer()
  const { progress } = usePlayerProgress()
  const { settings, setAppSettings } = useAppSettings()
  const enabled = Boolean(api) && settings.desktopLyrics
  const { result } = useLyrics(currentTrack, enabled)

  useEffect(() => {
    api?.setEnabled(enabled)
  }, [api, enabled])

  useEffect(() => {
    return api?.onEnabledChange((next) => {
      if (!next) setAppSettings({ desktopLyrics: false })
    })
    // eslint-disable-next-line react-hooks/exhaustive-deps
  }, [api])

  useEffect(() => {
    if (!enabled) return
    api?.setLyrics({
      hasTrack: Boolean(currentTrack),
      title: currentTrack?.title || '',
      artist: currentTrack?.artist || '',
      synced: Boolean(result?.synced),
      instrumental: Boolean(result?.instrumental),
      lines: result?.lines || [],
    })
  }, [api, enabled, currentTrack, result])

  useEffect(() => {
    if (!enabled) return
    api?.setPlayback({ time: progress, playing: isPlaying })
  }, [api, enabled, progress, isPlaying])

  return null
}
