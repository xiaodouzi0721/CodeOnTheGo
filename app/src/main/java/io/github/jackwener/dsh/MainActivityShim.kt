package io.github.jackwener.dsh

import android.app.Activity
import android.content.Intent
import android.os.Bundle

/**
 * Notification entry point kept for DSH's notification code. The merged app's real UI lives in
 * CodeOnTheGo, so this forwards to the IDE's main screen and is not registered as a launcher.
 */
class MainActivity : Activity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        runCatching {
            startActivity(Intent().setClassName(packageName, "com.itsaky.androidide.activities.MainActivity"))
        }
        finish()
    }

    companion object {
        const val EXTRA_SESSION = "dsh.session"
        const val EXTRA_SECTION = "dsh.section"
        const val EXTRA_OPEN_RUNNING = "dsh.open_running"
    }
}
