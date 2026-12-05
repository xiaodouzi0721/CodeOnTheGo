package io.github.jackwener.dsh

/**
 * Stand-in for DSH's generated `BuildConfig`. The merged app ships under CodeOnTheGo's
 * namespace, so the fields DSH's code reads are declared here with the same names.
 */
object BuildConfig {
    const val APPLICATION_ID: String = "com.itsaky.androidide.dshstudio"
    const val DEBUG: Boolean = true
    const val VERSION_NAME: String = "1.0.0-dshstudio"
    const val VERSION_CODE: Int = 10000
    const val SHIZUKU_VERSION: String = ""
    const val SHIZUKU_VERSION_CODE: Int = 0
}
