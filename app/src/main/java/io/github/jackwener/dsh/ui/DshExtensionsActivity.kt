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
import io.github.jackwener.dsh.core.data.SettingsRepository
import io.github.jackwener.dsh.core.extensions.McpServer
import kotlinx.coroutines.flow.firstOrNull
import kotlinx.coroutines.launch
import javax.inject.Inject

/**
 * Extensions: the MCP servers the assistant can call. Rows follow the same plain style as the rest
 * of the assistant screens; adding takes a name and a Streamable-HTTP endpoint.
 */
@AndroidEntryPoint
class DshExtensionsActivity : AppCompatActivity() {

	@Inject lateinit var settings: SettingsRepository

	private lateinit var list: LinearLayout
	private lateinit var addButton: TextView

	override fun onCreate(savedInstanceState: Bundle?) {
		super.onCreate(savedInstanceState)
		setContentView(buildRoot())
		DshPalette.apply(window.decorView)
		addButton.setOnClickListener { addServer() }
		reload()
	}

	private fun buildRoot(): android.view.View {
		list = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(16, 16, 16, 16) }
		val root = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setBackgroundColor(0xFFFFFFFF.toInt()) }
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
			text = getString(R.string.dsh_extensions_title)
			textSize = 16f
			setTextColor(0xFF0B1F3A.toInt())
			setTypeface(typeface, android.graphics.Typeface.BOLD)
			setPadding((6 * resources.displayMetrics.density).toInt(), (18 * resources.displayMetrics.density).toInt(), (8 * resources.displayMetrics.density).toInt(), (18 * resources.displayMetrics.density).toInt())
		}, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
		addButton = TextView(this).apply {
			text = getString(R.string.dsh_automation_add)
			textSize = 13f
			setTextColor(0xFF4D6BFE.toInt())
			setPadding(8, 18, 18, 18)
		}
		header.addView(addButton)
		root.addView(header)
		root.addView(android.view.View(this).apply { setBackgroundColor(0xFFF0F2F5.toInt()) }, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, 1))
		root.addView(android.widget.ScrollView(this).apply { addView(list) },
			LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f))
		return root
	}

	private fun reload() {
		lifecycleScope.launch {
			val st = settings.settings.firstOrNull()
			val servers = st?.mcpServers.orEmpty()
			list.removeAllViews()
			if (servers.isEmpty()) {
				list.addView(TextView(this@DshExtensionsActivity).apply {
					text = getString(R.string.dsh_extensions_empty)
					textSize = 13f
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
			servers.forEach { s ->
				list.addView(serverRow(s), LinearLayout.LayoutParams(
					LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT,
				).apply { bottomMargin = 12 })
			}
		}
	}

	private fun serverRow(server: McpServer): android.view.View {
		val box = LinearLayout(this).apply {
			orientation = LinearLayout.VERTICAL
			setPadding(16, 14, 16, 14)
			background = android.graphics.drawable.GradientDrawable().apply {
				cornerRadius = 26f
				setColor(0xFFFFFFFF.toInt())
				setStroke(2, 0xFFE6E9EF.toInt())
			}
		}
		box.addView(TextView(this).apply {
			text = server.name
			textSize = 14.5f
			setTextColor(0xFF0B1F3A.toInt())
			setTypeface(typeface, android.graphics.Typeface.BOLD)
		})
		box.addView(TextView(this).apply {
			text = (server.url ?: server.`package` ?: getString(R.string.dsh_extensions_local)) +
				" · " + if (server.enabled) getString(R.string.dsh_extensions_on) else getString(R.string.dsh_extensions_off)
			textSize = 12f
			setTextColor(0xFF6B7280.toInt())
			setPadding(0, 4, 0, 0)
		})
		// Long press removes it. Without this a server added by mistake (or by 分享) could never go away.
		// (The row used to be added to the list here AND by the caller, which crashed this screen with
		// "The specified child already has a parent" as soon as any server existed.)
		box.setOnLongClickListener {
			AlertDialog.Builder(this)
				.setTitle(server.name)
				.setMessage(server.url ?: server.`package` ?: getString(R.string.dsh_extensions_local))
				.setPositiveButton(R.string.dsh_automation_delete) { _, _ ->
					lifecycleScope.launch {
						runCatching { settings.deleteMcpServer(server.id) }
						reload()
					}
				}
				.setNegativeButton(R.string.dsh_chat_key_cancel, null)
				.show()
			true
		}
		return box
	}

	private fun addServer() {
		val name = EditText(this).apply { hint = getString(R.string.dsh_extensions_name) }
		val url = EditText(this).apply { hint = getString(R.string.dsh_extensions_url) }
		val box = LinearLayout(this).apply {
			orientation = LinearLayout.VERTICAL
			setPadding(24, 8, 24, 8)
			addView(name)
			addView(url)
		}
		AlertDialog.Builder(this)
			.setTitle(R.string.dsh_extensions_add)
			.setView(box)
			.setPositiveButton(R.string.dsh_chat_key_save) { _, _ ->
				val n = name.text?.toString()?.trim().orEmpty()
				val u = url.text?.toString()?.trim().orEmpty()
				if (n.isEmpty() || u.isEmpty()) return@setPositiveButton
				val id = n.lowercase().replace(Regex("[^a-z0-9_]"), "_")
				lifecycleScope.launch {
					runCatching {
						settings.saveMcpServer(McpServer(id = id, name = n, kind = "remote", url = u))
					}
					reload()
				}
			}
			.setNegativeButton(R.string.dsh_chat_key_cancel, null)
			.show()
	}
}
