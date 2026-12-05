package io.github.jackwener.dsh.ui

import android.os.Bundle

/**
 * The same chat in a floating window -- what the editor's AI button opens, so the project stays
 * visible behind the conversation. Sized here rather than in the theme: a dialog theme alone gives
 * a box far too small for a conversation.
 */
class DshChatPopupActivity : DshChatActivity() {
	override fun onStart() {
		super.onStart()
		val metrics = resources.displayMetrics
		window?.setLayout(
			(metrics.widthPixels * 0.94f).toInt(),
			(metrics.heightPixels * 0.86f).toInt(),
		)
	}
}
