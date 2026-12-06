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
		findViewById<TextView>(R.id.chat_reasoning).setOnClickListener { showEffortPicker() }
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

	/** Conversation picker: a white rounded card, one row per conversation. */
	private fun showSessions() {
		lifecycleScope.launch {
			val rows = sessions.topLevelSessions().firstOrNull()
				?.filter { io.github.jackwener.dsh.core.session.SessionVisibility.listed(it) }
				.orEmpty()
			val dialog = android.app.Dialog(this@DshChatActivity)
			val card = LinearLayout(this@DshChatActivity).apply {
				orientation = LinearLayout.VERTICAL
				background = GradientDrawable().apply {
					cornerRadius = 56f
					setColor(0xFFFFFFFF.toInt())
				}
				setPadding(0, 12, 0, 8)
			}
			card.addView(TextView(this@DshChatActivity).apply {
				text = getString(R.string.dsh_chat_sessions)
				textSize = 17f
				setTypeface(typeface, android.graphics.Typeface.BOLD)
				setTextColor(0xFF111418.toInt())
				setPadding(28, 18, 28, 10)
			})
			val list = LinearLayout(this@DshChatActivity).apply {
				orientation = LinearLayout.VERTICAL
				setPadding(12, 0, 12, 0)
			}
			if (rows.isEmpty()) {
				list.addView(TextView(this@DshChatActivity).apply {
					text = getString(R.string.dsh_chat_untitled)
					textSize = 14f
					setTextColor(0xFF8A9099.toInt())
					setPadding(24, 20, 24, 20)
				})
			} else {
				rows.forEach { row ->
					val item = LinearLayout(this@DshChatActivity).apply {
						orientation = LinearLayout.VERTICAL
						setPadding(20, 14, 20, 14)
						background = GradientDrawable().apply {
							cornerRadius = 36f
							setColor(0x00FFFFFF)
						}
						setOnClickListener {
							lastRendered = ""
							messages.removeAllViews()
							openSession(row.id)
							dialog.dismiss()
						}
						setOnLongClickListener {
							androidx.appcompat.app.AlertDialog.Builder(this@DshChatActivity)
								.setMessage(getString(R.string.dsh_chat_delete_hint))
								.setPositiveButton(R.string.dsh_automation_delete) { _, _ ->
									lifecycleScope.launch { sessions.deleteSession(row.id); dialog.dismiss() }
								}
								.setNegativeButton(R.string.dsh_chat_key_cancel, null)
								.show()
							true
						}
					}
					item.addView(TextView(this@DshChatActivity).apply {
						text = row.title.ifBlank { getString(R.string.dsh_chat_untitled) }
						textSize = 15.5f
						setTextColor(0xFF111418.toInt())
					})
					item.addView(TextView(this@DshChatActivity).apply {
						text = DateFormat.format("MM-dd HH:mm", row.updatedAt)
						textSize = 12f
						setTextColor(0xFF8A9099.toInt())
						setPadding(0, 3, 0, 0)
					})
					list.addView(item)
				}
			}
			card.addView(list, LinearLayout.LayoutParams(
				ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f,
			))
			val actions = LinearLayout(this@DshChatActivity).apply {
				orientation = LinearLayout.HORIZONTAL
				gravity = Gravity.END
				setPadding(20, 8, 20, 10)
			}
			actions.addView(TextView(this@DshChatActivity).apply {
				text = getString(R.string.dsh_chat_new)
				textSize = 14.5f
				setTextColor(0xFF4D6BFE.toInt())
				setPadding(16, 12, 16, 12)
				setOnClickListener { startNewSession(); dialog.dismiss() }
			})
			actions.addView(TextView(this@DshChatActivity).apply {
				text = getString(R.string.dsh_chat_close)
				textSize = 14.5f
				setTextColor(0xFF5B6472.toInt())
				setPadding(16, 12, 16, 12)
				setOnClickListener { dialog.dismiss() }
			})
			card.addView(actions)
			dialog.setContentView(card)
			dialog.window?.setBackgroundDrawableResource(android.R.color.transparent)
			dialog.window?.setLayout(
				(resources.displayMetrics.widthPixels * 0.88f).toInt(),
				(resources.displayMetrics.heightPixels * 0.62f).toInt(),
			)
			dialog.show()
		}
	}

	// ---- model row ----------------------------------------------------------------------


	private fun refreshModelRow() {
		val route = engine.currentRoute
		val label = route?.let {
			it.model + if (it.effort.isNotBlank()) " · " + it.effort else ""
		} ?: getString(R.string.dsh_chat_model_default)
		findViewById<TextView>(R.id.chat_model_label)?.text = label
		findViewById<TextView>(R.id.chat_reasoning)?.let {
			it.text = if (route?.effort.isNullOrBlank()) getString(R.string.dsh_chat_reasoning_off)
			else getString(R.string.dsh_chat_reasoning_on)
		}
	}

	/** Route picker: a small popup menu on the model label, like the original client. */
	/** Rounded white card with a title and tappable rows (used by both pickers). */
	private fun showMenuCard(title: String, rows: List<Pair<String, () -> Unit>>) {
		val dialog = android.app.Dialog(this)
		val card = LinearLayout(this).apply {
			orientation = LinearLayout.VERTICAL
			background = GradientDrawable().apply { cornerRadius = 44f; setColor(0xFFFFFFFF.toInt()) }
			setPadding(10, 14, 10, 10)
		}
		card.addView(TextView(this).apply {
			text = title
			textSize = 13f
			setTextColor(0xFF8A9099.toInt())
			setPadding(18, 6, 18, 10)
		})
		rows.forEach { (label, action) ->
			card.addView(TextView(this).apply {
				text = label
				textSize = 16f
				setTextColor(0xFF111418.toInt())
				setPadding(18, 14, 18, 14)
				setOnClickListener { action(); dialog.dismiss() }
			})
		}
		dialog.setContentView(card)
		dialog.window?.setBackgroundDrawableResource(android.R.color.transparent)
		dialog.window?.setLayout(
			(resources.displayMetrics.widthPixels * 0.62f).toInt(),
			android.view.ViewGroup.LayoutParams.WRAP_CONTENT,
		)
		dialog.show()
	}

	private fun showModelPicker() {
		val current = engine.currentRoute
		val provider = current?.provider ?: "deepseek-official"
		val models = listOf(
			Triple("deepseek-flash", "Flash", "快速"),
			Triple("deepseek-pro", "Pro", "专业"),
		)
		showMenuCard(
			getString(R.string.dsh_chat_model_pick),
			models.map { (id, label, desc) ->
				(label + " · " + desc) to {
					sessionId?.let { session ->
						lifecycleScope.launch {
							runCatching { sessions.setModel(session, SessionModel(provider, id, null)) }
							refreshModelRow()
						}
					}
				}
			},
		)
	}

	/** Reasoning levels: also a small popup. */
	private fun showEffortPicker() {
		val current = engine.currentRoute
		val provider = current?.provider ?: "deepseek-official"
		val model = current?.model ?: "deepseek-flash"
		val levels = listOf(
			"" to getString(R.string.dsh_effort_off),
			"high" to getString(R.string.dsh_effort_high),
			"max" to getString(R.string.dsh_effort_max),
		)
		showMenuCard(
			getString(R.string.dsh_chat_reasoning_on),
			levels.map { (effort, label) ->
				label to {
					sessionId?.let { session ->
						lifecycleScope.launch {
							runCatching { sessions.setModel(session, SessionModel(provider, model, effort.ifBlank { null })) }
							refreshModelRow()
						}
					}
				}
			},
		)
	}

	private fun toggleReasoning() {
		val route = engine.currentRoute
		val provider = route?.provider ?: "deepseek-official"
		val model = route?.model ?: "deepseek-chat"
		val next = when (route?.effort) {
			null, "" -> "high"
			"high" -> "max"
			else -> ""
		}
		val id = sessionId ?: return
		lifecycleScope.launch {
			runCatching { sessions.setModel(id, SessionModel(provider, model, next.ifBlank { null })) }
			refreshModelRow()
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
