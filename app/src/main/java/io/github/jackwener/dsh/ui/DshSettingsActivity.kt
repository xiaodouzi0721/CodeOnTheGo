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
		row(
			getString(R.string.dsh_settings_key),
			secrets.read()?.let { mask(it) } ?: getString(R.string.dsh_settings_key_empty),
		) { editKey() }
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
			val label = runCatching {
				val st = settings.current()
				val catalog = engine.catalog(st)
				val provider = catalog.providers.firstOrNull { it.id == st.provider } ?: catalog.providers.firstOrNull()
				val model = provider?.models?.firstOrNull { it.id == st.model } ?: provider?.models?.firstOrNull()
				listOfNotNull(provider?.label, model?.name ?: model?.id ?: st.model.takeIf { it.isNotBlank() })
					.ifEmpty { listOf("DeepSeek") }
					.joinToString(" · ")
			}.getOrDefault("")
			(modelRow.getChildAt(1) as? TextView)?.text = label
		}
		row(getString(R.string.dsh_settings_usage), usageLabel()) { }
		row(getString(R.string.dsh_settings_workspace), workspaceLabel()) { }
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
		row(getString(R.string.dsh_settings_remote), getString(R.string.dsh_settings_remote_hint)) { }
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

	/** Model picker: every route the engine reports, flat. */
	private fun showModelPicker() {
		lifecycleScope.launch {
			val st = settings.current()
			val catalog = engine.catalog(st)
			val entries = catalog.providers.flatMap { p ->
				p.models.map { m -> (p.label + " · " + (m.name ?: m.id)) to (p.id to m.id) }
			}
			if (entries.isEmpty()) {
				AlertDialog.Builder(this@DshSettingsActivity)
					.setMessage(R.string.dsh_settings_model_empty)
					.setPositiveButton(R.string.dsh_chat_key_close, null)
					.show()
				return@launch
			}
			AlertDialog.Builder(this@DshSettingsActivity)
				.setTitle(R.string.dsh_settings_model)
				.setItems(entries.map { it.first }.toTypedArray()) { _, i ->
					val (provider, model) = entries[i].second
					lifecycleScope.launch {
						runCatching { settings.setModel(provider, model) }
						build()
					}
				}
				.setNegativeButton(R.string.dsh_chat_key_cancel, null)
				.show()
		}
	}

	private fun usageLabel(): String = "点开查看各日用量"

	private fun workspaceLabel(): String =
		runCatching { java.io.File(filesDir, "home").path }.getOrDefault("")

	/** Engine web_search tool: on by default; the agent may still choose not to search. */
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
		val field = EditText(this).apply {
			hint = getString(R.string.dsh_chat_key_hint)
			setText(secrets.read().orEmpty())
			setSingleLine()
		}
		AlertDialog.Builder(this)
			.setTitle(R.string.dsh_chat_key_title)
			.setView(field)
			.setPositiveButton(R.string.dsh_chat_key_save) { _, _ ->
				val key = field.text?.toString()?.trim().orEmpty()
				if (key.isEmpty()) secrets.clear() else secrets.write(key)
				lifecycleScope.launch {
					runCatching { engine.stop() }
					runCatching { engine.keepAlive() }
					build()
				}
			}
			.setNegativeButton(R.string.dsh_chat_key_cancel, null)
			.show()
	}
}
