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
		_pending.value = _pending.value.filterNot { it.id == id }
		file
	}

	fun reject(id: String) {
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
}
