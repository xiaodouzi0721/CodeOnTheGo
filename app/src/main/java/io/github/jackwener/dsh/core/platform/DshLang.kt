package io.github.jackwener.dsh.core.platform

import android.content.Context
import android.content.res.Configuration

/**
 * The language of the app's own screens (首次进入时的选择 / 偏好设置 → 语言).
 *
 * The IDE screens read their text from resources, which Android localizes on its own (values/ is
 * English, values-zh-rCN is Chinese); the DSH screens draw their text from Kotlin code instead, so
 * every string they show goes through [t] and follows the same choice. The chosen language is what
 * [AppLanguage] stores for the whole app, so `resources.configuration` already reflects it when an
 * activity starts — [install] only has to remember it.
 */
object DshLang {

	/** True when the app runs in English (per-app language, else the system's). */
	@Volatile
	private var english = false

	val isEnglish: Boolean get() = english

	/** Remember the language every DSH screen then draws in (call from onCreate). */
	fun install(context: Context) = apply(context.resources.configuration)

	/** Same, for a configuration change the screen handled itself. */
	fun install(configuration: Configuration) = apply(configuration)

	private fun apply(c: Configuration) {
		english = c.locales.takeIf { !it.isEmpty }?.get(0)?.language?.equals("en", ignoreCase = true) == true
	}

	/** [zh] when the app is Chinese, [en] when English. */
	fun t(zh: String, en: String): String = if (english) en else zh

	/** The language the AI is asked to answer in. */
	val aiLanguage: String get() = if (english) "English" else "Simplified Chinese"
}
