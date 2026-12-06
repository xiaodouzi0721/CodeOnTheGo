package io.github.jackwener.dsh.ui

import android.content.Intent
import android.graphics.drawable.GradientDrawable
import android.os.Bundle
import android.speech.tts.TextToSpeech
import android.text.format.DateFormat
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.EditText
import android.widget.ImageButton
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.lifecycle.lifecycleScope
import com.itsaky.androidide.R
import dagger.hilt.android.AndroidEntryPoint
import io.github.jackwener.dsh.core.data.SecretStore
import io.github.jackwener.dsh.core.data.SettingsRepository
import io.github.jackwener.dsh.core.engine.EngineManager
import io.github.jackwener.dsh.core.session.Block
import io.github.jackwener.dsh.core.session.Conversation
import io.github.jackwener.dsh.core.session.Projector
import io.github.jackwener.dsh.core.session.SessionModel
import io.github.jackwener.dsh.core.session.SessionStore
import io.github.jackwener.dsh.core.session.ToolState
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.firstOrNull
import kotlinx.coroutines.launch
import java.util.Locale
import javax.inject.Inject

/**
 * The assistant, modelled on the DeepSeek client: bare white canvas, a small header, the model row
 * above the composer (route + reasoning switch), and the conversation itself. All assistant
 * surfaces are drawn with plain views here; this screen is the only entry point to them.
 */
@AndroidEntryPoint
open class DshChatActivity : AppCompatActivity() {

	@Inject lateinit var sessions: SessionStore
	@Inject lateinit var settings: SettingsRepository
	@Inject lateinit var engine: EngineManager
	@Inject lateinit var secrets: SecretStore

	private var sessionId: String? = null
	private var observing: Job? = null
	private lateinit var messages: LinearLayout
	private lateinit var scroll: ScrollView
	private lateinit var input: EditText
	private lateinit var greeting: View
	private var lastRendered = ""
	private var lastAssistantText: String? = null
	private var deepThink = false
	private var webSearch = false

	override fun onCreate(savedInstanceState: Bundle?) {
		super.onCreate(savedInstanceState)
		setContentView(R.layout.activity_dsh_chat)
		messages = findViewById(R.id.chat_messages)
		scroll = findViewById(R.id.chat_scroll)
		input = findViewById(R.id.chat_input)
		greeting = findViewById(R.id.chat_greeting)

		findViewById<ImageButton>(R.id.chat_send).setOnClickListener { submit() }
		findViewById<ImageButton>(R.id.chat_sessions).setOnClickListener { showSessions() }
		findViewById<ImageButton>(R.id.chat_new).setOnClickListener { startNewSession() }
		findViewById<ImageButton>(R.id.chat_speak).setOnClickListener { speakLast() }
		findViewById<ImageButton>(R.id.chat_settings).setOnClickListener {
			startActivity(Intent(this, DshSettingsActivity::class.java))
		}
		findViewById<TextView>(R.id.chat_model_label).setOnClickListener { showModelPicker() }
		findViewById<TextView>(R.id.chat_reasoning).setOnClickListener { toggleReasoning() }
		findViewById<TextView>(R.id.chat_deep_think).setOnClickListener {
			deepThink = !deepThink
			it.alpha = if (deepThink) 1f else 0.45f
		}
		findViewById<TextView>(R.id.chat_web_search).setOnClickListener {
			webSearch = !webSearch
			it.alpha = if (webSearch) 1f else 0.45f
		}

		// reopen the last conversation; a new one only when nothing is stored
		val stored = savedInstanceState?.getString(KEY_SESSION)
			?: getSharedPreferences("dsh_chat", MODE_PRIVATE).getString(KEY_SESSION, null)
		openSession(stored)
		refreshModelRow()
	}

	override fun onSaveInstanceState(outState: Bundle) {
		super.onSaveInstanceState(outState)
		sessionId?.let { outState.putString(KEY_SESSION, it) }
	}

