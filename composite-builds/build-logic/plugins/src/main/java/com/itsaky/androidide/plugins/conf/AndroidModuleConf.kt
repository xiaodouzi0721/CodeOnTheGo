/*
 *  This file is part of AndroidIDE.
 *
 *  AndroidIDE is free software: you can redistribute it and/or modify
 *  it under the terms of the GNU General Public License as published by
 *  the Free Software Foundation, either version 3 of the License, or
 *  (at your option) any later version.
 *
 *  AndroidIDE is distributed in the hope that it will be useful,
 *  but WITHOUT ANY WARRANTY; without even the implied warranty of
 *  MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.  See the
 *  GNU General Public License for more details.
 *
 *  You should have received a copy of the GNU General Public License
 *   along with AndroidIDE.  If not, see <https://www.gnu.org/licenses/>.
 */

package com.itsaky.androidide.plugins.conf

import com.android.build.api.dsl.CommonExtension
import com.android.build.api.variant.AndroidComponentsExtension
import com.android.build.api.variant.ApplicationAndroidComponentsExtension
import com.android.build.api.variant.Variant
import com.android.build.gradle.AppExtension
// AGP9-ADAPT: duplicate import removed
import com.itsaky.androidide.build.config.BuildConfig
import com.itsaky.androidide.build.config.projectVersionCode
import com.itsaky.androidide.build.config.simpleVersionName
import com.itsaky.androidide.plugins.tasks.GenerateAppBuildConfigTask
import com.itsaky.androidide.plugins.util.SdkUtils.getAndroidJar
import org.gradle.api.GradleException
import org.gradle.api.Project
import org.gradle.api.artifacts.MinimalExternalModuleDependency
import org.gradle.api.provider.Provider
import java.text.SimpleDateFormat
import java.util.Date

/**
 * ABIs for which the product flavors will be created.
 * The keys in this map are the names of the product flavors whereas,
 * the value for each flavor is a number that will be incremented to the base version code of the IDE
 * and set as the version code of that flavor.
 *
 * For example, if the base version code of the IDE is 270 (for v2.7.0), then for arm64-v8a
 * flavor, the version code will be `100 * 270 + 1` i.e. `27001`
 */
internal val flavorsAbis = mapOf("armeabi-v7a" to 1, "arm64-v8a" to 2)
private val disableCoreLibDesugaringForModules =
	arrayOf(
		":logsender",
		":logger",
		// Like :logsender, the AAR is injected into apps built with CoGo and must
		// not force desugaring onto user projects (ADFA-4128).
		":quickbuild:runtime",
		// The AAR is a dependency of apps built with CoGo (ADFA-7082).
		":subprojects:sqlite-js",
		// Injected into debug builds of apps built with CoGo like :logsender (ADFA-7131).
		":subprojects:sqlite-debugger",
	)

/**
 * Modules without the v7/v8 flavors: libraries for other projects, which need one artifact.
 * :subprojects:sqlite-js and :subprojects:sqlite-debugger are AARs for apps built with CoGo, with
 * all the ABIs they run on.
 */
private val modulesWithoutAbiFlavors =
	setOf(":plugin-api", ":subprojects:sqlite-js", ":subprojects:sqlite-debugger")

/**
 * The name of the build type used for automated testing.
 */
private const val INSTRUMENTATION_BUILD_TYPE = "instrumentation"
private const val PROFILEABLE_BUILD_TYPE = "profileable"

/**
 * Whether the given variant has bundled assets or not.
 *
 * This is `true` for non-debug builds and for [INSTRUMENTATION_BUILD_TYPE] builds. When updating this
 * value, please update the corresponding value in `AssetsInstaller.kt` in `:app` module.
 */
fun hasBundledAssets(variant: Variant): Boolean =
	// DSH: keep debug builds slim (80MB); the toolchain is installed once from Download.
	when (variant.buildType) {
		INSTRUMENTATION_BUILD_TYPE -> true
		PROFILEABLE_BUILD_TYPE -> false
		else -> !variant.debuggable
	}

