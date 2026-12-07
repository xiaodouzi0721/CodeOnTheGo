package io.github.jackwener.dsh.ui

import android.os.Bundle
import android.view.Gravity
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.TextView
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.lifecycle.lifecycleScope
import com.itsaky.androidide.R
import dagger.hilt.android.AndroidEntryPoint
import io.github.jackwener.dsh.core.data.SecretStore
import io.github.jackwener.dsh.core.data.SettingsRepository
import io.github.jackwener.dsh.core.engine.EngineManager
import io.github.jackwener.dsh.core.update.UpdateFailure
import io.github.jackwener.dsh.core.update.UpdateState
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import javax.inject.Inject

/**
 * Settings for the assistant: the DeepSeek credential, the model the engine reports, and the
 * engine's own lifecycle. Drawn with plain rows so it matches the chat screen.
 */
@AndroidEntryPoint
class DshSettingsActivity : AppCompatActivity() {

	@Inject lateinit var secrets: SecretStore
	@Inject lateinit var engine: EngineManager
	@Inject lateinit var settings: SettingsRepository
	@Inject lateinit var usage: io.github.jackwener.dsh.core.data.UsageDao
	@Inject lateinit var updater: io.github.jackwener.dsh.core.update.AppUpdater

	private lateinit var list: LinearLayout
	/** The updater's dialog is a single window: its state emits repeatedly while downloading. */
	private var updateDialog: AlertDialog? = null
	private var updatePromptKey: String? = null

	override fun onCreate(savedInstanceState: Bundle?) {
		super.onCreate(savedInstanceState)
		setContentView(R.layout.activity_dsh_settings)
		list = findViewById(R.id.settings_list)
		build()
	}

