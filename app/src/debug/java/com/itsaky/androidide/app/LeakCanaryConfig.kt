package com.itsaky.androidide.app

/**
 * LeakCanary is not shipped in this product build (its launcher icon showed up next to the app's
 * own). The hook stays so the shared application loader keeps compiling.
 */
internal object LeakCanaryConfig {
	fun applyFromFeatureFlags() {}
}
