package io.github.jackwener.dsh

/**
 * Stand-in for DSH's generated `BuildConfig`. The merged app ships under CodeOnTheGo's
 * namespace, so the fields DSH's code reads are declared here with the same names.
 */
object BuildConfig {
    const val APPLICATION_ID: String = "com.itsaky.androidide.dshstudio"
    const val DEBUG: Boolean = true
    const val VERSION_NAME: String = "1.0.0-dshstudio"
    const val VERSION_CODE: Long = 10000L
    const val SHIZUKU_VERSION: String = ""
    const val SHIZUKU_VERSION_CODE: Long = 0L
}
