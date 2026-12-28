import AVFoundation
import MediaPlayer

/// A player and all its observers belong to one load. Never borrow the latest
/// instance number to label a callback from a retired item.
@MainActor
final class AudioEngine: PlaybackOutput {
    private let send: (Command) -> Void
    private var player: AVPlayer?
    private var instance: Int64 = 0
    private var observations: [NSKeyValueObservation] = []
    private var notifications: [NSObjectProtocol] = []
    private var clock: Any?
    private var commands: [(MPRemoteCommand, Any)] = []
    private var toggleAction: Command = .resume
    #if os(iOS)
    private var activationID: UUID?
    private var routeDisconnected = false
    #endif

    init(send: @escaping (Command) -> Void) {
        self.send = send
        let center = MPRemoteCommandCenter.shared()
        register(center.playCommand) { _ in .resume }
        register(center.pauseCommand) { _ in .pause }
        register(center.togglePlayPauseCommand) { $0.toggleAction }
        register(center.nextTrackCommand) { _ in .next }
        register(center.previousTrackCommand) { _ in .previous }
        let seek = center.changePlaybackPositionCommand
        seek.isEnabled = true
        commands.append((seek, seek.addTarget { event in
            guard let jump = event as? MPChangePlaybackPositionCommandEvent else { return .commandFailed }
            let value = Self.milliseconds(jump.positionTime)
            DispatchQueue.main.async { send(.seek(positionMs: value)) }
            return .success
        }))
    }

    private func register(_ action: MPRemoteCommand, _ command: @escaping @MainActor (AudioEngine) -> Command) {
        action.isEnabled = true
        commands.append((action, action.addTarget { [weak self] _ in
            DispatchQueue.main.async { [weak self] in
                if let self { self.send(command(self)) }
            }
            return .success
        }))
    }

    private nonisolated static func milliseconds(_ seconds: Double) -> Int64 {
        guard seconds.isFinite && seconds > 0 && seconds < Double(Int64.max) / 1000 else { return 0 }
        return Int64((seconds * 1000).rounded())
    }

    private func clearNowPlaying() {
        let center = MPNowPlayingInfoCenter.default()
        center.nowPlayingInfo = nil
        #if os(macOS)
        center.playbackState = .stopped
        #else
        AudioSession.release()
        #endif
    }

    func update(_ value: PlaybackState) {
        // Reflect the same intent as the play button, including during buffering.
        toggleAction = value.wantsPlay ? .pause : .resume
        guard let track = value.current?.track else {
            clearNowPlaying()
            return
        }
        let center = MPNowPlayingInfoCenter.default()
        let playing = value.phase == .playing
        var info: [String: Any] = [
            MPMediaItemPropertyTitle: track.title,
            MPMediaItemPropertyArtist: track.artist,
            MPMediaItemPropertyPlaybackDuration: Double(value.durationMs) / 1000,
            MPNowPlayingInfoPropertyElapsedPlaybackTime: Double(value.positionMs) / 1000,
            MPNowPlayingInfoPropertyPlaybackRate: playing ? 1.0 : 0.0
        ]
        if let album = track.albumTitle, !album.isEmpty { info[MPMediaItemPropertyAlbumTitle] = album }
        center.nowPlayingInfo = info
        #if os(macOS)
        center.playbackState = playing ? .playing : .paused
        #endif
    }

    func execute(_ action: AudioAction) {
        guard action.op == .load || instance == action.instance else { return }
        let id = action.instance
        switch action.op {
        case .load: load(action)
        case .play:
            #if os(iOS)
            guard let native = player else { return }
            // Pause and resume can refer to the same load. Only the most
            // recent activation may start that particular native player.
            let token = UUID()
            activationID = token
            routeDisconnected = false
            AudioSession.activate { [weak self, weak native] success in
                guard let self, self.activationID == token else { return }
                self.activationID = nil
                if success { native?.play() }
                else { self.send(.feedback(instance: id, signal: .failed, value: 0)) }
            }
            #else
            player?.play()
            #endif
        case .pause:
            #if os(iOS)
            activationID = nil
            #endif
            player?.pause()
            send(.feedback(instance: id, signal: .paused, value: 0))
        case .seek:
            let target = CMTime(value: action.positionMs, timescale: 1000)
            player?.seek(to: target, toleranceBefore: .zero, toleranceAfter: .zero)
        case .volume: player?.volume = Float(action.volume)
        case .stop: retire()
        }
    }

