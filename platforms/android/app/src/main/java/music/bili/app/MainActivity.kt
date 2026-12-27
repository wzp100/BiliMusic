package music.bili.app

import android.content.*
import android.os.Bundle
import android.os.IBinder
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.runtime.*
import androidx.lifecycle.Lifecycle
import music.bili.core.Command

class MainActivity : ComponentActivity(), ServiceConnection {
    internal var connection by mutableStateOf<ServiceClient?>(null)
        private set
    private var bound = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        bound = bindService(Intent(this, MusicService::class.java).setAction(UI_BIND), this, BIND_AUTO_CREATE)
        setContent {
            val result = connection?.opened
            val music = result?.getOrNull()
            when {
                music != null -> MusicApp(music)
                !bound || result?.isFailure == true -> StartupScreen("未能启动播放服务")
                else -> StartupScreen()
            }
        }
    }
    override fun onServiceConnected(name: ComponentName, binder: IBinder) {
        connection = (binder as MusicService.Local).binding
        connection?.send(if (lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED))
            Command.Foreground else Command.Background)
    }
    override fun onServiceDisconnected(name: ComponentName) { connection = null }
    override fun onStart() { super.onStart(); connection?.send(Command.Foreground) }
    override fun onStop() { connection?.send(Command.Background); super.onStop() }
    override fun onDestroy() {
        if (bound) unbindService(this)
        connection = null
        super.onDestroy()
    }
}
internal const val UI_BIND = "music.bili.app.UI_BIND"
