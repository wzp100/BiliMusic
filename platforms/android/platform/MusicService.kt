package music.bili.app

import android.app.PendingIntent
import android.content.Intent
import android.net.Uri
import android.os.Binder
import android.os.IBinder
import androidx.annotation.OptIn
import androidx.media3.common.*
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DefaultDataSource
import androidx.media3.datasource.DefaultHttpDataSource
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.analytics.AnalyticsListener
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import androidx.media3.session.MediaSession
import androidx.media3.session.MediaSessionService
import androidx.media3.session.DefaultMediaNotificationProvider
import kotlinx.coroutines.*
import music.bili.core.*
import music.bili.core.Command

@OptIn(UnstableApi::class)
class MusicService : MediaSessionService() {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private lateinit var client: ServiceClient
    private lateinit var engine: ExoPlayer
    private lateinit var session: MediaSession
    private var observer: Player.Listener? = null
    private var tick: Job? = null
    private var instance = 0L
    private val http = DefaultHttpDataSource.Factory()

    inner class Local : Binder() {
        internal val binding get() = this@MusicService.client
        val client get() = requireNotNull(binding.opened).getOrThrow()
        // The same-process diagnostic reader samples actual decoder time on
        // lyric changes. This never drives the playback state machine.
        internal fun decoderPositionMs(): Long = engine.currentPosition
        internal val sessionToken get() = session.token
        internal fun observeDecoder(listener: AnalyticsListener) = engine.addAnalyticsListener(listener)
        internal fun stopObservingDecoder(listener: AnalyticsListener) = engine.removeAnalyticsListener(listener)
    }

