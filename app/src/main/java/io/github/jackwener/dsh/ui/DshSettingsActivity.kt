package io.github.jackwener.dsh.ui

import android.os.Bundle
import android.view.Gravity
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.TextView
import androidx.appcompat.app.AppCompatActivity
import androidx.lifecycle.lifecycleScope
import com.itsaky.androidide.R
import dagger.hilt.android.AndroidEntryPoint
import io.github.jackwener.dsh.core.data.SecretStore
import io.github.jackwener.dsh.core.data.SettingsRepository
import io.github.jackwener.dsh.core.engine.EngineManager
import io.github.jackwener.dsh.core.platform.DshLang
import io.github.jackwener.dsh.core.update.UpdateFailure
import io.github.jackwener.dsh.core.update.UpdateState
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withContext
import java.io.File
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import javax.inject.Inject

/**
 * Settings for the assistant: the DeepSeek credential, the model the engine reports, and the
 * engine's own lifecycle. Drawn with plain rows so it matches the chat screen.
 */
@AndroidEntryPoint
class DshSettingsActivity : AppCompatActivity() {

	@Inject lateinit var secrets: SecretStore
	@Inject lateinit var engine: EngineManager
	@Inject lateinit var settings: SettingsRepository
	@Inject lateinit var usage: io.github.jackwener.dsh.core.data.UsageDao
	@Inject lateinit var updater: io.github.jackwener.dsh.core.update.AppUpdater
	@Inject lateinit var balance: io.github.jackwener.dsh.core.data.BalanceClient
	@Inject lateinit var account: io.github.jackwener.dsh.core.account.AccountRepository

	private lateinit var list: LinearLayout
	/** The updater's dialog is a single window: its state emits repeatedly while downloading. */
	private var updateDialog: android.app.Dialog? = null
	private var updatePromptKey: String? = null

	override fun onCreate(savedInstanceState: Bundle?) {
		super.onCreate(savedInstanceState)
		DshLang.install(this)
		setContentView(R.layout.activity_dsh_settings)
		list = findViewById(R.id.settings_list)
		build()
	}

