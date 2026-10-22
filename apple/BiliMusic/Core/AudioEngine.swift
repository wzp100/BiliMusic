import AVFoundation
import Foundation
import MediaPlayer

/// 原生播放引擎。
///
/// B站的 DASH 音频流是 URL 以 `.m4s` 结尾的分片 MP4。AVFoundation 仅凭扩展名
/// 会把资源判定为不支持的媒体（AVError -11828），因此必须在创建 AVURLAsset 时
/// 用 `AVURLAssetOutOfBandMIMETypeKey` 显式声明 `audio/mp4`，之后流式播放与
/// 拖动进度均正常。
final class AudioEngine: NSObject, ObservableObject, @unchecked Sendable {
    @Published private(set) var currentTime: TimeInterval = 0
    @Published private(set) var duration: TimeInterval = 0
    @Published private(set) var isPlaying = false
    @Published private(set) var isLoading = false
    @Published private(set) var lastError: String?

    @Published var volume: Double = 0.8 {
        didSet {
            player.volume = Float(volume)
            UserDefaults.standard.set(volume, forKey: Self.volumeKey)
            UserDefaults.standard.set(isMuted, forKey: Self.mutedKey)
        }
    }

    @Published var isMuted = false {
        didSet {
            player.isMuted = isMuted
            UserDefaults.standard.set(isMuted, forKey: Self.mutedKey)
        }
    }

    var onFinish: (() -> Void)?

    private static let volumeKey = "bilimusic_volume"
    private static let mutedKey = "bilimusic_muted"

    private let player = AVPlayer()
    private var timeObserver: Any?
    private var statusObservation: NSKeyValueObservation?
    private var endObserver: NSObjectProtocol?
    private var audioSessionObservers: [NSObjectProtocol] = []
    #if os(iOS)
    private var outputVolumeObservation: NSKeyValueObservation?
    private var outputMuteObservation: NSKeyValueObservation?
    #endif
    private var wantsPlayback = false
    private var isActivatingSession = false
    private var pendingActivationCompletions: [(Bool) -> Void] = []
    private var loadedTrackID: String?
    private var loadGeneration = 0

    override init() {
        super.init()
        configureAudioSession()
        let stored = UserDefaults.standard.object(forKey: Self.volumeKey) as? Double
        #if os(iOS)
        // iOS 输出音量由系统控制；旧版本保存的 0 不应在重装后继续静音。
        volume = 1
        isMuted = false
        #else
        volume = stored ?? 0.8
        isMuted = UserDefaults.standard.object(forKey: Self.mutedKey) as? Bool ?? false
        #endif
        player.volume = Float(volume)
        player.isMuted = isMuted
        player.actionAtItemEnd = .pause
        configureRemoteCommands()
        observeTime()
    }

    deinit {
        if let timeObserver { player.removeTimeObserver(timeObserver) }
        if let endObserver { NotificationCenter.default.removeObserver(endObserver) }
        removeAudioSessionObservers()
    }

    // MARK: - 播放控制

    /// 载入曲目。同一曲目重复调用会走 seek 而不是重建 player item。
    func load(
        track: Track,
        url: URL,
        autoplay: Bool,
        startAt: TimeInterval = 0,
        mimeType: String? = nil
    ) {
        loadGeneration += 1
        if loadedTrackID == track.id, player.currentItem != nil {
            if startAt > 0 { seek(to: startAt) }
            if autoplay { play() }
            return
        }

        loadedTrackID = track.id
        lastError = nil
        isLoading = true
        duration = track.duration

        // 关键：显式声明 MIME，绕开 `.m4s` 扩展名导致的 "media format not supported"。
        var options: [String: Any] = [
            "AVURLAssetOutOfBandMIMETypeKey": mimeType ?? "audio/mp4",
        ]
        if url.isFileURL {
            options["AVURLAssetPreferPreciseDurationAndTimingKey"] = true
        } else {
            options["AVURLAssetHTTPHeaderFieldsKey"] = BiliSession.streamHeaders
        }
        let asset = AVURLAsset(url: url, options: options)
        let item = AVPlayerItem(asset: asset)
        item.preferredForwardBufferDuration = 12

        let generation = loadGeneration
        statusObservation = item.observe(\.status, options: [.new]) { [weak self] (item: AVPlayerItem, _: NSKeyValueObservedChange<AVPlayerItem.Status>) in
            guard let self, generation == self.loadGeneration else { return }
            Task { @MainActor in
                guard generation == self.loadGeneration else { return }
                switch item.status {
                case .readyToPlay:
                    self.isLoading = false
                    PlaybackLatencyRecorder.shared.noteReady()
                    let assetDuration = item.duration.seconds
                    if assetDuration.isFinite, assetDuration > 0 {
                        self.duration = assetDuration
                    }
                case .failed:
                    self.isLoading = false
                    self.isPlaying = false
                    self.lastError = item.error?.localizedDescription ?? "音频加载失败"
                default:
                    break
                }
            }
        }

        if let endObserver { NotificationCenter.default.removeObserver(endObserver) }
        endObserver = NotificationCenter.default.addObserver(
            forName: AVPlayerItem.didPlayToEndTimeNotification, object: item, queue: .main
        ) { [weak self] _ in
            guard let self, generation == self.loadGeneration else { return }
            self.isPlaying = false
            self.currentTime = self.duration
            self.onFinish?()
        }

        player.replaceCurrentItem(with: item)
        // 音频起播优先级高于下载完整文件；缓冲上限交给 preferredForwardBufferDuration。
        player.automaticallyWaitsToMinimizeStalling = false
        currentTime = max(0, startAt)
        if autoplay { play() }
        updateNowPlaying(track: track)
    }

