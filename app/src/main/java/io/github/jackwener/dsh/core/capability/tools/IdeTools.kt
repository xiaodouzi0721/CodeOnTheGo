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
 * The IDE side of the merge: the assistant reads and edits the Android projects that Code on the Go
 * keeps in its projects folder, so "ask the AI to change that file" works on the real project
 * instead of the shared-download folder. Paths are relative to the projects folder and cannot
 * escape it.
 */
@Singleton
class IdeTools @Inject constructor(@ApplicationContext private val context: Context) : ToolSet {

	/** Code on the Go's projects folder (Environment.PROJECTS_FOLDER) on shared storage. */
	private val root: File
		get() = File(android.os.Environment.getExternalStorageDirectory(), "CodeOnTheGoProjects")

	/** All-files access, the same requirement FileTools has for shared storage. */
	private fun hasAllFilesAccess(): Boolean =
		android.os.Environment.isExternalStorageManager() ||
			context.checkSelfPermission(android.Manifest.permission.READ_EXTERNAL_STORAGE) ==
			android.content.pm.PackageManager.PERMISSION_GRANTED

	/** Resolves [path] inside [root]; throws when it would leave it. */
	private fun resolve(path: String): File {
		val f = (if (path.startsWith("/")) File(path) else File(root, path)).canonicalFile
		val base = root.canonicalFile
		if (f != base && !f.path.startsWith(base.path + File.separator))
			throw IllegalArgumentException("Path is outside the projects folder: $path")
		return f
	}

	override val tools = listOf(
		object : Tool(
			"ide_projects", ToolGroup.Ide, Risk.read, false,
			"List the Android projects in the IDE's projects folder (CodeOnTheGoProjects), with their size and last change.",
			{},
		) {
			override suspend fun invoke(args: JsonObject, call: CallContext): ToolResult = withContext(Dispatchers.IO) {
				val base = root
				if (!hasAllFilesAccess())
					return@withContext ToolResult.error("permission_missing",
						"All files access is not granted, so the projects folder is invisible. Ask the user to enable it in Settings → Apps → DSH Studio → Special app access → All files access.")
				if (!base.isDirectory) return@withContext ToolResult.text("No projects folder yet (${base.path}). Create a project in the IDE first.")
				val rows = base.listFiles()?.filter { it.isDirectory }?.sortedBy { -it.lastModified() } ?: emptyList()
				if (rows.isEmpty()) return@withContext ToolResult.text("The projects folder (${base.path}) is empty.")
				ToolResult.text(rows.joinToString("\n") { d ->
					val size = runCatching { d.walkTopDown().filter { it.isFile }.sumOf { it.length() } }.getOrDefault(0L)
					"${d.name}  (${size / 1024} KB, ${java.text.SimpleDateFormat("yyyy-MM-dd HH:mm", java.util.Locale.getDefault()).format(java.util.Date(d.lastModified()))})"
				})
			}
		},

		object : Tool(
			"ide_read_file", ToolGroup.Ide, Risk.read, false,
			"Read a text file from an IDE project. Give the path relative to the projects folder, e.g. 'MyApp/app/src/main/AndroidManifest.xml'.",
			{ string("path", "File path relative to CodeOnTheGoProjects", required = true) },
		) {
			override suspend fun invoke(args: JsonObject, call: CallContext): ToolResult = withContext(Dispatchers.IO) {
				val f = resolve(args.reqStr("path"))
				if (!f.isFile) return@withContext ToolResult.error("not_found", "No such file: ${f.path}")
				if (f.length() > 512 * 1024) return@withContext ToolResult.error("too_large", "${f.path} is ${f.length() / 1024} KB; read it in the editor.")
				ToolResult.text(f.readText())
			}
		},

		object : Tool(
			"ide_write_file", ToolGroup.Ide, Risk.write, false,
			"Write (create or overwrite) a text file in an IDE project. Use for small edits; the IDE picks the change up when the file is reopened.",
			{
				string("path", "File path relative to CodeOnTheGoProjects", required = true)
				string("content", "Full new content of the file", required = true)
			},
		) {
			override suspend fun invoke(args: JsonObject, call: CallContext): ToolResult = withContext(Dispatchers.IO) {
				val f = resolve(args.reqStr("path"))
				if (f.isDirectory) return@withContext ToolResult.error("invalid_args", "${f.path} is a directory")
				f.parentFile?.mkdirs()
				f.writeText(args.reqStr("content"))
				ToolResult.text("Wrote ${f.path} (${f.length()} bytes).")
			}
		},

		object : Tool(
			"ide_list_files", ToolGroup.Ide, Risk.read, false,
			"List files in a folder of an IDE project (path relative to the projects folder; '/custom' lists the projects folder).",
			{ string("path", "Folder path relative to CodeOnTheGoProjects", required = false) },
		) {
			override suspend fun invoke(args: JsonObject, call: CallContext): ToolResult = withContext(Dispatchers.IO) {
				val rel = runCatching { args.reqStr("path") }.getOrDefault(".")
				val dir = resolve(rel.ifBlank { "." })
				if (!dir.isDirectory) return@withContext ToolResult.error("not_found", "No such folder: ${dir.path}")
				val rows = dir.listFiles()?.sortedBy { it.name } ?: emptyList()
				if (rows.isEmpty()) return@withContext ToolResult.text("${dir.path} is empty.")
				ToolResult.text(rows.joinToString("\n") { f ->
					if (f.isDirectory) "📁 ${f.name}/" else "📄 ${f.name} (${f.length()} B)"
				})
			}
		},
	)
}
