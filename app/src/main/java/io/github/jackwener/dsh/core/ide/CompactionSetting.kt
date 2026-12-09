package io.github.jackwener.dsh.core.ide

import android.content.Context

/**
 * 上下文自动压缩 setting, and the engine patch rows that implement it.
 *
 * The engine ships compaction plugins (`dsh-compaction`, `dsh-command-compact`) that are not enabled by
 * default, so the context ring used to climb to 100% with nothing happening. Stored in SharedPreferences
 * rather than the settings database: adding a column to that Room entity would need a migration for a
 * single pair of values.
 */
object CompactionSetting {

	private fun prefs(c: Context) = c.getSharedPreferences("dsh_compaction", Context.MODE_PRIVATE)

	fun enabled(c: Context): Boolean = prefs(c).getBoolean("enabled", true)

	fun threshold(c: Context): Int = prefs(c).getInt("threshold", 90).coerceIn(50, 98)

	fun setEnabled(c: Context, on: Boolean) = prefs(c).edit().putBoolean("enabled", on).apply()

	fun setThreshold(c: Context, pct: Int) = prefs(c).edit().putInt("threshold", pct.coerceIn(50, 98)).apply()

	/** The settings row's detail line. */
	fun summary(c: Context): String =
		if (enabled(c)) "开 · 到 ${threshold(c)}% 自动压缩" else "关（上下文满了只能手动压）"

	/**
	 * `compaction` does the work at [threshold] percent and keeps the last 6 messages; `command-compact`
	 * adds the /compact command, which the chat's 立即压缩 button sends.
	 */
	fun patchRows(c: Context): String {
		if (!enabled(c)) return ""
		val ratio = threshold(c) / 100.0
		return "\n- id: compaction\n  config: {\"threshold\":$ratio,\"keepRecent\":6}\n" +
			"- id: command-compact\n  disabled: false\n"
	}
}
