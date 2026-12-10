package io.github.jackwener.dsh.core.capability.tools

import android.content.Context
import dagger.hilt.android.qualifiers.ApplicationContext
import io.github.jackwener.dsh.core.capability.CallContext
import io.github.jackwener.dsh.core.capability.Tool
import io.github.jackwener.dsh.core.capability.ToolResult
import io.github.jackwener.dsh.core.capability.ToolSet
import io.github.jackwener.dsh.core.capability.bool
import io.github.jackwener.dsh.core.capability.int
import io.github.jackwener.dsh.core.capability.reqStr
import io.github.jackwener.dsh.core.capability.str
import io.github.jackwener.dsh.core.model.Risk
import io.github.jackwener.dsh.core.model.ToolGroup
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.json.JsonObject
import java.io.File
import javax.inject.Inject
import javax.inject.Singleton

/**
 * The IDE side of the merge: the assistant reads and edits the Android projects of this app's IDE
 * (DSH Studio) in its projects folder, so "ask the AI to change that file" works on the real
 * project instead of the shared-download folder. Paths are relative to the projects folder and
 * cannot escape it.
 *
 * The folder is still `/sdcard/CodeOnTheGoProjects`: that path is where the IDE (and the projects
 * users already have) live, so it is kept as a location, not as the product's name.
 */
@Singleton
class IdeTools @Inject constructor(@ApplicationContext private val context: Context) : ToolSet {

	/** The IDE's projects folder on shared storage (kept from upstream so existing projects stay put). */
	private val root: File
		get() = File(android.os.Environment.getExternalStorageDirectory(), "CodeOnTheGoProjects")

	/** How the folder is named to the model: product name first, path second. */
	private val folderLabel: String get() = "DSH Studio projects"

	/**
	 * All-files access, the same requirement FileTools has for shared storage. This app still runs with
	 * targetSdk 28, where the legacy READ_EXTERNAL_STORAGE grant also covers shared storage, so it is
	 * accepted there as well — but only when legacy storage is really in force (targetSdk < 29), otherwise
	 * an unreadable folder would look "empty" instead of reporting a missing permission.
	 */
	private fun hasAllFilesAccess(): Boolean =
		android.os.Environment.isExternalStorageManager() ||
			(context.applicationInfo.targetSdkVersion < 29 &&
				context.checkSelfPermission(android.Manifest.permission.READ_EXTERNAL_STORAGE) ==
				android.content.pm.PackageManager.PERMISSION_GRANTED)

	/** One message for every tool: the same text the projects list has always shown. */
	private fun permissionMissing(): ToolResult = ToolResult.error(
		"permission_missing",
		"All files access is not granted, so the DSH Studio projects folder is invisible. Ask the user to enable " +
			"it in Settings → Apps → DSH Studio → Special app access → All files access.",
	)

	/** Resolves [path] inside [root]; throws when it would leave it. */
	private fun resolve(path: String): File {
		val f = (if (path.startsWith("/")) File(path) else File(root, path)).canonicalFile
		val base = root.canonicalFile
		if (f != base && !f.path.startsWith(base.path + File.separator))
			throw IllegalArgumentException("Path is outside the projects folder: $path")
		return f
	}

	/** A one-line header naming the folder, printed before every listing so the model knows where it is. */
	private fun header(count: Int? = null): String =
		"$folderLabel (${root.path})" + if (count != null) " — $count project(s)" else ""

