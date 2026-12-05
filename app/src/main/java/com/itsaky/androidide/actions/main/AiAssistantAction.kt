package com.itsaky.androidide.actions.main

import android.content.Context
import android.content.Intent
import android.graphics.drawable.Drawable
import androidx.core.content.ContextCompat
import com.itsaky.androidide.R
import com.itsaky.androidide.actions.ActionData
import com.itsaky.androidide.actions.ActionItem
import com.itsaky.androidide.actions.markInvisible
import io.github.jackwener.dsh.ui.DshChatActivity

/**
 * Opens the AI assistant: DSH's engine wrapped in a plain chat screen. This is the merged app's
 * "AI on top of the IDE" entry point.
 */
class AiAssistantAction(context: Context) : ActionItem {

	override val id: String = ID

	companion object {
		const val ID = "ide.main.ai"
	}

	override var label: String = context.getString(R.string.dsh_ai_assistant)
	override var visible: Boolean = true
	override var enabled: Boolean = true
	override var icon: Drawable? = ContextCompat.getDrawable(context, R.drawable.cogo_brand_mark)
	override var requiresUIThread: Boolean = true
	override var location: ActionItem.Location = ActionItem.Location.MAIN_SCREEN
	/** Before the project actions: the assistant is the first thing to try in this build. */
	override val order: Int = 0

	override fun prepare(data: ActionData) {
		super.prepare(data)
		if (data.get(Context::class.java) == null) {
			markInvisible()
		}
	}

	override suspend fun execAction(data: ActionData): Any {
		val context = data.get(Context::class.java) ?: return false
		context.startActivity(Intent(context, DshChatActivity::class.java))
		return true
	}
}
