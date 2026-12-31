package com.tvremote.app

import android.os.Bundle
import android.view.KeyEvent
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import com.tvremote.app.ui.RemoteApp
import com.tvremote.app.ui.TvRemoteTheme
import com.tvremote.core.Controller
import com.tvremote.core.RemoteCommand

class MainActivity : ComponentActivity() {
    private lateinit var controller: Controller
    private lateinit var finder: TvFinder

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        installCrashLog(filesDir)
        enableEdgeToEdge()
        controller = AppState.controller(this)
        finder = TvFinder(this) { controller.setMdnsResults(it) }
        setContent {
            TvRemoteTheme {
                RemoteApp(controller)
            }
        }
    }

    override fun onStart() {
        super.onStart()
        finder.start()
        controller.resume()
    }

    override fun onStop() {
        super.onStop()
        finder.stop()
        // Keep the connection while the phone only turns; drop it when the app is really left.
        if (!isChangingConfigurations) controller.pause()
    }

    /** The phone's own volume buttons change the TV's volume while the remote is open. */
    override fun onKeyDown(keyCode: Int, event: KeyEvent?): Boolean {
        if (controller.isConnected) {
            when (keyCode) {
                KeyEvent.KEYCODE_VOLUME_UP -> { controller.send(RemoteCommand.VolumeUp); return true }
                KeyEvent.KEYCODE_VOLUME_DOWN -> { controller.send(RemoteCommand.VolumeDown); return true }
                KeyEvent.KEYCODE_VOLUME_MUTE -> { controller.send(RemoteCommand.Mute); return true }
            }
        }
        return super.onKeyDown(keyCode, event)
    }

    override fun onKeyUp(keyCode: Int, event: KeyEvent?): Boolean {
        if (controller.isConnected && (keyCode == KeyEvent.KEYCODE_VOLUME_UP || keyCode == KeyEvent.KEYCODE_VOLUME_DOWN ||
                keyCode == KeyEvent.KEYCODE_VOLUME_MUTE)) return true
        return super.onKeyUp(keyCode, event)
    }
}
