package io.github.jackwener.dsh.core.ide

import android.content.Context
import java.io.File
import java.util.zip.ZipInputStream

/**
 * 额外工具链 (git, node/npm …) that the APK ships as `assets/toolchain-extra.zip`.
 *
 * The bundled `usr/` toolchain was built for the upstream package name, so anything that needs more
 * than the JDK links against the wrong prefix and refuses to start. The extra tools are therefore
 * rebuilt in CI: their ELF RUNPATH is rewritten to `<filesDir>/usr-extra/lib` and the result is
 * unpacked here, next to (not over) `usr/`, so nothing that already works can be broken by it.
 *
 * Everything is idempotent: [ensure] unpacks only when the marker is missing or names another asset
 * version, and [isInstalled] is a cheap file check the splash and the settings screen use.
 */
object ToolchainExtras {

	/** Asset name, written by the "Fetch extra toolchain" step of build-apk.yml. */
	const val ASSET = "toolchain-extra.zip"

	/** Where the tools land: `<files>/usr-extra/bin`, `…/lib`. Kept apart from `usr/` on purpose. */
	fun prefix(context: Context): File = File(context.filesDir, "usr-extra")

	fun binDir(context: Context): File = File(prefix(context), "bin")

	fun libDir(context: Context): File = File(prefix(context), "lib")

	private fun marker(context: Context): File = File(prefix(context), ".installed")

	/** True when the asset was unpacked and the two tools people actually ask for are there. */
	fun isInstalled(context: Context): Boolean {
		val bin = binDir(context)
		// git is what this build ships; node is a later download, so it must not make the row claim
		// "待安装" forever (it did, until this check only asked for git).
		return marker(context).isFile && File(bin, "git").isFile
	}

	/** Is the asset in this build at all? A build without the CI step simply has no extras. */
	fun hasAsset(context: Context): Boolean = runCatching {
		context.assets.open(ASSET).close()
		true
	}.getOrDefault(false)

	/** One-line state for the settings row / splash line. */
	fun describe(context: Context): String = when {
		isInstalled(context) -> {
			val git = runCatching { GitVersion.of(binDir(context)) }.getOrNull()
			io.github.jackwener.dsh.core.platform.DshLang.t("已安装（${git ?: "git / node"}）", "Installed (${git ?: "git / node"})")
		}
		hasAsset(context) -> io.github.jackwener.dsh.core.platform.DshLang.t("待安装（内置了 ${sizeMb(context)} MB 的 git / node）", "Not unpacked yet (${sizeMb(context)} MB of git / node is bundled)")
		else -> io.github.jackwener.dsh.core.platform.DshLang.t("这个构建没有内置（只影响 git / node）", "Not bundled in this build (only affects git / node)")
	}

	private fun sizeMb(context: Context): Long = runCatching {
		context.assets.open(ASSET).use { input ->
			// The zip's central directory carries the sizes; asking the asset itself is not allowed, so
			// just report a rounded figure from the file length when the platform exposes it.
			val avail = input.available().toLong()
			if (avail > 0) avail / 1024 / 1024 else 0L
		}
	}.getOrDefault(0L)

	/**
	 * Unpacks [ASSET] into [prefix]. Symlinks cannot live in a zip, so CI stores real files; here we
	 * only have to write them and mark the binaries executable. Returns the number of files written.
	 */
	fun ensure(context: Context): Result<Int> = runCatching {
		if (!hasAsset(context)) error("这个构建没有内置额外工具")
		val root = prefix(context)
		val stamp = assetStamp(context)
		if (marker(context).readTextOrEmpty() == stamp && isInstalled(context)) {
			return@runCatching 0
		}
		root.mkdirs()
		var count = 0
		context.assets.open(ASSET).use { raw ->
			ZipInputStream(raw.buffered()).use { zip ->
				while (true) {
					val entry = zip.nextEntry ?: break
					val out = File(root, entry.name)
					if (!out.canonicalPath.startsWith(root.canonicalPath)) {
						zip.closeEntry()
						continue
					}
					if (entry.isDirectory) {
						out.mkdirs()
					} else {
						out.parentFile?.mkdirs()
						out.outputStream().use { fileOut -> zip.copyTo(fileOut, 64 * 1024) }
						if (entry.name.startsWith("bin/") || entry.name.contains("/bin/")) {
							runCatching { out.setExecutable(true) }
						}
						count++
					}
					zip.closeEntry()
				}
			}
		}
		// A zip cannot store symlinks or hardlinks, so CI ships one copy of each file plus a manifest.
		// Recreate them here: git's ~110 git-* helpers are links to one binary, and without this the
		// asset would have to carry them as full copies (285 MB instead of ~45 MB).
		val links = File(root, ".symlinks")
		val restored = runCatching {
			if (!links.isFile) return@runCatching 0
			var made = 0
			links.forEachLine { line ->
				val tab = line.indexOf('\t')
				if (tab <= 0) return@forEachLine
				val link = File(root, line.substring(0, tab))
				val target = File(root, line.substring(tab + 1))
				if (!target.exists()) return@forEachLine
				link.parentFile?.mkdirs()
				runCatching { link.delete() }
				val ok = runCatching {
					android.system.Os.symlink(target.path, link.path)
					true
				}.getOrElse {
					runCatching {
						ProcessBuilder("ln", "-s", target.path, link.path).start().waitFor() == 0
					}.getOrDefault(false)
				}
				if (ok) made++
			}
			made
		}.getOrDefault(0)
		runCatching { links.delete() }
		marker(context).writeText(stamp)
		count
	}

	private fun assetStamp(context: Context): String = runCatching {
		val info = context.packageManager.getPackageInfo(context.packageName, 0)
		"v" + (if (android.os.Build.VERSION.SDK_INT >= 28) info.longVersionCode else 0L)
	}.getOrDefault("v0")

	private fun File.readTextOrEmpty(): String = runCatching { readText() }.getOrDefault("")

	/** `git` prints its version on the first line; used only for the settings label. */
	private object GitVersion {
		fun of(bin: File): String? = runCatching {
			val git = File(bin, "git").takeIf { it.isFile } ?: return null
			val p = ProcessBuilder(git.path, "--version").redirectErrorStream(true).start()
			val line = p.inputStream.bufferedReader().readLine()
			p.waitFor()
			line?.removePrefix("git version ")?.take(16)
		}.getOrNull()
	}
}
