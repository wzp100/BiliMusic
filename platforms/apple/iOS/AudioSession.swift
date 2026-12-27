import AVFoundation

enum AudioSession {
    // Routing and activation can block while a Bluetooth device connects.
    // Keep deactivation on the same serial queue so a late activation cannot
    // take audio focus back after the queue has been cleared.
    private static let queue = DispatchQueue(label: "music.bili.audio-session", qos: .userInitiated)

    static func activate(completion: @escaping @MainActor (Bool) -> Void) {
        queue.async {
            let success: Bool
            do {
                let session = AVAudioSession.sharedInstance()
                try session.setCategory(.playback, mode: .default)
                try session.setActive(true)
                success = true
            } catch {
                success = false
            }
            DispatchQueue.main.async { completion(success) }
        }
    }
    static func release() {
        queue.async {
            try? AVAudioSession.sharedInstance().setActive(false, options: .notifyOthersOnDeactivation)
        }
    }
    static func observe(_ emit: @escaping (AudioSignal) -> Void,
                        disconnected: @escaping () -> Void) -> [NSObjectProtocol] {
        let hub = NotificationCenter.default
        return [
            hub.addObserver(forName: AVAudioSession.interruptionNotification, object: nil, queue: .main) { note in
                guard let raw = note.userInfo?[AVAudioSessionInterruptionTypeKey] as? UInt,
                      let action = AVAudioSession.InterruptionType(rawValue: raw) else { return }
                switch action {
                case .began: emit(.interrupted)
                case .ended:
                    let flags = note.userInfo?[AVAudioSessionInterruptionOptionKey] as? UInt ?? 0
                    if AVAudioSession.InterruptionOptions(rawValue: flags).contains(.shouldResume) { emit(.resumeAllowed) }
                @unknown default: break
                }
            },
            hub.addObserver(forName: AVAudioSession.routeChangeNotification, object: nil, queue: .main) { note in
                if note.userInfo?[AVAudioSessionRouteChangeReasonKey] as? UInt == AVAudioSession.RouteChangeReason.oldDeviceUnavailable.rawValue {
                    disconnected()
                }
            },
            hub.addObserver(forName: AVAudioSession.mediaServicesWereResetNotification, object: nil, queue: .main) { _ in
                // Existing AVPlayer objects are no longer usable. The core
                // owns retries, including resuming at the saved position.
                emit(.failed)
            }
        ]
    }
}
