/*
 * Zero Player (2026) | Spotify -> TIDAL conversion via the official TIDAL API
 * GPL-3.0 License | Contributors: see git history
 */

package moe.rukamori.archivetune.tidal

import android.app.Activity
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.asSharedFlow

/** Recebe o retorno do login do TIDAL (zeroplayer://tidal-auth?code=...&state=...). */
class TidalAuthCallbackActivity : Activity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        handle(intent)
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        handle(intent)
    }

    private fun handle(intent: Intent?) {
        intent?.data?.let(TidalAuthCoordinator::emit)
        // Volta para o app já aberto
        packageManager.getLaunchIntentForPackage(packageName)?.let { launch ->
            launch.addFlags(Intent.FLAG_ACTIVITY_REORDER_TO_FRONT or Intent.FLAG_ACTIVITY_SINGLE_TOP)
            startActivity(launch)
        }
        finish()
    }
}

object TidalAuthCoordinator {
    const val REDIRECT_URI = "zeroplayer://tidal-auth"

    private val callbacks = MutableSharedFlow<Uri>(replay = 1, extraBufferCapacity = 1)
    val events: SharedFlow<Uri> = callbacks.asSharedFlow()

    fun emit(uri: Uri) {
        callbacks.tryEmit(uri)
    }

    @OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
    fun consume() {
        callbacks.resetReplayCache()
    }
}
