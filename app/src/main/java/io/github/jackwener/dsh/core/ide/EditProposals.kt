package io.github.jackwener.dsh.core.ide

import android.content.Context
import android.util.Log
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import java.io.File
import java.util.UUID

/**
 * Files the assistant wants to change, waiting for the user to accept them in the conversation.
 *
 * `ide_write_file` writes straight to disk; that is fine for "create this file", but a change to code
 * the user is looking at should be shown before it lands. The assistant submits here, the chat draws
 * a card per proposal, and only 应用 writes — with the previous file kept next to it as `<name>.dsh-bak`.
 */
object EditProposals {

	private const val TAG = "EditProposals"
	private const val MAX_PENDING = 8

	data class Proposal(
		val id: String,
		val path: String,
		val displayPath: String,
		val content: String,
		val summary: String?,
		val added: Int,
		val removed: Int,
	)

	private val _pending = MutableStateFlow<List<Proposal>>(emptyList())
	val pending: StateFlow<List<Proposal>> = _pending

	/** Suggests [content] for [file]; returns the proposal the chat will show. */
	fun submit(file: File, content: String, summary: String?, projectsRoot: File): Proposal? {
		if (!file.canonicalPath.startsWith(projectsRoot.canonicalPath + File.separator)) {
			Log.w(TAG, "refused a proposal outside the projects folder: ${file.path}")
			return null
		}
		val before = runCatching { file.readText() }.getOrDefault("")
		val (added, removed) = diffStat(before, content)
		val proposal = Proposal(
			id = UUID.randomUUID().toString(),
			path = file.path,
			displayPath = file.path.removePrefix(projectsRoot.path + File.separator),
			content = content,
			summary = summary,
			added = added,
			removed = removed,
		)
		_pending.value = (_pending.value.filterNot { it.path == proposal.path } + proposal).takeLast(MAX_PENDING)
		return proposal
	}

	fun find(id: String): Proposal? = _pending.value.firstOrNull { it.id == id }

	/** Writes the proposal; keeps the old file as `<name>.dsh-bak` so an accepted change is undoable. */
	fun accept(id: String): Result<File> = runCatching {
		val proposal = find(id) ?: error("这个改动建议已经不在了")
		val file = File(proposal.path)
		file.parentFile?.mkdirs()
		if (file.isFile) runCatching { file.copyTo(File(file.path + ".dsh-bak"), overwrite = true) }
		file.writeText(proposal.content)
		applied.addLast(file.path)
		_pending.value = _pending.value.filterNot { it.id == id }
		file
	}

	fun reject(id: String) {

	/** The files the assistant changed through here, newest last: what `ide_undo_last_edit` undoes. */
	private val applied = ArrayDeque<String>()

	fun appliedCount(): Int = applied.size

	/** Restores the `.dsh-bak` of the most recent accepted edit. */
	fun undoLast(): Result<String> = runCatching {
		val path = applied.removeLastOrNull() ?: error("这里没有可以撤销的改动（AI 还没应用过改动，或已经撤销完）")
		val file = File(path)
		val backup = File(path + ".dsh-bak")
		if (!backup.isFile) error("$path 找不到备份文件 .dsh-bak")
		backup.copyTo(file, overwrite = true)
		backup.delete()
		"已撤销：$path（恢复成 AI 改动之前的内容）"
	}
		_pending.value = _pending.value.filterNot { it.id == id }
	}

	/** Lines added/removed, from a cheap longest-common-prefix/suffix comparison. */
	private fun diffStat(before: String, after: String): Pair<Int, Int> {
		val a = before.lines()
		val b = after.lines()
		var prefix = 0
		while (prefix < a.size && prefix < b.size && a[prefix] == b[prefix]) prefix++
		var suffix = 0
		while (suffix < a.size - prefix && suffix < b.size - prefix &&
			a[a.size - 1 - suffix] == b[b.size - 1 - suffix]
		) suffix++
		return (b.size - prefix - suffix).coerceAtLeast(0) to (a.size - prefix - suffix).coerceAtLeast(0)
	}

	/**
	 * A unified-diff-ish preview of [proposal] against the file on disk: removed lines with `-`,
	 * added with `+`, unchanged context trimmed to the changed region. Capped, because this is read
	 * on a phone.
	 */
	fun diff(proposal: Proposal, maxLines: Int = 120): String {
		val before = runCatching { File(proposal.path).readText() }.getOrDefault("").lines()
		val after = proposal.content.lines()
		var prefix = 0
		while (prefix < before.size && prefix < after.size && before[prefix] == after[prefix]) prefix++
		var suffix = 0
		while (suffix < before.size - prefix && suffix < after.size - prefix &&
			before[before.size - 1 - suffix] == after[after.size - 1 - suffix]
		) suffix++
		val removed = before.subList(prefix, before.size - suffix)
		val added = after.subList(prefix, after.size - suffix)
		if (removed.isEmpty() && added.isEmpty()) return ""
		return buildString {
			append("@@ 第 ").append(prefix + 1).append(" 行起 @@\n")
			removed.take(maxLines / 2).forEach { append("- ").append(it).append('\n') }
			added.take(maxLines / 2).forEach { append("+ ").append(it).append('\n') }
			val more = (removed.size + added.size) - (removed.take(maxLines / 2).size + added.take(maxLines / 2).size)
			if (more > 0) append("… 还有 ").append(more).append(" 行（在编辑器里看完整文件）")
		}
	}
}
