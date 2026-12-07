package io.github.jackwener.dsh.core.engine

import android.content.Context
import android.system.Os
import java.io.File
import java.util.zip.ZipInputStream

/** Unpacks assets/engine.zip into files/engine/<sha> once per engine build. Runs in :engine. */
object EngineInstaller {
    fun install(context: Context): File {
        val sha = context.assets.open("engine.sha256").bufferedReader().readText().trim().take(16)
        val root = File(context.filesDir, "engine")
        val dir = File(root, sha)
        val marker = File(dir, ".installed")
        if (!marker.exists()) {
            root.listFiles()?.filter { it.name != sha }?.forEach { it.deleteRecursively() }
            dir.deleteRecursively()
            dir.mkdirs()
            ZipInputStream(context.assets.open("engine.zip").buffered()).use { zip ->
                generateSequence { zip.nextEntry }.forEach { e ->
                    val out = File(dir, e.name).canonicalFile
                    require(out.path.startsWith(dir.canonicalPath)) { "bad entry ${e.name}" }
                    if (e.isDirectory) out.mkdirs() else {
                        out.parentFile?.mkdirs()
                        out.outputStream().use { zip.copyTo(it) }
                    }
                }
            }
            marker.writeText(sha)
        }
        patchHardlinkFallback(dir)
        linkTools(context)
        return dir
    }

    /**
     * dsh publishes a *newly created* file with a hard link (`link(2)`) when the fs-observation
     * policy asks for "create if absent". Some OEM SELinux policies — MIUI's among them — deny
     * `link(2)` for app data, so `write` of a new file failed with EACCES and the model had to fall
     * back to shell redirection. This teaches that one function to publish with an exclusive create
     * (`wx`) instead, which keeps both the no-clobber guarantee and the read-before-overwrite policy.
     *
     * Idempotent, and a silent no-op when a future engine changes that line.
     */
    private fun patchHardlinkFallback(dir: File) {
        val f = File(dir, "node_modules/@deepseek-ai/dsh-fs-local/lib/index.js")
        if (!f.isFile) return
        val text = runCatching { f.readText() }.getOrNull() ?: return
        if (text.contains(MARKER)) return
        val from = "\tconst linkFile = internals.linkFile ?? link;"
        if (!text.contains(from)) return
        val js = "\t// " + MARKER + ": OEM SELinux policies can deny link(2) in app data; publish a new\n" +
            "\t// file with an exclusive create instead, which cannot clobber a concurrent writer.\n" +
            "\tconst linkFile = internals.linkFile ?? ((from, to) => link(from, to).catch(async (error) => {\n" +
            "\t\tconst code = error && error.code ? error.code : '';\n" +
            "\t\tif (code !== 'EACCES' && code !== 'EPERM' && code !== 'ENOTSUP' && code !== 'ENOSYS') throw error;\n" +
            "\t\tconst target = await open(to, 'wx', 384);\n" +
            "\t\ttry { await target.writeFile(await readFile(from)); await target.sync(); }\n" +
            "\t\tcatch (writeError) { await target.close(); await rm(to, { force: true }); throw writeError; }\n" +
            "\t\tawait target.close();\n" +
            "\t}));"
        // Atomic replace: a half-written index.js would stop the engine from importing anything, and the
        // .installed marker would keep it from being unpacked again.
        val tmp = File(f.parentFile, f.name + ".new")
        runCatching {
            tmp.writeText(text.replace(from, js))
            if (!tmp.renameTo(f)) throw java.io.IOException("could not replace ${f.path}")
        }.onFailure {
            runCatching { tmp.delete() }
            android.util.Log.w("EngineInstaller", "hardlink fallback patch skipped", it)
        }
    }

    /** files/bin holds symlinks to executables shipped as lib*.so (the only exec-allowed location). */
    private fun linkTools(context: Context) {
        val bin = File(context.filesDir, "bin").apply { mkdirs() }
        val nativeDir = context.applicationInfo.nativeLibraryDir
        mapOf("rg" to "librg.so", "node" to "libdshnode.so").forEach { (name, lib) ->
            val link = File(bin, name)
            val target = File(nativeDir, lib)
            if (!target.exists()) return@forEach
            runCatching { if (Os.readlink(link.path) == target.path) return@forEach }
            link.delete()
            Os.symlink(target.path, link.path)
        }
    }

    private const val MARKER = "dsh-android:hardlink-fallback"
}