    func play() {
        wantsPlayback = true
        #if os(iOS)
        activateAudioSession { [weak self] activated in
            guard let self, self.wantsPlayback else { return }
            guard activated else {
                self.player.pause()
                self.isPlaying = false
                return
            }
            self.player.play()
            self.isPlaying = true
        }
        #else
        player.play()
        isPlaying = true
        #endif
    }

    /// 当前音频输出路由与实际输出音量。iOS 用来区分“播放器在走”与“声音没有送达”。
    var outputDescription: String? {
        #if os(iOS)
        let session = AVAudioSession.sharedInstance()
        let route = session.currentRoute.outputs.first?.portName ?? "无输出设备"
        let volume = Int((session.outputVolume * 100).rounded())
        let mute = session.isOutputMuted ? " · 系统已静音" : ""
        return "\(route) · 系统音量 \(volume)%\(mute)"
        #else
        return nil
        #endif
    }

    func pause() {
        wantsPlayback = false
        player.pause()
        isPlaying = false
    }

    func toggle() {
        isPlaying ? pause() : play()
    }

    func report(error: String?) {
        lastError = error
    }

    func stop() {
        wantsPlayback = false
        player.pause()
        player.replaceCurrentItem(with: nil)
        loadedTrackID = nil
        isPlaying = false
        currentTime = 0
    }

    func seek(to time: TimeInterval) {
        let clamped = max(0, min(time, duration > 0 ? duration : time))
        currentTime = clamped
        player.seek(to: CMTime(seconds: clamped, preferredTimescale: 600),
                    toleranceBefore: .zero, toleranceAfter: .zero)
    }

    var bufferedProgress: Double {
        guard let item = player.currentItem, duration > 0 else { return 0 }
        let ranges = item.loadedTimeRanges.map { $0.timeRangeValue }
        let end = ranges.map { $0.start.seconds + $0.duration.seconds }.max() ?? 0
        return min(1, max(0, end / duration))
    }

    func updateNowPlaying(track: Track) {
        var info: [String: Any] = [
            MPMediaItemPropertyTitle: track.title,
            MPMediaItemPropertyArtist: track.artist,
            MPNowPlayingInfoPropertyElapsedPlaybackTime: currentTime,
            MPMediaItemPropertyPlaybackDuration: duration,
            MPNowPlayingInfoPropertyPlaybackRate: isPlaying ? 1.0 : 0.0,
        ]
        if let album = track.albumTitle, !album.isEmpty {
            info[MPMediaItemPropertyAlbumTitle] = album
        }
        if !track.coverUrl.isEmpty, let url = URL(string: track.coverUrl) {
            Task.detached {
                if let (data, _) = try? await URLSession.shared.data(from: url),
                   let image = PlatformImage(data: data) {
                    await MainActor.run {
                        MPNowPlayingInfoCenter.default().nowPlayingInfo?[MPMediaItemPropertyArtwork] =
                            MPMediaItemArtwork(boundsSize: image.size) { _ in image }
                    }
                }
            }
        }
        MPNowPlayingInfoCenter.default().nowPlayingInfo = info
    }

    private func observeTime() {
        timeObserver = player.addPeriodicTimeObserver(
            forInterval: CMTime(seconds: 0.25, preferredTimescale: 600), queue: .main
        ) { [weak self] time in
            guard let self else { return }
            let seconds = time.seconds
            guard seconds.isFinite else { return }
            self.currentTime = seconds
            Task { @MainActor in
                await PlaybackLatencyRecorder.shared.noteFirstProgress()
            }
            if let item = self.player.currentItem {
                let itemDuration = item.duration.seconds
                if itemDuration.isFinite, itemDuration > 0 {
                    self.duration = itemDuration
                }
            }
        }
    }

