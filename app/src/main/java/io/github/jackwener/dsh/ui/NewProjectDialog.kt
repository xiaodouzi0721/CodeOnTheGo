package io.github.jackwener.dsh.ui

import android.app.Activity
import android.widget.EditText
import android.widget.LinearLayout
import java.io.File

/**
 * 「创建新项目」 as one dialog, shared by the main screen's action and the assistant's settings.
 *
 * The IDE's own wizard lists templates it downloads, and on this build that list is empty, so tapping
 * 创建新项目 opened a blank page. This asks for a name, then a language, and writes a project that
 * builds offline (see [io.github.jackwener.dsh.core.ide.NewProject]).
 */
object NewProjectDialog {

	fun show(activity: Activity) {
		val setting = io.github.jackwener.dsh.core.ide.NewProject
		if (!setting.canWrite(activity)) {
			DshDialogs.show(
				activity,
				"创建新项目",
				"需要「所有文件访问」权限才能写到 /sdcard/CodeOnTheGoProjects。\n\n去系统设置 → 应用 → DSH Studio → 权限里允许后重试。",
			)
			return
		}
		val density = activity.resources.displayMetrics.density
		val name = EditText(activity).apply {
			hint = "项目名，例如 HelloWorld"
			setSingleLine(true)
		}
		val box = LinearLayout(activity).apply {
			orientation = LinearLayout.VERTICAL
			setPadding((18 * density).toInt(), (6 * density).toInt(), (18 * density).toInt(), (6 * density).toInt())
		}
		box.addView(name)
		DshDialogs.show(activity, "创建新项目", content = box)
		val actions = listOf("Java（Empty Activity）", "Kotlin（Empty Activity）", "取消")
		DshDialogs.choose(activity, "用什么语言？", actions) { index ->
			if (index >= 2) return@choose
			val language = if (index == 0) io.github.jackwener.dsh.core.ide.NewProject.Language.JAVA
			else io.github.jackwener.dsh.core.ide.NewProject.Language.KOTLIN
			val typed = name.text?.toString()?.trim().orEmpty().ifBlank { "HelloWorld" }
			val dist = File(activity.filesDir, "home/.gradle/dists-local/gradle-9.1.0-bin.zip")
			io.github.jackwener.dsh.core.ide.NewProject.create(typed, language, dist).fold(
				{ dir ->
					DshDialogs.show(
						activity,
						"创建新项目",
						"已创建 ${dir.name}\n${dir.path}\n\n用 IDE 打开它就能构建（AGP 8.7.3 + 本地 Gradle 9.1，离线）。",
					)
				},
				{ e -> DshDialogs.show(activity, "创建新项目", "创建失败：" + (e.message ?: e.javaClass.simpleName)) },
			)
		}
	}
}