	private fun build() {
		list.removeAllViews()
		// SecretStore reads and decrypts through AndroidKeyStore: never on the main thread. The row is
		// created with a placeholder and filled once the value arrives.
		val keyRow = row(
			getString(R.string.dsh_settings_key),
			getString(R.string.dsh_settings_key_empty),
		) { editKey() }
		lifecycleScope.launch {
			val key = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) { runCatching { secrets.read() }.getOrNull() }
			if (!isFinishing) (keyRow.getChildAt(1) as? TextView)?.text =
				key?.let { mask(it) } ?: getString(R.string.dsh_settings_key_empty)
		}
		val st = engine.state.value.toString()
		row(getString(R.string.dsh_settings_engine), st, null)
		row(getString(R.string.dsh_settings_restart), getString(R.string.dsh_settings_restart_hint)) {
			lifecycleScope.launch {
				runCatching { engine.stop() }
				runCatching { engine.keepAlive() }
				build()
			}
		}
		row(getString(R.string.dsh_automation_title), getString(R.string.dsh_automation_empty)) {
			startActivity(android.content.Intent(this, DshAutomationActivity::class.java))
		}
		val modelRow = row(getString(R.string.dsh_settings_model), "") { showModelPicker() }
		lifecycleScope.launch {
			val route = engine.currentRoute
			val label = route?.let {
				it.model.removePrefix("deepseek-").removePrefix("DeepSeek-") +
					(if (it.effort.isNotBlank()) " · " + it.effort else "")
			} ?: getString(R.string.dsh_chat_model_default)
			(modelRow.getChildAt(1) as? TextView)?.text = label
		}
		row(getString(R.string.dsh_settings_usage), usageLabel()) { showUsage() }
		row(getString(R.string.dsh_settings_workspace), workspaceLabel(), null)
		row(getString(R.string.dsh_settings_web_search), getString(R.string.dsh_settings_web_search_hint)) { toggleWebSearch() }
		row(getString(R.string.dsh_account_title), getString(R.string.dsh_account_hint)) {
			startActivity(android.content.Intent(this, DshAccountActivity::class.java))
		}
		row(getString(R.string.dsh_extensions_title), getString(R.string.dsh_extensions_empty)) {
			startActivity(android.content.Intent(this, DshExtensionsActivity::class.java))
		}
		// 检查更新 goes through the in-app updater (download, SHA-256 + signer check, then install).
		// It used to open the GitHub release page, which meant a manual APK download every time.
		val updateRow = row(getString(R.string.dsh_settings_update), "点这里检查并安装更新") {
			updater.checkNow()
		}
		updateRow.setOnLongClickListener {
			openReleasePage()
			true
		}
		lifecycleScope.launch {
			updater.state.collect { st -> renderUpdateState(st, updateRow) }
		}
		// A manual check that finds nothing must still say so ("已是最新"), otherwise the row looks dead.
		lifecycleScope.launch {
			updater.lastCheck.collect { last ->
				val at = last?.let {
					java.text.SimpleDateFormat("HH:mm", java.util.Locale.getDefault()).format(java.util.Date(it.at))
				}
				val text = when (val r = last?.result) {
					null -> null
					io.github.jackwener.dsh.core.update.CheckResult.UpToDate -> "已是最新版本 · $at"
					is io.github.jackwener.dsh.core.update.CheckResult.Found -> "发现新版本 ${r.versionName} · $at"
					is io.github.jackwener.dsh.core.update.CheckResult.Unsupported -> "${r.versionName} 需要 Android API ${r.minSdk}+"
					is io.github.jackwener.dsh.core.update.CheckResult.Skipped -> "${r.versionName} 已跳过"
					is io.github.jackwener.dsh.core.update.CheckResult.Failed -> "检查失败：${r.detail}"
				}
				if (text != null && updateDialog?.isShowing != true) {
					(updateRow.getChildAt(1) as? TextView)?.text = text
				}
			}
		}
		row(getString(R.string.dsh_settings_trajectory), "") {
			startActivity(android.content.Intent(this, DshTrajectoryActivity::class.java))
		}
		// 远程模式 has no implementation yet: say so instead of pretending the row opens something.
		row(
			getString(R.string.dsh_settings_remote),
			getString(R.string.dsh_settings_remote_hint) + "（暂未实现，需要电脑端运行 dsh）",
			null,
		)
		row(getString(R.string.dsh_settings_about), getString(R.string.app_name)) {
			startActivity(android.content.Intent(this, com.itsaky.androidide.activities.AboutActivity::class.java))
		}
	}

	/** One tappable settings row: title, optional detail, chevron when it opens something. */
	private fun row(title: String, detail: String?, onClick: (() -> Unit)?): LinearLayout {
		val box = LinearLayout(this).apply {
			orientation = LinearLayout.VERTICAL
			setPadding(18, 16, 18, 16)
			background = android.graphics.drawable.GradientDrawable().apply {
				cornerRadius = 26f
				setColor(0xFFFFFFFF.toInt())
				setStroke(2, 0xFFE6E9EF.toInt())
			}
			if (onClick != null) setOnClickListener { onClick() }
		}
		box.addView(TextView(this).apply {
			text = title
			textSize = 15.5f
			setTextColor(0xFF0B1F3A.toInt())
			setTypeface(typeface, android.graphics.Typeface.BOLD)
		})
		if (!detail.isNullOrBlank()) box.addView(TextView(this).apply {
			text = detail
			textSize = 13f
			setTextColor(0xFF6B7280.toInt())
			setPadding(0, 6, 0, 0)
		})
		list.addView(box, LinearLayout.LayoutParams(
			LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT,
		).apply { bottomMargin = 12 })
		return box
	}

	/** Opens the release page: the APK ships from there, so that is the canonical update source. */
	/** The release page stays reachable (long-press the row) for a manual download. */
	/** The release page stays reachable (long-press the update row) for a manual download. */
	private fun openReleasePage() {
		runCatching {
			startActivity(
				android.content.Intent(
					android.content.Intent.ACTION_VIEW,
					android.net.Uri.parse("https://github.com/xiaodouzi0721/CodeOnTheGo/releases/tag/dsh-latest"),
				),
			)
		}
	}

	/** One line for the row: what the updater is doing right now. */
	private fun updateDetail(st: UpdateState): String = when (st) {
		UpdateState.None -> "点这里检查并安装更新"
		is UpdateState.Available -> "发现新版本 ${st.m.versionName}，点这里下载"
		is UpdateState.Downloading -> {
			val pct = if (st.total > 0) st.done * 100 / st.total else 0
			"正在下载 ${st.m.versionName}… $pct%"
		}
		is UpdateState.Verifying -> "正在校验 ${st.m.versionName}…"
		is UpdateState.Ready -> "${st.m.versionName} 已下载，点这里安装"
		is UpdateState.AwaitingUnknownSources -> "允许「安装未知应用」后会自动继续"
		is UpdateState.Installing -> "正在安装…"
		is UpdateState.Failed -> "上次失败，点这里重试"
	}

	private fun renderUpdateState(st: UpdateState, row: LinearLayout) {
		if (isFinishing) return
		(row.getChildAt(1) as? TextView)?.text = updateDetail(st)
		when (st) {
			is UpdateState.Available -> if (!st.signerOk) {
				prompt(
					"available-${st.m.versionCode}",
					"发现新版本 ${st.m.versionName}",
					"这个发布包的签名和当前安装的不一致（自己编译的包会这样），不能覆盖安装，只能手动下载。",
					"打开发布页" to { openReleasePage() },
					"稍后" to null,
				)
			} else {
				prompt(
					"available-${st.m.versionCode}",
					"发现新版本 ${st.m.versionName}",
					"下载会接着上次的进度继续；装包前会校验 SHA-256 和签名。",
					"下载" to { updater.startDownload() },
					"跳过此版本" to { updater.skip() },
					"稍后" to { updater.later() },
				)
			}
			is UpdateState.Ready -> prompt(
				"ready-${st.m.versionCode}",
				"${st.m.versionName} 已下载",
				"安装会替换当前应用，正在进行的对话会被结束。" +
					if (updater.agentBusy()) "\n\n（现在有一条任务正在跑，安装会中断它。）" else "",
				"安装" to { updater.install(this, updater.agentBusy()) },
				"稍后" to { updater.later() },
			)
			is UpdateState.Failed -> prompt(
				"failed-${System.currentTimeMillis() / 60_000}",
				"更新失败",
				when (val f = st.failure) {
					is UpdateFailure.Network -> f.detail
					is UpdateFailure.NoSpace -> "空间不足，需要 ${f.needed / (1024 * 1024)} MB"
					is UpdateFailure.Apk -> f.problem.toString()
					UpdateFailure.UnknownSourcesDenied -> "没有允许「安装未知应用」"
					is UpdateFailure.Install -> "安装失败：${f.message ?: f.status}"
				},
				"知道了" to null,
			)
			else -> Unit
		}
	}

	/**
	 * One updater dialog at a time. [key] keeps a state that keeps emitting (download progress) from
	 * reopening a dialog the user already dismissed.
	 */
	private fun prompt(key: String, title: String, message: String, vararg buttons: Pair<String, (() -> Unit)?>) {
		if (updatePromptKey == key) return
		updateDialog?.dismiss()
		updatePromptKey = key
		val builder = AlertDialog.Builder(this).setTitle(title).setMessage(message)
		buttons.getOrNull(0)?.let { b -> builder.setPositiveButton(b.first) { _, _ -> b.second?.invoke() } }
		buttons.getOrNull(1)?.let { b -> builder.setNeutralButton(b.first) { _, _ -> b.second?.invoke() } }
		buttons.getOrNull(2)?.let { b -> builder.setNegativeButton(b.first) { _, _ -> b.second?.invoke() } }
		builder.setOnDismissListener {
			updateDialog = null
			if (updatePromptKey == key) updatePromptKey = null
		}
		updateDialog = builder.show()
	}

	private fun usageLabel(): String = "点开查看各日用量"

	private fun workspaceLabel(): String =
		runCatching { java.io.File(filesDir, "home").path }.getOrDefault("")

	/** Model picker with the DeepSeek models (the engine catalog is empty on this build). */
	private fun showModelPicker() {
		val route = engine.currentRoute
		val provider = route?.provider ?: "deepseek-official"
		val models = listOf(
			"deepseek-flash" to "DeepSeek-V4.1-Flash",
			"deepseek-v4-pro" to "DeepSeek-V4-Pro",
		)
		androidx.appcompat.app.AlertDialog.Builder(this)
			.setTitle(R.string.dsh_settings_model)
			.setItems(models.map { it.second }.toTypedArray()) { _, i ->
				lifecycleScope.launch {
					runCatching {
						settings.setModel(provider, models[i].first)
					}
					build()
				}
			}
			.setNegativeButton(R.string.dsh_chat_key_cancel, null)
			.show()
	}

	/** Per-day token usage from the local table (the key rows are the engine's own meter). */
	private fun showUsage() {
		lifecycleScope.launch {
			val days = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
				runCatching { usage.observe().first() }.getOrNull().orEmpty()
			}
			val total = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
				runCatching { usage.observeTotal().first() }.getOrNull()
			}
			val lines = buildList {
				total?.let {
					add("合计：输入 ${fmtTokens(it.inputTokens)} · 输出 ${fmtTokens(it.outputTokens)} · 缓存命中 ${fmtTokens(it.cachedTokens)}")
					add("")
				}
				if (days.isEmpty()) add("还没有用量记录") else days.forEach { d ->
					add("${d.day}：输入 ${fmtTokens(d.inputTokens)} · 输出 ${fmtTokens(d.outputTokens)} · 缓存 ${fmtTokens(d.cachedTokens)}")
				}
			}
			if (isFinishing) return@launch
			androidx.appcompat.app.AlertDialog.Builder(this@DshSettingsActivity)
				.setTitle(R.string.dsh_settings_usage)
				.setMessage(lines.joinToString("\n"))
				.setPositiveButton(android.R.string.ok, null)
				.show()
		}
	}

	private fun fmtTokens(v: Long): String = when {
		v >= 1_000_000 -> String.format(java.util.Locale.US, "%.1fM", v / 1_000_000.0)
		v >= 1_000 -> String.format(java.util.Locale.US, "%.1fk", v / 1_000.0)
		else -> v.toString()
	}

	private fun toggleWebSearch() {
		lifecycleScope.launch {
			val st = settings.current()
			runCatching { settings.setWebSearch(!st.webSearch) }
			build()
		}
	}

	private fun mask(key: String): String =
		if (key.length <= 8) "••••" else key.take(4) + "••••" + key.takeLast(4)

	private fun editKey() {
		// Read the stored key off the main thread, then open the editor with what is there.
		lifecycleScope.launch {
			val current = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
				runCatching { secrets.read() }.getOrNull()
			}
			if (isFinishing) return@launch
			val field = EditText(this@DshSettingsActivity).apply {
				hint = getString(R.string.dsh_chat_key_hint)
				setText(current.orEmpty())
				setSingleLine()
			}
			AlertDialog.Builder(this@DshSettingsActivity)
				.setTitle(R.string.dsh_chat_key_title)
				.setView(field)
				.setPositiveButton(R.string.dsh_chat_key_save) { _, _ ->
					val key = field.text?.toString()?.trim().orEmpty()
					lifecycleScope.launch {
						kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
							if (key.isEmpty()) secrets.clear() else secrets.write(key)
						}
						runCatching { engine.stop() }
						runCatching { engine.keepAlive() }
						build()
					}
				}
				.setNegativeButton(R.string.dsh_chat_key_cancel, null)
				.show()
		}
	}
}
