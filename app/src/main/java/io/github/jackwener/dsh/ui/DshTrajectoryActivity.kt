package io.github.jackwener.dsh.ui

import android.graphics.drawable.GradientDrawable
import android.os.Bundle
import android.view.Gravity
import android.view.View
import android.widget.LinearLayout
import android.widget.TextView
import androidx.appcompat.app.AppCompatActivity
import androidx.lifecycle.lifecycleScope
import com.itsaky.androidide.R
import dagger.hilt.android.AndroidEntryPoint
import io.github.jackwener.dsh.core.session.Block
import io.github.jackwener.dsh.core.session.Projector
import io.github.jackwener.dsh.core.session.SessionStore
import io.github.jackwener.dsh.core.session.ToolState
import kotlinx.coroutines.flow.firstOrNull
import kotlinx.coroutines.launch
import javax.inject.Inject

/**
 * Trajectory: every tool the assistant ran in this conversation, in order. Built with the same card
 * look as the rest of the assistant's screens (white cards, hairline borders, a status chip) instead
 * of a dark title bar over raw JSON.
 */
@AndroidEntryPoint
class DshTrajectoryActivity : AppCompatActivity() {

	@Inject lateinit var sessions: SessionStore

	private lateinit var list: LinearLayout
	private val density get() = resources.displayMetrics.density
	private fun dp(v: Int) = (v * density).toInt()

	override fun onCreate(savedInstanceState: Bundle?) {
		super.onCreate(savedInstanceState)
		val root = LinearLayout(this).apply {
			orientation = LinearLayout.VERTICAL
			background = androidx.core.content.ContextCompat.getDrawable(this@DshTrajectoryActivity, android.R.color.white)
		}
		// Header in the same style as the other assistant screens: back arrow + title + subtitle.
		val header = LinearLayout(this).apply {
			orientation = LinearLayout.HORIZONTAL
			gravity = Gravity.CENTER_VERTICAL
			setPadding(dp(10), dp(12), dp(16), dp(10))
		}
		header.addView(TextView(this).apply {
			text = "‹"
			textSize = 26f
			setTextColor(0xFF111418.toInt())
			setPadding(dp(8), 0, dp(12), 0)
			setOnClickListener { finish() }
		})
		val titles = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
		titles.addView(TextView(this).apply {
			text = getString(R.string.dsh_trajectory_title)
			textSize = 19f
			setTextColor(0xFF0B1F3A.toInt())
			setTypeface(typeface, android.graphics.Typeface.BOLD)
		})
		subtitle = TextView(this).apply {
			text = "这一轮 AI 调用了哪些工具"
			textSize = 11.5f
			setTextColor(0xFF8A9099.toInt())
			setPadding(0, dp(2), 0, 0)
		}
		titles.addView(subtitle)
		header.addView(titles, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
		root.addView(header)
		root.addView(View(this).apply { setBackgroundColor(0xFFF0F2F5.toInt()) },
			LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, 1))
		list = LinearLayout(this).apply {
			orientation = LinearLayout.VERTICAL
			setPadding(dp(14), dp(10), dp(14), dp(24))
		}
		root.addView(android.widget.ScrollView(this).apply { setBackgroundColor(0xFFF7F8FA.toInt()); addView(list) },
			LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f))
		setContentView(root)
		DshPalette.apply(root)
		load()
	}

	private lateinit var subtitle: TextView

	private fun load() {
		lifecycleScope.launch {
			list.removeAllViews()
			val prefs = getSharedPreferences("dsh_chat", MODE_PRIVATE)
			val id = prefs.getString("dsh.chat.session", null)
			if (id == null) { empty("还没有对话：先在 AI 里聊一次，这里就有轨迹了"); return@launch }
			val all = runCatching { sessions.topLevelSessions().firstOrNull() }.getOrNull().orEmpty()
			val title = all.firstOrNull { it.id == id }?.title ?: "当前对话"
			subtitle.text = title
			val live = runCatching { sessions.state(id).value }.getOrNull()
			val conversation = live?.let { Projector.conversation(it.events, it.running) }
			val tools = conversation?.turns?.flatMap { turn -> turn.blocks.filterIsInstance<Block.Tool>() }.orEmpty()
			if (tools.isEmpty()) { empty("这一轮还没调用工具"); return@launch }
			tools.forEachIndexed { index, tool -> list.addView(card(index + 1, tool)) }
		}
	}

	private fun empty(text: String) {
		list.addView(TextView(this).apply {
			this.text = text
			textSize = 13f
			setTextColor(0xFF8A9099.toInt())
			gravity = Gravity.CENTER
			setPadding(dp(8), dp(40), dp(8), dp(40))
		})
	}

	private fun card(number: Int, tool: Block.Tool): View {
		val (statusText, statusColor) = when (tool.state) {
			ToolState.Running -> "运行中" to 0xFF4D6BFE.toInt()
			ToolState.Done -> "完成" to 0xFF22A06B.toInt()
			ToolState.Error -> "失败" to 0xFFD93025.toInt()
			else -> "等待" to 0xFF8A9099.toInt()
		}
		val box = LinearLayout(this).apply {
			orientation = LinearLayout.VERTICAL
			setPadding(dp(14), dp(11), dp(14), dp(11))
			background = GradientDrawable().apply {
				cornerRadius = 32f * density
				setColor(0xFFFFFFFF.toInt())
				setStroke(1, 0xFFE9EDF2.toInt())
			}
		}
		val row = LinearLayout(this).apply {
			orientation = LinearLayout.HORIZONTAL
			gravity = Gravity.CENTER_VERTICAL
		}
		row.addView(TextView(this).apply {
			text = number.toString()
			textSize = 11.5f
			gravity = Gravity.CENTER
			setTextColor(0xFF6B7280.toInt())
			width = dp(24)
			height = dp(24)
			background = GradientDrawable().apply {
				shape = GradientDrawable.OVAL
				setColor(0xFFF1F3F5.toInt())
			}
		})
		row.addView(TextView(this).apply {
			text = " " + tool.name
			textSize = 14.5f
			setTypeface(typeface, android.graphics.Typeface.BOLD)
			setTextColor(0xFF0B1F3A.toInt())
		}, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
		row.addView(TextView(this).apply {
			text = statusText
			textSize = 11f
			setTextColor(statusColor)
			setPadding(dp(8), dp(2), dp(8), dp(2))
			background = GradientDrawable().apply {
				cornerRadius = 20f * density
				setColor(0xFFF6F7F9.toInt())
			}
		})
		box.addView(row)
		val args = prettyArgs(tool.arguments)
		if (args.isNotBlank()) {
			box.addView(TextView(this).apply {
				text = args
				textSize = 12f
				setTextColor(0xFF6B7280.toInt())
				setLineSpacing(2f, 1.1f)
				setPadding(0, dp(6), 0, 0)
			})
		}
		list.addView(box, LinearLayout.LayoutParams(
			LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT,
		).apply { bottomMargin = dp(8) })
		return box
	}

	/** `{"path":"ChengYing/README.md"}` reads better as `path: ChengYing/README.md`. */
	private fun prettyArgs(raw: String): String {
		if (raw.isBlank()) return ""
		return runCatching {
			val obj = org.json.JSONObject(raw)
			obj.keys().asSequence().joinToString("\n") { key ->
				val value = obj.opt(key)?.toString().orEmpty().replace("\n", " ").take(220)
				"$key: $value"
			}
		}.getOrElse { raw.take(400) }
	}
}
