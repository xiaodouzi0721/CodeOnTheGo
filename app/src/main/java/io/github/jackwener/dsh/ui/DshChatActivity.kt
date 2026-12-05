package io.github.jackwener.dsh.ui

import android.graphics.Typeface
import android.os.Bundle
import android.view.Gravity
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import androidx.appcompat.app.AppCompatActivity
import androidx.lifecycle.lifecycleScope
import com.itsaky.androidide.R
import dagger.hilt.android.AndroidEntryPoint
import io.github.jackwener.dsh.core.session.Block
import io.github.jackwener.dsh.core.session.Conversation
import io.github.jackwener.dsh.core.session.Projector
import io.github.jackwener.dsh.core.data.SecretStore
import io.github.jackwener.dsh.core.engine.EngineManager
import io.github.jackwener.dsh.core.session.SessionStore
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import javax.inject.Inject
import kotlinx.coroutines.flow.firstOrNull

/**
 * The AI chat screen. It reuses DSH's session core ([SessionStore] for the engine round trip and
 * [Projector] for turning the event log into readable turns) and draws the result with plain views,
 * because the Compose UI of DSH needs a Compose generation this build cannot compile against.
 */
@AndroidEntryPoint
open class DshChatActivity : AppCompatActivity() {

	@Inject lateinit var sessions: SessionStore
	@Inject lateinit var secrets: SecretStore
	@Inject lateinit var engine: EngineManager

	private lateinit var messages: LinearLayout
	private lateinit var scroll: ScrollView
	private lateinit var input: EditText
	private lateinit var send: android.widget.ImageButton
	private var sessionId: String? = null
	private var observing: Job? = null
	private var lastRendered: String = ""
	/** Newest assistant prose, for the speak button. */
	private var lastAssistantText: String? = null
	private lateinit var greeting: android.view.View
	private var deepThink = false
	private var webSearch = false

	override fun onCreate(savedInstanceState: Bundle?) {
		super.onCreate(savedInstanceState)
		setContentView(R.layout.activity_dsh_chat)
		messages = findViewById(R.id.chat_messages)
		greeting = findViewById(R.id.chat_greeting)
		findViewById<android.widget.TextView>(R.id.chat_deep_think).setOnClickListener {
			deepThink = !deepThink
			(it as android.widget.TextView).alpha = if (deepThink) 1f else 0.45f
		}
		findViewById<android.widget.TextView>(R.id.chat_web_search).setOnClickListener {
			webSearch = !webSearch
			(it as android.widget.TextView).alpha = if (webSearch) 1f else 0.45f
		}
		scroll = findViewById(R.id.chat_scroll)
		input = findViewById(R.id.chat_input)
		send = findViewById(R.id.chat_send)
		send.setOnClickListener { submit() }
		findViewById<android.widget.ImageButton>(R.id.chat_settings).setOnClickListener {
			startActivity(android.content.Intent(this, DshSettingsActivity::class.java))
		}
		findViewById<android.widget.ImageButton>(R.id.chat_sessions).setOnClickListener { showSessions() }
		findViewById<android.widget.ImageButton>(R.id.chat_speak).setOnClickListener { speakLast() }
		findViewById<android.widget.ImageButton>(R.id.chat_new).setOnClickListener {
			openSession(null)
			lastRendered = ""
			messages.removeAllViews()
		}
		// Resume the last conversation on reopen; a new one is created only when the app process
		// starts without a stored id (or the user taps new chat).
		val stored = savedInstanceState?.getString(KEY_SESSION)
			?: getSharedPreferences("dsh_chat", MODE_PRIVATE).getString(KEY_SESSION, null)
		openSession(stored)
	}

	private fun openSession(existing: String?) {
		val id = existing ?: sessions.newSessionId()
		sessionId = id
		getSharedPreferences("dsh_chat", MODE_PRIVATE).edit().putString(KEY_SESSION, id).apply()
		observing?.cancel()
		observing = lifecycleScope.launch {
			sessions.state(id).collect { live ->
				val conversation = Projector.conversation(live.events, live.running)
				render(conversation, live.running)
			}
		}
	}

	/** API key entry: the engine reads the key when it starts, so saving restarts it. */
	private fun showSettings() {
		val field = EditText(this).apply {
			hint = getString(R.string.dsh_chat_key_hint)
			setText(secrets.read().orEmpty())
			setSingleLine()
		}
		androidx.appcompat.app.AlertDialog.Builder(this)
			.setTitle(R.string.dsh_chat_key_title)
			.setView(field)
			.setPositiveButton(R.string.dsh_chat_key_save) { _, _ ->
				val key = field.text?.toString()?.trim().orEmpty()
				if (key.isEmpty()) secrets.clear() else secrets.write(key)
				lifecycleScope.launch {
					runCatching { engine.stop() }
					runCatching { engine.keepAlive() }
				}
				addLine(getString(R.string.dsh_chat_key_saved), assistant = true, dim = true)
			}
			.setNegativeButton(R.string.dsh_chat_key_cancel, null)
			.show()
	}

