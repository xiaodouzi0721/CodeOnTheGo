package io.github.jackwener.dsh.core.ide

import android.content.Context
import android.provider.Settings

/**
 * What this install is actually allowed to do, phrased for the assistant.
 *
 * The assistant used to guess (it would try `pm install` and fail, or not try root at all). This turns
 * the permission screen's checks into the one paragraph written into AGENTS.md before every engine start.
 */
object PermissionState {

	fun allFiles(context: Context): Boolean = android.os.Environment.isExternalStorageManager()

	fun notifications(context: Context): Boolean =
		runCatching { androidx.core.app.NotificationManagerCompat.from(context).areNotificationsEnabled() }
			.getOrDefault(false)

	fun accessibility(context: Context): Boolean = runCatching {
		Settings.Secure.getString(context.contentResolver, Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES)
			.orEmpty().split(':').any { it.startsWith(context.packageName) }
	}.getOrDefault(false)

	fun wirelessAdb(context: Context): Boolean = runCatching {
		Settings.Global.getInt(context.contentResolver, "adb_wifi_enabled", 0) == 1
	}.getOrDefault(false)

	fun shizuku(): Boolean = runCatching { rikka.shizuku.Shizuku.pingBinder() }.getOrDefault(false)

	/** `su -c id` with a short wait; cached for the process because the answer does not change. */
	@Volatile private var rootCache: Boolean? = null

	fun root(): Boolean = rootCache ?: runCatching {
		val p = ProcessBuilder("su", "-c", "id").redirectErrorStream(true).start()
		val done = p.waitFor(1500, java.util.concurrent.TimeUnit.MILLISECONDS)
		val out = if (done) p.inputStream.bufferedReader().readText() else ""
		if (!done) runCatching { p.destroyForcibly() }
		(out.contains("uid=0")).also { rootCache = it }
	}.getOrElse { false }

	/** The paragraph appended to AGENTS.md. Written for the model, so it says what to do, not just what is on. */
	fun describe(context: Context): String {
		val root = root()
		val shizuku = shizuku()
		val a11y = accessibility(context)
		return buildString {
			appendLine("## 这台机器给了你哪些权限（每次启动由 App 写入，状态是实时的）")
			appendLine("- 所有文件访问：").append(if (allFiles(context)) "有（能读写 /sdcard 上的工程）" else "**没有**（读写 /sdcard 会失败，先让用户去「权限」页授权）").append('\n')
			appendLine("- 通知：").append(if (notifications(context)) "有" else "被关闭（发了提醒用户看不到）").append('\n')
			appendLine("- 无障碍（屏幕控制）：").append(if (a11y) "已开启（screen_* 系列工具可用）" else "**未开启**（screen_* 工具会失败，别硬试）").append('\n')
			appendLine("- 无线调试（ADB）：").append(if (wirelessAdb(context)) "已开启" else "未开启").append('\n')
			appendLine("- Shizuku：").append(if (shizuku) "运行中（可用 shell 身份装包、改系统设置）" else "未运行").append('\n')
			appendLine("- root：").append(
				if (root) {
					"**可用** —— 装包/重启/抓全量日志优先用 `su -c`（比 Shizuku 稳，也不用用户点确认）：" +
						"`su -c \"pm install -r -d <apk>\"`、`su -c \"am force-stop <包名>\"`、`su -c \"logcat -d\"`"
				} else {
					"没有 —— 装包要么走 Shizuku，要么让用户在系统弹窗点一次；logcat 只能看到本 App 进程"
				},
			).append('\n')
			appendLine("- 自己检查：`ide_terminal` 里 `id`、`adb devices`、`settings get global adb_wifi_enabled` 都能反映真实状态。")
		}
	}
}
