package io.github.jackwener.dsh.core.update

import android.content.Context
import android.os.Build
import androidx.core.content.edit
import io.github.jackwener.dsh.core.platform.DshLang
import io.github.jackwener.dsh.core.platform.Notifications

/**
 * 更新装好后不要自己弹出来。
 *
 * Some ROMs (HyperOS/MIUI among them) re-open an app right after it replaced itself, which dropped
 * the user out of whatever they were doing. This keeps that one launch out of the way: it is
 * detected from the package's own `lastUpdateTime` plus the versionCode the app last ran as, so no
 * broadcast has to arrive first (it often arrives after the activity). The engine still starts —
 * only the window is kept back — and the notification says the update is in place.
 */
object UpdateRestart {
	private const val PREFS = "app_update"
	private const val KEY_LAST_CODE = "last_version_code"
	private const val KEY_HIDDEN_AT = "hidden_at"
	/**
	 * A launch this soon after the install is the ROM's own re-open (measured at ~1.4 s), not the user
	 * tapping the icon minutes later; the window stays short so a tap right after updating still works.
	 */
	private const val WINDOW_MS = 45_000L
	private const val NOTIFICATION_ID = 0x51D0

	private fun versionCode(context: Context): Long = runCatching {
		val info = context.packageManager.getPackageInfo(context.packageName, 0)
		if (Build.VERSION.SDK_INT >= 28) info.longVersionCode else @Suppress("DEPRECATION") info.versionCode.toLong()
	}.getOrDefault(0L)

	private fun updatedAt(context: Context): Long = runCatching {
		context.packageManager.getPackageInfo(context.packageName, 0).lastUpdateTime
	}.getOrDefault(0L)

	/**
	 * True when this install went through an update rather than a first install: the package existed
	 * well before its lastUpdateTime. That is what makes the very first update (the one that brings
	 * this code in) suppress the ROM's re-open too — no earlier version could have left a marker.
	 */
	private fun isUpdate(context: Context): Boolean = runCatching {
		val info = context.packageManager.getPackageInfo(context.packageName, 0)
		info.lastUpdateTime - info.firstInstallTime > 60_000L
	}.getOrDefault(false)

	/**
	 * True once per install: the app was just updated and this is its first screen since. The next
	 * launch (the user's own tap) is never suppressed.
	 */
	fun suppressThisLaunch(context: Context): Boolean {
		val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
		val code = versionCode(context)
		val last = prefs.getLong(KEY_LAST_CODE, 0L)
		val at = updatedAt(context)
		val justUpdated = at > 0 && System.currentTimeMillis() - at in 0..WINDOW_MS
		prefs.edit { putLong(KEY_LAST_CODE, code) }
		// A fresh install (no earlier build) is the user opening what they just installed: never hidden.
		if (!isUpdate(context) || !justUpdated) return false
		if (last != 0L && last == code) return false
		if (prefs.getLong(KEY_HIDDEN_AT, 0L) >= at) return false
		prefs.edit { putLong(KEY_HIDDEN_AT, System.currentTimeMillis()) }
		return true
	}

	/** Says the update landed, so the screen staying away does not look like a crash. */
	fun notifyReady(context: Context) {
		runCatching {
			Notifications.createChannels(context)
			Notifications.post(
				context,
				Notifications.CHANNEL_UPDATES,
				NOTIFICATION_ID,
				DshLang.t("更新完成", "Update installed"),
				DshLang.t("新版本已经装好了，点这里打开。", "The new version is installed — tap to open."),
				null,
				Notifications.openRunning(context),
			)
		}
	}

	/** Debug helper: the installed versionCode this module compared against. */
	fun installedCode(context: Context): Long = versionCode(context)
}
