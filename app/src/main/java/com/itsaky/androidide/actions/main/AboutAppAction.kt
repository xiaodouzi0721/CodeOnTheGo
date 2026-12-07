package com.itsaky.androidide.actions.main

import android.content.Context
import android.content.Intent
import android.graphics.drawable.Drawable
import androidx.core.content.ContextCompat
import com.itsaky.androidide.R
import com.itsaky.androidide.actions.ActionData
import com.itsaky.androidide.actions.ActionItem
import com.itsaky.androidide.activities.AboutActivity

/**
 * Opens the About screen (product info, credits, contact). Sits at the end of the main menu.
 */
class AboutAppAction(context: Context) : ActionItem {

	override val id: String = ID

	companion object {
		const val ID = "ide.main.about"
	}

	override var label: String = context.getString(R.string.about)
	override var visible: Boolean = true
	override var enabled: Boolean = true
	override var icon: Drawable? = ContextCompat.getDrawable(context, R.drawable.dsw_info_outline)
	override var requiresUIThread: Boolean = true
	override var location: ActionItem.Location = ActionItem.Location.MAIN_SCREEN
	override val order: Int = 20

	override fun prepare(data: ActionData) {
		super.prepare(data)
		visible = data.get(Context::class.java) != null
	}

	override suspend fun execAction(data: ActionData): Any {
		val context = data.get(Context::class.java) ?: return false
		context.startActivity(Intent(context, AboutActivity::class.java))
		return true
	}
}
