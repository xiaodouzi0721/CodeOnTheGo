package com.itsaky.androidide.activities

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.graphics.drawable.GradientDrawable
import android.os.Build
import android.os.Bundle
import android.view.Gravity
import android.view.View
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import com.itsaky.androidide.R
import com.itsaky.androidide.app.EdgeToEdgeIDEActivity
import com.itsaky.androidide.databinding.ActivityAboutBinding
import com.itsaky.androidide.utils.BasicBuildInfo
import java.io.File

/**
 * About screen. This build is a merge of two open-source projects, so the page leads with what it
 * is, then the facts a user may need (build, device, engine, features), then credits both upstreams
 * with their avatars and links, then contact and the licence footer.
 */
class AboutActivity : EdgeToEdgeIDEActivity() {

	@Suppress("ktlint:standard:backing-property-naming")
	private var _binding: ActivityAboutBinding? = null
	private val binding: ActivityAboutBinding
		get() = checkNotNull(_binding) { "Activity has been destroyed" }

	override fun bindLayout(): View {
		_binding = ActivityAboutBinding.inflate(layoutInflater)
		return _binding!!.root
	}

	private val version: String get() = BasicBuildInfo.formatVersion()

	/** The engine bundle currently unpacked under files/engine (its directory is the sha prefix). */
	private val engineVersion: String
		get() = runCatching {
			File(filesDir, "engine").listFiles()
				?.filter { it.isDirectory }
				?.mapNotNull { dir -> File(dir, "engine-version.txt").takeIf { it.isFile }?.readText()?.trim() ?: dir.name }
				?.firstOrNull()
		}.getOrNull()?.takeIf { it.isNotBlank() } ?: "未安装"

	private val deviceLabel: String
		get() = listOf(Build.MANUFACTURER, Build.MODEL)
			.filter { it.isNotBlank() }
			.joinToString(" ")
			.replaceFirstChar { it.uppercase() }

	private val abi: String get() = Build.SUPPORTED_ABIS.firstOrNull() ?: "unknown"

	override fun onCreate(savedInstanceState: Bundle?) {
		super.onCreate(savedInstanceState)
		binding.aboutVersion?.text = version
		binding.aboutInfoContainer?.let { fillInfo(it) }
		binding.aboutFeaturesContainer?.let { fillFeatures(it) }
		addUpstream(
			R.drawable.avatar_adfa,
			getString(R.string.about_upstream_cotg),
			getString(R.string.about_upstream_cotg_by),
			"https://github.com/appdevforall/CodeOnTheGo",
		)
		addUpstream(
			R.drawable.avatar_jackwener,
			getString(R.string.about_upstream_dsh),
			getString(R.string.about_upstream_dsh_by),
			"https://github.com/jackwener/DSH-Android",
		)
		binding.aboutContactContainer?.let { fillContact(it) }
	}

	/** Build/device/engine facts, one row each. */
	private fun fillInfo(container: LinearLayout) {
		container.background = cardBackground()
		infoRow(container, "应用版本", version)
		infoRow(container, "桌面名称", "DSH Studio")
		infoRow(container, "Android", "${Build.VERSION.RELEASE}（SDK ${Build.VERSION.SDK_INT}）")
		infoRow(container, "设备", deviceLabel)
		infoRow(container, "架构", abi)
		infoRow(container, "AI 引擎", engineVersion)
		infoRow(container, "AI 模型", "DeepSeek-V4.1-Flash / V4-Pro（会话内切换）", last = true)
	}

