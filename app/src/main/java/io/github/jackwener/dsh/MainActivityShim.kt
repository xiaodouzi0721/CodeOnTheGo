package io.github.jackwener.dsh

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Intent
import android.os.Bundle
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.lifecycle.lifecycleScope
import dagger.hilt.EntryPoint
import dagger.hilt.InstallIn
import dagger.hilt.android.EntryPointAccessors
import dagger.hilt.components.SingletonComponent
import io.github.jackwener.dsh.core.account.AccountRepository
import io.github.jackwener.dsh.core.data.SettingsRepository
import io.github.jackwener.dsh.core.extensions.McpCandidate
import io.github.jackwener.dsh.core.extensions.McpConfig
import io.github.jackwener.dsh.core.extensions.McpServer
import io.github.jackwener.dsh.ui.DshAccountActivity
import io.github.jackwener.dsh.ui.DshExtensionsActivity
import kotlinx.coroutines.flow.firstOrNull
import kotlinx.coroutines.launch

/**
 * The entry point DSH's own links and the share sheet point at in the merged app:
 *
 * - `dsh-android://account/…` is the page the browser lands on when the DeepSeek sign-in finishes; the
 *   account state is re-read and the account screen opens (before this the link was dropped and the
 *   sign-in looked like it never completed).
 * - 分享到「DeepSeek Harness」: an `mcpServers` JSON is added as extensions right away, any other spec
 *   (link, package name) is copied for the paste flow. The manifest alias promised this all along and
 *   used to open the main screen and do nothing.
 * - Anything else (notifications, plain launches) forwards to the merged app's main screen.
 */
class MainActivity : ComponentActivity() {

	@EntryPoint
	@InstallIn(SingletonComponent::class)
	interface ShimEntryPoint {
		fun accounts(): AccountRepository
		fun settings(): SettingsRepository
	}

	private val entryPoint: ShimEntryPoint by lazy {
		EntryPointAccessors.fromApplication(applicationContext, ShimEntryPoint::class.java)
	}

	override fun onCreate(savedInstanceState: Bundle?) {
		super.onCreate(savedInstanceState)
		if (!handle(intent)) openMainScreen()
	}

	override fun onNewIntent(intent: Intent) {
		super.onNewIntent(intent)
		setIntent(intent)
		if (!handle(intent)) openMainScreen()
	}

	/** @return true when this activity took the intent over (it closes itself when done). */
	private fun handle(intent: Intent?): Boolean {
		val uri = intent?.data
		if (uri != null && uri.scheme == "dsh-android") {
			runCatching { entryPoint.accounts().onSignInReturned() }
			startActivity(Intent(this, DshAccountActivity::class.java))
			finish()
			return true
		}
		if (intent?.action == Intent.ACTION_SEND) {
			val shared = intent.getStringExtra(Intent.EXTRA_TEXT)?.trim().orEmpty()
			if (shared.isNotEmpty()) {
				acceptShared(shared)
				return true
			}
		}
		return false
	}

	private fun openMainScreen() {
		runCatching {
			startActivity(Intent().setClassName(packageName, "com.itsaky.androidide.activities.MainActivity"))
		}
		finish()
	}

	/** 分享 → 安装为扩展: MCP JSON is added directly, everything else goes through the paste box. */
	private fun acceptShared(shared: String) {
		val candidates = if (shared.startsWith("{")) {
			runCatching { McpConfig.parse(shared) }.getOrNull().orEmpty()
		} else {
			emptyList()
		}
		if (candidates.isEmpty()) {
			copyToClipboard(shared)
			toast("已复制分享内容，点「新建」粘贴即可安装")
			startActivity(Intent(this, DshExtensionsActivity::class.java))
			finish()
			return
		}
		lifecycleScope.launch {
			val taken = entryPoint.settings().settings.firstOrNull()?.mcpServers.orEmpty().map { it.id }.toMutableList()
			var added = 0
			var skipped = 0
			candidates.forEach { c ->
				val id = McpServer.newId(c.name, taken)
				val server = when (c) {
					is McpCandidate.Remote -> McpServer(id = id, name = c.name, kind = McpServer.KIND_REMOTE, url = c.url)
					is McpCandidate.Npm -> McpServer(
						id = id, name = c.name, kind = McpServer.KIND_NPM,
						`package` = c.pkg, args = c.args, env = c.env,
					)
					is McpCandidate.Unsupported -> null
				}
				if (server == null) {
					skipped++
				} else if (runCatching { entryPoint.settings().saveMcpServer(server) }.isSuccess) {
					taken += id
					added++
				} else {
					skipped++
				}
			}
			toast(
				when {
					added > 0 && skipped > 0 -> "已添加 $added 个扩展（$skipped 个需要电脑运行时，跳过）"
					added > 0 -> "已添加 $added 个扩展"
					else -> "这段配置需要电脑运行时，在本机装不了"
				},
			)
			startActivity(Intent(this@MainActivity, DshExtensionsActivity::class.java))
			finish()
		}
	}

	private fun copyToClipboard(text: String) {
		runCatching {
			getSystemService(ClipboardManager::class.java)?.setPrimaryClip(ClipData.newPlainText("DSH 扩展", text))
		}
	}

	private fun toast(message: String) {
		runCatching { Toast.makeText(this, message, Toast.LENGTH_LONG).show() }
	}

	companion object {
		const val EXTRA_SESSION = "dsh.session"
		const val EXTRA_SECTION = "dsh.section"
		const val EXTRA_OPEN_RUNNING = "dsh.open_running"
	}
}