	private fun openSession(existing: String?) {
		val id = existing ?: sessions.newSessionId()
		sessionId = id
		getSharedPreferences("dsh_chat", MODE_PRIVATE).edit().putString(KEY_SESSION, id).apply()
		observing?.cancel()
		observing = lifecycleScope.launch {
			sessions.state(id).collect { live ->
				render(Projector.conversation(live.events, live.running), live.running)
			}
		}
	}

	private fun startNewSession() = openSession(null)

	private fun submit() {
		val text = input.text?.toString()?.trim().orEmpty()
		val id = sessionId ?: return
		if (text.isEmpty()) return
		input.setText("")
		lifecycleScope.launch {
			runCatching { sessions.send(id, text) }
				.onFailure { addLine("发送失败：" + (it.message ?: ""), assistant = true, dim = true) }
		}
	}

	// ---- render -------------------------------------------------------------------------

	private fun render(conversation: Conversation, running: Boolean) {
		val stamp = buildString {
			append(conversation.turns.size)
			conversation.turns.forEach { append('|').append(it.key).append(it.blocks.size) }
			append(running)
		}
		if (stamp == lastRendered) return
		lastRendered = stamp
		messages.removeAllViews()
		greeting.visibility = if (conversation.turns.isEmpty()) View.VISIBLE else View.GONE
		lastAssistantText = conversation.turns.asReversed().asSequence()
			.flatMap { it.blocks.asReversed().asSequence() }
			.filterIsInstance<Block.Text>()
			.map { it.text }
			.firstOrNull { it.isNotBlank() }
		conversation.turns.forEach { turn ->
			turn.user?.let { addLine(it.text, assistant = false) }
			turn.blocks.forEach { b ->
				when (b) {
					is Block.Text -> if (b.text.isNotBlank()) addLine(b.text, assistant = true)
					is Block.Reasoning -> if (b.text.isNotBlank()) addReasoning(b.text)
					is Block.Tool -> {
						val mark = when (b.state) {
							ToolState.Running -> "…"
							ToolState.Done -> "✓"
							else -> "✕"
						}
						addLine("🔧 ${b.name} $mark", assistant = true, dim = true)
					}
					is Block.Notice -> addLine(b.text, assistant = true, dim = true)
					is Block.Compaction -> addLine("上下文已压缩", assistant = true, dim = true)
				}
			}
		}
		if (running) addLine("思考中…", assistant = true, dim = true)
		scroll.post { scroll.fullScroll(View.FOCUS_DOWN) }
	}

	/** Assistant prose: plain text on the canvas (DeepSeek's own layout). */
	private fun addLine(text: String, assistant: Boolean, dim: Boolean = false) {
		val tv = TextView(this).apply {
			this.text = text
			textSize = if (dim) 13f else 15.5f
			setTextIsSelectable(true)
			setLineSpacing(0f, 1.15f)
			setPadding(4, 6, 4, 6)
			setTextColor(
				when {
					dim -> 0xFF8A9099.toInt()
					assistant -> 0xFF111418.toInt()
					else -> 0xFF1B2A41.toInt()
				},
			)
			if (!assistant) {
				background = GradientDrawable().apply {
					cornerRadius = 36f
					setColor(0xFFEDF2FF.toInt())
				}
				setPadding(16, 10, 16, 10)
			}
		}
		messages.addView(tv, LinearLayout.LayoutParams(
			ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT,
		).apply {
			topMargin = 6
			gravity = if (assistant) Gravity.START else Gravity.END
		})
	}

	/** Reasoning block: folded until tapped. */
	private fun addReasoning(text: String) {
		val body = TextView(this).apply {
			this.text = text
			textSize = 13f
			setTextColor(0xFF6B7280.toInt())
			setPadding(4, 4, 4, 8)
			visibility = View.GONE
		}
		val head = TextView(this).apply {
			this.text = getString(R.string.dsh_chat_thinking)
			textSize = 13f
			setTextColor(0xFF8A9099.toInt())
			setPadding(4, 6, 4, 2)
			setOnClickListener {
				val show = body.visibility != View.VISIBLE
				body.visibility = if (show) View.VISIBLE else View.GONE
				this.text = if (show) getString(R.string.dsh_chat_thinking_open) else getString(R.string.dsh_chat_thinking)
			}
		}
		messages.addView(head)
		messages.addView(body)
	}

