package music.bili.app

import android.content.Context
import android.os.Handler
import android.os.Looper
import kotlinx.coroutines.android.asCoroutineDispatcher
import androidx.compose.runtime.*
import kotlinx.coroutines.*
import music.bili.core.*
import java.io.File

internal sealed interface Startup {
    data object Opening : Startup
    data object Ready : Startup
    data class Failed(val reason: String) : Startup
}

// Native observables are projections of module events. No secondary queue or playback policy.
@Stable
class MusicClient internal constructor(
    context: Context,
    directory: File? = testDirectory,
    autoStart: Boolean = true,
    private val onTerminated: () -> Unit = {},
    private val audio: (AudioAction) -> Unit
) {
    private val main = Handler(Looper.getMainLooper()).asCoroutineDispatcher().immediate
    private val scope = CoroutineScope(SupervisorJob() + main)
    private val vault = Vault(context)
    private val isolated = BuildConfig.DEBUG && directory != null
    private val data = if (isolated) requireNotNull(directory) else File(context.filesDir, "BiliMusic")
    private val secure = runCatching { if (isolated) "" else vault.read() }
    private val core = MusicCore(data.absolutePath, secure.getOrDefault(""),
        if (isolated) File(data,"legacy.json").readText() else "")
    var player by mutableStateOf<PlaybackState?>(null); private set
    internal var resolution: ResolutionTiming? = null; private set
    internal var resolvedAtNanos: Long = 0; private set
    var position by mutableLongStateOf(0L); private set
    var duration by mutableLongStateOf(0L); private set
    var queue by mutableStateOf(listOf<QueueItem>()); private set
    var library by mutableStateOf<LibraryState?>(null); private set
    var lyrics by mutableStateOf<LyricsState?>(null); private set
    var line by mutableStateOf<Int?>(null); private set
    var offset by mutableLongStateOf(0L); private set
    var candidates by mutableStateOf(listOf<Candidate>()); private set
    var auth by mutableStateOf<AuthState?>(null); private set
    var sync by mutableStateOf<SyncState?>(null); private set
    var settings by mutableStateOf<Settings?>(null); private set
    var page by mutableStateOf<Catalog?>(null); private set
    var commentPage by mutableStateOf<Catalog?>(null); private set
    var downloads by mutableStateOf(listOf<Download>()); private set
    val progress = mutableStateMapOf<String,Double>()
    val pending = mutableStateMapOf<Long,Boolean>()
    var version by mutableStateOf<ReleaseInfo?>(null); private set
    var exported by mutableStateOf<String?>(null)
    internal var startup by mutableStateOf<Startup>(Startup.Opening); private set
    internal val credentialWarning = if (secure.isFailure) "系统安全存储不可用，未覆盖原凭据" else null
    var message by mutableStateOf("")

    private var closed = false
    private var commentResetRequest = 0L
    private val reader: Job
    init {
        reader = scope.launch(Dispatchers.IO, start = CoroutineStart.LAZY) {
            var lastFailure: Failure? = null
            while (isActive) {
                val event = core.nextEvent()
                if (event == null) {
                    withContext(main) { streamEnded(lastFailure) }
                    break
                }
                // Import warnings can use request zero and still be followed
                // by a complete snapshot. Wait for the stream to end.
                lastFailure = (event as? CoreEvent.Failed)?.takeIf { it.request == 0L }?.error
                if (event is CoreEvent.Vault) {
                    if (!isolated && (secure.isFailure || runCatching { vault.save(event.value) }.isFailure)) send(Command.VaultFailed)
                } else withContext(main) { receive(event) }
            }
        }
        if (autoStart) start()
    }
    internal fun start() {
        if (reader.start() && !isolated) send(Command.Browse(Feed.RANKING, ""))
    }

    @Synchronized private fun streamEnded(failure: Failure?) {
        if (closed) return
        val reason = if (failure?.code == ErrorKind.STORAGE) "无法读写本地资料库"
            else failure?.message ?: "应用服务意外停止"
        startup = Startup.Failed(reason)
        pending.clear()
        onTerminated()
    }

    // Composition disposal and asynchronous media callbacks may happen
    // after service teardown. A closed core rejects commands with ID zero.
    @Synchronized fun send(command: Command): Long {
        if (closed || startup is Startup.Failed) return 0L
        val request = core.dispatch(command)
        if (request > 0 && command is Command.CommentPage && !command.append) {
            commentResetRequest = request
            commentPage = null
        }
        return request
    }
    private fun receive(event: CoreEvent) {
        when (event) {
            CoreEvent.Initialized -> startup = Startup.Ready
            is CoreEvent.Playback -> {
                if (player?.instance != event.state.instance) {
                    resolution = null
                    resolvedAtNanos = 0
                }
                player = event.state
                position = event.state.positionMs
                duration = event.state.durationMs
            }
            is CoreEvent.Position -> if (event.instance == player?.instance) {
                position = event.positionMs; duration = event.durationMs
            }
            is CoreEvent.SourceResolved -> if (event.instance == player?.instance) {
                resolution = event.timing
                resolvedAtNanos = android.os.SystemClock.elapsedRealtimeNanos()
            }
            is CoreEvent.Audio -> audio(event.action)
            is CoreEvent.Queue -> queue = event.items
            is CoreEvent.Library -> library = event.state
            is CoreEvent.Lyrics -> {
                lyrics = event.state
                line = event.state.activeIndex
                offset = event.state.offsetMs
            }
            is CoreEvent.Line -> if (event.instance == player?.instance) line = event.index
            is CoreEvent.Offset -> offset = event.offsetMs
            is CoreEvent.Candidates -> candidates = event.items
            is CoreEvent.Downloads -> {
                downloads = event.items
                progress.clear()
                event.items.forEach { progress[it.track.id] = it.progress }
            }
            is CoreEvent.DownloadProgress -> progress[event.id] = event.progress
            is CoreEvent.Results -> page = event.page
            is CoreEvent.CommentResults -> synchronized(this) {
                // Busy(true) precedes the new empty page. Ignore queued results
                // from a previous visit, including visits to the same song.
                if (commentResetRequest == 0L || pending.containsKey(commentResetRequest)) {
                    commentResetRequest = 0L
                    commentPage = event.page
                }
            }
            is CoreEvent.Auth -> auth = event.state
            is CoreEvent.Sync -> sync = event.state
            is CoreEvent.Preferences -> settings = event.settings
            is CoreEvent.Version -> version = event.info
            is CoreEvent.Exported -> exported = event.json
            is CoreEvent.Failed -> message = event.error.message
            is CoreEvent.Notice -> message = event.message
            is CoreEvent.Busy -> if (event.active) pending[event.request] = true else pending.remove(event.request)
            is CoreEvent.Vault -> Unit
        }
    }
    @Synchronized fun close() {
        if (closed) return
        closed = true
        scope.cancel()
        core.shutdown()
        // nextEvent is blocking. Release the UniFFI handle only once its
        // reader has left the native call, including cancellation at startup.
        reader.invokeOnCompletion { core.close() }
    }

    internal suspend fun awaitReader() = reader.join()

    companion object {
        @Volatile internal var testDirectory: File? = null
    }
}