    override fun onCreate() {
        super.onCreate()
        val sources = DefaultDataSource.Factory(this, http)
        engine = ExoPlayer.Builder(this).setMediaSourceFactory(DefaultMediaSourceFactory(sources)).build().apply {
            setAudioAttributes(AudioAttributes.DEFAULT, true)
            setHandleAudioBecomingNoisy(true)
            setWakeMode(C.WAKE_MODE_NETWORK)
        }
        client = ServiceClient(this, onTerminated = ::retire, audio = ::applyAudio)
        val commands = object : ForwardingPlayer(engine) {
            override fun play() { client.send(Command.Resume) }
            override fun pause() { client.send(Command.Pause) }
            override fun stop() { client.send(Command.Pause) }
            override fun seekTo(mediaItemIndex: Int, positionMs: Long) {
                if (mediaItemIndex == engine.currentMediaItemIndex) seekTo(positionMs)
            }
            override fun seekForward() = seekTo(engine.currentPosition + engine.seekForwardIncrement)
            override fun seekBack() = seekTo((engine.currentPosition - engine.seekBackIncrement).coerceAtLeast(0))
            override fun seekToDefaultPosition() = seekTo(0)
            override fun setPlayWhenReady(value: Boolean) { if (value) play() else pause() }
            override fun seekTo(positionMs: Long) { client.send(Command.Seek(positionMs)) }
            override fun seekToNext() { client.send(Command.Next) }
            override fun seekToPrevious() { client.send(Command.Previous) }
            override fun seekToNextMediaItem() = seekToNext()
            override fun seekToPreviousMediaItem() = seekToPrevious()
            override fun getAvailableCommands(): Player.Commands = super.getAvailableCommands().buildUpon()
                .add(Player.COMMAND_SEEK_TO_NEXT).add(Player.COMMAND_SEEK_TO_PREVIOUS)
                .add(Player.COMMAND_SEEK_TO_NEXT_MEDIA_ITEM).add(Player.COMMAND_SEEK_TO_PREVIOUS_MEDIA_ITEM)
                .remove(Player.COMMAND_CHANGE_MEDIA_ITEMS).remove(Player.COMMAND_SET_MEDIA_ITEM)
                .remove(Player.COMMAND_SET_REPEAT_MODE).remove(Player.COMMAND_SET_SHUFFLE_MODE)
                .remove(Player.COMMAND_SET_SPEED_AND_PITCH).build()
            override fun isCommandAvailable(command: Int) = availableCommands.contains(command)
        }
        val launch = PendingIntent.getActivity(this, 0, Intent(this, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE)
        session = MediaSession.Builder(this, commands).setId("playback.system").setSessionActivity(launch).build()
        setMediaNotificationProvider(DefaultMediaNotificationProvider.Builder(this)
            .setChannelId("playback.background").build())
    }

    override fun onBind(intent: Intent?): IBinder? =
        if (intent?.action == UI_BIND) Local() else super.onBind(intent)

    override fun onGetSession(controllerInfo: MediaSession.ControllerInfo): MediaSession? =
        if (controllerInfo.isTrusted || controllerInfo.packageName == packageName) session else null

    private fun retire() {
        tick?.cancel()
        observer?.let { engine.removeListener(it) }
        observer = null
        engine.stop()
        engine.clearMediaItems()
    }
    private fun applyAudio(action: AudioAction) {
        if (action.op != AudioOp.LOAD && action.instance != instance) return
        when (action.op) {
            AudioOp.LOAD -> {
                retire()
                instance = action.instance
                val id = action.instance
                fun emit(signal: AudioSignal, value: Long = 0L) { client.send(Command.Feedback(id, signal, value)) }
                val headers = if (action.referer.isEmpty()) emptyMap() else mapOf(
                    "Referer" to action.referer, "User-Agent" to mediaUserAgent()
                )
                http.setDefaultRequestProperties(headers)
                val track = client.opened?.getOrNull()?.player?.current?.track
                val meta = MediaMetadata.Builder().setTitle(track?.title).setArtist(track?.artist)
                track?.coverUrl?.takeIf { it.isNotEmpty() }?.let { meta.setArtworkUri(Uri.parse(it)) }
                val item = MediaItem.Builder().setUri(action.source).setMediaId(id.toString()).setMediaMetadata(meta.build())
                    .apply { if (action.mime.isNotEmpty()) setMimeType(action.mime) }.build()
                engine.volume = action.volume.toFloat()
                engine.playWhenReady = false
                engine.setMediaItem(item)
                val listener = object : Player.Listener {
                    override fun onPlayerError(error: PlaybackException) = emit(AudioSignal.FAILED)
                    override fun onPlaybackStateChanged(state: Int) {
                        when (state) {
                            Player.STATE_BUFFERING -> emit(AudioSignal.BUFFERING)
                            Player.STATE_READY -> {
                                emit(AudioSignal.DURATION, engine.duration)
                                emit(AudioSignal.READY)
                            }
                            Player.STATE_ENDED -> emit(AudioSignal.ENDED)
                        }
                    }
                    override fun onPlayWhenReadyChanged(ready: Boolean, reason: Int) {
                        if (ready) return
                        when (reason) {
                            // A route loss interrupts playback even while buffering.
                            Player.PLAY_WHEN_READY_CHANGE_REASON_AUDIO_BECOMING_NOISY -> emit(AudioSignal.INTERRUPTED)
                            Player.PLAY_WHEN_READY_CHANGE_REASON_END_OF_MEDIA_ITEM -> Unit
                            else -> emit(AudioSignal.PAUSED)
                        }
                    }
                    override fun onIsPlayingChanged(playing: Boolean) {
                        tick?.cancel()
                        if (playing) {
                            emit(AudioSignal.PLAYING)
                            tick = scope.launch {
                                while (isActive && engine.isPlaying) {
                                    emit(AudioSignal.POSITION, engine.currentPosition)
                                    delay(250)
                                }
                            }
                        } else if (engine.playbackSuppressionReason != Player.PLAYBACK_SUPPRESSION_REASON_NONE) {
                            emit(AudioSignal.BUFFERING)
                        }
                    }
                }
                observer = listener
                engine.addListener(listener)
                engine.prepare()
            }
            AudioOp.PLAY -> engine.play()
            AudioOp.PAUSE -> engine.pause()
            AudioOp.SEEK -> engine.seekTo(action.positionMs)
            AudioOp.STOP -> retire()
            AudioOp.VOLUME -> engine.volume = action.volume.toFloat()
        }
    }
    override fun onDestroy() {
        retire()
        scope.cancel()
        session.release()
        engine.release()
        client.close()
        super.onDestroy()
    }
}
