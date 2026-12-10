package io.github.jackwener.dsh.ui

import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.PowerManager
import android.provider.Settings
import android.view.Gravity
import android.view.View
import android.widget.LinearLayout
import android.widget.TextView
import androidx.appcompat.app.AppCompatActivity
import com.itsaky.androidide.R

/**
 * 权限：one screen that answers "does the assistant have what it needs on this phone?".
 *
 * Every row is checked at open (and again on return from system settings): file access, notifications,
 * the accessibility service screen control needs, wireless debugging (ADB) because several agent
 * abilities go through it, battery optimisation (the engine gets killed without it), Shizuku and root.
 * Root is only a note: the app never uses it by itself, but telling the user is honest — with root the
 * assistant can install, restart and read system files without the Shizuku step.
 */
class PermissionsActivity : AppCompatActivity() {

	private lateinit var list: LinearLayout
	private val density get() = resources.displayMetrics.density
	private fun dp(v: Int) = (v * density).toInt()

	override fun onCreate(savedInstanceState: Bundle?) {
		super.onCreate(savedInstanceState)
		val root = LinearLayout(this).apply {
			orientation = LinearLayout.VERTICAL
			setBackgroundColor(0xFFFFFFFF.toInt())
		}
		root.addView(header())
		root.addView(View(this).apply { setBackgroundColor(0xFFF0F2F5.toInt()) },
			LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, 1))
		list = LinearLayout(this).apply {
			orientation = LinearLayout.VERTICAL
			setPadding(dp(14), dp(10), dp(14), dp(24))
		}
		root.addView(android.widget.ScrollView(this).apply {
			setBackgroundColor(0xFFF7F8FA.toInt())
			addView(list)
		}, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f))
		setContentView(root)
		DshPalette.apply(root)
	}

	override fun onResume() {
		super.onResume()
		refresh()
	}

	private fun header(): View {
		val head = LinearLayout(this).apply {
			orientation = LinearLayout.HORIZONTAL
			gravity = Gravity.CENTER_VERTICAL
			setPadding(dp(6), dp(12), dp(14), dp(10))
		}
		head.addView(TextView(this).apply {
			text = "‹"
			textSize = 26f
			setTextColor(0xFF111418.toInt())
			setPadding(dp(10), 0, dp(10), 0)
			setOnClickListener { finish() }
		})
		val titles = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
		titles.addView(TextView(this).apply {
			text = "权限"
			textSize = 19f
			setTextColor(0xFF0B1F3A.toInt())
			setTypeface(typeface, android.graphics.Typeface.BOLD)
		})
		titles.addView(TextView(this).apply {
			text = "AI 能用多少能力，取决于这里"
			textSize = 11.5f
			setTextColor(0xFF8A9099.toInt())
			setPadding(0, dp(2), 0, 0)
		})
		head.addView(titles, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
		return head
	}

	private fun refresh() {
		list.removeAllViews()
		val hasAllFiles = android.os.Environment.isExternalStorageManager()
		val notifications = androidx.core.app.NotificationManagerCompat.from(this).areNotificationsEnabled()
		val accessibility = accessibilityEnabled()
		val wirelessAdb = setting("adb_wifi_enabled")
		val devOptions = setting("development_settings_enabled")
		val battery = runCatching {
			(getSystemService(POWER_SERVICE) as PowerManager).isIgnoringBatteryOptimizations(packageName)
		}.getOrDefault(false)
		val shizuku = runCatching { rikka.shizuku.Shizuku.pingBinder() }.getOrDefault(false)
		val root = rootAvailable()

		section("AI 助手")
		row("所有文件访问", if (hasAllFiles) "已允许" else "未允许（读写工程、截图都要它）", hasAllFiles,
			"去设置" to Intent(Settings.ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION, Uri.parse("package:$packageName")))
		row("通知", if (notifications) "已允许" else "被关闭（收不到提醒）", notifications,
			"去设置" to Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS).putExtra(Settings.EXTRA_APP_PACKAGE, packageName))
		row("后台不被杀", if (battery) "已忽略电池优化" else "未加入白名单（MIUI 可能杀后台）", battery,
			"去设置" to Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS))

		section("控制手机")
		row("无障碍服务", if (accessibility) "已开启" else "未开启（读屏/点按需要它）", accessibility,
			"去设置" to Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS))
		row(
			"无线调试（ADB）",
			when {
				wirelessAdb && devOptions -> "已开启"
				devOptions -> "开发者选项已开，无线调试未开"
				else -> "开发者选项未开（设置 → 关于手机 → 连点版本号）"
			},
			wirelessAdb,
			"去设置" to Intent(Settings.ACTION_APPLICATION_DEVELOPMENT_SETTINGS),
		)
		row("Shizuku", if (shizuku) "运行中（可静默装包/改系统设置）" else "未运行", shizuku,
			"去设置" to Intent(Settings.ACTION_APPLICATION_DEVELOPMENT_SETTINGS))

		section("可选：root")
		row(
			"Root",
			if (root) "可用 —— AI 可以直接装包、重启引擎、读系统文件（不用 Shizuku）" else "没有 root（不影响主要功能）",
			root,
			null,
		)
		note("为什么列 root：有 root 时助手能少走 Shizuku 这一步；没有时只是少几条便利，核心功能（改代码/构建/终端）不受影响。")
	}

	private fun section(title: String) {
		list.addView(TextView(this).apply {
			text = title
			textSize = 12f
			setTypeface(typeface, android.graphics.Typeface.BOLD)
			setTextColor(0xFF8A9099.toInt())
			setPadding(dp(20), dp(14), dp(8), dp(4))
		})
	}

	private fun row(title: String, detail: String, ok: Boolean, action: Pair<String, Intent>?) {
		val card = LinearLayout(this).apply {
			orientation = LinearLayout.VERTICAL
			setPadding(dp(16), dp(12), dp(16), dp(12))
			background = android.graphics.drawable.GradientDrawable().apply {
				cornerRadius = 18f * density
				setColor(0xFFFFFFFF.toInt())
				setStroke(dp(1), 0xFFEDEFF3.toInt())
			}
		}
		val head = LinearLayout(this).apply {
			orientation = LinearLayout.HORIZONTAL
			gravity = Gravity.CENTER_VERTICAL
		}
		head.addView(TextView(this).apply {
			text = if (ok) "✓" else "✕"
			textSize = 15f
			setTextColor(if (ok) 0xFF22A06B.toInt() else 0xFFD93025.toInt())
			setPadding(0, 0, dp(10), 0)
		})
		head.addView(TextView(this).apply {
			text = title
			textSize = 14.5f
			setTextColor(0xFF12161C.toInt())
		}, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
		if (action != null) {
			head.addView(TextView(this).apply {
				text = action.first
				textSize = 12.5f
				setTextColor(0xFF4D6BFE.toInt())
				setPadding(dp(8), dp(2), dp(2), dp(2))
				setOnClickListener { runCatching { startActivity(action.second) } }
			})
		}
		card.addView(head)
		card.addView(TextView(this).apply {
			text = detail
			textSize = 12f
			setTextColor(0xFF6B7280.toInt())
			setPadding(dp(24), dp(3), 0, 0)
		})
		list.addView(card, LinearLayout.LayoutParams(
			LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT,
		).apply { bottomMargin = dp(8) })
	}

	private fun note(text: String) {
		list.addView(TextView(this).apply {
			this.text = text
			textSize = 11.5f
			setTextColor(0xFF8A9099.toInt())
			setLineSpacing(dp(2).toFloat(), 1.1f)
			setPadding(dp(20), dp(10), dp(20), dp(10))
		})
	}

	private fun accessibilityEnabled(): Boolean = runCatching {
		val enabled = Settings.Secure.getString(contentResolver, Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES).orEmpty()
		enabled.split(':').any { it.startsWith(packageName) }
	}.getOrDefault(false)

	private fun setting(key: String): Boolean = runCatching {
		Settings.Global.getInt(contentResolver, key, 0) == 1
	}.getOrDefault(false)

	/** `su -c id` with a short timeout: a root prompt that nobody answers must not hang this screen. */
	private fun rootAvailable(): Boolean = runCatching {
		val p = ProcessBuilder("su", "-c", "id").redirectErrorStream(true).start()
		val done = p.waitFor(1500, java.util.concurrent.TimeUnit.MILLISECONDS)
		val out = p.inputStream.bufferedReader().readText()
		if (!done) {
			runCatching { p.destroyForcibly() }
			false
		} else {
			out.contains("uid=0")
		}
	}.getOrDefault(false)
}
