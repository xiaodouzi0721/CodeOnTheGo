/*
 *  This file is part of AndroidIDE.
 *
 *  AndroidIDE is free software: you can redistribute it and/or modify
 *  it under the terms of the GNU General Public License as published by
 *  the Free Software Foundation, either version 3 of the License, or
 *  (at your option) any later version.
 *
 *  AndroidIDE is distributed in the hope that it will be useful,
 *  but WITHOUT ANY WARRANTY; without even the implied warranty of
 *  MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.  See the
 *  GNU General Public License for more details.
 *
 *  You should have received a copy of the GNU General Public License
 *   along with AndroidIDE.  If not, see <https://www.gnu.org/licenses/>.
 */

package com.itsaky.androidide.activities

import android.app.Activity
import android.content.Intent
import android.os.Build
import android.os.Bundle
import android.os.SystemClock
import android.widget.LinearLayout
import android.widget.TextView
import com.itsaky.androidide.R
import com.itsaky.androidide.app.configuration.CpuArch
import com.itsaky.androidide.app.configuration.IDEBuildConfigProvider
import com.itsaky.androidide.ui.showLowStorageDialog
import com.itsaky.androidide.utils.FeatureFlags
import com.itsaky.androidide.utils.hasEnoughStorageAvailable
import dagger.hilt.EntryPoint
import dagger.hilt.InstallIn
import dagger.hilt.android.EntryPointAccessors
import dagger.hilt.components.SingletonComponent
import io.github.jackwener.dsh.core.account.AccountRepository
import io.github.jackwener.dsh.core.engine.EngineManager
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import kotlin.system.exitProcess

/**
 * Cold start. The work here is real: the Application has already initialised (that is where the
 * loaders run), and the engine starts on its own; this screen shows the checks that decide whether
 * the IDE and the assistant are usable, then opens the main screen.
 *
 * The screen never invents progress: each row is a fact read on this device (toolchain files,
 * storage permission, the engine's own state) or a step that has already happened.
 */
class SplashActivity : Activity() {

	@EntryPoint
	@InstallIn(SingletonComponent::class)
	interface SplashEntryPoint {
		fun engine(): EngineManager
		fun account(): AccountRepository
		fun secrets(): io.github.jackwener.dsh.core.data.SecretStore
	}
 
	private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
	private var stepViews = mutableMapOf<String, TextView>()
	private var steps: LinearLayout? = null
	private var finished = false

