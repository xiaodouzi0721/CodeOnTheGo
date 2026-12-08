package io.github.jackwener.dsh.core.ide

import android.content.Context
import android.util.Log
import java.io.File
import java.net.HttpURLConnection
import java.net.URL

/**
 * Checks and repairs what a Gradle project needs before the IDE's tooling server can start: the
 * bundled JDK/binaries, a usable Gradle distribution for the projects' wrappers, and — when only a
 * half-downloaded zip is on disk — a real distribution.
 *
 * The failure this exists for: `files/home/.gradle/wrapper/dists/…/gradle-9.6.1-bin.zip.part` with a
 * few KB in it makes every project open with "Tooling API 服务器不可用", with no hint why.
 */
object ToolchainDoctor {

	private const val TAG = "ToolchainDoctor"

	/** Gradle distributions are fetched through these, fastest first (github is slow on CN cellular). */
	private val GRADLE_MIRRORS = listOf(
		"https://ghfast.top/https://services.gradle.org/distributions/%s",
		"https://gh-proxy.com/https://services.gradle.org/distributions/%s",
		"https://services.gradle.org/distributions/%s",
	)

	enum class Kind { TOOLCHAIN, GRADLE }

	/** A concrete thing that is wrong, and whether [repair] knows how to fix it. */
	data class Problem(val kind: Kind, val message: String, val gradleVersion: String? = null, val fixable: Boolean = true)

	data class Report(val problems: List<Problem>, val gradleReady: String?) {
		val ok: Boolean get() = problems.isEmpty()
	}

	private fun files(context: Context) = context.filesDir

	private fun javaHome(context: Context) = File(files(context), "usr/lib/jvm/java-21-openjdk")

	private fun distsDir(context: Context) = File(files(context), "home/.gradle/wrapper/dists")

	/** Where a distribution we downloaded ourselves is kept (a `file://` wrapper target). */
	private fun localDir(context: Context) = File(files(context), "home/.gradle/dists-local")

	/** `/sdcard/CodeOnTheGoProjects`: the IDE's project folder. */
	private fun projectsDir() = File(android.os.Environment.getExternalStorageDirectory(), "CodeOnTheGoProjects")

	/** What a project's wrapper asks for, e.g. `gradle-9.6.1-bin`; null when there is no wrapper. */
	private fun wantedDist(project: File): String? {
		val props = File(project, "gradle/wrapper/gradle-wrapper.properties")
		if (!props.isFile) return null
		val url = props.readLines().firstOrNull { it.startsWith("distributionUrl=") } ?: return null
		return url.substringAfterLast('/').removeSuffix(".zip").takeIf { it.isNotBlank() }
	}

	private fun unpacked(dist: File): Boolean {
		val hash = dist.listFiles()?.firstOrNull { it.isDirectory } ?: return false
		return hash.listFiles()?.any { File(it, "bin/gradle").exists() } == true
	}

	fun inspect(context: Context): Report {
		val problems = mutableListOf<Problem>()

		val java = File(javaHome(context), "bin/java")
		val bins = File(files(context), "usr/bin").list()?.size ?: 0
		if (!java.exists() || bins < 100) {
			problems += Problem(
				Kind.TOOLCHAIN,
				if (!java.exists()) "开发工具链缺失：找不到内置 JDK（usr/lib/jvm/java-21-openjdk/bin/java）"
				else "开发工具链不完整：usr/bin 里只有 $bins 个命令",
				fixable = false,
			)
		}

		val dists = distsDir(context).listFiles()?.filter { it.isDirectory }.orEmpty()
		val ready = dists.firstOrNull { unpacked(it) }
		val wanted = projectsDir().listFiles()?.filter { it.isDirectory }
			?.mapNotNull { wantedDist(it) }?.distinct().orEmpty()

		if (ready == null) {
			if (wanted.isEmpty()) {
				problems += Problem(Kind.GRADLE, "没有可用的 Gradle：工程里也没有 wrapper，第一次构建会失败", fixable = false)
			} else {
				for (name in wanted) {
					val dist = dists.firstOrNull { it.name == name }
					val hash = dist?.listFiles()?.firstOrNull { it.isDirectory }
					val hasPart = hash?.list()?.any { it.endsWith(".part") || it.endsWith(".lck") } == true
					val hasZip = hash?.list()?.any { it.endsWith(".zip") } == true
					val local = File(localDir(context), "$name.zip")
					problems += when {
						hasPart || (dist != null && !hasZip) -> Problem(
							Kind.GRADLE,
							"Gradle「$name」没下载完（只剩残片）→ 打开工程会提示 Tooling API 不可用",
							name,
						)
						hasZip -> Problem(Kind.GRADLE, "Gradle「$name」有安装包但没解压 → 首次打开工程会解压，可能很慢", name)
						local.isFile -> Problem(Kind.GRADLE, "Gradle「$name」已下载到本地但工程还没指向它", name)
						else -> Problem(Kind.GRADLE, "缺少 Gradle「$name」（工程要求这个版本）", name)
					}
				}
			}
		}
		return Report(problems, ready?.name)
	}

