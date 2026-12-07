package io.github.jackwener.dsh.ui

import android.graphics.Typeface
import android.os.Bundle
import android.view.Gravity
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import androidx.lifecycle.lifecycleScope
import androidx.recyclerview.widget.RecyclerView
import com.google.android.material.bottomsheet.BottomSheetDialogFragment
import com.itsaky.androidide.R
import io.github.jackwener.dsh.core.session.Block
import io.github.jackwener.dsh.core.session.Conversation
import io.github.jackwener.dsh.core.session.Projector
import io.github.jackwener.dsh.core.session.SessionStore
import io.github.jackwener.dsh.core.session.ToolState
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import javax.inject.Inject

/**
 * The assistant in a bottom sheet: a real dialog window instead of a second Activity, so the
 * editor keeps its state and the keyboard behaves. Shares the session store with the full screen,
 * so both show the same conversation.
 */
class DshChatSheet : BottomSheetDialogFragment() {

	private val sessions: SessionStore by lazy {
		dagger.hilt.android.EntryPointAccessors.fromApplication(
			requireContext().applicationContext,
			DshEntryPoint::class.java,
		).sessions()
	}

	@dagger.hilt.EntryPoint
	@dagger.hilt.InstallIn(dagger.hilt.components.SingletonComponent::class)
	interface DshEntryPoint {
		fun sessions(): SessionStore
	}

	private var sessionId: String? = null
	private var observing: Job? = null
	private lateinit var messages: android.widget.LinearLayout
	private lateinit var scroll: android.widget.ScrollView
	private lateinit var input: android.widget.EditText
	private lateinit var greeting: View
	private var lastRendered: String = ""

	override fun onStart() {
		super.onStart()
		// keep the composer above the keyboard inside the sheet
		dialog?.window?.setSoftInputMode(android.view.WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE)
	}

	override fun onCreateView(inflater: LayoutInflater, container: ViewGroup?, savedInstanceState: Bundle?): View =
		inflater.inflate(R.layout.activity_dsh_chat, container, false)

	override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
		super.onViewCreated(view, savedInstanceState)
		messages = view.findViewById(R.id.chat_messages)
		scroll = view.findViewById(R.id.chat_scroll)
		input = view.findViewById(R.id.chat_input)
		greeting = view.findViewById(R.id.chat_greeting)
		// the sheet has no separate sessions/new buttons; keep it focused on the conversation
		view.findViewById<View>(R.id.chat_sessions)?.visibility = View.GONE
		view.findViewById<View>(R.id.chat_new)?.visibility = View.GONE
		view.findViewById<View>(R.id.chat_speak)?.visibility = View.GONE
		// the preset/mode chips and the model picker are not wired here: invisible, not gone, so the
		// send button keeps its place at the right edge
		view.findViewById<View>(R.id.chat_chip_row)?.visibility = View.GONE
		view.findViewById<View>(R.id.chat_model_box)?.visibility = View.INVISIBLE
		view.findViewById<View>(R.id.chat_settings)?.setOnClickListener { openSettings() }
		view.findViewById<View>(R.id.chat_send)?.setOnClickListener { submit() }
		openSession(savedInstanceState?.getString(KEY) ?: prefs()?.getString(KEY, null))
	}

	private fun prefs() = requireContext().getSharedPreferences("dsh_chat", android.content.Context.MODE_PRIVATE)

	private fun openSession(existing: String?) {
		val id = existing ?: sessions.newSessionId()
		sessionId = id
		prefs()?.edit()?.putString(KEY, id)?.apply()
		observing?.cancel()
		observing = lifecycleScope.launch {
			sessions.state(id).collect { live ->
				render(Projector.conversation(live.events, live.running), live.running)
			}
		}
	}

	private fun submit() {
		val text = input.text?.toString()?.trim().orEmpty()
		val id = sessionId ?: return
		if (text.isEmpty()) return
		input.setText("")
		lifecycleScope.launch { runCatching { sessions.send(id, text) } }
	}

	private fun openSettings() {
		startActivity(android.content.Intent(requireContext(), DshSettingsActivity::class.java))
	}

	private fun render(conversation: Conversation, running: Boolean) {
		val stamp = buildString {
			append(conversation.turns.size); conversation.turns.forEach { append('|').append(it.key).append(it.blocks.size) }; append(running)
		}
		if (stamp == lastRendered) return
		lastRendered = stamp
		messages.removeAllViews()
		greeting.visibility = if (conversation.turns.isEmpty()) View.VISIBLE else View.GONE
		conversation.turns.forEach { turn ->
			turn.user?.let { addLine(it.text, false) }
			turn.blocks.forEach { b ->
				when (b) {
					is Block.Text -> if (b.text.isNotBlank()) addLine(b.text, true)
					is Block.Reasoning -> if (b.text.isNotBlank()) addLine("💭 思考（点击展开）", true)
					is Block.Tool -> addLine("🔧 ${b.name} ${if (b.state == ToolState.Running) "…" else "✓"}", true)
					is Block.Notice -> addLine(b.text, true)
					is Block.Compaction -> addLine("上下文已压缩", true)
				}
			}
		}
		if (running) addLine(getString(R.string.dsh_chat_running), true)
		scroll.post { scroll.fullScroll(ScrollView_FOCUS_DOWN) }
	}

	private fun addLine(text: String, assistant: Boolean) {
		val v = android.widget.TextView(requireContext()).apply {
			this.text = text
			textSize = 15f
			setTextIsSelectable(true)
			setPadding(20, 12, 20, 12)
			if (assistant) {
				setTextColor(0xFF111418.toInt())
			} else {
				setTextColor(0xFF1B2A41.toInt())
				background = android.graphics.drawable.GradientDrawable().apply {
					cornerRadius = 36f; setColor(0xFFEDF2FF.toInt())
				}
			}
		}
		messages.addView(v, android.widget.LinearLayout.LayoutParams(
			android.widget.LinearLayout.LayoutParams.WRAP_CONTENT,
			android.widget.LinearLayout.LayoutParams.WRAP_CONTENT,
		).apply {
			topMargin = 8
			gravity = if (assistant) Gravity.START else Gravity.END
		})
	}

	override fun onSaveInstanceState(outState: Bundle) {
		super.onSaveInstanceState(outState)
		sessionId?.let { outState.putString(KEY, it) }
	}

	private companion object {
		const val KEY = "dsh.chat.session"
		const val ScrollView_FOCUS_DOWN = 130
	}
}