    private func load(_ action: AudioAction) {
        retire()
        instance = action.instance
        let id = action.instance
        let emit: (AudioSignal, Int64) -> Void = { [send] signal, value in
            send(.feedback(instance: id, signal: signal, value: value))
        }
        guard let url = URL(string: action.source) else { emit(.failed, 0); return }
        var options = [String: Any]()
        if url.isFileURL {
            options[AVURLAssetPreferPreciseDurationAndTimingKey] = true
        } else {
            options["AVURLAssetHTTPHeaderFieldsKey"] = [
                "Referer": action.referer, "User-Agent": mediaUserAgent()
            ]
            // DASH audio URLs often lack a recognized file extension.
            if !action.mime.isEmpty { options["AVURLAssetOutOfBandMIMETypeKey"] = action.mime }
        }
        let item = AVPlayerItem(asset: AVURLAsset(url: url, options: options))
        let native = AVPlayer(playerItem: item)
        player = native
        native.volume = Float(action.volume)
        native.actionAtItemEnd = .pause
        observations.append(item.observe(\.status, options: [.initial, .new]) { item, _ in
            switch item.status {
            case .readyToPlay: emit(.ready, 0)
            case .failed: emit(.failed, 0)
            default: break
            }
        })
        observations.append(item.observe(\.duration, options: [.initial, .new]) { item, _ in
            let ms = Self.milliseconds(item.duration.seconds)
            if ms > 0 { emit(.duration, ms) }
        })
        observations.append(native.observe(\.timeControlStatus, options: .new) { native, _ in
            switch native.timeControlStatus {
            case .playing: emit(.playing, 0)
            case .waitingToPlayAtSpecifiedRate: emit(.buffering, 0)
            default: break
            }
        })
        clock = native.addPeriodicTimeObserver(forInterval: CMTime(value: 1, timescale: 4), queue: .main) { [weak native] point in
            // AVPlayer can report an initial zero while paused, even after the
            // core has restored a checkpoint and requested its exact seek.
            // Paused seeks already publish their position through PlaybackState.
            guard native?.timeControlStatus == .playing, point.isNumeric else { return }
            emit(.position, Self.milliseconds(point.seconds))
        }
        let hub = NotificationCenter.default
        notifications.append(hub.addObserver(forName: AVPlayerItem.didPlayToEndTimeNotification,
            object: item, queue: .main) { _ in emit(.ended, 0) })
        notifications.append(hub.addObserver(forName: AVPlayerItem.failedToPlayToEndTimeNotification,
            object: item, queue: .main) { _ in emit(.failed, 0) })
        #if os(iOS)
        notifications += AudioSession.observe({ [weak self, weak native] signal in
            guard let self, let native, self.player === native else { return }
            if signal == .resumeAllowed && self.routeDisconnected { return }
            if signal == .interrupted || signal == .failed { self.activationID = nil }
            emit(signal, 0)
        }, disconnected: { [weak self, weak native] in
            guard let self, let native, self.player === native else { return }
            // A call can end after the headset was unplugged. Keep the
            // speaker silent until the next explicit play command.
            self.routeDisconnected = true
            self.activationID = nil
            native.pause()
            emit(.interrupted, 0)
        })
        #endif
    }

    private func retire() {
        #if os(iOS)
        activationID = nil
        #endif
        observations.forEach { $0.invalidate() }
        observations.removeAll()
        notifications.forEach { NotificationCenter.default.removeObserver($0) }
        notifications.removeAll()
        if let clock { player?.removeTimeObserver(clock) }
        clock = nil
        player?.pause()
        player?.replaceCurrentItem(with: nil)
        player = nil
    }

    func close() {
        retire()
        for (command, token) in commands { command.removeTarget(token) }
        commands.removeAll()
        clearNowPlaying()
    }
}
