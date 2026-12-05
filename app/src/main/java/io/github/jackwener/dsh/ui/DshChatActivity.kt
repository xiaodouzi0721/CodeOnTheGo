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

/**
 * The AI chat screen. It reuses DSH's session core ([SessionStore] for the engine round trip and
 * [Projector] for turning the event log into readable turns) and draws the result with plain views,
 * because the Compose UI of DSH needs a Compose generation this build cannot compile against.
 */
@AndroidEntryPoint
class DshChatActivity : AppCompatActivity() {

	@Inject lateinit var sessions: SessionStore
	@Inject lateinit var secrets: SecretStore
	@Inject lateinit var engine: EngineManager

	private lateinit var messages: LinearLayout
	private lateinit var scroll: ScrollView
	private lateinit var input: EditText
	private lateinit var send: Button
	private var sessionId: String? = null
	private var observing: Job? = null
	private var lastRendered: String = ""

	override fun onCreate(savedInstanceState: Bundle?) {
		super.onCreate(savedInstanceState)
		setContentView(R.layout.activity_dsh_chat)
		messages = findViewById(R.id.chat_messages)
		scroll = findViewById(R.id.chat_scroll)
		input = findViewById(R.id.chat_input)
		send = findViewById(R.id.chat_send)
		send.setOnClickListener { submit() }
		findViewById<Button>(R.id.chat_settings).setOnClickListener { showSettings() }
		openSession(savedInstanceState?.getString(KEY_SESSION))
	}

	private fun openSession(existing: String?) {
		val id = existing ?: sessions.newSessionId()
		sessionId = id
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
		if (conversation.turns.isEmpty()) {
			addLine(getString(R.string.dsh_chat_empty), assistant = true)
			return
		}
		conversation.turns.forEach { turn ->
			turn.user?.let { addLine(it.text, assistant = false) }
			turn.blocks.forEach { block ->
				when (block) {
					is Block.Text -> if (block.text.isNotBlank()) addLine(block.text, assistant = true)
					is Block.Reasoning -> if (block.text.isNotBlank()) addLine("思考：${block.text}", assistant = true, dim = true)
					is Block.Tool -> addLine("工具 ${block.name} · ${block.state}", assistant = true, dim = true)
					is Block.Notice -> addLine(block.text, assistant = true, dim = true)
					is Block.Compaction -> addLine("上下文已压缩（${block.count}）", assistant = true, dim = true)
				}
			}
			turn.error?.let { addLine("错误：${it.message}", assistant = false) }
		}
		if (running) addLine(getString(R.string.dsh_chat_running), assistant = true, dim = true)
		scroll.post { scroll.fullScroll(ScrollView.FOCUS_DOWN) }
	}

	private fun addLine(text: String, assistant: Boolean, dim: Boolean = false) {
		val view = TextView(this).apply {
			this.text = text
			textSize = 15f
			setPadding(28, 20, 28, 20)
			setTextColor(if (dim) 0xFF666666.toInt() else if (assistant) 0xFF1B2A41.toInt() else 0xFFFFFFFF.toInt())
			background = android.graphics.drawable.GradientDrawable().apply {
				cornerRadius = 24f
				setColor(if (assistant) 0xFFFFFFFF.toInt() else 0xFF2D6CDF.toInt())
			}
			if (dim) setTypeface(typeface, Typeface.ITALIC)
		}
		val params = LinearLayout.LayoutParams(
			LinearLayout.LayoutParams.WRAP_CONTENT,
			LinearLayout.LayoutParams.WRAP_CONTENT,
		).apply {
			topMargin = 10
			gravity = if (assistant) Gravity.START else Gravity.END
		}
		messages.addView(view, params)
	}

	override fun onSaveInstanceState(outState: Bundle) {
		super.onSaveInstanceState(outState)
		sessionId?.let { outState.putString(KEY_SESSION, it) }
	}

	private companion object {
		const val KEY_SESSION = "dsh.chat.session"
	}
}
