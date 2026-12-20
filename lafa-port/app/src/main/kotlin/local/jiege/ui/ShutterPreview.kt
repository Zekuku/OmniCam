package local.jiege.ui

import android.content.Context
import android.media.AudioAttributes
import android.media.MediaPlayer
import android.util.Log
import android.widget.Toast
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.platform.LocalContext
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import java.io.IOException
import local.jiege.settings.ShutterAudio

@Composable
internal fun rememberShutterPreview(): ShutterPreview {
    val context = LocalContext.current.applicationContext
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    val preview = remember(context) { ShutterPreview(context) }
    DisposableEffect(lifecycle, preview) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_STOP) preview.release()
        }
        lifecycle.addObserver(observer)
        onDispose {
            lifecycle.removeObserver(observer)
            preview.release()
        }
    }
    return preview
}

/** Runs on the UI thread. A new choice replaces any sound still preparing or playing. */
internal class ShutterPreview(private val context: Context) {
    private var player: MediaPlayer? = null

    fun play(style: Int) {
        release()
        try {
            val sound = ShutterAudio.open(context, style) ?: throw IOException("Missing shutter sound $style")
            sound.use {
                val next = MediaPlayer()
                player = next
                next.setAudioAttributes(
                    AudioAttributes.Builder()
                        .setUsage(AudioAttributes.USAGE_MEDIA)
                        .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION)
                        .build()
                )
                next.setDataSource(it)
                next.setOnPreparedListener { ready ->
                    if (ready === player) ready.start()
                }
                next.setOnCompletionListener { finished ->
                    if (finished === player) release()
                }
                next.setOnErrorListener { failed, what, extra ->
                    if (failed === player) reportFailure("MediaPlayer error $what/$extra")
                    true
                }
                next.prepareAsync()
            }
        } catch (error: Exception) {
            reportFailure("Preview failed", error)
        }
    }

    fun release() {
        val previous = player
        player = null
        previous?.release()
    }

    private fun reportFailure(message: String, error: Exception? = null) {
        release()
        Log.w("ShutterPreview", message, error)
        Toast.makeText(context, "无法试听这个快门音效", Toast.LENGTH_SHORT).show()
    }
}
