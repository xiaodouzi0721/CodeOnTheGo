package io.github.jackwener.dsh.feature.deferred

import android.app.Activity
import android.os.Bundle

/**
 * DSH used this activity to start the engine from a notification tap. The engine is started by
 * the IDE now, so the screen only closes itself; the extras keep DSH's notification code compiling.
 */
class DeferredRunActivity : Activity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        finish()
    }

    companion object {
        const val EXTRA_SESSION = "dsh.deferred.session"
        const val EXTRA_TEXT = "dsh.deferred.text"
        const val EXTRA_RULE = "dsh.deferred.rule"
    }
}