	/**
	 * Downloads the missing distribution(s) through the mirrors into `dists-local/` and points the
	 * projects' wrappers at the file, keeping a `.bak` of each wrapper it touched.
	 */
	suspend fun repair(context: Context, report: Report, onProgress: (String) -> Unit = {}): Boolean {
		var allOk = true
		val local = localDir(context)
		local.mkdirs()
		val versions = report.problems.filter { it.kind == Kind.GRADLE && it.gradleVersion != null }
			.mapNotNull { it.gradleVersion }.distinct()
		for (name in versions) {
			val target = File(local, "$name.zip")
			onProgress("正在下载 $name…")
			if (!download(context, "$name.zip", target, onProgress)) {
				allOk = false
				continue
			}
			onProgress("正在把工程指向 $name…")
			if (!pointProjectsAt(context, name, target)) allOk = false
		}
		// A distribution that only needs unpacking is left to the wrapper itself; nothing to do here.
		return allOk
	}

	private fun download(context: Context, fileName: String, target: File, onProgress: (String) -> Unit): Boolean {
		val part = File(target.path + ".part")
		for (mirror in GRADLE_MIRRORS) {
			val url = mirror.format(fileName)
			onProgress("正在下载 $fileName…" + if (mirror.startsWith("https://services")) "" else "（镜像）")
			try {
				val c = URL(url).openConnection() as HttpURLConnection
				c.instanceFollowRedirects = true
				c.connectTimeout = 20_000
				c.readTimeout = 60_000
				c.setRequestProperty("User-Agent", "dsh-studio")
				val have = if (part.isFile) part.length() else 0L
				if (have > 0) c.setRequestProperty("Range", "bytes=$have-")
				val code = c.responseCode
				if (code !in 200..299) {
					Log.w(TAG, "mirror $mirror answered $code")
					continue
				}
				c.inputStream.use { input ->
					java.io.FileOutputStream(part, have > 0 && code == 206).use { out ->
						val buf = ByteArray(1 shl 16)
						var total = have
						var last = 0L
						while (true) {
							val n = input.read(buf)
							if (n < 0) break
							out.write(buf, 0, n)
							total += n
							if (total - last > 8L * 1024 * 1024) { last = total; onProgress("正在下载 $fileName… ${total / 1024 / 1024} MB") }
						}
						out.fd.sync()
					}
				}
				if (!part.renameTo(target)) return false
				return true
			} catch (e: Throwable) {
				if (e is kotlinx.coroutines.CancellationException) throw e
				Log.w(TAG, "download from $mirror failed", e)
			}
		}
		return false
	}

	private fun pointProjectsAt(context: Context, distName: String, zip: File): Boolean {
		var ok = true
		val projects = projectsDir().listFiles()?.filter { it.isDirectory }.orEmpty()
		for (project in projects) {
			if (wantedDist(project) != distName) continue
			val props = File(project, "gradle/wrapper/gradle-wrapper.properties")
			val backup = File(props.path + ".bak")
			runCatching {
				if (!backup.isFile) props.copyTo(backup, overwrite = true)
				props.writeText("distributionUrl=file\\://${zip.path}\n")
			}.onFailure { ok = false; Log.w(TAG, "cannot rewrite ${props.path}", it) }
		}
		return ok
	}
}
