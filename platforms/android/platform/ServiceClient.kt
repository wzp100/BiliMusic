package music.bili.app

import android.content.Context
import android.os.Handler
import android.os.Looper
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import kotlinx.coroutines.runBlocking
import music.bili.core.AudioAction
import music.bili.core.Command
import java.util.concurrent.CompletableFuture
import java.util.concurrent.Executors

/** Serializes opening and closing a single installation away from the service
 * main thread. Media callbacks and the UI remain on the application looper.
 * A quick rebind cannot open the database before the last owner flushed it. */
internal class ServiceClient(
    context: Context,
    onTerminated: () -> Unit = {},
    audio: (AudioAction) -> Unit
) {
    private val main = Handler(Looper.getMainLooper())
    private val waiting = ArrayDeque<Command>()
    private var owned: MusicClient? = null // accessed only on storage
    @Volatile private var stopped = false
    var opened by mutableStateOf<Result<MusicClient>?>(null)
        private set
    val termination = CompletableFuture<Unit>()

    init {
        val directory = MusicClient.testDirectory
        val app = context.applicationContext
        storage.execute {
            if (stopped) return@execute
            val result = runCatching {
                MusicClient(app, directory, autoStart = false,
                    onTerminated = { if (!stopped) onTerminated() }) { if (!stopped) audio(it) }
            }
            owned = result.getOrNull()
            main.post {
                if (stopped) return@post
                opened = result
                result.getOrNull()?.let { client ->
                    client.start()
                    waiting.forEach { client.send(it) }
                }
                waiting.clear()
            }
        }
    }

    fun send(command: Command) {
        if (stopped) return
        val result = opened
        if (result == null) waiting.addLast(command) else result.getOrNull()?.send(command)
    }

    fun close() {
        if (stopped) return
        stopped = true
        waiting.clear()
        opened = null
        storage.execute {
            try {
                owned?.let { client ->
                    client.close()
                    // A credential write already in flight must finish before
                    // the next owner reads the system vault.
                    runBlocking { client.awaitReader() }
                }
                termination.complete(Unit)
            } catch (error: Throwable) {
                termination.completeExceptionally(error)
            } finally {
                owned = null
            }
        }
    }

    private companion object {
        val storage = Executors.newSingleThreadExecutor { task ->
            Thread(task, "BiliMusic-installation").apply { isDaemon = true }
        }
    }
}
