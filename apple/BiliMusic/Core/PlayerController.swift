import Foundation
import Combine

/// 单次起播链路采样，仅用于本机性能面板，不上报服务端。
struct PlaybackLatencySample: Identifiable, Sendable {
    var id = UUID()
    let trackID: String
    let startedAt: Date
    var sourceType: String
    var resolveMillis: Int?
    var readyMillis: Int?
    var firstProgressMillis: Int?
}

@MainActor
final class PlaybackLatencyRecorder: ObservableObject {
    static let shared = PlaybackLatencyRecorder()

    @Published private(set) var samples: [PlaybackLatencySample] = []
    @Published private(set) var isSampling = true

    private var activeSample: PlaybackLatencySample?

    var latest: PlaybackLatencySample? { samples.first }
    var last10Average: (resolve: Int?, ready: Int?, firstProgress: Int?) {
        let recent = samples.prefix(10)
        return (
            average(recent.compactMap(\.resolveMillis)),
            average(recent.compactMap(\.readyMillis)),
            average(recent.compactMap(\.firstProgressMillis))
        )
    }

    func start(track: Track, cached: Bool) {
        activeSample = PlaybackLatencySample(
            trackID: track.id,
            startedAt: Date(),
            sourceType: cached ? "cached" : "network"
        )
    }

    func noteCacheHit() {
        activeSample?.sourceType = "cache"
    }

    func noteResolve(milliseconds: Int) {
        activeSample?.resolveMillis = milliseconds
    }

    func noteReady() {
        guard let sample = activeSample else { return }
        activeSample?.readyMillis = Int(Date().timeIntervalSince(sample.startedAt) * 1000)
    }

    func noteFirstProgress() {
        guard var sample = activeSample, sample.firstProgressMillis == nil else { return }
        sample.firstProgressMillis = Int(Date().timeIntervalSince(sample.startedAt) * 1000)
        samples.insert(sample, at: 0)
        if samples.count > 20 { samples.removeLast(samples.count - 20) }
        activeSample = nil
    }

    func clear() {
        samples = []
    }

    private func average(_ values: [Int]) -> Int? {
        guard !values.isEmpty else { return nil }
        return values.reduce(0, +) / values.count
    }
}

/// 播放状态机：队列、随机、循环、收藏、音源解析与持久化。
/// 对应 Electron 端 `src/contexts/PlayerContext.tsx`。
@MainActor
final class PlayerController: ObservableObject {
    @Published private(set) var currentTrack: Track?
    @Published private(set) var queue: [Track] = []
    @Published private(set) var currentIndex = -1
    @Published private(set) var repeatMode: RepeatMode = .none
    @Published private(set) var isShuffled = false
    @Published private(set) var resolvingTrackID: String?
    @Published var toast: String?

    let engine = AudioEngine()
    let downloads: DownloadManager

    /// 进度节流：UI 每 0.25 秒刷新一次即可。
    @Published private(set) var progress: TimeInterval = 0
    @Published private(set) var duration: TimeInterval = 0

    private var shuffledOrder: [Int] = []
    private var cancellables = Set<AnyCancellable>()
    private var toastTask: Task<Void, Never>?
    private var resolutionTask: Task<Void, Never>?
    private var lastPlayedTrackID: String?
    private var prefetchingIDs = Set<String>()

    private static let stateKey = "bilimusic_player_state"

    private struct PersistedState: Codable {
        var currentTrack: Track?
        var queue: [Track]
        var progress: TimeInterval
        var duration: TimeInterval
        var repeatMode: RepeatMode
        var isShuffled: Bool
        var currentIndex: Int
    }

