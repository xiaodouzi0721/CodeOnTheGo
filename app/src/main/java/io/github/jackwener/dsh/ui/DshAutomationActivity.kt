package io.github.jackwener.dsh.ui

import android.os.Bundle
import android.view.Gravity
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.Switch
import android.widget.TextView
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.lifecycle.lifecycleScope
import com.itsaky.androidide.R
import dagger.hilt.android.AndroidEntryPoint
import io.github.jackwener.dsh.core.data.RuleDao
import io.github.jackwener.dsh.core.data.RuleEntity
import io.github.jackwener.dsh.core.engine.RpcJson
import io.github.jackwener.dsh.core.model.RuleAction
import io.github.jackwener.dsh.core.model.RuleSpec
import io.github.jackwener.dsh.core.model.Trigger
import kotlinx.coroutines.flow.firstOrNull
import kotlinx.coroutines.launch
import javax.inject.Inject

/**
 * Automations: DSH's rule engine (a trigger plus an assistant task) with a plain list. The engine
 * fires these on its own -- the scheduler and receivers are DSH's, this screen only edits rows.
 */
@AndroidEntryPoint
class DshAutomationActivity : AppCompatActivity() {

	@Inject lateinit var rules: RuleDao

	private lateinit var list: LinearLayout
	private lateinit var addButton: TextView

	override fun onCreate(savedInstanceState: Bundle?) {
		super.onCreate(savedInstanceState)
		setContentView(buildRoot())
		DshPalette.apply(window.decorView)
		addButton.setOnClickListener { createRule() }
		reload()
	}