	override fun onCreate(savedInstanceState: Bundle?) {
		super.onCreate(savedInstanceState)
		io.github.jackwener.dsh.core.platform.DshLang.install(this)
		// 首次进入: 选中文还是英文, once per install; every screen (and the update log) follows it.
		if (io.github.jackwener.dsh.core.platform.LanguageSetup.needed(this)) {
			io.github.jackwener.dsh.core.platform.LanguageSetup.show(this) { recreate() }
			return
		}
		// 更新装好后不要自己弹出来: some ROMs re-open an app right after it updates itself. The engine
		// still starts (the Application did that), only this window is kept out of the user's way.
		if (io.github.jackwener.dsh.core.update.UpdateRestart.suppressThisLaunch(this)) {
			finished = true
			runCatching { io.github.jackwener.dsh.core.update.UpdateRestart.notifyReady(this) }
			finishAffinity()
			moveTaskToBack(true)
			return
		}
		// A warm start is not a cold start: the launcher restarts this trampoline whenever the user taps
		// the icon (the system resets the task to the launcher activity), and replaying the loading screen
		// there threw the user back to the menu in the middle of a chat. If the main screen is still in
		// this process, get out of the way instantly -- finishing this activity returns the task, with the
		// screen it had, to the front.
		if (MainActivity.alive) {
			finished = true
			finish()
			@Suppress("DEPRECATION")
			overridePendingTransition(0, 0)
			return
		}

		if (!hasEnoughStorageAvailable()) {
			showLowStorageDialog()
			return
		}
		val isX86 = Build.SUPPORTED_ABIS.firstOrNull() in listOf(CpuArch.X86_64.abi, CpuArch.X86.abi)
		if (isX86 && (!IDEBuildConfigProvider.getInstance().supportsCpuAbi() || !FeatureFlags.isEmulatorUseEnabled)) {
			finishAffinity()
			exitProcess(0)
		}

		setContentView(R.layout.activity_splash)
		steps = findViewById(R.id.splash_steps)
		// "应用初始化" is not a guess: the Application's loaders ran before this activity existed, and on
		// any later (warm) start the process is already initialised.
		addStep("init", "应用初始化", "完成")
		addStep("storage", "存储访问", "检查中…")
		addStep("toolchain", "开发工具链", "检查中…")
		addStep("gradle", "Gradle 离线包", "检查中…")
		addStep("engine", "AI 引擎", "等待启动…")
		addStep("account", "账号", "检查中…")
		addStep("network", "网络与更新", "检查中…")
		addStep("integrity", "APP 完整性", "检查中…")
		addStep("notify", "通知权限", "检查中…")
		addStep("space", "存储空间", "检查中…")

		val started = SystemClock.elapsedRealtime()
		val entry = runCatching {
			EntryPointAccessors.fromApplication(applicationContext, SplashEntryPoint::class.java)
		}.getOrNull()

		scope.launch {
			// Real checks only: each row reports what was actually found, and the same values are what
			// the IDE and the engine will see a second later. Any row that ends with "!" makes the
			// splash stay 3 s longer, so a problem is actually readable instead of flashing by.
			runCatching { checkStorage() }
			runCatching { checkToolchain() }
			runCatching { checkGradle() }
			runCatching { checkIntegrity() }
			runCatching { checkNotifications() }
			runCatching { checkSpace() }
			runCatching { checkAccount(entry?.account(), entry?.secrets()) }
			runCatching { checkNetwork() }
			runCatching { awaitEngine(entry?.engine()) }
			if (finished) return@launch
			// The hold starts AFTER every check has finished: the user asked for "两秒停留" meaning two
			// seconds with the finished result on screen, not two seconds added to the checking phase.
			// (With the old `elapsed < hold` form a slow check swallowed the hold entirely.)
			delay(if (failedSteps.isNotEmpty()) POST_HOLD_FAILED_MS else POST_HOLD_MS)
			if (finished) return@launch
			// 重要的项没过 → do not walk the user into a broken IDE: show a button and wait for them.
			val critical = failedSteps.filter { it in CRITICAL_STEPS }
			if (critical.isNotEmpty()) {
				showEnterManually(critical)
				return@launch
			}
			openMain()
		}
	}

	override fun onDestroy() {
		finished = true
		scope.cancel()
		super.onDestroy()
	}

	/**
	 * A critical row failed: keep the user on this screen with the checks visible and one clear action,
	 * instead of dropping them into an IDE that will not build.
	 */
	private fun showEnterManually(critical: List<String>) {
		val labels = mapOf(
			"integrity" to "APP 完整性", "storage" to "存储访问", "toolchain" to "开发工具链",
			"engine" to "AI 引擎", "account" to "账号",
		)
		val names = critical.joinToString("、") { labels[it] ?: it }
		val density = resources.displayMetrics.density
		fun dp(v: Int) = (v * density).toInt()
		val box = LinearLayout(this).apply {
			orientation = LinearLayout.VERTICAL
			gravity = android.view.Gravity.CENTER
			setPadding(dp(28), dp(18), dp(28), dp(26))
		}
		box.addView(TextView(this).apply {
			text = "$names 没通过，先别急着进"
			textSize = 13.5f
			setTextColor(0xFFD9822B.toInt())
			gravity = android.view.Gravity.CENTER
		})
		box.addView(TextView(this).apply {
			text = "进入 App 后可以到 设置 → 构建环境 / 关于 里处理；也可以现在退出修复。"
			textSize = 12f
			setTextColor(0xFF8A9099.toInt())
			gravity = android.view.Gravity.CENTER
			setPadding(0, dp(6), 0, dp(14))
		})
		box.addView(TextView(this).apply {
			text = "仍然进入 App"
			textSize = 14f
			gravity = android.view.Gravity.CENTER
			setTextColor(0xFFFFFFFF.toInt())
			setPadding(dp(26), dp(12), dp(26), dp(12))
			background = android.graphics.drawable.GradientDrawable().apply {
				cornerRadius = 40f * density
				setColor(0xFF4D6BFE.toInt())
			}
			setOnClickListener { if (!finished) openMain() }
		})
		box.addView(TextView(this).apply {
			text = "退出"
			textSize = 13f
			gravity = android.view.Gravity.CENTER
			setTextColor(0xFF8A9099.toInt())
			setPadding(dp(26), dp(10), dp(26), dp(4))
			setOnClickListener { finish() }
		})
		val root = window.decorView as? android.view.ViewGroup
		root?.addView(box, android.view.ViewGroup.LayoutParams(
			android.view.ViewGroup.LayoutParams.MATCH_PARENT,
			android.view.ViewGroup.LayoutParams.WRAP_CONTENT,
		))
	}