	override val tools = listOf(
		// ---- 终端：让助手的命令跑在 IDE 那套工具链环境里 ------------------------------------------------
		// The engine's own `bash` tool is a bare /system/bin/sh. This one starts the same kind of shell the
		// IDE terminal does, with the bundled JDK, Android SDK and the usr/ prefix on PATH, so "build it"
		// works without the user copying commands into the terminal by hand.
		object : Tool(
			"ide_terminal", ToolGroup.Ide, Risk.write, false,
			"Run a shell command with the IDE toolchain environment (bundled OpenJDK 21, Android SDK " +
				"platform/build-tools, the usr/ prefix on PATH, HOME = the app's home) in a project folder, and " +
				"return its output and exit code. Use this — not `bash` — for anything that needs java, javac or " +
				"a project's ./gradlew; `bash` is a bare /system/bin/sh without that environment. Runs without " +
				"the IDE being open. Default timeout 120 s; a Gradle build needs a longer timeout and usually " +
				"`./gradlew :app:assembleDebug --offline`.",
			{
				string("command", "Shell command to run", required = true)
				string("project", "Project folder (default: the project named by the command's path)", required = false)
				string("workdir", "Working directory, absolute or relative to the projects folder", required = false)
				int("timeoutSeconds", "Kill the command after this many seconds (default 120, max 600)", required = false)
			},
		) {
			override suspend fun invoke(args: JsonObject, call: CallContext): ToolResult = withContext(Dispatchers.IO) {
				val command = args.str("command")?.trim().orEmpty()
				if (command.isEmpty()) return@withContext ToolResult.error("bad_args", "command is required")
				if (!hasAllFilesAccess()) return@withContext permissionMissing()
				val timeout = (args.int("timeoutSeconds") ?: 120).coerceIn(5, 600)
				val cwd = runCatching {
					args.str("workdir")?.takeIf { it.isNotBlank() }?.let { resolve(it) }
						?: args.str("project")?.takeIf { it.isNotBlank() }?.let { resolve(it) }
						?: root
				}.getOrElse { return@withContext ToolResult.error("bad_args", it.message ?: "bad workdir") }
				if (!cwd.isDirectory) {
					return@withContext ToolResult.error("no_project", "Not a folder: ${cwd.path}")
				}

				// One env for every toolchain command (ide_terminal and the gradlew fallback share it).
				val env = toolchainEnv(context)
				val started = System.currentTimeMillis()
				val process = runCatching {
					ProcessBuilder("/system/bin/sh", "-c", command)
						.directory(cwd)
						.redirectErrorStream(true)
						.apply { environment().putAll(env) }
						.start()
				}.getOrElse { e ->
					return@withContext ToolResult.error("terminal_failed", e.message ?: e.javaClass.simpleName)
				}
				// Drain the pipe on its own thread: waiting for the process first would deadlock once the
				// child writes more than a pipe buffer (a Gradle build easily does).
				val text = java.lang.StringBuilder()
				val pump = Thread {
					runCatching {
						process.inputStream.bufferedReader().forEachLine { line ->
							synchronized(text) {
								if (text.length < MAX_TERMINAL_CHARS) text.append(line).append('\n')
							}
						}
					}
				}.apply { isDaemon = true; name = "ide-terminal-pump"; start() }
				val done = runCatching {
					process.waitFor(timeout.toLong(), java.util.concurrent.TimeUnit.SECONDS)
				}.getOrDefault(false)
				if (!done) {
					runCatching { process.destroyForcibly() }
					runCatching { pump.join(500) }
					val partial = synchronized(text) { text.toString() }.trimEnd()
					return@withContext ToolResult.text(
						"exit timeout · ${timeout}s · ${cwd.path}\n" +
							(if (partial.isBlank()) "（超时前没有输出）" else partial.takeLast(MAX_TERMINAL_CHARS)),
					)
				}
				runCatching { pump.join(1_500) }
				val code = runCatching { process.exitValue() }.getOrDefault(-1)
				val body = synchronized(text) { text.toString() }.trimEnd()
				val took = (System.currentTimeMillis() - started) / 1000
				ToolResult.text(
					buildString {
						append("exit ").append(code).append(" · ").append(took).append("s · ").append(cwd.path)
						append('\n')
						append(if (body.isBlank()) "（没有输出）" else body.takeLast(MAX_TERMINAL_CHARS))
					},
				)
			}
		},

		// ---- 构建环境：自检 + 自愈 --------------------------------------------------------------------
		object : Tool(
			"ide_toolchain", ToolGroup.Ide, Risk.write, false,
			"Check (and with repair=true, fix) the Android build environment on this phone: the bundled " +
				"JDK, the usr/ binaries, and the Gradle distribution the projects' wrappers ask for — a " +
				"half-downloaded Gradle zip is what makes the IDE report \"Tooling API 服务器不可用\" when a " +
				"project opens. repair downloads the missing Gradle through mirrors and points the projects' " +
				"wrappers at the local file (keeping a .bak). Say what you found before repairing.",
			{ bool("repair", "Download and wire up what is missing (default false: only report)", required = false) },
		) {
			override suspend fun invoke(args: JsonObject, call: CallContext): ToolResult = withContext(Dispatchers.IO) {
				val report = runCatching { io.github.jackwener.dsh.core.ide.ToolchainDoctor.inspect(context) }
					.getOrElse { return@withContext ToolResult.error("doctor_failed", it.message ?: "inspect failed") }
				val head = if (report.ok) {
					"构建环境正常（Gradle: ${report.gradleReady ?: "未知"}）"
				} else {
					"发现 ${report.problems.size} 个问题：\n" + report.problems.joinToString("\n") { "· " + it.message }
				}
				if (report.ok || args.bool("repair") != true) return@withContext ToolResult.text(head)
				val logs = mutableListOf<String>()
				val fixed = runCatching {
					io.github.jackwener.dsh.core.ide.ToolchainDoctor.repair(context, report) { stage -> logs += stage }
				}.getOrDefault(false)
				ToolResult.text(
					buildString {
						append(head).append("\n\n修复：").append(if (fixed) "成功" else "失败（网络？）")
						if (logs.isNotEmpty()) append("\n").append(logs.joinToString("\n"))
						append("\n\n修复后让用户重新打开工程；`ide_terminal` 里 `sh gradlew --version` 可以验证。")
					},
				)
			}
		},

		// ---- 改动建议：让用户先看到 diff 再落盘 --------------------------------------------------------
		object : Tool(
			"ide_propose_edit", ToolGroup.Ide, Risk.write, false,
			"Propose a change to a file in a project instead of writing it: the user sees the diff in the " +
				"conversation with 应用/放弃 and only 应用 writes the file (the old file is kept as " +
				"`.dsh-bak`). Use this for edits to code the user is working on; use `ide_write_file` only " +
				"for brand-new files nobody has looked at yet.",
			{
				string("path", "File path relative to /sdcard/CodeOnTheGoProjects", required = true)
				string("content", "The complete new file content", required = true)
				string("summary", "One line for the card: what changed and why", required = false)
			},
		) {
			override suspend fun invoke(args: JsonObject, call: CallContext): ToolResult = withContext(Dispatchers.IO) {
				if (!hasAllFilesAccess()) return@withContext permissionMissing()
				val file = runCatching { resolve(args.reqStr("path")) }
					.getOrElse { return@withContext ToolResult.error("bad_args", it.message ?: "bad path") }
				val content = args.reqStr("content")
				val summary = args.str("summary")?.trim()?.takeIf { it.isNotEmpty() }
				val proposal = io.github.jackwener.dsh.core.ide.EditProposals.submit(file, content, summary, root)
					?: return@withContext ToolResult.error("outside_projects", "只能用工程目录里的文件")
				ToolResult.text(
					"已提交改动建议：${proposal.displayPath}" +
						"（+${proposal.added} / -${proposal.removed} 行）" +
						"\n在对话里点「应用」才会写盘；用户放弃就什么都不改。",
				)
			}
		},

		object : Tool(
			"ide_projects", ToolGroup.Ide, Risk.read, false,
			"List the Android projects of this app's IDE (DSH Studio), with their size and last change. " +
				"They live in the DSH Studio projects folder /sdcard/CodeOnTheGoProjects (that path keeps the " +
				"projects this app already had; the IDE itself is called DSH Studio).",
			{},
		) {
			override suspend fun invoke(args: JsonObject, call: CallContext): ToolResult = withContext(Dispatchers.IO) {
				val base = root
				if (!hasAllFilesAccess()) return@withContext permissionMissing()
				if (!base.isDirectory) return@withContext ToolResult.text(header(0) + "\n（还没有工程：先在 IDE 里新建一个项目）")
				val dirs = base.listFiles()?.filter { it.isDirectory }?.sortedBy { -it.lastModified() } ?: emptyList()
				if (dirs.isEmpty()) return@withContext ToolResult.text(header(0))
				val stamp = java.text.SimpleDateFormat("yyyy-MM-dd HH:mm", java.util.Locale.getDefault())
				val rows = dirs.joinToString("\n") { d ->
					val size = runCatching { d.walkTopDown().filter { it.isFile }.sumOf { it.length() } }.getOrDefault(0L)
					val kind = when {
						File(d, "build.gradle.kts").isFile || File(d, "build.gradle").isFile -> "Gradle 工程"
						File(d, "settings.gradle.kts").isFile || File(d, "settings.gradle").isFile -> "Gradle 工程"
						else -> "目录"
					}
					"- ${d.name} · ${size / 1024} KB · ${stamp.format(java.util.Date(d.lastModified()))} · $kind"
				}
				ToolResult.text(header(dirs.size) + "\n" + rows)
			}
		},

		object : Tool(
			"ide_read_file", ToolGroup.Ide, Risk.read, false,
			"Read a text file from a project of this app's IDE (DSH Studio). Give the path relative to the " +
				"projects folder /sdcard/CodeOnTheGoProjects, e.g. 'MyApp/app/src/main/AndroidManifest.xml'.",
			{ string("path", "File path relative to /sdcard/CodeOnTheGoProjects", required = true) },
		) {
			override suspend fun invoke(args: JsonObject, call: CallContext): ToolResult = withContext(Dispatchers.IO) {
				if (!hasAllFilesAccess()) return@withContext permissionMissing()
				val f = resolve(args.reqStr("path"))
				if (!f.isFile) return@withContext ToolResult.error("not_found", "No such file: ${f.path}")
				if (f.length() > 512 * 1024) return@withContext ToolResult.error("too_large", "${f.path} is ${f.length() / 1024} KB; read it in the editor.")
				ToolResult.text(f.readText())
			}
		},

		object : Tool(
			"ide_write_file", ToolGroup.Ide, Risk.write, false,
			"Write (create or overwrite) a text file in a project of this app's IDE (DSH Studio). Use for " +
				"small edits; the IDE shows the change when the file is reopened.",
			{
				string("path", "File path relative to /sdcard/CodeOnTheGoProjects", required = true)
				string("content", "Full new content of the file", required = true)
			},
		) {
			override suspend fun invoke(args: JsonObject, call: CallContext): ToolResult = withContext(Dispatchers.IO) {
				val f = resolve(args.reqStr("path"))
				if (f.isDirectory) return@withContext ToolResult.error("invalid_args", "${f.path} is a directory")
				f.parentFile?.mkdirs()
				val existed = f.exists()
				f.writeText(args.reqStr("content"))
				ToolResult.text(
					(if (existed) "Replaced" else "Created") + " " + f.path +
						" (${f.length()} bytes) in the DSH Studio projects folder.",
				)
			}
		},

		object : Tool(
			"ide_list_files", ToolGroup.Ide, Risk.read, false,
			"List files in a folder of a project of this app's IDE (DSH Studio). Path is relative to " +
				"/sdcard/CodeOnTheGoProjects; omit it (or pass '/') to list the projects folder itself.",
			{ string("path", "Folder path relative to /sdcard/CodeOnTheGoProjects", required = false) },
		) {
			override suspend fun invoke(args: JsonObject, call: CallContext): ToolResult = withContext(Dispatchers.IO) {
				val rel = runCatching { args.reqStr("path") }.getOrDefault(".")
				if (!hasAllFilesAccess()) return@withContext permissionMissing()
				val dir = resolve(rel.ifBlank { "." })
				if (!dir.isDirectory) return@withContext ToolResult.error("not_found", "No such folder: ${dir.path}")
				val rows = dir.listFiles()?.sortedBy { it.name }
					?: return@withContext ToolResult.error("permission_missing", "读不了 ${dir.path}（没有文件访问权限）")
				val where = if (dir == root.canonicalFile) header() else "$folderLabel — ${dir.path}"
				if (rows.isEmpty()) return@withContext ToolResult.text("$where\n（空）")
				ToolResult.text(where + "\n" + rows.joinToString("\n") { f ->
					if (f.isDirectory) "📁 ${f.name}/" else "📄 ${f.name} (${f.length()} B)"
				})
			}
		},

		// ---- 构建：让助手真正"跑"一次，而不是猜 -----------------------------------------------------------------
		object : Tool(
			"ide_build", ToolGroup.Ide, Risk.write, false,
			"Build the project that is open in the IDE (DSH Studio) with Gradle and return the compiler " +
				"errors in the form file:line: message, so a build failure can be fixed right away. " +
				"DEFAULT TASK: ':app:assembleDebug'. A quicker syntax check is ':app:compileDebugKotlin'. " +
				"Requires the project to be open in the IDE (it runs the build server); if it is not, the " +
				"error says so. A full build takes minutes — say so before running it.",
			{
				string("task", "Gradle task (default :app:assembleDebug)", required = false)
				bool("cancel", "Stop the build that is running instead of starting one", required = false)
				string("project", "Project folder name for the command-line fallback (default: the only one)", required = false)
			},
		) {
			override suspend fun invoke(args: JsonObject, call: CallContext): ToolResult = withContext(Dispatchers.IO) {
				val task = args.str("task")?.trim()?.takeIf { it.isNotEmpty() } ?: ":app:assembleDebug"
				val service = runCatching { com.itsaky.androidide.plugins.manager.services.IdeBuildServiceImpl.getInstance() }
					.getOrNull()
					?: return@withContext ToolResult.error("unsupported", "This build has no IDE build service.")
				// cancel=true: stop whatever is running, so a build that takes too long does not have to be
				// waited out before the next attempt.
				if (args.bool("cancel") == true) {
					if (!service.isBuildInProgress()) return@withContext ToolResult.text("现在没有正在跑的构建。")
					val cancelled = runCatching { runningBuild?.cancel() }.getOrNull() != null
					return@withContext ToolResult.text(if (cancelled) "已请求停止构建。" else "停止构建失败（IDE 没有暴露取消接口）。")
				}
				if (!service.isToolingServerStarted()) {
					// No IDE session: fall back to the command line. The assistant used to stop here with
					// "open the project first", which made a build impossible on a fresh phone — the
					// whole point of ide_build is that the app can build without the user driving it.
					val project = args.str("project")?.trim()?.takeIf { it.isNotEmpty() }
					return@withContext buildWithGradlew(task, project)
				}
				if (service.isBuildInProgress()) {
					return@withContext ToolResult.error("build_in_progress", "The IDE is already building. Wait for it to finish.")
				}
				val handle = runCatching { service.startTaskRun(listOf(task)) }
					.getOrElse { return@withContext ToolResult.error("build_failed", "Could not start $task: ${it.message}") }
				runningBuild = handle
				val result = runCatching { handle.result.get(BUILD_TIMEOUT_MIN, java.util.concurrent.TimeUnit.MINUTES) }
					.getOrElse { e ->
						runCatching { handle.cancel() }
						runningBuild = null
						return@withContext ToolResult.error("build_timeout", "$task did not finish in $BUILD_TIMEOUT_MIN min (${e.message})")
					}
				runningBuild = null
				val output = runCatching { handle.output() }.getOrDefault("")
				val head = when (result) {
					is com.itsaky.androidide.plugins.services.GradleTaskResult.Success -> "Build OK: $task"
					is com.itsaky.androidide.plugins.services.GradleTaskResult.Failed -> "Build FAILED ($task): ${result.reason}"
					is com.itsaky.androidide.plugins.services.GradleTaskResult.Refused -> "Build refused ($task): ${result.reason}"
					else -> "Build cancelled ($task)"
				}
				val errors = buildErrors(output)
				val tail = if (errors.isEmpty()) output.lines().takeLast(LAST_LINES).joinToString("\n") else ""
				lastBuild = LastBuild(task, head, errors, System.currentTimeMillis())
				ToolResult.text(
					buildString {
						append(head)
						if (errors.isNotEmpty()) {
							append("\n\nErrors (").append(errors.size).append("):\n")
							append(errors.take(MAX_ERRORS).joinToString("\n"))
						}
						if (tail.isNotBlank()) append("\n\nLast output lines:\n").append(tail)
					},
				)
			}
		},

		// ---- 编辑器：让助手看见"你正在看的那个文件/那一行" -------------------------------------------------------
		object : Tool(
			"ide_editor_state", ToolGroup.Ide, Risk.read, false,
			"What the user is doing in the IDE editor right now: the file in front, the files opened, the " +
				"cursor line/column and any selected text. Use it when the user says \"this file\", \"this " +
				"error\" or \"what I selected\", instead of guessing.",
			{},
		) {
			override suspend fun invoke(args: JsonObject, call: CallContext): ToolResult = withContext(Dispatchers.IO) {
				val provider = IdeEditorBridge.provider
					?: return@withContext ToolResult.error("ide_not_open", "The IDE editor is not open right now.")
				val current = runCatching { provider.getCurrentFile() }.getOrNull()
				val open = runCatching { provider.getOpenFiles() }.getOrDefault(emptyList())
				val pos = runCatching { provider.getCurrentCursorPosition() }.getOrNull()
				val selection = runCatching { provider.getCurrentSelection() }.getOrNull()
				ToolResult.text(
					buildString {
						append(header())
						append("\nfront: ").append(current?.path ?: "（none）")
						if (pos != null) append("\ncursor: line ").append(pos.line + 1).append(", column ").append(pos.column + 1)
						if (!selection.isNullOrBlank()) {
							append("\nselection (").append(selection.length).append(" chars):\n")
							append(selection.take(MAX_SELECTION))
							if (selection.length > MAX_SELECTION) append("\n…（truncated）")
						}
						if (open.isNotEmpty()) {
							append("\nopen files (").append(open.size).append("):")
							open.take(MAX_OPEN).forEach { append("\n- ").append(it.path) }
						}
					},
				)
			}
		},

		object : Tool(
			"ide_open_file", ToolGroup.Ide, Risk.write, false,
			"Open a file of the open project in the IDE editor, optionally at a line — e.g. right after " +
				"reporting build errors, so the user lands on the line. Requires an open editor.",
			{
				string("path", "File path (project-relative or absolute)", required = true)
				int("line", "1-based line to reveal", required = false)
			},
		) {
			override suspend fun invoke(args: JsonObject, call: CallContext): ToolResult = withContext(Dispatchers.IO) {
				val provider = IdeEditorBridge.provider
					?: return@withContext ToolResult.error("ide_not_open", "The IDE editor is not open right now.")
				val f = resolve(args.reqStr("path"))
				if (!f.isFile) return@withContext ToolResult.error("not_found", "No such file: ${f.path}")
				val line = (args.int("line") ?: 1).coerceAtLeast(1) - 1
				val opened = runCatching { provider.openFileAt(f, line, 0) }.getOrDefault(false)
				if (!opened) ToolResult.error("not_opened", "The editor did not open ${f.path}（工程可能没打开）")
				else ToolResult.text("Opened ${f.path} at line ${line + 1} in the DSH Studio editor.")
			}
		},

		// ---- 工程上下文：把 IDE 已经算好的东西一次交给助手 ---------------------------------------------
		object : Tool(
			"ide_project_context", ToolGroup.Ide, Risk.read, false,
			"Everything the IDE already knows about a project, in one call: Gradle wrapper version, " +
				"settings/build files, AndroidManifest facts (package, sdk levels), the notes recorded for " +
				"this project, the toolchain state, and the errors of the last build run from here. Use this " +
				"first instead of scanning the tree with several calls.",
			{ string("project", "Project folder name (default: the only one, or the first)", required = false) },
		) {
			override suspend fun invoke(args: JsonObject, call: CallContext): ToolResult = withContext(Dispatchers.IO) {
				if (!hasAllFilesAccess()) return@withContext permissionMissing()
				val projects = root.listFiles()?.filter { it.isDirectory }?.sortedBy { it.name }.orEmpty()
				if (projects.isEmpty()) return@withContext ToolResult.error("no_projects", "工程目录是空的")
				val name = args.str("project")?.takeIf { it.isNotBlank() }
				val project = (name?.let { n -> projects.firstOrNull { it.name == n } } ?: projects.first())
				val notes = File(project, ".dsh/notes.md").takeIf { it.isFile }?.let { runCatching { it.readText() }.getOrNull() }
				val wrapper = File(project, "gradle/wrapper/gradle-wrapper.properties")
					.takeIf { it.isFile }?.let { runCatching { it.readText() }.getOrNull() }
					?.lines()?.firstOrNull { it.startsWith("distributionUrl=") }
					?.substringAfterLast('/')?.removeSuffix(".zip")
				val manifest = File(project, "app/src/main/AndroidManifest.xml").takeIf { it.isFile }
				val manifestText = manifest?.let { runCatching { it.readText() }.getOrNull() }
				val packageName = manifestText?.let { Regex("""package="([^"]+)"""").find(it)?.groupValues?.get(1) }
				val doctor = runCatching { io.github.jackwener.dsh.core.ide.ToolchainDoctor.inspect(context) }.getOrNull()
				ToolResult.text(
					buildString {
						append("工程：").append(project.name).append('\n')
						append("Gradle wrapper：").append(wrapper ?: "没有 wrapper").append('\n')
						append("包名：").append(packageName ?: "（未在 manifest 里找到，可能在 build.gradle）").append('\n')
						append("工程数：").append(projects.size).append("（").append(projects.joinToString { it.name }).append("）\n")
						append("文件：")
						append(listOf("settings.gradle.kts", "settings.gradle", "build.gradle.kts", "gradle.properties")
							.filter { File(project, it).isFile }.joinToString { it }.ifBlank { "（常规结构）" })
						append('\n')
						doctor?.let { append("构建环境：").append(if (it.ok) "正常（Gradle ${it.gradleReady ?: "?"}）" else it.problems.first().message).append('\n') }
						lastBuild?.let { b ->
							append("上次构建：").append(b.task).append(" → ").append(b.result)
							append("（").append(b.errors.size).append(" 个错误）\n")
							if (b.errors.isNotEmpty()) append(b.errors.take(10).joinToString("\n") { "  " + it }).append('\n')
						}
						if (!notes.isNullOrBlank()) append("\n工程笔记（.dsh/notes.md）：\n").append(notes.take(2_000))
					},
				)
			}
		},

		// ---- 在编辑器里看改动 -----------------------------------------------------------------------
		object : Tool(
			"ide_show_diff", ToolGroup.Ide, Risk.write, false,
			"Show a proposed change next to the original in the IDE editor: writes `<file>.dsh-proposed` and " +
				"opens it, so the user can compare two tabs instead of reading a diff in the chat. Use it when " +
				"a change is bigger than a few lines or the user is looking at the file right now.",
			{
				string("path", "File path relative to /sdcard/CodeOnTheGoProjects", required = true)
				string("content", "The proposed complete content", required = true)
			},
		) {
			override suspend fun invoke(args: JsonObject, call: CallContext): ToolResult = withContext(Dispatchers.IO) {
				if (!hasAllFilesAccess()) return@withContext permissionMissing()
				val f = runCatching { resolve(args.reqStr("path")) }
					.getOrElse { return@withContext ToolResult.error("bad_args", it.message ?: "bad path") }
				val proposed = File(f.parentFile, f.name + ".dsh-proposed")
				proposed.writeText(args.reqStr("content"))
				val provider = IdeEditorBridge.provider
					?: return@withContext ToolResult.text("已写入对比文件：${proposed.path}（编辑器没开，打开它就能看）")
				val opened = runCatching { provider.openFileAt(proposed, 0, 0) }.getOrDefault(false)
				ToolResult.text(
					if (opened) "已在编辑器打开对比文件 ${proposed.name}（原文件 ${f.name} 在同一目录）"
					else "已写入对比文件 ${proposed.path}，但编辑器没能打开它",
				)
			}
		},

		// ---- 工程笔记：跨会话记住这个工程怎么用 ------------------------------------------------------
		object : Tool(
			"ide_remember", ToolGroup.Ide, Risk.write, false,
			"Append a note to this project's `.dsh/notes.md` (what it is, how it builds, traps hit, decisions). " +
				"`ide_project_context` reads it back in later sessions, so keep it short and factual.",
			{
				string("project", "Project folder name (default: the first)", required = false)
				string("note", "One or two sentences to remember", required = true)
			},
		) {
			override suspend fun invoke(args: JsonObject, call: CallContext): ToolResult = withContext(Dispatchers.IO) {
				if (!hasAllFilesAccess()) return@withContext permissionMissing()
				val projects = root.listFiles()?.filter { it.isDirectory }?.sortedBy { it.name }.orEmpty()
				val project = args.str("project")?.takeIf { it.isNotBlank() }
					?.let { n -> projects.firstOrNull { it.name == n } }
					?: projects.firstOrNull()
					?: return@withContext ToolResult.error("no_projects", "工程目录是空的")
				val file = File(project, ".dsh/notes.md")
				file.parentFile?.mkdirs()
				val stamp = java.text.SimpleDateFormat("yyyy-MM-dd HH:mm", java.util.Locale.US).format(java.util.Date())
				file.appendText("- $stamp " + args.reqStr("note").trim() + "\n")
				ToolResult.text("已记到 ${project.name}/.dsh/notes.md（下次用 ide_project_context 能看到）")
			}
		},

		// ---- 撤销 AI 的上一次改动 -------------------------------------------------------------------
		object : Tool(
			"ide_undo_last_edit", ToolGroup.Ide, Risk.write, false,
			"Undo the last file change the user accepted from this conversation (restores the `.dsh-bak`). " +
				"Use when the user says the change was wrong.",
			{},
		) {
			override suspend fun invoke(args: JsonObject, call: CallContext): ToolResult =
				io.github.jackwener.dsh.core.ide.EditProposals.undoLast()
					.map { message -> ToolResult.text(message) }
					.getOrElse { e -> ToolResult.error("undo_failed", e.message ?: "撤销失败") }
		},

		// ---- 新建工程：IDE 的向导没有模板（那份列表要联网下载），这里直接写一个能编的工程 -------------
		object : Tool(
			"ide_new_project", ToolGroup.Ide, Risk.write, false,
			"Create a new Android project that builds offline: a single Activity with a title and a button, " +
				"AGP 8.7.3 (the bundled Gradle 9.1 cannot run AGP 9), wrapper already pointing at the Gradle " +
				"on this device. Use it instead of the IDE's 新建项目 screen, whose template list is empty.",
			{
				string("name", "Project folder name, e.g. HelloWorld", required = true)
				string("language", "java or kotlin (default java)", required = false)
			},
		) {
			override suspend fun invoke(args: JsonObject, call: CallContext): ToolResult = withContext(Dispatchers.IO) {
				if (!hasAllFilesAccess()) return@withContext permissionMissing()
				val name = args.reqStr("name").trim()
				val lang = when (args.str("language")?.trim()?.lowercase()) {
					"kotlin", "kt" -> io.github.jackwener.dsh.core.ide.NewProject.Language.KOTLIN
					else -> io.github.jackwener.dsh.core.ide.NewProject.Language.JAVA
				}
				val dist = File(context.filesDir, "home/.gradle/dists-local/gradle-9.1.0-bin.zip")
				io.github.jackwener.dsh.core.ide.NewProject.create(name, lang, dist).fold(
					{ dir ->
						ToolResult.text(
							"已创建 ${dir.name}（${lang.title}）\n" + dir.path +
								"\n\n下一步：ide_build task=\":app:assembleDebug\" project=\"${dir.name}\"" +
								"\n（AGP 8.7.3 + 本地 Gradle 9.1.0，无需联网）",
						)
					},
					{ e -> ToolResult.error("create_failed", e.message ?: "创建失败") },
				)
			}
		},

		// ---- 运行与日志：装上去、跑起来、看崩溃 ------------------------------------------------------
		object : Tool(
			"ide_run_app", ToolGroup.Ide, Risk.write, false,
			"Install the project's built debug APK on this phone and start it. Looks for the newest APK under " +
				"the project's build/outputs, installs it with `pm install -r -d`, resolves the launcher " +
				"activity with aapt2 and starts it. Combine with `ide_logcat` to see what happens.",
			{ string("project", "Project folder name (default: the first)", required = false) },
		) {
			override suspend fun invoke(args: JsonObject, call: CallContext): ToolResult = withContext(Dispatchers.IO) {
				if (!hasAllFilesAccess()) return@withContext permissionMissing()
				val projects = root.listFiles()?.filter { it.isDirectory }?.sortedBy { it.name }.orEmpty()
				val project = args.str("project")?.takeIf { it.isNotBlank() }
					?.let { n -> projects.firstOrNull { it.name == n } }
					?: projects.firstOrNull()
					?: return@withContext ToolResult.error("no_projects", "工程目录是空的")
				val apk = project.walkTopDown()
					.filter { it.isFile && it.name.endsWith(".apk") && it.path.contains("/build/outputs/") }
					.maxByOrNull { it.lastModified() }
					?: return@withContext ToolResult.error("no_apk", "没找到构建产物：先构建一次（ide_build）")
				// root 优先：有 su 就静默装（用户不用点系统弹窗），否则退回普通 pm install。
				val install = if (io.github.jackwener.dsh.core.ide.PermissionState.root()) {
					runShell("/system/bin/sh", "-c", "su -c \"pm install -r -d '${apk.path}'\" 2>&1 | tail -2")
				} else {
					runShell("/system/bin/sh", "-c", "pm install -r -d '${apk.path}' 2>&1 | tail -2")
				}
				val badging = install
				val aapt = File(context.filesDir, "home/android-sdk/build-tools").listFiles()?.sortedBy { it.name }?.lastOrNull()
					?.let { File(it, "aapt2") }?.takeIf { it.exists() }
				val badgingInfo = aapt?.let {
					runShell("${it.path}", "dump", "badging", apk.path).lines().firstOrNull { l -> l.startsWith("launchable-activity") }
				}
				val component = badgingInfo
					?.substringAfter("name='")?.substringBefore("'")
				if (component.isNullOrBlank()) return@withContext ToolResult.text("安装结果：$badging\n但没解析出启动 Activity")
				runShell("/system/bin/sh", "-c", "am start -n '$component' 2>&1 | tail -2")
				ToolResult.text("已安装并启动：$component\n（安装输出：$badging）")
			}
		},

		object : Tool(
			"ide_logcat", ToolGroup.Ide, Risk.read, false,
			"What is happening on this phone right now: the last logcat lines, optionally filtered. Use it " +
				"after `ide_run_app` to see a crash or a log the app prints.",
			{
				string("filter", "Only lines containing this text (case-insensitive)", required = false)
				int("lines", "How many lines to scan (default 400, max 3000)", required = false)
			},
		) {
			override suspend fun invoke(args: JsonObject, call: CallContext): ToolResult = withContext(Dispatchers.IO) {
				val limit = (args.int("lines") ?: 400).coerceIn(50, 3000)
				val filter = args.str("filter")?.trim()
				val raw = runShell("/system/bin/sh", "-c", "logcat -d -t $limit 2>/dev/null | tail -$limit")
				val text = if (filter.isNullOrBlank()) raw
				else raw.lines().filter { it.contains(filter, ignoreCase = true) }.joinToString("\n")
				ToolResult.text(
					if (text.isBlank()) "（没有匹配的日志）" else text.takeLast(12_000),
				)
			}
		},
	)

	/** Runs a command and returns stdout+stderr, blocking (callers are on Dispatchers.IO). */
	private fun runShell(vararg command: String): String = runCatching {
		val p = ProcessBuilder(*command).redirectErrorStream(true).start()
		val out = p.inputStream.bufferedReader().readText()
		p.waitFor()
		out.trim()
	}.getOrDefault("")

	/**
	 * Builds without an IDE session: `sh gradlew <task>` in the project, with the toolchain env the
	 * terminal tool uses. This is what makes `ide_build` work on a phone where nobody opened the
	 * project by hand, and it reports the same `file:line: message` list the IDE path does.
	 */
	private suspend fun buildWithGradlew(task: String, projectName: String?): ToolResult = withContext(Dispatchers.IO) {
		if (!hasAllFilesAccess()) return@withContext permissionMissing()
		val projects = root.listFiles()?.filter { it.isDirectory }?.sortedBy { it.name }.orEmpty()
		val project = projectName?.let { name -> projects.firstOrNull { it.name == name } }
			?: projects.firstOrNull()
			?: return@withContext ToolResult.error("no_projects", "工程目录是空的")
		val gradlew = File(project, "gradlew")
		if (!gradlew.isFile) {
			return@withContext ToolResult.error("no_gradlew", "${project.name} 里没有 gradlew，请先把这个工程用 IDE 打开一次（或补上 wrapper）")
		}
		val started = System.currentTimeMillis()
		val process = runCatching {
			ProcessBuilder("/system/bin/sh", "-c", "sh gradlew $task --console=plain 2>&1")
				.directory(project)
				.redirectErrorStream(true)
				.apply { environment().putAll(toolchainEnv(context)) }
				.start()
		}.getOrElse { e ->
			return@withContext ToolResult.error("build_failed", "起不了 gradlew：${e.message ?: e.javaClass.simpleName}")
		}
		val out = java.lang.StringBuilder()
		val pump = Thread {
			runCatching {
				process.inputStream.bufferedReader().forEachLine { line ->
					synchronized(out) { if (out.length < 400_000) out.append(line).append('\n') }
				}
			}
		}.apply { isDaemon = true; name = "dsh-gradle-pump"; start() }
		val done = runCatching { process.waitFor(BUILD_TIMEOUT_MIN, java.util.concurrent.TimeUnit.MINUTES) }
			.getOrDefault(false)
		if (!done) {
			runCatching { process.destroyForcibly() }
			return@withContext ToolResult.error("build_timeout", "$task 在 $BUILD_TIMEOUT_MIN 分钟内没跑完（已强制结束）")
		}
		pump.join(2_000)
		val output = synchronized(out) { out.toString() }
		val errors = buildErrors(output)
		val ok = process.exitValue() == 0
		val head = (if (ok) "Build OK" else "Build FAILED") + " ($task, 命令行模式) · " +
			((System.currentTimeMillis() - started) / 1000) + " 秒 · 工程 ${project.name}"
		lastBuild = LastBuild(task, head, errors, System.currentTimeMillis())
		ToolResult.text(
			buildString {
				append(head)
				if (errors.isNotEmpty()) {
					append("\n\n错误（").append(errors.size).append(" 条）：\n")
					append(errors.take(MAX_ERRORS).joinToString("\n"))
				}
				if (errors.isEmpty()) {
					append("\n\n").append(output.lines().takeLast(LAST_LINES).joinToString("\n"))
				}
			}.take(MAX_TERMINAL_CHARS),
		)
	}

	/** The env every toolchain command gets: same values for ide_terminal and the gradlew fallback. */
	private fun toolchainEnv(context: android.content.Context): Map<String, String> {
		val files = context.filesDir
		val home = File(files, "home")
		val prefix = File(files, "usr")
		val tmp = File(files, "tmp").apply { runCatching { mkdirs() } }
		val extras = io.github.jackwener.dsh.core.ide.ToolchainExtras
		return mapOf(
			"HOME" to home.path,
			"PREFIX" to prefix.path,
			"PATH" to extras.binDir(context).path + ":" +
				"${prefix.path}/bin:${prefix.path}/bin/applets:${File(prefix, "lib/jvm/java-21-openjdk/bin").path}:/system/bin:/system/xbin:/sbin",
			"LD_LIBRARY_PATH" to listOfNotNull(
				extras.libDir(context).path,
				File(prefix, "lib").path,
				System.getenv("LD_LIBRARY_PATH"),
			).filter { it.isNotBlank() }.joinToString(":"),
			"JAVA_HOME" to File(prefix, "lib/jvm/java-21-openjdk").path,
			// The JDK carries a java.io.tmpdir that points at the upstream package name (a directory that
			// does not exist here), which made Gradle fail before it printed anything: override it for
			// every JVM the toolchain starts.
			"JDK_JAVA_OPTIONS" to "-Djava.io.tmpdir=${tmp.path}",
			"_JAVA_OPTIONS" to "-Djava.io.tmpdir=${tmp.path}",
			"ANDROID_HOME" to File(home, "android-sdk").path,
			"ANDROID_SDK_ROOT" to File(home, "android-sdk").path,
			"GRADLE_USER_HOME" to File(home, ".gradle").path,
			"TMPDIR" to tmp.path,
			"LANG" to "en_US.UTF-8",
			"TERM" to "dumb",
		).filterValues { it.isNotBlank() }
	}

	/** Build log lines that name a source position: kotlinc (`e: file://…`) and javac (`File.java:12: error:`). */
	private fun buildErrors(output: String): List<String> = output.lines()
		.map { it.trim() }
		.filter { line ->
			line.startsWith("e: ") || line.contains(": error: ") || line.contains(": error; ") ||
				line.matches(Regex(""".*\.(kt|java|xml):\d+:.*"""))
		}
		.distinct()
		.toList()

	/** The build currently started from here, so `ide_build cancel=true` can stop it. */
	@Volatile
	private var runningBuild: com.itsaky.androidide.plugins.manager.services.GradleRunHandle? = null
	/** What the last build run from here returned: read back by `ide_project_context`. */
	@Volatile
	private var lastBuild: LastBuild? = null

	private companion object {
		const val BUILD_TIMEOUT_MIN = 20L
		const val MAX_ERRORS = 40
		const val LAST_LINES = 30
		const val MAX_SELECTION = 4_000
		/** Terminal output kept for the model: enough for a stack trace, not enough to flood a turn. */
		const val MAX_TERMINAL_CHARS = 12_000
		const val MAX_OPEN = 15
	}
}

/**
 * The editor the IDE publishes while an editor screen is alive (set by `EditorProviderImpl`). The
 * assistant tools read it to see what the user is looking at and to reveal a file/line.
 */
object IdeEditorBridge {
	@Volatile
	var provider: com.itsaky.androidide.plugins.manager.services.IdeEditorServiceImpl.EditorProvider? = null
}

/** The outcome of the last `ide_build` run from the assistant, read back by `ide_project_context`. */
data class LastBuild(val task: String, val result: String, val errors: List<String>, val at: Long)
