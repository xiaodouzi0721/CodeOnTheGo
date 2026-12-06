package io.github.jackwener.dsh.ui

import android.os.Bundle
import android.view.Gravity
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
 * Trajectory: every tool the assistant ran in the most recent conversation, in order, with its
 * arguments and outcome. The original app shows this as a per-call inspector; this is the same
 * information as one readable list.
 */
@AndroidEntryPoint
class DshTrajectoryActivity : AppCompatActivity() {

	@Inject lateinit var sessions: SessionStore

	private lateinit var list: LinearLayout

	override fun onCreate(savedInstanceState: Bundle?) {
		super.onCreate(savedInstanceState)
		val root = LinearLayout(this).apply {
			orientation = LinearLayout.VERTICAL
			setBackgroundColor(0xFFFAFBFC.toInt())
		}
		val header = LinearLayout(this).apply {
			orientation = LinearLayout.HORIZONTAL
			gravity = Gravity.CENTER_VERTICAL
			setBackgroundColor(0xFF0B1F3A.toInt())
		}
		header.addView(TextView(this).apply {
			text = getString(R.string.dsh_trajectory_title)
			textSize = 17f
			setTextColor(0xFFFFFFFF.toInt())
			setTypeface(typeface, android.graphics.Typeface.BOLD)
			setPadding(18, 18, 18, 18)
		})
		root.addView(header)
		list = LinearLayout(this).apply {
			orientation = LinearLayout.VERTICAL
			setPadding(16, 16, 16, 16)
		}
		root.addView(android.widget.ScrollView(this).apply { addView(list) },
			LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f))
		setContentView(root)
		load()
	}

	private fun load() {
		lifecycleScope.launch {
			list.removeAllViews()
			val prefs = getSharedPreferences("dsh_chat", MODE_PRIVATE)
			val id = prefs.getString("dsh.chat.session", null)
			val rows = if (id != null) {
				val all = sessions.topLevelSessions().firstOrNull().orEmpty()
				list.addView(section(getString(R.string.dsh_trajectory_title) + " · " + (all.firstOrNull { it.id == id }?.title ?: id)))
				val live = runCatching { sessions.state(id).value }.getOrNull()
				val conversation = live?.let { Projector.conversation(it.events, it.running) }
				conversation?.turns?.flatMap { turn -> turn.blocks.filterIsInstance<Block.Tool>() }.orEmpty()
			} else emptyList()
			if (rows.isEmpty()) {
				list.addView(TextView(this@DshTrajectoryActivity).apply {
					text = getString(R.string.dsh_trajectory_empty)
					textSize = 14f
					setTextColor(0xFF6B7280.toInt())
					setPadding(8, 20, 8, 20)
				})
				return@launch
			}
			rows.forEachIndexed { index, tool ->
				val mark = when (tool.state) {
					ToolState.Running -> "…"
					ToolState.Done -> "✓"
					ToolState.Error -> "✕"
					else -> "·"
				}
				val box = LinearLayout(this@DshTrajectoryActivity).apply {
					orientation = LinearLayout.VERTICAL
					setPadding(16, 12, 16, 12)
					background = android.graphics.drawable.GradientDrawable().apply {
						cornerRadius = 26f
						setColor(0xFFFFFFFF.toInt())
						setStroke(2, 0xFFE6E9EF.toInt())
					}
				}
				box.addView(TextView(this@DshTrajectoryActivity).apply {
					text = "${index + 1}. " + tool.name + "  " + mark
					textSize = 14.5f
					setTypeface(typeface, android.graphics.Typeface.BOLD)
					setTextColor(0xFF0B1F3A.toInt())
				})
				if (tool.arguments.isNotBlank()) box.addView(TextView(this@DshTrajectoryActivity).apply {
					text = tool.arguments.take(500)
					textSize = 12.5f
					setTextColor(0xFF6B7280.toInt())
					setPadding(0, 4, 0, 0)
				})
				list.addView(box, LinearLayout.LayoutParams(
					LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT,
				).apply { bottomMargin = 10 })
			}
		}
	}

	private fun section(text: String) = TextView(this).apply {
		this.text = text
		textSize = 13f
		setTextColor(0xFF8A9099.toInt())
		setPadding(8, 4, 8, 10)
	}
}