    private func configureAudioSession() {
        #if os(iOS)
        removeAudioSessionObservers()
        let session = AVAudioSession.sharedInstance()
        do {
            try session.setCategory(.playback, mode: .default, policy: .longFormAudio)
            // iOS 26 新增了会话级输出静音状态；媒体 App 需要避免从旧状态继承静音。
            if session.isOutputMuted {
                try session.setOutputMuted(false)
            }
        } catch {
            lastError = "音频会话初始化失败：\(error.localizedDescription)"
        }
        observeAudioSessionOutput(session)
        let center = NotificationCenter.default
        audioSessionObservers = [
            center.addObserver(
                forName: AVAudioSession.didBecomeInactiveNotification,
                object: session,
                queue: .main
            ) { [weak self] _ in
                // 后台/切前台也可能短暂触发 inactive；只同步 UI 状态，不暂停 AVPlayer。
                guard let self else { return }
                self.isPlaying = self.wantsPlayback && self.player.timeControlStatus != .paused
            },
            center.addObserver(
                forName: AVAudioSession.resumptionRecommendationNotification,
                object: session,
                queue: .main
            ) { [weak self] notification in
                guard let self, self.wantsPlayback,
                      let context = notification.userInfo?[AVAudioSession.resumptionContextKey]
                        as? AVAudioSession.ResumptionContext,
                      context.recommendation == .shouldResume
                else { return }
                self.resumePlayback()
            },
            center.addObserver(
                forName: AVAudioSession.outputMuteStateChangeNotification,
                object: session,
                queue: .main
            ) { [weak self] notification in
                guard let self,
                      let muted = notification.userInfo?[AVAudioSession.muteStateKey] as? Bool,
                      muted, self.wantsPlayback
                else { return }
                self.lastError = "系统已静音音频输出，请按音量加键恢复声音。"
            },
            center.addObserver(
                forName: AVAudioSession.mediaServicesWereResetNotification,
                object: session,
                queue: .main
            ) { [weak self] _ in
                guard let self else { return }
                self.configureAudioSession()
                guard self.wantsPlayback else { return }
                self.resumePlayback()
            },
        ]
        #endif
    }

    #if os(iOS)
    private func observeAudioSessionOutput(_ session: AVAudioSession) {
        // KVO 用于把输出音量/静音状态的变化推送到 SwiftUI 的“播放”页。
        outputVolumeObservation = session.observe(\.outputVolume, options: [.new]) { [weak self] _, _ in
            Task { @MainActor in self?.objectWillChange.send() }
        }
        outputMuteObservation = session.observe(\.isOutputMuted, options: [.new]) { [weak self] _, _ in
            Task { @MainActor in self?.objectWillChange.send() }
        }
    }
    #endif

    private func removeAudioSessionObservers() {
        audioSessionObservers.forEach { NotificationCenter.default.removeObserver($0) }
        audioSessionObservers.removeAll()
        #if os(iOS)
        outputVolumeObservation?.invalidate()
        outputVolumeObservation = nil
        outputMuteObservation?.invalidate()
        outputMuteObservation = nil
        #endif
    }

    private func resumePlayback() {
        guard wantsPlayback else { return }
        activateAudioSession { [weak self] activated in
            guard let self, activated, self.wantsPlayback else { return }
            self.player.play()
            self.isPlaying = true
        }
    }

    private func activateAudioSession(completion: ((Bool) -> Void)? = nil) {
        #if os(iOS)
        pendingActivationCompletions.append { activated in completion?(activated) }
        guard !isActivatingSession else { return }
        isActivatingSession = true
        // iOS 27 的异步激活 API 不会阻塞 SwiftUI 主线程。
        AVAudioSession.sharedInstance().activate(options: []) { [weak self] activated, error in
            Task { @MainActor in
                guard let self else { return }
                self.isActivatingSession = false
                if activated {
                    self.lastError = nil
                } else {
                    self.lastError = "音频输出激活失败：\(error?.localizedDescription ?? "未知错误")"
                }
                let completions = self.pendingActivationCompletions
                self.pendingActivationCompletions.removeAll()
                completions.forEach { $0(activated) }
            }
        }
        #else
        completion?(true)
        #endif
    }

    private func configureRemoteCommands() {
        let center = MPRemoteCommandCenter.shared()
        center.playCommand.addTarget { [weak self] _ in
            self?.play(); return .success
        }
        center.pauseCommand.addTarget { [weak self] _ in
            self?.pause(); return .success
        }
        center.togglePlayPauseCommand.addTarget { [weak self] _ in
            self?.toggle(); return .success
        }
        center.nextTrackCommand.addTarget { [weak self] _ in
            self?.onNextRequested?(); return .success
        }
        center.previousTrackCommand.addTarget { [weak self] _ in
            self?.onPreviousRequested?(); return .success
        }
        center.changePlaybackPositionCommand.addTarget { [weak self] event in
            guard let event = event as? MPChangePlaybackPositionCommandEvent else { return .commandFailed }
            self?.seek(to: event.positionTime)
            return .success
        }
    }

    /// 由 PlayerController 注入，供锁屏/耳机线控使用。
    var onNextRequested: (() -> Void)?
    var onPreviousRequested: (() -> Void)?
}
