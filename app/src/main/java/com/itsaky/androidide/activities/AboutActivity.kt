package com.itsaky.androidide.activities

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.graphics.drawable.GradientDrawable
import androidx.lifecycle.lifecycleScope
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
import kotlinx.coroutines.launch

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
		// Same bundled font and night palette as the AI pages: this screen is built in code too.
		io.github.jackwener.dsh.ui.DshPalette.apply(binding.root)
	}

	/** Build/device/engine facts, one row each. */
	// ---- 版本与更新 -----------------------------------------------------------------------
	// Kept at the top of the info card: 关于 is where people look for "有没有新版" and "这版改了什么".

	private val entryPoint by lazy {
		runCatching {
			dagger.hilt.android.EntryPointAccessors.fromApplication(
				applicationContext,
				AboutEntryPoint::class.java,
			)
		}.getOrNull()
	}

	@dagger.hilt.EntryPoint
	@dagger.hilt.InstallIn(dagger.hilt.components.SingletonComponent::class)
	interface AboutEntryPoint {
		fun updater(): io.github.jackwener.dsh.core.update.AppUpdater
	}

	private var updateStatus: TextView? = null
	private var updateNotes: TextView? = null
	private var updateCheck: TextView? = null
	private var updateDownload: TextView? = null
	private var notesScroll: android.widget.ScrollView? = null
	private var notesLangRow: LinearLayout? = null
	private var notesZhTab: TextView? = null
	private var notesEnTab: TextView? = null
	/** 更新日志 language (zh / en), picked with the two pills above the log. */
	private var notesLang = "zh"
	/** What the log currently shows, so the language pills can re-render without another check. */
	private var notesBodyZh: String? = null
	private var notesBodyEn: String? = null
	/** Last download sample, for the speed / ETA line. */
	private var lastDone = 0L
	private var lastDoneAt = 0L
	private var updateInstall: TextView? = null
	private var updateSkip: TextView? = null
	private var updateBar: android.widget.ProgressBar? = null

	private val updater: io.github.jackwener.dsh.core.update.AppUpdater? get() = entryPoint?.updater()

	/** 版本与更新: current build, live update state, the release notes, and the actions. */
	private fun fillUpdate(container: LinearLayout) {
		val density = resources.displayMetrics.density
		fun dp(v: Int) = (v * density).toInt()

		container.addView(TextView(this).apply {
			text = "版本与更新"
			textSize = 14.5f
			setTypeface(typeface, android.graphics.Typeface.BOLD)
			setTextColor(0xFF0B1F3A.toInt())
			setPadding(dp(12), dp(12), dp(12), dp(4))
		})
		container.addView(TextView(this).apply {
			val code = runCatching { updater?.installedVersionCode }.getOrNull()
			text = "当前版本  $version" + if (code != null) "（versionCode $code）" else ""
			textSize = 11.5f
			setTextColor(0xFF6B7280.toInt())
			setPadding(dp(12), 0, dp(12), dp(6))
		})
		updateStatus = TextView(this).apply {
			text = "点「检查更新」看看有没有新版本"
			textSize = 12.5f
			setTextColor(0xFF374151.toInt())
			setPadding(dp(12), dp(2), dp(12), dp(6))
		}
		container.addView(updateStatus)

		// 更新日志: a 中文 / English 滑块, and the whole changelog inside a scroll box instead of the
		// first seven lines. [notesLang] is what the user picked; the button re-renders from it.
		val langRow = LinearLayout(this).apply {
			orientation = LinearLayout.HORIZONTAL
			setPadding(dp(12), 0, dp(12), dp(6))
			visibility = View.GONE
		}
		notesLangRow = langRow
		val zhTab = pill("中文") { setNotesLang("zh") }
		val enTab = pill("English") { setNotesLang("en") }
		notesZhTab = zhTab
		notesEnTab = enTab
		langRow.addView(zhTab)
		langRow.addView(TextView(this).apply { text = " "; textSize = 1f })
		langRow.addView(enTab)
		container.addView(langRow)

		updateNotes = TextView(this).apply {
			textSize = 11.5f
			setTextColor(0xFF4B5563.toInt())
			setLineSpacing(dp(2).toFloat(), 1.1f)
			setPadding(dp(12), dp(2), dp(12), dp(6))
			setTextIsSelectable(true)
			// 日志很长：让它自己能滚，弹窗不会被撑爆，也不怕外层不接手。
			movementMethod = android.text.method.ScrollingMovementMethod()
		}
		notesScroll = android.widget.ScrollView(this).apply {
			addView(updateNotes)
			visibility = View.GONE
			layoutParams = LinearLayout.LayoutParams(
				LinearLayout.LayoutParams.MATCH_PARENT, dp(190),
			).apply { leftMargin = dp(12); rightMargin = dp(12); bottomMargin = dp(4) }
		}
		container.addView(notesScroll)

		val buttons = LinearLayout(this).apply {
			orientation = LinearLayout.HORIZONTAL
			setPadding(dp(10), 0, dp(10), dp(10))
		}
		updateCheck = pill("检查更新") { checkForUpdate() }
		updateDownload = pill("下载") { runCatching { updater?.startDownload() } }
		updateInstall = pill("安装") { installUpdate() }
		updateSkip = pill("跳过此版本") { runCatching { updater?.skip() }; renderUpdate(null) }
		listOfNotNull(updateCheck, updateDownload, updateInstall, updateSkip).forEach { buttons.addView(it) }
		container.addView(buttons)

		// A real bar under the status line: the percentage text alone was too easy to miss.
		updateBar = android.widget.ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal).apply {
			max = 100
			progress = 0
			visibility = View.GONE
			layoutParams = LinearLayout.LayoutParams(
				LinearLayout.LayoutParams.MATCH_PARENT, dp(6),
			).apply { leftMargin = dp(12); rightMargin = dp(12); bottomMargin = dp(10) }
		}
		container.addView(updateBar)

		val dsh = updater ?: return
		lifecycleScope.launch {
			dsh.checking.collect { checking ->
				if (updateStatus == null) return@collect
				if (checking) updateStatus?.text = "正在检查更新…"
			}
		}
		lifecycleScope.launch {
			dsh.lastCheck.collect { last ->
				if (last == null) return@collect
				if (dsh.state.value !is io.github.jackwener.dsh.core.update.UpdateState.Available &&
					dsh.state.value !is io.github.jackwener.dsh.core.update.UpdateState.Downloading &&
					dsh.state.value !is io.github.jackwener.dsh.core.update.UpdateState.Ready
				) {
					updateStatus?.text = describeCheck(last)
				}
			}
		}
		lifecycleScope.launch {
			dsh.state.collect { st -> renderUpdate(st) }
		}
		renderUpdate(dsh.state.value)
	}


	private fun checkForUpdate() {
		val dsh = updater ?: run {
			toast("这个构建里没有更新组件")
			return
		}
		updateStatus?.text = "正在检查更新…"
		dsh.checkNow()
	}

	private fun installUpdate() {
		val dsh = updater ?: return
		runCatching { dsh.install(this, dsh.agentBusy()) }
			.onFailure { toast("安装没有启动：" + (it.message ?: it.javaClass.simpleName)) }
	}
	/** 更新日志 language switch: two pills, one highlighted, the log re-rendered from what we already have. */
	private fun setNotesLang(lang: String) {
		notesLang = lang
		paintLangTabs()
		showNotes(notesBodyZh, notesBodyEn)
	}

	private fun paintLangTabs() {
		listOf(notesZhTab to "zh", notesEnTab to "en").forEach { (tab, lang) ->
			val on = notesLang == lang
			tab?.setTextColor(if (on) 0xFFFFFFFF.toInt() else 0xFF4D6BFE.toInt())
			tab?.background = android.graphics.drawable.GradientDrawable().apply {
				cornerRadius = (30 * resources.displayMetrics.density)
				setColor(if (on) 0xFF4D6BFE.toInt() else 0xFFF2F4F8.toInt())
			}
		}
	}

	/** Shows the full changelog (no 7-line trim) in the scroll box; the language pills appear with it. */
	private fun showNotes(zh: String?, en: String?) {
		notesBodyZh = zh
		notesBodyEn = en
		val body = (if (notesLang == "en") en else zh)?.takeIf { it.isNotBlank() }
		val scroll = notesScroll ?: return
		if (body == null) {
			scroll.visibility = View.GONE
			notesLangRow?.visibility = View.GONE
			return
		}
		updateNotes?.text = body
		scroll.visibility = View.VISIBLE
		scroll.scrollTo(0, 0)
		// 只有两边内容真的不同才显示语言滑块：以前中文提交也让英文页存在，切过去还是中文，看着像坏了。
		val differ = !en.isNullOrBlank() && !zh.isNullOrBlank() && en.trim() != zh.trim()
		notesLangRow?.visibility = if (differ) View.VISIBLE else View.GONE
		paintLangTabs()
	}

	private fun renderUpdate(st: io.github.jackwener.dsh.core.update.UpdateState?) {
		val status = updateStatus ?: return
		val s = st ?: updater?.state?.value
		when (s) {
			null, is io.github.jackwener.dsh.core.update.UpdateState.None -> {
				updateBar?.visibility = View.GONE
				// A skipped version must not leave its changelog behind (that was the "跳过了还在显示" bug).
				showNotes(null, null)
				updateCheck?.visibility = View.VISIBLE
				updateDownload?.visibility = View.GONE
				updateInstall?.visibility = View.GONE
				updateSkip?.visibility = View.GONE
			}
			is io.github.jackwener.dsh.core.update.UpdateState.Available -> {
				updateBar?.visibility = View.GONE
				status.text = "发现新版本 ${s.m.versionName}（versionCode ${s.m.versionCode}）" +
					if (s.signerOk) "" else " · 签名与当前安装不一致，只能手动下载"
				val zh = s.m.notesFor("zh")?.takeIf { it.isNotBlank() }
					?: "版本 ${s.m.versionName}，大小 ${s.m.apk.size / 1024 / 1024} MB"
				showNotes(zh, s.m.notesFor("en"))
				updateCheck?.visibility = View.GONE
				updateDownload?.visibility = if (s.signerOk) View.VISIBLE else View.GONE
				updateInstall?.visibility = View.GONE
				updateSkip?.visibility = View.VISIBLE
			}
			is io.github.jackwener.dsh.core.update.UpdateState.Downloading -> {
				val pct = if (s.total > 0) (s.done * 100 / s.total) else 0
				val now = android.os.SystemClock.elapsedRealtime()
				if (lastDoneAt == 0L || s.done < lastDone) { lastDone = s.done; lastDoneAt = now }
				val speed = if (lastDoneAt != 0L && now > lastDoneAt && s.done > lastDone) {
					(s.done - lastDone) * 1000.0 / (now - lastDoneAt)
				} else 0.0
				if (speed > 0) { lastDone = s.done; lastDoneAt = now }
				val left = if (speed > 0) ((s.total - s.done) / speed).toLong() else 0L
				status.text = "正在下载 ${s.m.versionName}… ${fmtSize(s.done)} / ${fmtSize(s.total)}" +
					"（$pct%）" +
					(if (speed > 0) " · ${fmtSize(speed.toLong())}/s · 剩余 ${fmtLeft(left)}" else "")
				updateBar?.visibility = View.VISIBLE
				updateBar?.isIndeterminate = s.total <= 0
				updateBar?.progress = pct.toInt()
				updateCheck?.visibility = View.GONE
				updateDownload?.visibility = View.GONE
				updateInstall?.visibility = View.GONE
				updateSkip?.visibility = View.VISIBLE
			}
			is io.github.jackwener.dsh.core.update.UpdateState.Verifying -> {
				updateBar?.visibility = View.GONE
				status.text = "正在校验安装包…"
			}
			is io.github.jackwener.dsh.core.update.UpdateState.Ready -> {
				status.text = "${s.m.versionName} 已下载，可以安装（安装会重启 App）"
				showNotes(s.m.notesFor("zh"), s.m.notesFor("en"))
				updateCheck?.visibility = View.GONE
				updateDownload?.visibility = View.GONE
				updateInstall?.visibility = View.VISIBLE
				updateSkip?.visibility = View.GONE
			}
			is io.github.jackwener.dsh.core.update.UpdateState.AwaitingUnknownSources -> {
				status.text = "允许「安装未知应用」后会自动继续"
			}
			is io.github.jackwener.dsh.core.update.UpdateState.Installing -> status.text = "正在安装…"
			is io.github.jackwener.dsh.core.update.UpdateState.Failed -> {
				status.text = "更新失败：" + failureText(s.failure)
				updateCheck?.visibility = View.VISIBLE
				updateDownload?.visibility = View.GONE
				updateInstall?.visibility = View.GONE
				updateSkip?.visibility = View.GONE
			}
		}
	}

	private fun failureText(f: io.github.jackwener.dsh.core.update.UpdateFailure): String = when (f) {
		is io.github.jackwener.dsh.core.update.UpdateFailure.Network -> f.detail
		is io.github.jackwener.dsh.core.update.UpdateFailure.NoSpace -> "空间不足，需要 ${f.needed / 1024 / 1024} MB"
		is io.github.jackwener.dsh.core.update.UpdateFailure.Apk -> f.problem.toString()
		io.github.jackwener.dsh.core.update.UpdateFailure.UnknownSourcesDenied -> "没有允许安装未知应用"
		is io.github.jackwener.dsh.core.update.UpdateFailure.Install -> "安装失败：${f.message ?: f.status}"
	}

	private fun describeCheck(last: io.github.jackwener.dsh.core.update.LastCheck): String {
		val at = java.text.SimpleDateFormat("HH:mm", java.util.Locale.getDefault()).format(java.util.Date(last.at))
		return when (val r = last.result) {
			io.github.jackwener.dsh.core.update.CheckResult.UpToDate -> "已是最新版本 · $at"
			is io.github.jackwener.dsh.core.update.CheckResult.Found -> "发现新版本 ${r.versionName} · $at"
			is io.github.jackwener.dsh.core.update.CheckResult.Unsupported -> "${r.versionName} 需要 Android API ${r.minSdk}+"
			is io.github.jackwener.dsh.core.update.CheckResult.Skipped -> "${r.versionName} 已跳过"
			is io.github.jackwener.dsh.core.update.CheckResult.Failed -> "检查失败：${r.detail}"
		}
	}

	/** A small rounded action used by the update block. */
	private fun pill(label: String, onClick: () -> Unit): TextView {
		val density = resources.displayMetrics.density
		return TextView(this).apply {
			text = label
			textSize = 12.5f
			gravity = Gravity.CENTER
			setTextColor(0xFF4D6BFE.toInt())
			setPadding((14 * density).toInt(), (7 * density).toInt(), (14 * density).toInt(), (7 * density).toInt())
			background = GradientDrawable().apply {
				cornerRadius = 30f * density
				setColor(0xFFF1F4FF.toInt())
			}
			setOnClickListener { onClick() }
			layoutParams = LinearLayout.LayoutParams(
				LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT,
			).apply { marginEnd = (8 * density).toInt() }
		}
	}

	private fun toast(message: String) {
		runCatching { android.widget.Toast.makeText(this, message, android.widget.Toast.LENGTH_SHORT).show() }
	}

	private fun fillInfo(container: LinearLayout) {
		container.background = cardBackground()
		fillUpdate(container)
		container.addView(divider())
		infoRow(container, "应用版本", version)
		infoRow(container, "桌面名称", "DSH Studio")
		infoRow(container, "Android", "${Build.VERSION.RELEASE}（SDK ${Build.VERSION.SDK_INT}）")
		infoRow(container, "设备", deviceLabel)
		infoRow(container, "架构", abi)
		infoRow(container, "AI 引擎", engineVersion)
		infoRow(container, "AI 模型", "V4.1-Flash / V4-Pro（可切换）", last = true)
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
		val lines = listOf(
			"AI 助手 · 在手机上直接干活：读工程、改代码（点「应用」才落盘，可撤销）、跑 Gradle 构建、装 APK、抓日志；对话可排队插话，有上下文环和待办清单",
			"AI 掌握 IDE · 工程上下文一次拿全（构建环境 + 上次报错 + 工程笔记）、编辑器内看改动、记住「这个工程怎么用」、一键撤回上次改动、装好并启动 App、看 logcat",
			"编辑器 · 语法高亮、LSP 补全与诊断、代码格式化、多标签与文件树（AndroidIDE 的编辑器）",
			"构建 · 内置 OpenJDK 21 + Gradle 9.1 + Android SDK 36：Kotlin / Java / Compose 工程可离线构建；纯 Java（javac）、C/C++（clang 21）、Python 脚本也能跑",
			"自动化 · 到点 / 到家 / 连上 Wi-Fi / 收到某条通知时让 AI 做一件事，锁屏也能跑",
			"扩展（MCP）· 让 AI 调用别的服务的工具",
			"集成 · Git（IDE 内）、屏幕控制与系统设置（需 Shizuku）、语音输入、朗读回复",
			"设置 · 账号与余额（进页面自动刷新）、模型与思考强度、权限预设、用量与轨迹",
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

	/** 12.3 MB / 980 KB — the download line and the speed line both need this. */
	private fun fmtSize(bytes: Long): String {
		val kb = bytes / 1024.0
		return when {
			kb < 1024 -> String.format(java.util.Locale.US, "%.0f KB", kb)
			kb < 1024 * 1024 -> String.format(java.util.Locale.US, "%.1f MB", kb / 1024)
			else -> String.format(java.util.Locale.US, "%.2f GB", kb / 1024 / 1024)
		}
	}

	/** Seconds → 1 分 20 秒 / 45 秒 / 2 小时 5 分. */
	private fun fmtLeft(seconds: Long): String {
		if (seconds <= 0) return "—"
		if (seconds < 60) return "${seconds} 秒"
		val m = seconds / 60
		if (m < 60) return "${m} 分 ${seconds % 60} 秒"
		return "${m / 60} 小时 ${m % 60} 分"
	}
}
