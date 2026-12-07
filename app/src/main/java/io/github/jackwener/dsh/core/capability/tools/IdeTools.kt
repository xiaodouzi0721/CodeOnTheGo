package io.github.jackwener.dsh.core.capability.tools

import android.content.Context
import dagger.hilt.android.qualifiers.ApplicationContext
import io.github.jackwener.dsh.core.capability.CallContext
import io.github.jackwener.dsh.core.capability.Tool
import io.github.jackwener.dsh.core.capability.ToolResult
import io.github.jackwener.dsh.core.capability.ToolSet
import io.github.jackwener.dsh.core.capability.reqStr
import io.github.jackwener.dsh.core.model.Risk
import io.github.jackwener.dsh.core.model.ToolGroup
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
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
	)
}