	private fun addStep(id: String, label: String, state: String) {
		val row = LinearLayout(this).apply {
			orientation = LinearLayout.HORIZONTAL
			setPadding(0, 7, 0, 7)
		}
		val mark = TextView(this).apply {
			text = "○"
			textSize = 11f
			setTextColor(0xFFB6BCC6.toInt())
			setPadding(0, 0, 10, 0)
		}
		val name = TextView(this).apply {
			text = label
			textSize = 13f
			setTextColor(0xFF3B4250.toInt())
		}
		val value = TextView(this).apply {
			text = state
			textSize = 12f
			setTextColor(0xFF8A9099.toInt())
			gravity = android.view.Gravity.END
			setPadding(10, 0, 0, 0)
			layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
		}
		row.addView(mark)
		row.addView(name)
		row.addView(value)
		steps?.addView(row)
		stepViews[id] = value
		// the mark before the label follows the state text
	}

	private val failedSteps = mutableListOf<String>()
	private fun state(id: String, text: String, ok: Boolean? = null) {
		if (finished) return
		if (ok == false) failedSteps.add(id)
		stepViews[id]?.text = text
		val row = stepViews[id]?.parent as? LinearLayout
		(row?.getChildAt(0) as? TextView)?.let { mark ->
			mark.text = when (ok) {
				true -> "✓"
				false -> "!"
				null -> "○"
			}
			mark.setTextColor(
				when (ok) {
					true -> 0xFF22A06B.toInt()
					false -> 0xFFD9822B.toInt()
					null -> 0xFFB6BCC6.toInt()
				},
			)
		}
	}

	/** Shared storage is where the projects live; without it the IDE opens but cannot see a project. */
	private suspend fun checkStorage() = withContext(Dispatchers.IO) {
		val ok = android.os.Environment.isExternalStorageManager()
		val usable = ok || android.os.Environment.getExternalStorageDirectory().canRead()
		state("storage", if (usable) "可用" else "需要「所有文件访问」", usable)
	}

	/** The bundled JDK/SDK/binaries: a missing toolchain is the difference between building and not. */
	private suspend fun checkToolchain() = withContext(Dispatchers.IO) {
		val root = File(filesDir, "usr")
		val jdk = File(root, "lib/jvm/java-21-openjdk/bin/java").exists()
		val bins = File(root, "bin").list()?.size ?: 0
		val sdk = File(filesDir, "home/android-sdk").exists()
		val ready = jdk && bins > 100
		state(
			"toolchain",
			if (ready) "就绪" + (if (sdk) "" else "（Java 可用）") else "未安装（打开「偏好设置 → 工具链」）",
			ready,
		)
	}

	/**
	 * Gradle/toolchain: the same inspection 设置 → 构建环境 offers to repair, so the splash and that
	 * button never disagree. A half-downloaded wrapper zip is what makes the IDE say
	 * "Tooling API 服务器不可用" when a project opens.
	 */
	private suspend fun checkGradle() = withContext(Dispatchers.IO) {
		val report = runCatching { io.github.jackwener.dsh.core.ide.ToolchainDoctor.inspect(this@SplashActivity) }.getOrNull()
		if (report == null) {
			state("gradle", "检查失败", false)
			return@withContext
		}
		val text = when {
			report.ok -> "就绪（${report.gradleReady ?: "Gradle"}）"
			else -> report.problems.first().message + "（在 设置 → 构建环境 修复）"
		}
		state("gradle", text, report.ok)
	}

	/** Whether github is reachable: the update manifest and the engine bundle both come from there. */
	private suspend fun checkNetwork() = withContext(Dispatchers.IO) {
		val ok = runCatching {
			val url = java.net.URL("https://github.com/xiaodouzi0721/CodeOnTheGo/releases/latest/download/update.json")
			val c = url.openConnection() as java.net.HttpURLConnection
			c.connectTimeout = 6_000
			c.readTimeout = 6_000
			c.instanceFollowRedirects = true
			val code = c.responseCode
			c.disconnect()
			code in 200..399
		}.getOrDefault(false)
		state("network", if (ok) "可用（可检查更新）" else "连不上 github（更新可能失败）", ok)
	}