	private fun build() {
		list.removeAllViews()
		// ---- 账号（最重要，放最上面）----------------------------------------------------------------
		buildAccountHeader()
		// ---- 语言（首次进入时选过一次，这里随时可以改）----------------------------------------------
		section(DshLang.t("通用", "General"))
		val langRow = row(DshLang.t("语言", "Language"), languageLabel(), null)
		langRow.setOnClickListener { pickLanguage() }
		// ---- 连接 ------------------------------------------------------------------------------
		section(DshLang.t("连接", "Connection"))
		// SecretStore reads and decrypts through AndroidKeyStore: never on the main thread. The row is
		// created with a placeholder and filled once the value arrives.
		val keyRow = row(getString(R.string.dsh_settings_key), getString(R.string.dsh_settings_key_empty)) { editKey() }
		lifecycleScope.launch {
			val key = withContext(Dispatchers.IO) { runCatching { secrets.read() }.getOrNull() }
			if (!isFinishing) rowDetail(keyRow)?.text =
				key?.let { mask(it) } ?: getString(R.string.dsh_settings_key_empty)
		}
		// 引擎 state is informational, but tapping it offers the two things people actually want:重启 or 关闭。
		val engineRow = row(getString(R.string.dsh_settings_engine), engineLabel(), null)
		engineRow.setOnClickListener {
			val actions = listOf(DshLang.t("重启引擎", "Restart the engine"), DshLang.t("关闭引擎", "Stop the engine"))
			io.github.jackwener.dsh.ui.DshDialogs.choose(this, DshLang.t("AI 引擎 · ", "AI engine · ") + engineLabel(), actions) { index ->
				when (index) {
					0 -> lifecycleScope.launch {
						runCatching { engine.stop() }
						runCatching { engine.keepAlive() }
						build()
					}
					1 -> lifecycleScope.launch {
						runCatching { engine.stop() }
						build()
					}
					else -> Unit
				}
			}
		}
		row(getString(R.string.dsh_settings_restart), getString(R.string.dsh_settings_restart_hint)) {
			lifecycleScope.launch {
				runCatching { engine.stop() }
				runCatching { engine.keepAlive() }
				build()
			}
		}

		// ---- 模型 ------------------------------------------------------------------------------
		section(DshLang.t("模型", "Model"))
		// The detail line is a placeholder, not "": row() only creates the second TextView when the text
		// is non-blank, and these two rows are filled once the engine/settings state is read.
		val modelRow = row(getString(R.string.dsh_settings_model), DshLang.t("读取中…", "Reading…")) { showModelPicker() }
		lifecycleScope.launch {
			val st = runCatching { settings.current() }.getOrNull()
			val route = runCatching { engine.currentRoute }.getOrNull()
			val label = when {
				route != null -> route.model.removePrefix("deepseek-").removePrefix("DeepSeek-") +
					(if (route.effort.isNotBlank()) " · " + route.effort else "")
				st != null && st.model.isNotBlank() -> st.model.removePrefix("deepseek-").removePrefix("DeepSeek-")
				else -> getString(R.string.dsh_chat_model_default)
			}
			if (!isFinishing) rowDetail(modelRow)?.text = label
		}
		val webRow = row(getString(R.string.dsh_settings_web_search), DshLang.t("读取中…", "Reading…"), null)
		lifecycleScope.launch {
			runCatching { settings.current() }.getOrNull()?.let { st ->
				if (!isFinishing) rowDetail(webRow)?.text =
					if (st.webSearch) DshLang.t("已开启", "On") else DshLang.t("已关闭", "Off")
			}
		}
		webRow.setOnClickListener { toggleWebSearch() }
		row(getString(R.string.dsh_settings_usage), usageLabel()) { showUsage() }

		// ---- 能力 ------------------------------------------------------------------------------
		section(DshLang.t("能力", "Capabilities"))
		// 额外工具 (git / node): the CI-built asset is unpacked into <files>/usr-extra on demand. The row
		// says what this build can do instead of pretending the tools are always there.
		var toolsRow: LinearLayout? = null
		toolsRow = row(DshLang.t("额外工具（git）", "Extra toolchain (git)"), io.github.jackwener.dsh.core.ide.ToolchainExtras.describe(this)) {
			val label = toolsRow ?: return@row
			if (!io.github.jackwener.dsh.core.ide.ToolchainExtras.hasAsset(this)) {
				DshDialogs.show(
					this,
					"额外工具",
					"这个构建没有内置 git。\n\n内置工具链里的 apt 用不了（那批二进制是按上游包名编译的），" +
						"所以缺的工具只能通过新构建补进来。",
				)
				return@row
			}
			DshDialogs.show(this, "额外工具", "正在解包到 files/usr-extra…")
			lifecycleScope.launch {
				val result = withContext(Dispatchers.IO) {
					io.github.jackwener.dsh.core.ide.ToolchainExtras.ensure(this@DshSettingsActivity)
				}
				rowDetail(label)?.text = io.github.jackwener.dsh.core.ide.ToolchainExtras.describe(this@DshSettingsActivity)
				result.onSuccess { count ->
					DshDialogs.show(
						this@DshSettingsActivity,
						"额外工具",
						"完成：写入 $count 个文件。\n\n在 IDE 终端里试：git --version",
					)
				}.onFailure { e ->
					DshDialogs.show(this@DshSettingsActivity, "额外工具", "解包失败：" + (e.message ?: e.javaClass.simpleName))
				}
			}
		}
		// 新建工程：和主界面那个入口共用同一个对话框（以前这里有一份重复实现，改一处忘另一处）。
		row(DshLang.t("新建项目", "New project"), DshLang.t("Java / Kotlin 的 Empty Activity，离线可构建", "A Java / Kotlin Empty Activity that builds offline")) {
			io.github.jackwener.dsh.ui.NewProjectDialog.show(this)
		}
		// 上下文自动压缩（引擎 compaction 插件的开关与阈值）
		var compactRow: LinearLayout? = null
		compactRow = row(
			DshLang.t("上下文自动压缩", "Automatic context compaction"),
			io.github.jackwener.dsh.core.ide.CompactionSetting.summary(this),
		) {
			val label = compactRow ?: return@row
			val opts = listOf(DshLang.t("关闭", "Off"), DshLang.t("80% 时压缩", "At 80%"), DshLang.t("90% 时压缩（推荐）", "At 90% (recommended)"), DshLang.t("95% 时压缩", "At 95%"))
			DshDialogs.choose(this, DshLang.t("上下文快满时", "When the context fills up"), opts) { i ->
				val setting = io.github.jackwener.dsh.core.ide.CompactionSetting
				if (i == 0) setting.setEnabled(this, false) else {
					setting.setEnabled(this, true)
					setting.setThreshold(this, listOf(90, 80, 90, 95)[i])
				}
				rowDetail(label)?.text = setting.summary(this)
			}
		}
		row(DshLang.t("自动化", "Automations"), DshLang.t("到点/到家/连上 Wi-Fi 时让 AI 做一件事", "Let the AI do something at a time, on arrival or on Wi-Fi")) {
			startActivity(android.content.Intent(this, DshAutomationActivity::class.java))
		}
		row(DshLang.t("扩展（MCP 服务器）", "Extensions (MCP servers)"), DshLang.t("让 AI 调用别的服务的工具", "Let the AI call tools of other services")) {
			startActivity(android.content.Intent(this, DshExtensionsActivity::class.java))
		}

		// ---- 更新与其它 ------------------------------------------------------------------------
		section(DshLang.t("更新与其它", "Updates and more"))
		// 检查更新 goes through the in-app updater (download, SHA-256 + signer check, then install).
		// It used to open the GitHub release page, which meant a manual APK download every time.
		// Tapping the row must react at once: the check can take a few seconds (several sources) and a
		// row that does nothing meanwhile reads as "broken".
		var pending: LinearLayout? = null
		pending = row(getString(R.string.dsh_settings_update), DshLang.t("点这里检查并安装更新", "Tap to check for and install an update")) {
			pending?.let { rowDetail(it)?.text = DshLang.t("正在检查更新…", "Checking…") }
			updater.checkNow()
		}
		val updateRow = requireNotNull(pending)
		updateRow.setOnLongClickListener {
			openReleasePage()
			true
		}
		lifecycleScope.launch {
			updater.state.collect { st -> renderUpdateState(st, updateRow) }
		}
		// A manual check that finds nothing must still say so ("已是最新"), otherwise the row looks dead.
		lifecycleScope.launch {
			updater.lastCheck.collect { last ->
				val at = last?.let {
					java.text.SimpleDateFormat("HH:mm", java.util.Locale.getDefault()).format(java.util.Date(it.at))
				}
				val text = when (val r = last?.result) {
					null -> null
					io.github.jackwener.dsh.core.update.CheckResult.UpToDate -> DshLang.t("已是最新版本 · $at", "You are on the latest version · $at")
					is io.github.jackwener.dsh.core.update.CheckResult.Found -> DshLang.t("发现新版本 ${r.versionName} · $at", "New version ${r.versionName} · $at")
					is io.github.jackwener.dsh.core.update.CheckResult.Unsupported -> "${r.versionName} 需要 Android API ${r.minSdk}+"
					is io.github.jackwener.dsh.core.update.CheckResult.Skipped -> DshLang.t("${r.versionName} 已跳过", "${r.versionName} skipped")
					is io.github.jackwener.dsh.core.update.CheckResult.Failed -> DshLang.t("检查失败：", "Check failed: ") + "${r.detail}"
				}
				if (text != null && updateDialog?.isShowing != true) {
					rowDetail(updateRow)?.text = text
				}
			}
		}
		row(getString(R.string.dsh_settings_trajectory), DshLang.t("看看这一轮 AI 都做了什么", "See what the AI did in this run")) {
			startActivity(android.content.Intent(this, DshTrajectoryActivity::class.java))
		}
		val workspaceRow = row(getString(R.string.dsh_settings_workspace), workspaceLabel(), null)
		workspaceRow.setOnClickListener {
			val path = workspaceLabel()
			io.github.jackwener.dsh.ui.DshDialogs.show(
				this,
				DshLang.t("工作区", "Workspace"),
				"AI 的 bash/read/write 能直接访问这里：\n\n$path\n\n工程目录是 /sdcard/CodeOnTheGoProjects。",
			)
		}
		// 远程模式 has no implementation yet: say so instead of pretending the row opens something.
		val remoteRow = row(getString(R.string.dsh_settings_remote), DshLang.t("暂未实现（需要电脑端运行 dsh）", "Not implemented yet (needs dsh on a computer)"), null)
		remoteRow.setOnClickListener {
			io.github.jackwener.dsh.ui.DshDialogs.show(
				this,
				"远程模式",
				"还没做。计划是在电脑上跑 dsh，手机通过局域网连过去，用电脑的算力跑引擎和构建。" +
					"\n\n现在可以先用：手机上的 IDE 终端 + AI 工具（ide_terminal / ide_build）。",
			)
		}
		// 构建环境自检/修复: the Gradle distribution and the toolchain, checked the same way the splash does.
		var doctorRow: LinearLayout? = null
		doctorRow = row(DshLang.t("构建环境", "Build environment"), DshLang.t("检查 Gradle 与开发工具链", "Check Gradle and the toolchain")) {
			doctorRow?.let { runToolchainRepair(it) }
		}
		row(getString(R.string.dsh_settings_about), getString(R.string.app_full_name)) {
			startActivity(android.content.Intent(this, com.itsaky.androidide.activities.AboutActivity::class.java))
		}
	}