    init(downloads: DownloadManager? = nil) {
        let downloads = downloads ?? DownloadManager()
        self.downloads = downloads
        restore()
        downloads.objectWillChange
            .receive(on: RunLoop.main)
            .sink { [weak self] _ in self?.objectWillChange.send() }
            .store(in: &cancellables)
        engine.onFinish = { [weak self] in
            Task { @MainActor in self?.handleTrackFinished() }
        }
        engine.onNextRequested = { [weak self] in
            Task { @MainActor in self?.next() }
        }
        engine.onPreviousRequested = { [weak self] in
            Task { @MainActor in self?.previous() }
        }
        engine.$currentTime
            .receive(on: RunLoop.main)
            .sink { [weak self] value in self?.progress = value }
            .store(in: &cancellables)
        engine.$duration
            .receive(on: RunLoop.main)
            .sink { [weak self] value in
                guard value > 0 else { return }
                self?.duration = value
            }
            .store(in: &cancellables)
    }

    var isPlaying: Bool { engine.isPlaying }
    var isLoadingAudio: Bool { engine.isLoading || resolvingTrackID != nil }

    var currentTrackIsFavorite: Bool {
        guard let currentTrack else { return false }
        return LibraryStore.isFavorite(id: currentTrack.id)
    }

    var currentTrackIsDownloaded: Bool {
        guard let currentTrack else { return false }
        return downloads.isDownloaded(currentTrack)
    }

    // MARK: - 播放入口

    /// 立即播放单曲，并把它放在队列首位之后的当前位置。
    func playNow(_ track: Track) {
        enqueueIfNeeded(track)
        if let index = queue.firstIndex(where: { $0.id == track.id }) {
            currentIndex = index
        }
        start(track, autoplay: true)
    }

    /// 预解析音源，但不创建 AVPlayerItem。列表项出现时提前做这一步，
    /// 点击时直接命中缓存；真实音频只在用户点击后才拉取。
    func prefetch(_ track: Track) {
        guard prefetchingIDs.insert(track.id).inserted else { return }
        Task { [weak self] in
            do {
                _ = try await BiliPlayAPI.cachedExtractAudio(
                    bvid: track.bvid.isEmpty ? track.id : track.bvid,
                    aid: track.aid,
                    cid: track.cid,
                    cacheKey: "\(track.id)|\(LibraryStore.settings().playQuality.rawValue)"
                )
            } catch {
                // 预取失败不打断浏览；点击时会重新解析并给出错误。
            }
            self?.prefetchingIDs.remove(track.id)
        }
    }

    /// 以整张列表为队列并从头播放。
    func playAll(_ tracks: [Track], startAt index: Int = 0) {
        guard !tracks.isEmpty else { return }
        queue = tracks
        currentIndex = min(max(0, index), tracks.count - 1)
        shuffledOrder = []
        start(queue[currentIndex], autoplay: true)
    }

    func playFromQueue(at index: Int) {
        guard queue.indices.contains(index) else { return }
        currentIndex = index
        start(queue[index], autoplay: true)
    }

    func addToQueue(_ track: Track) {
        enqueueIfNeeded(track)
        showToast("已加入播放队列")
    }

    func addTracksToQueue(_ tracks: [Track]) {
        var known = Set(queue.map(\.id))
        for track in tracks where !known.contains(track.id) {
            queue.append(track)
            known.insert(track.id)
        }
        showToast("已加入 \(tracks.count) 首")
    }

    func playNext(_ track: Track) {
        if let index = queue.firstIndex(where: { $0.id == track.id }) {
            queue.remove(at: index)
            if currentIndex > index { currentIndex -= 1 }
        }
        let insertAt = queue.isEmpty ? 0 : min(currentIndex + 1, queue.count)
        queue.insert(track, at: insertAt)
        showToast("已插入下一首")
    }

    func removeFromQueue(id: String) {
        guard let index = queue.firstIndex(where: { $0.id == id }) else { return }
        let wasCurrent = index == currentIndex
        queue.remove(at: index)
        if index < currentIndex { currentIndex -= 1 }
        if wasCurrent {
            if queue.isEmpty {
                currentIndex = -1
                currentTrack = nil
                engine.stop()
            } else {
                currentIndex = min(currentIndex, queue.count - 1)
                start(queue[currentIndex], autoplay: engine.isPlaying)
            }
        }
        persist()
    }