	/**
	 * APP 完整性: the parts that must be in this APK for the app to work at all. A stale install, a
	 * half-copied package or a stripped build shows up here instead of as a crash later.
	 */
	private suspend fun checkIntegrity() = withContext(Dispatchers.IO) {
		val apk = File(applicationInfo.sourceDir)
		val problems = mutableListOf<String>()
		if (!apk.isFile) problems += "安装包文件不见了"
		if (apk.length() < 20L * 1024 * 1024) problems += "安装包异常小（${apk.length() / 1024 / 1024} MB）"
		val assets = runCatching { assets.list("")?.toList().orEmpty() }.getOrDefault(emptyList())
		if (assets.isEmpty()) problems += "assets 读不出来"
		val engineClass = runCatching {
			Class.forName("io.github.jackwener.dsh.core.engine.EngineManager")
		}.isSuccess
		if (!engineClass) problems += "核心类缺失（安装不完整）"
		val sigOk = runCatching {
			val pm = packageManager
			val info = pm.getPackageInfo(packageName, android.content.pm.PackageManager.GET_SIGNATURES)
			info.signatures?.firstOrNull() != null
		}.getOrDefault(false)
		if (!sigOk) problems += "读不到签名"
		state(
			"integrity",
			if (problems.isEmpty()) "完整（${apk.length() / 1024 / 1024} MB）" else problems.joinToString("；"),
			problems.isEmpty(),
		)
	}

	/** 通知权限: without it the "AI 有问题问你" and update notifications never show. */
	private suspend fun checkNotifications() {
		val enabled = runCatching {
			androidx.core.app.NotificationManagerCompat.from(this).areNotificationsEnabled()
		}.getOrDefault(false)
		state("notify", if (enabled) "已允许" else "被关闭（收不到提醒）", enabled)
	}

	/** 存储空间: a build or an engine unpack needs room; below this it will fail half-way. */
	private suspend fun checkSpace() = withContext(Dispatchers.IO) {
		val free = runCatching { filesDir.usableSpace }.getOrDefault(0L)
		val gb = free / 1024.0 / 1024 / 1024
		val ok = free > 1_500L * 1024 * 1024
		state("space", if (ok) String.format(java.util.Locale.US, "可用 %.1f GB", gb) else String.format(java.util.Locale.US, "只剩 %.1f GB（构建会失败）", gb), ok)
	}
	private suspend fun checkAccount(account: AccountRepository?, secrets: io.github.jackwener.dsh.core.data.SecretStore?) =
		withContext(Dispatchers.IO) {
			val signedIn = runCatching { account?.state?.value?.signedIn == true }.getOrDefault(false)
			val hasKey = runCatching { secrets?.read() != null }.getOrDefault(false)
			state("account", if (signedIn) "已登录" else if (hasKey) "用 API Key" else "未登录", signedIn || hasKey)
		}

	/**
	 * The engine is the only genuinely slow part of a cold start: it unpacks/validates its bundle and
	 * boots Node in its own process. Its state flow is the truth, so the row follows it.
	 */
	private suspend fun awaitEngine(engine: EngineManager?) {
		if (engine == null) {
			state("engine", "不可用", false)
			return
		}
		val deadline = SystemClock.elapsedRealtime() + ENGINE_WAIT_MS
		while (SystemClock.elapsedRealtime() < deadline) {
			val s = runCatching { engine.state.value.toString() }.getOrDefault("")
			when (s) {
				"Ready" -> {
					state("engine", "就绪", true)
					return
				}
				"Starting" -> state("engine", "启动中…", null)
				"Stopped" -> state("engine", "已停止（进入后自动启动）", false)
				else -> state("engine", s, null)
			}
			delay(250)
		}
		state("engine", "启动较慢，继续进入", false)
	}

	private fun openMain() {
		finished = true
		startActivity(Intent(this, MainActivity::class.java))
		finish()
	}

	private companion object {
		/** After the last check finishes, stay this long so every row can be seen green. */
		const val POST_HOLD_MS = 2_000L
		const val POST_HOLD_FAILED_MS = 3_000L
		/** The engine usually reports Ready in 1–3 s on a cold start; beyond this we just go on. */
		const val ENGINE_WAIT_MS = 6_000L
		/** A failure here means the app cannot do its job: no auto-enter, ask the user instead. */
		val CRITICAL_STEPS = setOf("integrity", "storage", "toolchain", "engine", "account")
	}
}
