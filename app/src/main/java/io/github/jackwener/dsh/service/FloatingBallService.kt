package io.github.jackwener.dsh.service

import android.app.Service
import android.content.Intent
import android.os.IBinder
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/**
 * The merged app has no floating ball: CodeOnTheGo draws its own chrome and the user asked for the
 * overlay to go away. The class stays because DSH's screenshot path hides its own overlays through
 * [withoutOverlays]; with no overlays there is nothing to hide, so it only runs the capture.
 */
class FloatingBallService : Service() {
    override fun onBind(intent: Intent?): IBinder? = null

    companion object {
        private val shotLock = Mutex()

        /** Runs [capture] with DSH's own overlays hidden. None exist in this build. */
        suspend fun <T> withoutOverlays(capture: suspend () -> T): T = shotLock.withLock { capture() }
    }
}