	/**
	 * 构建环境: report what the doctor finds, then repair it in the background (mirror download for the
	 * Gradle distribution, wrapper pointed at the local file). The row shows the outcome.
	 */
	private fun runToolchainRepair(row: LinearLayout) {
		lifecycleScope.launch {
			rowDetail(row)?.text = "正在检查…"
			val report = withContext(kotlinx.coroutines.Dispatchers.IO) {
				runCatching { io.github.jackwener.dsh.core.ide.ToolchainDoctor.inspect(this@DshSettingsActivity) }.getOrNull()
			}
			if (report == null) {
				rowDetail(row)?.text = "检查失败"
				return@launch
			}
			if (report.ok) {
				rowDetail(row)?.text = "正常（Gradle ${report.gradleReady ?: "已就绪"}）"
				return@launch
			}
			val first = report.problems.first()
			rowDetail(row)?.text = first.message
			if (!first.fixable) return@launch
			val fixed = withContext(kotlinx.coroutines.Dispatchers.IO) {
				runCatching {
					io.github.jackwener.dsh.core.ide.ToolchainDoctor.repair(this@DshSettingsActivity, report) { stage ->
						lifecycleScope.launch(kotlinx.coroutines.Dispatchers.Main) { rowDetail(row)?.text = stage }
					}
				}.getOrDefault(false)
			}
			rowDetail(row)?.text = if (fixed) "已修复：重新打开工程试试" else "修复没成功（网络？）"
		}
	}

