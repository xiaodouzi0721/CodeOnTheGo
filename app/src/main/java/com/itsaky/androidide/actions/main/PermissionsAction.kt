package com.itsaky.androidide.actions.main

import android.content.Context
import android.content.Intent
import android.graphics.drawable.Drawable
import androidx.core.content.ContextCompat
import com.itsaky.androidide.R
import com.itsaky.androidide.actions.ActionData
import com.itsaky.androidide.actions.ActionItem
import com.itsaky.androidide.idetooltips.TooltipTag

/**
 * 权限 (main screen): opens the screen that shows what the assistant is allowed to do on this phone —
 * file access, notifications, accessibility, wireless debugging, Shizuku, root.
 */
class PermissionsAction(context: Context) : ActionItem {

	override val id: String = ID

	companion object {
		const val ID = "ide.main.permissions"
	}

	override var label: String =
		io.github.jackwener.dsh.core.platform.DshLang.t("权限", "Permissions")
	override var visible: Boolean = true
	override var enabled: Boolean = true
	override var icon: Drawable? = ContextCompat.getDrawable(context, R.drawable.ic_settings)
	override var requiresUIThread: Boolean = true
	override var location: ActionItem.Location = ActionItem.Location.MAIN_SCREEN
	override val order: Int = 6

	override fun retrieveTooltipTag(isReadOnlyContext: Boolean): String = TooltipTag.MAIN_PREFERENCES

	override suspend fun execAction(data: ActionData): Any {
		val context = data.get(Context::class.java) ?: return false
		return runCatching {
			context.startActivity(Intent(context, io.github.jackwener.dsh.ui.PermissionsActivity::class.java))
			true
		}.getOrDefault(false)
	}
}