	// ---- sessions -----------------------------------------------------------------------

	private fun showSessions() {
		lifecycleScope.launch {
			val rows = sessions.topLevelSessions().firstOrNull()
				?.filter { io.github.jackwener.dsh.core.session.SessionVisibility.listed(it) }
				.orEmpty()
			val labels = rows.map { s ->
				(s.title.ifBlank { getString(R.string.dsh_chat_untitled) }) + "   " +
					DateFormat.format("MM-dd HH:mm", s.updatedAt)
			}.toTypedArray()
			AlertDialog.Builder(this@DshChatActivity)
				.setTitle(R.string.dsh_chat_sessions)
				.setItems(labels) { _, which ->
					val target = rows.getOrNull(which) ?: return@setItems
					lastRendered = ""
					messages.removeAllViews()
					openSession(target.id)
				}
				.setNeutralButton(R.string.dsh_chat_new) { _, _ -> startNewSession() }
				.setNegativeButton(R.string.dsh_chat_close, null)
				.show()
		}
	}

	// ---- model row ----------------------------------------------------------------------

	private fun showModelPicker() {
		lifecycleScope.launch {
			runCatching {
				val st = settings.current()
				val catalog = engine.catalog(st)
				val entries = catalog.providers.flatMap { p ->
					p.models.map { m -> (p.label + " · " + (m.name ?: m.id)) to (p.id to m.id) }
				}
				if (entries.isEmpty()) {
					addLine(getString(R.string.dsh_settings_model_empty), assistant = true, dim = true)
					return@launch
				}
				AlertDialog.Builder(this@DshChatActivity)
					.setTitle(R.string.dsh_chat_model_pick)
					.setItems(entries.map { it.first }.toTypedArray()) { _, i ->
						val (provider, model) = entries[i].second
						val id = sessionId ?: return@setItems
						lifecycleScope.launch {
							runCatching { sessions.setModel(id, SessionModel(provider, model, null)) }
							refreshModelRow()
						}
					}
					.setNegativeButton(R.string.dsh_chat_key_cancel, null)
					.show()
			}.onFailure { addLine("模型列表不可用：" + (it.message ?: ""), assistant = true, dim = true) }
		}
	}

	private fun refreshModelRow() {
		lifecycleScope.launch {
			runCatching {
				val st = settings.current()
				val catalog = engine.catalog(st)
				val provider = catalog.providers.firstOrNull { it.id == st.provider } ?: catalog.providers.firstOrNull()
				val model = provider?.models?.firstOrNull { it.id == st.model } ?: provider?.models?.firstOrNull()
				val text = listOfNotNull(provider?.label, model?.name ?: model?.id).joinToString(" · ")
				findViewById<TextView>(R.id.chat_model_label)?.text =
					text.ifBlank { getString(R.string.dsh_chat_model_default) }
			}
		}
	}

	private fun toggleReasoning() {
		lifecycleScope.launch {
			runCatching {
				val id = sessionId ?: return@launch
				val st = settings.current()
				val effort = if (st.reasoningCatalog != null) "high" else null
				sessions.setModel(id, SessionModel(st.provider, st.model, effort))
				addLine(getString(R.string.dsh_chat_reasoning_on), assistant = true, dim = true)
			}
		}
	}

	// ---- speech -------------------------------------------------------------------------

	private fun speakLast() {
		val text = lastAssistantText
		if (text.isNullOrBlank()) {
			addLine(getString(R.string.dsh_chat_nothing_to_speak), assistant = true, dim = true)
			return
		}
		runCatching {
			val tts = TextToSpeech(this) { }
			tts.language = Locale.CHINA
			tts.speak(text.take(4000), TextToSpeech.QUEUE_FLUSH, null, "dsh-reply")
		}.onFailure { addLine(getString(R.string.dsh_chat_tts_failed), assistant = true, dim = true) }
	}

	private companion object {
		const val KEY_SESSION = "dsh.chat.session"
	}
}