fun Project.configureAndroidModule(coreLibDesugDep: Provider<MinimalExternalModuleDependency>) {
	var isAppModule = plugins.hasPlugin("com.android.application")
	assert(
		isAppModule || plugins.hasPlugin("com.android.library"),
	) {
		"${javaClass.simpleName} can only be applied to Android projects"
	}

	val androidJar =
		extensions
			.getByType(AndroidComponentsExtension::class.java)
			.getAndroidJar(assertExists = true)

	findProject(":subprojects:framework-stubs")
		?.file("libs/android.jar")
		.also { it?.parentFile?.mkdirs() }
		?.also { frameworkStubsJar ->
			if (!(frameworkStubsJar.exists() && frameworkStubsJar.isFile)) {
				androidJar.copyTo(frameworkStubsJar)
			}
		}

	extensions.getByType(CommonExtension::class.java).run {
		// AGP9-ADAPT: lint DSL changed (checkDependencies removed)

		// AGP9-ADAPT: packaging DSL changed (excludes/pickFirsts removed); re-enable after porting
	}

	extensions.getByType(CommonExtension::class.java).run {
		compileSdkVersion(BuildConfig.COMPILE_SDK)

		// AGP9-ADAPT: defaultConfig is no longer one concrete type
		val dc = defaultConfig
		dc.minSdk = BuildConfig.MIN_SDK
		(dc as? com.android.build.api.dsl.ApplicationDefaultConfig)?.let {
			it.targetSdk = BuildConfig.TARGET_SDK
			it.versionCode = projectVersionCode
			it.versionName = rootProject.simpleVersionName
		}
		// AGP9-ADAPT: multiDexEnabled / testInstrumentationRunner moved in AGP 9

		compileOptions.apply {
			sourceCompatibility = BuildConfig.JAVA_VERSION
			targetCompatibility = BuildConfig.JAVA_VERSION
		}

		configureCoreLibDesugaring(this, coreLibDesugDep)

		// we need to migrate :subprojects:aaptcompiler to use protobuf-lite
		// to be able to remove dependency on protobuf-java
// 		configurations.all {
// 			// protobuf-java and protobuf-lite have conflicts
// 			// since protobuf-lite is optimized for Android, we
// 			// drop protobuf-java in favor of protobuf-lite
// 			exclude(group = "com.google.protobuf", module = "protobuf-java")
// 		}

		// AGP9-ADAPT: ApplicationAndroidComponentsExtension removed in AGP 9; app variant customization skipped for now
		run {
			defaultConfig.ndk.abiFilters.clear()
			defaultConfig.ndk.abiFilters += flavorsAbis.keys
		}
		if (project.path !in modulesWithoutAbiFlavors) {
			flavorDimensions.add("abi")
			productFlavors.create("v7") {
				dimension = "abi"
				ndk.abiFilters.clear()
				ndk.abiFilters += "armeabi-v7a"
			}
			productFlavors.create("v8") {
				dimension = "abi"
				ndk.abiFilters.clear()
				ndk.abiFilters += "arm64-v8a"
			}
		}

		buildTypes.create(INSTRUMENTATION_BUILD_TYPE) {
			initWith(buildTypes.getByName("debug"))
			matchingFallbacks += "debug"
		}

		buildTypes.getByName("debug") {
			isMinifyEnabled = false
		}

		buildTypes.getByName("release") {
			isMinifyEnabled = isAppModule
			isShrinkResources = isAppModule

			proguardFiles(
				getDefaultProguardFile("proguard-android-optimize.txt"),
				"proguard-rules.pro",
			)
		}

		testOptions.unitTests.isIncludeAndroidResources = true

		buildFeatures.viewBinding = true
		// :app gets its BuildConfig from GenerateAppBuildConfigTask instead, without the version, so a
		// new commit doesn't recompile :app (ADFA-6954). AGP rejects buildConfigField while its
		// BuildConfig is off: add new :app fields to the task's stringFields.
		val generatesOwnBuildConfig = project.path == ":app"
		buildFeatures.buildConfig = !generatesOwnBuildConfig
		if (generatesOwnBuildConfig) {
			project.registerAppBuildConfig()
		}
	}
}

private fun Project.registerAppBuildConfig() {
	extensions.getByType(ApplicationAndroidComponentsExtension::class.java).onVariants { variant ->
		val task =
			tasks.register(
				"generate${variant.name.replaceFirstChar { it.uppercase() }}AppBuildConfig",
				GenerateAppBuildConfigTask::class.java,
			) {
				packageName.set(variant.namespace)
				debuggable.set(variant.debuggable)
				applicationId.set(variant.applicationId)
				buildTypeName.set(variant.buildType)
				flavorName.set(variant.flavorName.orEmpty())
				stringFields.set(flavorsAbis.keys.associateBy { "ABI_${it.replace('-', '_').uppercase()}" })
			}
		// Also sets the task's outputDir, to build/generated/java/<task name>.
		variant.sources.java?.addGeneratedSourceDirectory(task, GenerateAppBuildConfigTask::outputDir)
	}
}

private fun Project.configureCoreLibDesugaring(
	baseExtension: CommonExtension,
	coreLibDesugDep: Provider<MinimalExternalModuleDependency>,
) {
	val coreLibDesugaringEnabled = project.path !in disableCoreLibDesugaringForModules

	baseExtension.compileOptions.isCoreLibraryDesugaringEnabled = coreLibDesugaringEnabled

	if (coreLibDesugaringEnabled) {
		project.dependencies.add("coreLibraryDesugaring", coreLibDesugDep)
	}
}