	/** Conversation list: switch, delete, or start a new one. */
	private fun showSessions() {
		lifecycleScope.launch {
			val rows = sessions.topLevelSessions().firstOrNull()?.filter {
				io.github.jackwener.dsh.core.session.SessionVisibility.listed(it)
			}.orEmpty()
			val labels = rows.map { s ->
				val t = s.title.ifBlank { getString(R.string.dsh_chat_untitled) }
				t + "   " + android.text.format.DateFormat.format("MM-dd HH:mm", s.updatedAt)
			}.toTypedArray()
			androidx.appcompat.app.AlertDialog.Builder(this@DshChatActivity)
				.setTitle(R.string.dsh_chat_sessions)
				.setItems(labels) { _, which ->
					val target = rows.getOrNull(which) ?: return@setItems
					openSession(target.id)
					lastRendered = ""
					messages.removeAllViews()
				}
				.setNeutralButton(R.string.dsh_chat_new) { _, _ ->
					openSession(null); lastRendered = ""; messages.removeAllViews()
				}
				.setNegativeButton(R.string.dsh_chat_close, null)
				.show()
		}
	}

	/** Speaks the newest assistant reply (Android TTS, Chinese by default). */
	private fun speakLast() {
		val text = lastAssistantText
		if (text.isNullOrBlank()) {
			addLine(getString(R.string.dsh_chat_nothing_to_speak), assistant = true, dim = true)
			return
		}
		runCatching {
			val tts = android.speech.tts.TextToSpeech(this) { }
			tts.language = java.util.Locale.CHINA
			tts.speak(text.take(4000), android.speech.tts.TextToSpeech.QUEUE_FLUSH, null, "dsh-reply")
		}.onFailure { addLine(getString(R.string.dsh_chat_tts_failed), assistant = true, dim = true) }
	}

	private fun submit() {
		val text = input.text?.toString()?.trim().orEmpty()
		val id = sessionId ?: return
		if (text.isEmpty()) return
		input.setText("")
		lifecycleScope.launch {
			runCatching { sessions.send(id, text) }
				.onFailure { addLine("发送失败：${it.message}", assistant = false) }
		}
	}

	private fun render(conversation: Conversation, running: Boolean) {
		val stamp = buildString {
			append(conversation.turns.size)
			conversation.turns.forEach { append('|').append(it.key).append(it.blocks.size).append(it.status) }
			append(running)
		}
		if (stamp == lastRendered) return
		lastRendered = stamp
		messages.removeAllViews()
		lastAssistantText = conversation.turns.asReversed().asSequence()
			.flatMap { it.blocks.asReversed().asSequence() }
			.filterIsInstance<Block.Text>()
			.map { it.text }
			.firstOrNull { it.isNotBlank() }
		greeting.visibility = if (conversation.turns.isEmpty()) android.view.View.VISIBLE else android.view.View.GONE
		if (conversation.turns.isEmpty()) {
			addLine(getString(R.string.dsh_chat_empty), assistant = true)
			return
		}
		conversation.turns.forEach { turn ->
			turn.user?.let { addLine(it.text, assistant = false) }
			turn.blocks.forEach { block ->
				when (block) {
					is Block.Text -> if (block.text.isNotBlank()) addLine(block.text, assistant = true)
					is Block.Reasoning -> if (block.text.isNotBlank()) addReasoning(block.text)
					is Block.Tool -> {
						// trajectory row: what ran, with the arguments/result folded behind a tap
						val status = when (block.state) {
							io.github.jackwener.dsh.core.session.ToolState.Running -> "…"
							io.github.jackwener.dsh.core.session.ToolState.Done -> "✓"
							else -> "✕"
						}
						val args = block.arguments.take(120)
						addLine("🔧 ${block.name} $status${if (args.isNotBlank()) " · $args" else ""}", assistant = true, dim = true)
					}
					is Block.Notice -> addLine(block.text, assistant = true, dim = true)
					is Block.Compaction -> addLine("上下文已压缩（${block.count}）", assistant = true, dim = true)
				}
			}
			turn.error?.let { addLine("错误：${it.message}", assistant = false) }
		}
		if (running) addLine(getString(R.string.dsh_chat_running), assistant = true, dim = true)
		scroll.post { scroll.fullScroll(ScrollView.FOCUS_DOWN) }
	}