    func removeFromQueue(ids: [String]) {
        let removing = Set(ids)
        guard !removing.isEmpty else { return }
        let currentID = currentTrack?.id
        queue.removeAll { removing.contains($0.id) }
        if let currentID, removing.contains(currentID) {
            if queue.isEmpty {
                currentIndex = -1
                currentTrack = nil
                engine.stop()
            } else {
                currentIndex = min(currentIndex, queue.count - 1)
                start(queue[currentIndex], autoplay: engine.isPlaying)
            }
        } else if let currentID, let index = queue.firstIndex(where: { $0.id == currentID }) {
            currentIndex = index
        }
        persist()
    }

    func moveInQueue(from source: Int, to destination: Int) {
        guard queue.indices.contains(source), destination >= 0, destination <= queue.count else { return }
        let currentID = currentTrack?.id
        let item = queue.remove(at: source)
        queue.insert(item, at: destination > source ? destination - 1 : destination)
        if let currentID, let index = queue.firstIndex(where: { $0.id == currentID }) {
            currentIndex = index
        }
        shuffledOrder = []
        persist()
    }

    func clearQueue() {
        queue.removeAll()
        currentIndex = -1
        currentTrack = nil
        lastPlayedTrackID = nil
        engine.stop()
        persist()
    }

    // MARK: - 传输控制

    func togglePlay() {
        guard currentTrack != nil else {
            if !queue.isEmpty { playFromQueue(at: 0) }
            return
        }
        engine.toggle()
        engine.updateNowPlaying(track: currentTrack!)
        persist()
    }

    func next(userInitiated: Bool = true) {
        guard !queue.isEmpty else { return }
        let nextIndex = resolveNextIndex()
        guard let nextIndex else {
            // 队列结束且不循环：停在最后一首。
            engine.pause()
            return
        }
        currentIndex = nextIndex
        start(queue[nextIndex], autoplay: true)
    }

    func previous() {
        guard !queue.isEmpty else { return }
        // 播放超过 3 秒时，第一次按上一首回到开头。
        if progress > 3 {
            engine.seek(to: 0)
            return
        }
        let prevIndex: Int
        if isShuffled, !shuffledOrder.isEmpty {
            let position = shuffledOrder.firstIndex(of: currentIndex) ?? 0
            prevIndex = shuffledOrder[(position - 1 + shuffledOrder.count) % shuffledOrder.count]
        } else {
            prevIndex = currentIndex > 0 ? currentIndex - 1 : (repeatMode == .all ? queue.count - 1 : 0)
        }
        currentIndex = prevIndex
        start(queue[prevIndex], autoplay: true)
    }

    func setRepeatMode(_ mode: RepeatMode) {
        repeatMode = mode
        persist()
    }

    func cycleRepeatMode() {
        switch repeatMode {
        case .none: setRepeatMode(.all)
        case .all: setRepeatMode(.one)
        case .one: setRepeatMode(.none)
        }
    }

    func setShuffled(_ value: Bool) {
        isShuffled = value
        if value {
            buildShuffledOrder()
        } else {
            shuffledOrder = []
        }
        persist()
    }

    func toggleShuffled() {
        setShuffled(!isShuffled)
    }

    func seek(to time: TimeInterval) {
        engine.seek(to: time)
        persist()
    }

    // MARK: - 收藏

    func toggleLike(_ trackID: String) {
        if let index = queue.firstIndex(where: { $0.id == trackID }) {
            LibraryStore.toggleFavorite(queue[index])
        } else if let track = currentTrack, track.id == trackID {
            LibraryStore.toggleFavorite(track)
        }
        objectWillChange.send()
    }

    func toggleLikeCurrent() {
        guard let currentTrack else { return }
        LibraryStore.toggleFavorite(currentTrack)
        objectWillChange.send()
        showToast(LibraryStore.isFavorite(id: currentTrack.id) ? "已加入我喜欢" : "已取消喜欢")
    }

    func downloadCurrentTrack() {
        guard let currentTrack else { return }
        if downloads.isDownloaded(currentTrack) {
            showToast("这首歌已在本地下载")
        } else {
            downloads.download(currentTrack)
            showToast("已开始下载")
        }
    }