	private fun infoRow(container: LinearLayout, label: String, value: String, last: Boolean = false) {
		val row = LinearLayout(this).apply {
			orientation = LinearLayout.HORIZONTAL
			gravity = Gravity.CENTER_VERTICAL
			setPadding(12, 11, 12, 11)
		}
		row.addView(TextView(this).apply {
			text = label
			textSize = 12.5f
			setTextColor(0xFF6B7280.toInt())
		}, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 0.42f))
		row.addView(TextView(this).apply {
			text = value
			textSize = 12.5f
			setTextColor(0xFF111418.toInt())
			gravity = Gravity.END
			maxLines = 2
		}, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 0.58f))
		container.addView(row, LinearLayout.LayoutParams(
			LinearLayout.LayoutParams.MATCH_PARENT,
			LinearLayout.LayoutParams.WRAP_CONTENT,
		))
		if (!last) container.addView(divider())
	}

	/** What this app actually does, in the user's terms. */
	private fun fillFeatures(container: LinearLayout) {
		container.background = cardBackground()
		val lines = listOf(
			"AI 助手 · 多会话抽屉、工具调用、审批/权限/提问卡片、排队插话、上下文环、待办清单",
			"编辑器 · 语法高亮、LSP 补全与诊断、代码格式化、多标签与文件树",
			"终端与工具链 · 内置 bash、coreutils、OpenJDK 21，可运行 Gradle",
			"构建与安装 · Gradle 构建、快速构建、直接安装 APK",
			"Git · 克隆仓库、提交与分支、工程内 diff",
			"扩展 · MCP 服务器、自动化规则、屏幕控制（需要 Shizuku）",
			"设置 · 模型与思考强度、权限预设、会话模式、用量与轨迹",
		)
		lines.forEach { line ->
			container.addView(TextView(this).apply {
				text = "·  $line"
				textSize = 12.5f
				setTextColor(0xFF374151.toInt())
				setLineSpacing(2f, 1f)
				setPadding(12, 7, 12, 7)
			})
		}
	}

	/** Email, project page and a one-tap copy of the version block for bug reports. */
	private fun fillContact(container: LinearLayout) {
		container.background = cardBackground()
		actionRow(container, "邮箱", "1377188017@qq.com") {
			runCatching {
				startActivity(android.content.Intent(android.content.Intent.ACTION_SENDTO, android.net.Uri.parse("mailto:1377188017@qq.com")))
			}
		}
		container.addView(divider())
		actionRow(container, "项目主页", "github.com/xiaodouzi0721/CodeOnTheGo") {
			openUrl("https://github.com/xiaodouzi0721/CodeOnTheGo")
		}
		container.addView(divider())
		actionRow(container, "复制版本信息", "反馈问题时附上，方便定位") { copyBuildInfo() }
	}

	private fun actionRow(container: LinearLayout, title: String, value: String, onClick: () -> Unit) {
		val row = LinearLayout(this).apply {
			orientation = LinearLayout.HORIZONTAL
			gravity = Gravity.CENTER_VERTICAL
			setPadding(12, 12, 8, 12)
			setOnClickListener { onClick() }
		}
		val texts = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
		texts.addView(TextView(this).apply {
			text = title
			textSize = 13f
			setTextColor(0xFF111418.toInt())
		})
		texts.addView(TextView(this).apply {
			text = value
			textSize = 11.5f
			setTextColor(0xFF6B7280.toInt())
			setPadding(0, 2, 0, 0)
		})
		row.addView(texts, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
		row.addView(TextView(this).apply {
			text = "›"
			textSize = 20f
			setTextColor(0xFF9CA3AF.toInt())
			setPadding(8, 0, 4, 0)
		})
		container.addView(row, LinearLayout.LayoutParams(
			LinearLayout.LayoutParams.MATCH_PARENT,
			LinearLayout.LayoutParams.WRAP_CONTENT,
		))
	}

	private fun copyBuildInfo() {
		val info = buildString {
			appendLine("DSH Studio / DeepSeek Harness")
			appendLine("版本：$version")
			appendLine("Android：${Build.VERSION.RELEASE}（SDK ${Build.VERSION.SDK_INT}）")
			appendLine("设备：$deviceLabel")
			appendLine("架构：$abi")
			append("AI 引擎：$engineVersion")
		}
		runCatching {
			val clipboard = getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
			clipboard.setPrimaryClip(ClipData.newPlainText("DSH Studio 版本信息", info))
			android.widget.Toast.makeText(this, "版本信息已复制", android.widget.Toast.LENGTH_SHORT).show()
		}
	}

	private fun divider() = View(this).apply { setBackgroundColor(0xFFF0F2F5.toInt()) }
		.let { v -> v.apply { layoutParams = LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, 1) } }

	private fun cardBackground() = GradientDrawable().apply {
		cornerRadius = 26f
		setColor(0xFFFFFFFF.toInt())
		setStroke(2, 0xFFE6E9EF.toInt())
	}

	private fun openUrl(url: String) {
		runCatching {
			startActivity(android.content.Intent(android.content.Intent.ACTION_VIEW, android.net.Uri.parse(url)))
		}
	}

	/** One credit row: round avatar, project name, author, and the repository it links to. */
	private fun addUpstream(avatarRes: Int, title: String, subtitle: String, url: String) {
		val row = LinearLayout(this).apply {
			orientation = LinearLayout.HORIZONTAL
			gravity = Gravity.CENTER_VERTICAL
			setPadding(16, 14, 16, 14)
			background = GradientDrawable().apply {
				cornerRadius = 28f
				setColor(0xFFFFFFFF.toInt())
				setStroke(2, 0xFFE6E9EF.toInt())
			}
			setOnClickListener { openUrl(url) }
		}
		val avatar = ImageView(this).apply {
			setImageResource(avatarRes)
			contentDescription = title
		}
		row.addView(avatar, LinearLayout.LayoutParams(56, 56).apply { marginEnd = 16 })

		val texts = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
		texts.addView(TextView(this).apply {
			text = title
			textSize = 15f
			setTextColor(0xFF0B1F3A.toInt())
			setTypeface(typeface, android.graphics.Typeface.BOLD)
		})
		texts.addView(TextView(this).apply {
			text = subtitle
			textSize = 12.5f
			setTextColor(0xFF6B7280.toInt())
		})
		row.addView(texts, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))

		row.addView(TextView(this).apply {
			text = "›"
			textSize = 22f
			setTextColor(0xFF9CA3AF.toInt())
			setPadding(8, 0, 4, 0)
		})

		binding.aboutThanksContainer?.addView(row, LinearLayout.LayoutParams(
			LinearLayout.LayoutParams.MATCH_PARENT,
			LinearLayout.LayoutParams.WRAP_CONTENT,
		).apply { bottomMargin = 12 })
	}
}