	private fun buildRoot(): android.view.View {
		list = LinearLayout(this).apply {
			orientation = LinearLayout.VERTICAL
			setPadding(16, 16, 16, 16)
		}
		val root = LinearLayout(this).apply {
			orientation = LinearLayout.VERTICAL
			setBackgroundColor(0xFFFFFFFF.toInt())
		}
		val header = LinearLayout(this).apply {
			orientation = LinearLayout.HORIZONTAL
			gravity = Gravity.CENTER_VERTICAL
			setBackgroundColor(0xFFFFFFFF.toInt())
		}
		header.addView(TextView(this).apply {
			text = "‹"
			textSize = 26f
			setTextColor(0xFF111418.toInt())
			setPadding((10 * resources.displayMetrics.density).toInt(), 0, (10 * resources.displayMetrics.density).toInt(), 0)
			setOnClickListener { finish() }
		})
		header.addView(TextView(this).apply {
			text = getString(R.string.dsh_automation_title)
			textSize = 17f
			setTextColor(0xFF0B1F3A.toInt())
			setTypeface(typeface, android.graphics.Typeface.BOLD)
			setPadding((6 * resources.displayMetrics.density).toInt(), (18 * resources.displayMetrics.density).toInt(), (8 * resources.displayMetrics.density).toInt(), (18 * resources.displayMetrics.density).toInt())
		}, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
		addButton = TextView(this).apply {
			text = getString(R.string.dsh_automation_add)
			textSize = 14f
			setTextColor(0xFF4D6BFE.toInt())
			setPadding(8, 18, 18, 18)
		}
		header.addView(addButton)
		root.addView(header)
		root.addView(android.view.View(this).apply { setBackgroundColor(0xFFF0F2F5.toInt()) }, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, 1))
		root.addView(android.widget.ScrollView(this).apply {
			addView(list)
		}, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f))
		return root
	}

	private fun reload() {
		lifecycleScope.launch {
			val rows = rules.observe().firstOrNull().orEmpty()
			list.removeAllViews()
			if (rows.isEmpty()) {
				list.addView(TextView(this@DshAutomationActivity).apply {
					text = getString(R.string.dsh_automation_empty)
					textSize = 14f
					setTextColor(0xFF6B7280.toInt())
					setPadding(20, 26, 20, 26)
			background = android.graphics.drawable.GradientDrawable().apply {
				cornerRadius = 18f * resources.displayMetrics.density
				setColor(0xFFFFFFFF.toInt())
				setStroke((1 * resources.displayMetrics.density).toInt(), 0xFFEDEFF3.toInt())
			}
				})
				return@launch
			}
			rows.forEach { entity -> list.addView(ruleRow(entity)) }
		}
	}

	private fun ruleRow(entity: RuleEntity): android.view.View {
		val spec = runCatching { RpcJson.decodeFromString(RuleSpec.serializer(), entity.specJson) }.getOrNull()
		val box = LinearLayout(this).apply {
			orientation = LinearLayout.VERTICAL
			setPadding(16, 14, 16, 10)
			background = android.graphics.drawable.GradientDrawable().apply {
				cornerRadius = 26f
				setColor(0xFFFFFFFF.toInt())
				setStroke(2, 0xFFE6E9EF.toInt())
			}
		}
		box.addView(TextView(this).apply {
			text = spec?.name ?: getString(R.string.dsh_automation_unnamed)
			textSize = 15.5f
			setTextColor(0xFF0B1F3A.toInt())
			setTypeface(typeface, android.graphics.Typeface.BOLD)
		})
		box.addView(TextView(this).apply {
			text = describe(spec)
			textSize = 12.5f
			setTextColor(0xFF6B7280.toInt())
			setPadding(0, 4, 0, 0)
		})
		val tools = LinearLayout(this).apply {
			orientation = LinearLayout.HORIZONTAL
			gravity = Gravity.END
			setPadding(0, 10, 0, 0)
		}
		tools.addView(TextView(this).apply {
			text = getString(R.string.dsh_automation_delete)
			textSize = 13f
			setTextColor(0xFFDC2626.toInt())
			setPadding(12, 6, 12, 6)
			setOnClickListener {
				lifecycleScope.launch { rules.delete(entity.id); reload() }
			}
		})
		tools.addView(Switch(this).apply {
			isChecked = entity.enabled
			setOnCheckedChangeListener { _, checked ->
				lifecycleScope.launch { rules.upsert(entity.copy(enabled = checked)); reload() }
			}
		})
		box.addView(tools)
		box.layoutParams = LinearLayout.LayoutParams(
			LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT,
		).apply { bottomMargin = 12 }
		return box
	}

	private fun describe(spec: RuleSpec?): String {
		if (spec == null) return getString(R.string.dsh_automation_invalid)
		val t = when (val tr = spec.trigger) {
			is Trigger.Time -> tr.at?.let { getString(R.string.dsh_automation_at, it) } ?: getString(R.string.dsh_automation_time)
			is Trigger.Wifi -> getString(R.string.dsh_automation_wifi)
			is Trigger.Bluetooth -> getString(R.string.dsh_automation_bt)
			is Trigger.Power -> getString(R.string.dsh_automation_power)
			else -> spec.trigger.toString()
		}
		val a = when (val ac = spec.action) {
			is RuleAction.Agent -> ac.prompt
			else -> ac.toString()
		}
		return "$t · ${a.take(60)}"
	}

	private fun createRule() {
		val name = EditText(this).apply { hint = getString(R.string.dsh_automation_name) }
		val time = EditText(this).apply { hint = getString(R.string.dsh_automation_time_hint); setText("08:00") }
		val prompt = EditText(this).apply { hint = getString(R.string.dsh_automation_prompt) }
		val box = LinearLayout(this).apply {
			orientation = LinearLayout.VERTICAL
			setPadding(24, 8, 24, 8)
			addView(name)
			addView(time)
			addView(prompt)
		}
		AlertDialog.Builder(this)
			.setTitle(R.string.dsh_automation_add)
			.setView(box)
			.setPositiveButton(R.string.dsh_chat_key_save) { _, _ ->
				val spec = RuleSpec(
					name = name.text?.toString()?.ifBlank { getString(R.string.dsh_automation_unnamed) }
						?: getString(R.string.dsh_automation_unnamed),
					trigger = Trigger.Time(at = time.text?.toString()?.ifBlank { "08:00" } ?: "08:00"),
					action = RuleAction.Agent(prompt.text?.toString().orEmpty()),
				)
				lifecycleScope.launch {
					runCatching {
						rules.insert(
							RuleEntity(specJson = RpcJson.encodeToString(RuleSpec.serializer(), spec))
						)
					}
					reload()
				}
			}
			.setNegativeButton(R.string.dsh_chat_key_cancel, null)
			.show()
	}
}