    // MARK: - 内部

    private func enqueueIfNeeded(_ track: Track) {
        guard !queue.contains(where: { $0.id == track.id }) else { return }
        queue.append(track)
        shuffledOrder = []
    }

    /// 解析音源并交给引擎。已带 audioUrl 的曲目跳过解析。
    private func start(_ track: Track, autoplay: Bool) {
        currentTrack = track
        resolutionTask?.cancel()

        if let offline = downloads.offlineURL(for: track) {
            PlaybackLatencyRecorder.shared.start(track: track, cached: true)
            engine.load(
                track: track,
                url: offline,
                autoplay: autoplay,
                mimeType: downloads.offlineMimeType(for: track) ?? track.audioMimeType ?? "audio/mp4"
            )
            afterStart(track)
            return
        }

        if let cached = track.audioUrl, !cached.isEmpty, let url = URL(string: cached) {
            PlaybackLatencyRecorder.shared.start(track: track, cached: true)
            engine.load(
                track: track,
                url: url,
                autoplay: autoplay,
                mimeType: track.audioMimeType
            )
            afterStart(track)
            return
        }

        resolvingTrackID = track.id
        PlaybackLatencyRecorder.shared.start(track: track, cached: false)
        resolutionTask = Task { [weak self] in
            guard let self else { return }
            do {
                let source = try await BiliPlayAPI.cachedExtractAudio(
                    bvid: track.bvid.isEmpty ? track.id : track.bvid,
                    aid: track.aid,
                    cid: track.cid,
                    cacheKey: "\(track.id)|\(LibraryStore.settings().playQuality.rawValue)"
                )
                if Task.isCancelled { return }

                var resolved = track
                if !source.title.isEmpty {
                    resolved.title = source.title
                }
                if !source.artist.isEmpty {
                    resolved.artist = source.artist
                }
                if !source.coverUrl.isEmpty {
                    resolved.coverUrl = source.coverUrl
                }
                resolved.audioUrl = source.audioUrl
                resolved.audioMimeType = source.audioMimeType
                if resolved.duration == 0 { resolved.duration = source.duration }
                if resolved.cid == nil, source.cid > 0 { resolved.cid = String(source.cid) }
                if resolved.aid == nil, source.aid > 0 { resolved.aid = String(source.aid) }

                self.currentTrack = resolved
                self.resolvingTrackID = nil
                self.replaceTrackInCollection(resolved)
                guard let url = URL(string: source.audioUrl) else {
                    self.engine.report(error: "无法构造音频地址")
                    return
                }
                self.engine.load(
                    track: resolved,
                    url: url,
                    autoplay: autoplay,
                    mimeType: source.audioMimeType
                )
                self.afterStart(resolved)

                // 异步补齐音乐元数据（真正的曲名/歌手/专辑）。
                Task { [weak self] in
                    guard let self else { return }
                    guard let metadata = await BiliMusicAPI.metadata(for: resolved) else { return }
                    var enriched = self.currentTrack ?? resolved
                    guard enriched.id == resolved.id else { return }
                    if let title = metadata.title, !title.isEmpty { enriched.title = title }
                    if let artist = metadata.artist, !artist.isEmpty { enriched.artist = artist }
                    if let album = metadata.albumTitle, !album.isEmpty { enriched.albumTitle = album }
                    if let cover = metadata.coverUrl, !cover.isEmpty { enriched.coverUrl = cover }
                    self.currentTrack = enriched
                    self.replaceTrackInCollection(enriched)
                    self.engine.updateNowPlaying(track: enriched)
                    self.persist()
                }
                if !autoplay, engine.isPlaying { engine.pause() }
            } catch {
                if Task.isCancelled { return }
                self.resolvingTrackID = nil
                self.engine.report(error: (error as? LocalizedError)?.errorDescription
                    ?? error.localizedDescription)
            }
        }
    }