	/** A small caption above a group of rows: the screen reads as sections instead of one long list. */
	/**
	 * The account card at the top: who is signed in, what is left, and the two things people come here
	 * for (登录/切换账号, 刷新余额). The balance refreshes by itself every time this screen opens.
	 */
	private fun buildAccountHeader() {
		val density = resources.displayMetrics.density
		fun dp(v: Int) = (v * density).toInt()
		val card = LinearLayout(this).apply {
			orientation = LinearLayout.VERTICAL
			setPadding(dp(16), dp(14), dp(16), dp(12))
			background = android.graphics.drawable.GradientDrawable().apply {
				cornerRadius = 44f * density
				setColor(0xFFF5F6FA.toInt())
			}
		}
		val head = LinearLayout(this).apply {
			orientation = LinearLayout.HORIZONTAL
			gravity = android.view.Gravity.CENTER_VERTICAL
		}
		val avatar = android.widget.ImageView(this).apply {
			setImageResource(com.itsaky.androidide.R.drawable.ic_launcher_atom)
			scaleType = android.widget.ImageView.ScaleType.CENTER_CROP
			background = android.graphics.drawable.GradientDrawable().apply {
				shape = android.graphics.drawable.GradientDrawable.OVAL
				setColor(0xFFFFFFFF.toInt())
			}
			clipToOutline = true
		}
		head.addView(avatar, LinearLayout.LayoutParams(dp(56), dp(56)).apply { marginEnd = dp(12) })
		val texts = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
		val nameView = TextView(this).apply {
			text = DshLang.t("点这里登录 / 切换账号", "Tap to sign in or switch account")
			textSize = 17f
			setTypeface(typeface, android.graphics.Typeface.BOLD)
			setTextColor(0xFF111418.toInt())
		}
		val statusView = TextView(this).apply {
			text = DshLang.t("登录后可用账号额度，不需要填 API Key", "Signed in, your account quota is used — no API key needed")
			textSize = 12f
			setTextColor(0xFF6B7280.toInt())
			setPadding(0, dp(2), 0, 0)
		}
		texts.addView(nameView)
		texts.addView(statusView)
		head.addView(texts, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
		head.addView(TextView(this).apply {
			text = "›"
			textSize = 22f
			setTextColor(0xFF9CA3AF.toInt())
			setPadding(dp(6), 0, 0, 0)
		})
		card.addView(head)
		head.setOnClickListener { openAccount() }

		val balanceView = TextView(this).apply {
			text = DshLang.t("余额 读取中…", "Balance loading…")
			textSize = 20f
			setTypeface(typeface, android.graphics.Typeface.BOLD)
			setTextColor(0xFF0B1F3A.toInt())
			setPadding(0, dp(12), 0, 0)
		}
		card.addView(balanceView)
		val hint = TextView(this).apply {
			text = DshLang.t("点卡片看用量 / 充值 / 退出登录", "Tap the card for usage, top-up or sign out")
			textSize = 11.5f
			setTextColor(0xFF8A9099.toInt())
			setPadding(0, dp(2), 0, 0)
		}
		card.addView(hint)
		list.addView(card, LinearLayout.LayoutParams(
			LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT,
		).apply { setMargins(dp(14), dp(10), dp(14), dp(4)) })

		// Live: the wallet arrives a moment after account/details, so follow the state instead of reading once.
		lifecycleScope.launch {
			account.state.collect { st ->
				val profile = st.displayProfile
				nameView.text = profile?.name ?: if (st.signedIn) DshLang.t("DeepSeek 账号", "DeepSeek account") else DshLang.t("点这里登录 / 切换账号", "Tap to sign in or switch account")
				statusView.text = when {
					st.signedIn -> (profile?.contact ?: DshLang.t("已登录", "signed in")) + DshLang.t(" · 可用账号额度", " · account quota")
					else -> DshLang.t("登录后可用账号额度，不需要填 API Key", "Signed in, your account quota is used — no API key needed")
				}
				val bal = st.balance
				balanceView.text = when {
					!st.signedIn -> DshLang.t("余额 —", "Balance —")
					bal is io.github.jackwener.dsh.core.account.Loaded.Ready -> {
						val text = bal.value.wallets.joinToString("  ") { formatBalanceOf(it) }.ifBlank { "0.00" }
						DshLang.t("余额 ", "Balance ") + text
					}
					bal is io.github.jackwener.dsh.core.account.Loaded.Failed -> DshLang.t("余额 读取失败", "Balance unavailable")
					else -> DshLang.t("余额 读取中…", "Balance loading…")
				}
			}
		}
		lifecycleScope.launch {
			account.avatar.collect { bitmap ->
				if (bitmap != null) runCatching { avatar.setImageBitmap(bitmap) }
			}
		}
		// 进入设置就刷新一次（余额、头像、昵称都跟着更新）。
		lifecycleScope.launch { runCatching { account.refresh() } }
	}

	private fun openAccount() {
		startActivity(android.content.Intent(this, DshAccountActivity::class.java))
	}

	private fun section(title: String) {
		list.addView(TextView(this).apply {
			text = title
			textSize = 12f
			setTextColor(0xFF8A9099.toInt())
			setTypeface(typeface, android.graphics.Typeface.BOLD)
			letterSpacing = 0.06f
			setPadding(20, 14, 8, 4)
		}, LinearLayout.LayoutParams(
			LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT,
		))
	}

	/** One tappable settings row: title, optional detail, chevron when it opens something. */
	private fun row(title: String, detail: String?, onClick: (() -> Unit)?): LinearLayout {
		val density = resources.displayMetrics.density
		val box = LinearLayout(this).apply {
			orientation = LinearLayout.HORIZONTAL
			gravity = android.view.Gravity.CENTER_VERTICAL
			setPadding((16 * density).toInt(), (13 * density).toInt(), (14 * density).toInt(), (13 * density).toInt())
			background = android.graphics.drawable.GradientDrawable().apply {
				cornerRadius = 18f * density
				setColor(0xFFFFFFFF.toInt())
				setStroke((1 * density).toInt(), 0xFFEDEFF3.toInt())
			}
			if (onClick != null) setOnClickListener { onClick() }
		}
		val text = LinearLayout(this).apply {
			orientation = LinearLayout.VERTICAL
			layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
		}
		text.addView(TextView(this).apply {
			this.text = title
			textSize = 14.5f
			setTextColor(0xFF12161C.toInt())
			letterSpacing = 0.01f
		})
		if (!detail.isNullOrBlank()) text.addView(TextView(this).apply {
			this.text = detail
			textSize = 12f
			setTextColor(0xFF78808C.toInt())
			setPadding(0, (3 * density).toInt(), 0, 0)
		})
		box.addView(text)
		if (onClick != null) {
			// A chevron only where the row really opens something.
			box.addView(TextView(this).apply {
				this.text = "›"
				textSize = 18f
				setTextColor(0xFFC3C9D2.toInt())
				setPadding((8 * density).toInt(), 0, 0, 0)
			})
		}
		list.addView(box, LinearLayout.LayoutParams(
			LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT,
		).apply { bottomMargin = (8 * density).toInt() })
		return box
	}
	/** The detail line of a row (the second line inside its text column). */
	private fun rowDetail(row: LinearLayout): TextView? =
		((row.getChildAt(0) as? LinearLayout)?.getChildAt(1)) as? TextView


	/** Opens the release page: the APK ships from there, so that is the canonical update source. */
	/** The release page stays reachable (long-press the row) for a manual download. */
	/** The release page stays reachable (long-press the update row) for a manual download. */
	private fun openReleasePage() {
		runCatching {
			startActivity(
				android.content.Intent(
					android.content.Intent.ACTION_VIEW,
					android.net.Uri.parse("https://github.com/xiaodouzi0721/CodeOnTheGo/releases/latest"),
				),
			)
		}
	}

	/** One line for the row: what the updater is doing right now. */
	private fun updateDetail(st: UpdateState): String = when (st) {
		UpdateState.None -> DshLang.t("点这里检查并安装更新", "Tap to check for and install an update")
		is UpdateState.Available -> DshLang.t("发现新版本 ${st.m.versionName}，点这里下载", "New version ${st.m.versionName} — tap to download")
		is UpdateState.Downloading -> {
			val pct = if (st.total > 0) st.done * 100 / st.total else 0
			"正在下载 ${st.m.versionName}… $pct%"
		}
		is UpdateState.Verifying -> DshLang.t("正在校验 ${st.m.versionName}…", "Verifying ${st.m.versionName}…")
		is UpdateState.Ready -> DshLang.t("${st.m.versionName} 已下载，点这里安装", "${st.m.versionName} downloaded — tap to install")
		is UpdateState.AwaitingUnknownSources -> DshLang.t("允许「安装未知应用」后会自动继续", "It continues once installing unknown apps is allowed")
		is UpdateState.Installing -> DshLang.t("正在安装…", "Installing…")
		is UpdateState.Failed -> DshLang.t("上次失败，点这里重试", "The last attempt failed — tap to retry")
	}

	private fun renderUpdateState(st: UpdateState, row: LinearLayout) {
		if (isFinishing) return
		rowDetail(row)?.text = updateDetail(st)
		when (st) {
			is UpdateState.Available -> if (!st.signerOk) {
				prompt(
					"available-${st.m.versionCode}",
					"发现新版本 ${st.m.versionName}",
					"这个发布包的签名和当前安装的不一致（自己编译的包会这样），不能覆盖安装，只能手动下载。",
					"打开发布页" to { openReleasePage() },
					"稍后" to null,
				)
			} else {
				prompt(
					"available-${st.m.versionCode}",
					"发现新版本 ${st.m.versionName}（versionCode ${st.m.versionCode}）",
					"更新日志：\n" + (st.m.notesFor("zh")?.takeIf { it.isNotBlank() } ?: "（这个版本没有提供更新说明）") +
						"\n\n下载会接着上次的进度继续；装包前会校验 SHA-256 和签名。",
					"下载" to { updater.startDownload() },
					"跳过此版本" to { updater.skip() },
					"稍后" to { updater.later() },
				)
			}
			is UpdateState.Ready -> prompt(
				"ready-${st.m.versionCode}",
				"${st.m.versionName} 已下载",
				"安装会替换当前应用，正在进行的对话会被结束。" +
					if (updater.agentBusy()) "\n\n（现在有一条任务正在跑，安装会中断它。）" else "",
				"安装" to { updater.install(this, updater.agentBusy()) },
				"稍后" to { updater.later() },
			)
			is UpdateState.Failed -> prompt(
				"failed-${System.currentTimeMillis() / 60_000}",
				"更新失败",
				when (val f = st.failure) {
					is UpdateFailure.Network -> f.detail
					is UpdateFailure.NoSpace -> "空间不足，需要 ${f.needed / (1024 * 1024)} MB"
					is UpdateFailure.Apk -> f.problem.toString()
					UpdateFailure.UnknownSourcesDenied -> "没有允许「安装未知应用」"
					is UpdateFailure.Install -> "安装失败：${f.message ?: f.status}"
				},
				"知道了" to null,
			)
			else -> Unit
		}
	}

	/**
	 * One updater dialog at a time. [key] keeps a state that keeps emitting (download progress) from
	 * reopening a dialog the user already dismissed.
	 */
	private fun prompt(key: String, title: String, message: String, vararg buttons: Pair<String, (() -> Unit)?>) {
		if (updatePromptKey == key) return
		updateDialog?.dismiss()
		updatePromptKey = key
		val dialog = DshDialogs.show(this, title, message, buttons = buttons.toList())
		dialog.setOnDismissListener {
			updateDialog = null
			if (updatePromptKey == key) updatePromptKey = null
		}
		updateDialog = dialog
	}

	/** 语言: what the app runs in now (the per-app language AppLanguage stores). */
	private fun languageLabel(): String {
		val tags = io.github.jackwener.dsh.core.platform.AppLanguage.supported(this)
		return when (io.github.jackwener.dsh.core.platform.LanguageSetup.current(this)) {
			"zh" -> "简体中文"
			"en" -> "English"
			else -> io.github.jackwener.dsh.core.platform.LanguageSetup.label(tags.firstOrNull() ?: "zh")
		}
	}

	/** 语言 picker: Android re-creates the screens with the new locale, so the whole app follows. */
	private fun pickLanguage() {
		val tags = io.github.jackwener.dsh.core.platform.AppLanguage.supported(this).filter { it == "zh" || it == "en" }
		if (tags.isEmpty()) return
		val current = io.github.jackwener.dsh.core.platform.LanguageSetup.current(this)
		val labels = tags.map { io.github.jackwener.dsh.core.platform.LanguageSetup.label(it) }.toTypedArray()
		androidx.appcompat.app.AlertDialog.Builder(this)
			.setTitle(DshLang.t("语言 / Language", "Language / 语言"))
			.setSingleChoiceItems(labels, tags.indexOfFirst { it == current }) { d, which ->
				d.dismiss()
				io.github.jackwener.dsh.core.platform.LanguageSetup.choose(this, tags[which])
			}
			.setNegativeButton(DshLang.t("取消", "Cancel"), null)
			.show()
	}

	private fun usageLabel(): String = DshLang.t("点开查看各日用量", "Tap to see usage by day")

	/** The engine state in words (it is an enum, and "Stopped" next to Chinese rows reads wrong). */
	private fun engineLabel(): String = when (engine.state.value.toString()) {
		"Ready" -> DshLang.t("运行中", "Running")
		"Stopped" -> DshLang.t("已停止（打开聊天会自动启动）", "Stopped (opening the chat starts it)")
		"Starting" -> DshLang.t("启动中…", "Starting…")
		else -> engine.state.value.toString()
	}

	private fun workspaceLabel(): String =
		runCatching { java.io.File(filesDir, "home").path }.getOrDefault("")

	/** Model picker: the engine catalog is empty on this build, so the two DeepSeek models are listed. */
	private fun showModelPicker() {
		val route = engine.currentRoute
		val provider = route?.provider ?: "deepseek-official"
		val models = listOf(
			"deepseek-flash" to "DeepSeek-V4.1-Flash（快）",
			"deepseek-v4-pro" to "DeepSeek-V4-Pro（强）",
		)
		val current = models.indexOfFirst { it.first == route?.model }
		DshDialogs.choose(this, getString(R.string.dsh_settings_model), models.map { it.second }, current) { index ->
			lifecycleScope.launch {
				runCatching { settings.setModel(provider, models[index].first) }
				build()
			}
		}
	}

	/** 账户余额: signed in → the engine's own wallet (no API key needed); otherwise the API-key endpoint. */
	private fun showBalance(row: LinearLayout) {
		val detail = rowDetail(row)
		detail?.text = "查询中…"
		lifecycleScope.launch {
			if (runCatching { account.state.value.signedIn }.getOrDefault(false)) {
				// account/details carries the wallet; refresh() asks the engine for it asynchronously.
				runCatching { account.refresh() }
				var wallets: io.github.jackwener.dsh.core.account.Balances? = null
				val deadline = System.currentTimeMillis() + 8_000
				while (System.currentTimeMillis() < deadline) {
					when (val b = account.state.value.balance) {
						is io.github.jackwener.dsh.core.account.Loaded.Ready -> {
							wallets = b.value
							break
						}
						io.github.jackwener.dsh.core.account.Loaded.Failed -> break
						null -> Unit
					}
					delay(300)
				}
				if (isFinishing) return@launch
				val lines = wallets?.let { formatWallets(it.wallets, it.bonus) }.orEmpty()
				if (lines.isEmpty()) {
					detail?.text = "账号余额读取失败"
					alert("已登录账号，但没读到余额（可能刚登录还没同步）。稍后再点一次，或在上面填一个 API Key。")
				} else {
					detail?.text = lines.joinToString(" · ")
					alert(lines.joinToString("\n"))
				}
				return@launch
			}
			// Not signed in: the API key answers the same question.
			val result = balance.fetch()
			if (isFinishing) return@launch
			result.fold(
				onSuccess = { bal ->
					when {
						bal == null -> {
							detail?.text = "未登录 / 未填 Key"
							alert("还没有登录账号，也没有填 API Key。两种方式任选其一：在上面填 Key，或去「DeepSeek 账号」登录。")
						}
						bal.buckets.isEmpty() -> {
							detail?.text = "没有余额信息"
							alert("DeepSeek 没有返回余额信息。")
						}
						else -> {
							val lines = bal.buckets.map { b ->
								val extra = listOfNotNull(
									b.granted?.takeIf { it != "0.00" && it != "0" }?.let { "赠金 $it" },
									b.toppedUp?.takeIf { it != "0.00" && it != "0" }?.let { "充值 $it" },
								)
								"${b.currency} ${b.total}" + if (extra.isEmpty()) "" else "（${extra.joinToString(" · ")}）"
							}
							detail?.text = lines.joinToString(" · ")
							alert(lines.joinToString("\n") + if (bal.available) "" else "\n\n（余额不足，可能无法继续对话）")
						}
					}
				},
				onFailure = { e ->
					val why = e.message ?: e.javaClass.simpleName
					detail?.text = "查询失败：$why"
					alert("查不到余额：$why")
				},
			)
		}
	}

	/** Account wallets, formatted the way the DeepSeek platform shows them (bonus listed separately). */
	private fun formatWallets(
		wallets: List<io.github.jackwener.dsh.core.account.Wallet>,
		bonus: List<io.github.jackwener.dsh.core.account.Wallet>,
	): List<String> = wallets.map { w ->
		val extra = bonus.filter { it.currency == w.currency }
			.map { "赠金 " + io.github.jackwener.dsh.core.account.formatBalance(it.balance, it.symbol) }
		"${formatBalanceOf(w)}" + if (extra.isEmpty()) "" else "（" + extra.joinToString(" · ") + "）"
	}

	private fun formatBalanceOf(w: io.github.jackwener.dsh.core.account.Wallet): String =
		"${w.currency} " + io.github.jackwener.dsh.core.account.formatBalance(w.balance, w.symbol)

	private fun alert(message: String) {
		if (isFinishing) return
		DshDialogs.show(this, "账户余额", message)
	}



	/** Per-day token usage from the local table (the key rows are the engine's own meter). */
	private fun showUsage() {
		// Open the sheet first and fill it in: the row used to look dead while Room/engine data was read.
		val rows = LinearLayout(this).apply {
			orientation = LinearLayout.VERTICAL
			setPadding(20, 6, 20, 6)
		}
		val loading = detailLine(DshLang.t("读取中…", "Reading…"))
		rows.addView(loading)
		val scroll = android.widget.ScrollView(this).apply { addView(rows) }
		DshDialogs.show(this, getString(R.string.dsh_settings_usage), content = scroll)
		lifecycleScope.launch {
			val data = withContext(Dispatchers.IO) {
				runCatching {
					kotlinx.coroutines.withTimeoutOrNull(4_000) {
						val days = usage.observe().first()
						val total = runCatching { usage.observeTotal().first() }.getOrNull()
						days to total
					}
				}.getOrNull()
			}
			if (isFinishing) return@launch
			rows.removeAllViews()
			if (data == null) {
				rows.addView(detailLine("读不到用量记录（数据库没准备好，或这次超时了），稍后再点一次"))
				return@launch
			}
			val (days, total) = data
			total?.let {
				rows.addView(detailLine("合计　输入 ${fmtTokens(it.inputTokens)} · 输出 ${fmtTokens(it.outputTokens)} · 缓存 ${fmtTokens(it.cachedTokens)}", bold = true))
			}
			if (days.isEmpty()) {
				rows.addView(detailLine("还没有用量记录：聊一次天之后就会有"))
			} else {
				days.forEach { d ->
					rows.addView(detailLine("${d.day}　输入 ${fmtTokens(d.inputTokens)} · 输出 ${fmtTokens(d.outputTokens)} · 缓存 ${fmtTokens(d.cachedTokens)}"))
				}
			}
		}
	}

	/** A line of the usage list: the label part is grey, the numbers stay readable. */
	private fun detailLine(text: String, bold: Boolean = false): TextView = TextView(this).apply {
		this.text = text
		textSize = 12.5f
		setTextColor(if (bold) 0xFF0B1F3A.toInt() else 0xFF4B5563.toInt())
		if (bold) setTypeface(typeface, android.graphics.Typeface.BOLD)
		setPadding(0, 6, 0, 6)
	}

	private fun fmtTokens(v: Long): String = when {
		v >= 1_000_000 -> String.format(java.util.Locale.US, "%.1fM", v / 1_000_000.0)
		v >= 1_000 -> String.format(java.util.Locale.US, "%.1fk", v / 1_000.0)
		else -> v.toString()
	}

	private fun toggleWebSearch() {
		lifecycleScope.launch {
			val st = settings.current()
			runCatching { settings.setWebSearch(!st.webSearch) }
			build()
		}
	}

	private fun mask(key: String): String =
		if (key.length <= 8) "••••" else key.take(4) + "••••" + key.takeLast(4)

	private fun editKey() {
		// Read the stored key off the main thread, then open the editor with what is there.
		lifecycleScope.launch {
			val current = withContext(Dispatchers.IO) { runCatching { secrets.read() }.getOrNull() }
			if (isFinishing) return@launch
			val field = EditText(this@DshSettingsActivity).apply {
				hint = getString(R.string.dsh_chat_key_hint)
				setText(current.orEmpty())
				setSingleLine()
				// Hidden by default: the dialog is often open with someone else looking at the screen.
				inputType = android.text.InputType.TYPE_CLASS_TEXT or android.text.InputType.TYPE_TEXT_VARIATION_PASSWORD
				textSize = 14f
			}
			val show = android.widget.CheckBox(this@DshSettingsActivity).apply {
				text = "显示 Key"
				textSize = 12.5f
				setTextColor(0xFF6B7280.toInt())
				setPadding(0, 8, 0, 0)
				setOnCheckedChangeListener { _, checked ->
					field.inputType = if (checked) {
						android.text.InputType.TYPE_CLASS_TEXT or android.text.InputType.TYPE_TEXT_VARIATION_VISIBLE_PASSWORD
					} else {
						android.text.InputType.TYPE_CLASS_TEXT or android.text.InputType.TYPE_TEXT_VARIATION_PASSWORD
					}
					field.setSelection(field.text?.length ?: 0)
				}
			}
			val box = LinearLayout(this@DshSettingsActivity).apply {
				orientation = LinearLayout.VERTICAL
				setPadding(24, 8, 24, 0)
				addView(field)
				addView(show)
			}
			DshDialogs.show(
				this@DshSettingsActivity,
				getString(R.string.dsh_chat_key_title),
				message = "留空保存即清除。Key 只保存在本机（加密），不会上传。",
				content = box,
				buttons = listOf(
					getString(R.string.dsh_chat_key_save) to {
						val key = field.text?.toString()?.trim().orEmpty()
						lifecycleScope.launch {
							withContext(Dispatchers.IO) {
								runCatching { if (key.isEmpty()) secrets.clear() else secrets.write(key) }
							}
							runCatching { engine.stop() }
							runCatching { engine.keepAlive() }
							build()
						}
					},
					"获取 Key" to {
						runCatching {
							startActivity(
								android.content.Intent(
									android.content.Intent.ACTION_VIEW,
									android.net.Uri.parse("https://platform.deepseek.com/api_keys"),
								),
							)
						}
					},
					getString(R.string.dsh_chat_key_cancel) to null,
				),
			)
		}
	}
}
