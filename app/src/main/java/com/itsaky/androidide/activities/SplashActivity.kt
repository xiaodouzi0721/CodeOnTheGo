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

		val started = SystemClock.elapsedRealtime()
		val entry = runCatching {
			EntryPointAccessors.fromApplication(applicationContext, SplashEntryPoint::class.java)
		}.getOrNull()

		scope.launch {
			// Real checks only: each row reports what was actually found, and the same values are what
			// the IDE and the engine will see a second later.
			runCatching { checkStorage() }
			runCatching { checkToolchain() }
			runCatching { checkGradle() }
			runCatching { checkAccount(entry?.account(), entry?.secrets()) }
			runCatching { checkNetwork() }
			runCatching { awaitEngine(entry?.engine()) }
			// Give the rows a moment to be readable, but never hold the user on a splash screen: the
			// main screen finishes its own setup anyway.
			val elapsed = SystemClock.elapsedRealtime() - started
			if (elapsed < MIN_VISIBLE_MS) delay(MIN_VISIBLE_MS - elapsed)
			if (!finished) openMain()
		}
	}

	override fun onDestroy() {
		finished = true
		scope.cancel()
		super.onDestroy()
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

	private fun state(id: String, text: String, ok: Boolean? = null) {
		if (finished) return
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
	 * The Gradle distribution the IDE's tooling server needs. The wrapper unpacks it into
	 * files/home/.gradle/wrapper/dists; a `.part` there means an earlier download never finished,
	 * which is exactly what makes "Tooling API 服务器不可用" appear when a project opens.
	 */
	private suspend fun checkGradle() = withContext(Dispatchers.IO) {
		val dists = File(filesDir, "home/.gradle/wrapper/dists")
		val dirs = dists.listFiles()?.filter { it.isDirectory }.orEmpty()
		var installed: String? = null
		var broken: String? = null
		for (dist in dirs) {
			val hash = dist.listFiles()?.firstOrNull { it.isDirectory } ?: continue
			val files = hash.list()
			val hasPart = files?.any { it.endsWith(".part") || it.endsWith(".lck") } == true
			val hasDist = files?.any { it.endsWith(".zip") } == true
			val unpacked = hash.listFiles()?.any { it.isDirectory && File(it, "bin/gradle").exists() } == true
			if (unpacked) installed = dist.name else if (hasPart && !hasDist) broken = dist.name
		}
		val text = when {
			installed != null -> "就绪（$installed）"
			broken != null -> "未下载完（$broken）→ 首次构建会卡住"
			else -> "未安装（首次构建需要联网下载）"
		}
		state("gradle", text, installed != null)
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
		/** Long enough to read the rows, short enough not to annoy: the main screen does its own setup. */
		const val MIN_VISIBLE_MS = 1_800L
		/** The engine usually reports Ready in 1–3 s on a cold start; beyond this we just go on. */
		const val ENGINE_WAIT_MS = 6_000L
	}
}