	/** Chain of thought: collapsed to one tap-able row so long turns stay readable. */
	private fun addReasoning(reasoning: String) {
		val body = reasoning
		val label = TextView(this).apply {
			this.text = getString(R.string.dsh_chat_thinking)
			textSize = 13f
			setTextColor(0xFF6B7280.toInt())
			setPadding(20, 12, 20, 12)
			background = android.graphics.drawable.GradientDrawable().apply {
				cornerRadius = 28f
				setColor(0xFFEDEFF3.toInt())
			}
			var expanded = false
			setOnClickListener { v ->
				expanded = !expanded
				(v as TextView).text =
					if (expanded) getString(R.string.dsh_chat_thinking_open) + "\n" + body
					else getString(R.string.dsh_chat_thinking)
			}
		}
		messages.addView(label, LinearLayout.LayoutParams(
			LinearLayout.LayoutParams.WRAP_CONTENT,
			LinearLayout.LayoutParams.WRAP_CONTENT,
		).apply { topMargin = 6; gravity = Gravity.START })
	}

	/** Minimal inline markdown: **bold** and `code` (markers dropped, styling applied). */
	private fun emphasis(raw: String): CharSequence {
		val builder = android.text.SpannableStringBuilder()
		var i = 0
		val n = raw.length
		while (i < n) {
			when {
				raw.startsWith("**", i) -> {
					val close = raw.indexOf("**", i + 2)
					if (close < 0) { builder.append(raw.substring(i)); break }
					val start = builder.length
					builder.append(raw, i + 2, close)
					builder.setSpan(android.text.style.StyleSpan(Typeface.BOLD), start, builder.length, android.text.Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
					i = close + 2
				}
				raw[i] == '`' -> {
					val close = raw.indexOf('`', i + 1)
					if (close < 0) { builder.append(raw.substring(i)); break }
					val start = builder.length
					builder.append(raw, i + 1, close)
					builder.setSpan(android.text.style.TypefaceSpan("monospace"), start, builder.length, android.text.Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
					i = close + 1
				}
				else -> { builder.append(raw[i]); i++ }
			}
		}
		return builder
	}

	private fun addLine(text: String, assistant: Boolean, dim: Boolean = false) {
		val bubble = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
		// split fenced code blocks out of the prose: they read better in a fixed-width block
		val fence = "```"
		val parts = text.split(fence)
		parts.forEachIndexed { index, part ->
			if (part.isBlank()) return@forEachIndexed
			val isCode = index % 2 == 1
			val view = TextView(this).apply {
				this.text = if (isCode) part.trim('\n') else emphasis(part.trim())
				textSize = if (isCode) 13f else 15f
				setTextIsSelectable(true)
				setPadding(24, if (isCode) 16 else 14, 24, if (isCode) 16 else 14)
				if (isCode) {
					setTextColor(0xFF1B2A41.toInt())
					typeface = Typeface.MONOSPACE
					background = android.graphics.drawable.GradientDrawable().apply {
						cornerRadius = 16f
						setColor(0xFFE8EBF0.toInt())
					}
				} else {
					setTextColor(if (dim) 0xFF8A9099.toInt() else if (assistant) 0xFF111418.toInt() else 0xFF1B2A41.toInt())
					if (dim) typeface = Typeface.create(Typeface.DEFAULT, Typeface.ITALIC)
					// DeepSeek's own look: the assistant speaks on the bare canvas, the user in a
					// pale blue pill.
					background = if (assistant) null else android.graphics.drawable.GradientDrawable().apply {
						cornerRadius = 40f
						setColor(0xFFEDF2FF.toInt())
					}
				}
			}
			bubble.addView(view, LinearLayout.LayoutParams(
				LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT,
			).apply { topMargin = if (index == 0) 0 else 6 })
		}
		if (bubble.childCount == 0) return
		// Wrap the content, then cap each child: a fixed bubble width would defeat the gravity below.
		val max = (resources.displayMetrics.widthPixels * 0.84f).toInt()
		for (i in 0 until bubble.childCount) (bubble.getChildAt(i) as? TextView)?.maxWidth = max
		val params = LinearLayout.LayoutParams(
			LinearLayout.LayoutParams.WRAP_CONTENT,
			LinearLayout.LayoutParams.WRAP_CONTENT,
		).apply {
			topMargin = 10
			gravity = if (assistant) Gravity.START else Gravity.END
		}
		messages.addView(bubble, params)
	}

	override fun onSaveInstanceState(outState: Bundle) {
		super.onSaveInstanceState(outState)
		sessionId?.let { outState.putString(KEY_SESSION, it) }
	}

	private companion object {
		const val KEY_SESSION = "dsh.chat.session"
	}
}
