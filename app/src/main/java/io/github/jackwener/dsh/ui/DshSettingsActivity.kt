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

	private lateinit var list: LinearLayout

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
		row(getString(R.string.dsh_settings_update), getString(R.string.dsh_settings_update_hint)) { checkUpdate() }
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
	private fun checkUpdate() {
		startActivity(
			android.content.Intent(
				android.content.Intent.ACTION_VIEW,
				android.net.Uri.parse("https://github.com/xiaodouzi0721/CodeOnTheGo/releases/tag/dsh-latest"),
			)
		)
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