    private func afterStart(_ track: Track) {
        // 自动播放设置关闭时不自动开始，但仍载入曲目。
        if !LibraryStore.settings().autoPlay, engine.isPlaying { engine.pause() }
        lastPlayedTrackID = track.id
        LibraryStore.addRecentTrack(track)
        persist()
        NotificationCenter.default.post(name: .biliPlayerStateChanged, object: nil)
    }

    /// 把解析后的曲目回写到队列 / 歌单 / 最近播放，避免重复解析。
    private func replaceTrackInCollection(_ track: Track) {
        if let index = queue.firstIndex(where: { $0.id == track.id }) {
            queue[index] = track
        }
        var recent = LibraryStore.recentTracks()
        if let index = recent.firstIndex(where: { $0.id == track.id }) {
            recent[index] = track
            LibraryStore.saveRecentTracks(recent)
        }
    }

    private func handleTrackFinished() {
        if repeatMode == .one {
            engine.seek(to: 0)
            engine.play()
            return
        }
        next(userInitiated: false)
    }

    private func buildShuffledOrder() {
        guard !queue.isEmpty else { shuffledOrder = []; return }
        var indices = Array(queue.indices)
        // 当前曲目始终排在随机序列首位，避免切换随机后立刻跳走。
        if queue.indices.contains(currentIndex) {
            indices.removeAll { $0 == currentIndex }
        }
        indices.shuffle()
        shuffledOrder = (queue.indices.contains(currentIndex) ? [currentIndex] : []) + indices
    }

    private func resolveNextIndex() -> Int? {
        guard !queue.isEmpty else { return nil }
        if isShuffled {
            if shuffledOrder.count != queue.count { buildShuffledOrder() }
            guard let position = shuffledOrder.firstIndex(of: currentIndex) else {
                return shuffledOrder.first
            }
            let next = position + 1
            if next < shuffledOrder.count { return shuffledOrder[next] }
            return repeatMode == .all ? shuffledOrder.first : nil
        }
        let next = currentIndex + 1
        if next < queue.count { return next }
        return repeatMode == .all ? 0 : nil
    }

    private func showToast(_ message: String) {
        toast = message
        toastTask?.cancel()
        toastTask = Task { [weak self] in
            try? await Task.sleep(nanoseconds: 2_000_000_000)
            guard !Task.isCancelled else { return }
            self?.toast = nil
        }
    }

    // MARK: - 持久化

    private func persist() {
        let state = PersistedState(
            currentTrack: currentTrack,
            queue: queue,
            progress: progress,
            duration: duration,
            repeatMode: repeatMode,
            isShuffled: isShuffled,
            currentIndex: currentIndex
        )
        guard let data = try? JSONEncoder().encode(state) else { return }
        UserDefaults.standard.set(data, forKey: Self.stateKey)
    }

    private func restore() {
        guard let data = UserDefaults.standard.data(forKey: Self.stateKey),
              let state = try? JSONDecoder().decode(PersistedState.self, from: data) else { return }
        queue = state.queue
        currentIndex = state.currentIndex
        repeatMode = state.repeatMode
        isShuffled = state.isShuffled
        progress = state.progress
        duration = state.duration
        // 恢复曲目但不自动播放：启动即出声会打断用户。
        if let track = state.currentTrack {
            currentTrack = track
            if let offline = downloads.offlineURL(for: track) {
                engine.load(
                    track: track,
                    url: offline,
                    autoplay: false,
                    startAt: state.progress,
                    mimeType: downloads.offlineMimeType(for: track)
                        ?? track.audioMimeType
                        ?? "audio/mp4"
                )
            } else if track.audioUrl.flatMap(URL.init(string:)) != nil {
                // 在线音频不随启动恢复；避免启动时立刻拉流抢占带宽。
                // 用户点击播放时 playNow 会用该地址重新加载。
            }
        }
    }

    #if DEBUG
    /// 集成测试入口：强制走一次正常的 start 路径，用于验证离线优先级。
    func startForTesting(_ track: Track) {
        start(track, autoplay: true)
    }
    #endif
}
