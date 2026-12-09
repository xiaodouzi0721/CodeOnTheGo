package io.github.jackwener.dsh.ui

import android.app.Dialog
import android.content.Context
import android.graphics.Color
import android.graphics.drawable.ColorDrawable
import android.graphics.drawable.GradientDrawable
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.Window
import android.widget.LinearLayout
import android.widget.TextView

/**
 * One modern dialog for the assistant's screens: a rounded card, a clear title, an optional message,
 * arbitrary content and pill buttons. The AppCompat dialogs are flat and small; these screens are
 * mostly read on a phone, so a card with real spacing and one filled primary action reads better.
 */
object DshDialogs {

    private const val ACCENT = 0xFF4D6BFE.toInt()
    private const val TITLE = 0xFF0B1F3A.toInt()
    private const val BODY = 0xFF4B5563.toInt()
    private const val MUTED = 0xFF6B7280.toInt()

    fun show(
        context: Context,
        title: String?,
        message: String? = null,
        content: View? = null,
        buttons: List<Pair<String, (() -> Unit)?>> = listOf("确定" to null),
    ): Dialog {
        val density = context.resources.displayMetrics.density
        fun dp(v: Int) = (v * density).toInt()

        val card = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(22), dp(20), dp(22), dp(12))
            background = GradientDrawable().apply {
                cornerRadius = dp(26).toFloat()
                setColor(0xFFFFFFFF.toInt())
            }
        }
        title?.let {
            card.addView(TextView(context).apply {
                text = it
                textSize = 17f
                setTextColor(TITLE)
                setTypeface(typeface, android.graphics.Typeface.BOLD)
            })
        }
        message?.takeIf { it.isNotBlank() }?.let {
            card.addView(TextView(context).apply {
                text = it
                textSize = 13f
                setTextColor(BODY)
                setLineSpacing(dp(3).toFloat(), 1.15f)
                setPadding(0, if (title != null) dp(8) else 0, 0, 0)
            })
        }
        content?.let {
            card.addView(it, LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT,
            ).apply { topMargin = dp(14) })
        }

        val dialog = Dialog(context)
        dialog.requestWindowFeature(Window.FEATURE_NO_TITLE)
        dialog.setContentView(card)
        dialog.window?.let { w ->
            w.setBackgroundDrawable(ColorDrawable(Color.TRANSPARENT))
            w.setLayout((context.resources.displayMetrics.widthPixels * 0.88f).toInt(), ViewGroup.LayoutParams.WRAP_CONTENT)
            w.setDimAmount(0.35f)
            w.addFlags(Window.FEATURE_NO_TITLE)
        }

        if (buttons.isNotEmpty()) {
            val row = LinearLayout(context).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.END
                setPadding(0, dp(14), 0, dp(6))
            }
            buttons.forEachIndexed { index, (label, action) ->
                val primary = index == 0 && buttons.size > 1
                row.addView(TextView(context).apply {
                    text = label
                    textSize = 14f
                    setTypeface(typeface, android.graphics.Typeface.BOLD)
                    gravity = Gravity.CENTER
                    setPadding(dp(16), dp(10), dp(16), dp(10))
                    if (primary) {
                        setTextColor(Color.WHITE)
                        background = GradientDrawable().apply {
                            cornerRadius = dp(22).toFloat()
                            setColor(ACCENT)
                        }
                    } else {
                        setTextColor(MUTED)
                        background = GradientDrawable().apply {
                            cornerRadius = dp(22).toFloat()
                            setColor(0xFFF2F4F8.toInt())
                        }
                    }
                    setOnClickListener {
                        dialog.dismiss()
                        action?.invoke()
                    }
                }, LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT,
                ).apply { marginStart = dp(8) })
            }
            card.addView(row, LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT,
            ))
        }
		// The dialog was built and returned but never shown: every caller ignores the return value, so
		// 余额/用量/引擎/工作区/远程/模型 all looked like dead rows. Showing it here is the whole fix.
		runCatching { dialog.show() }.onFailure { android.util.Log.w("DshDialogs", "show failed", it) }
		return dialog
	}
    /** A single-choice list with the current entry marked; [picked] gets the index. */
    fun choose(
        context: Context,
        title: String,
        items: List<String>,
        checkedIndex: Int = -1,
        picked: (Int) -> Unit,
    ): Dialog {
        val density = context.resources.displayMetrics.density
        fun dp(v: Int) = (v * density).toInt()
        var dialogRef: Dialog? = null
        val list = LinearLayout(context).apply { orientation = LinearLayout.VERTICAL }
        items.forEachIndexed { index, label ->
            val row = LinearLayout(context).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                setPadding(dp(10), dp(13), dp(10), dp(13))
            }
            row.addView(TextView(context).apply {
                text = if (index == checkedIndex) "✓" else ""
                textSize = 15f
                gravity = Gravity.CENTER
                setTextColor(ACCENT)
                width = dp(26)
            })
            row.addView(TextView(context).apply {
                text = label
                textSize = 14.5f
                setTextColor(if (index == checkedIndex) ACCENT else TITLE)
                if (index == checkedIndex) setTypeface(typeface, android.graphics.Typeface.BOLD)
            }, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
            row.setOnClickListener {
                dialogRef?.dismiss()
                picked(index)
            }
            list.addView(row, LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT,
            ))
            if (index != items.lastIndex) {
                list.addView(View(context).apply { setBackgroundColor(0xFFEDEFF3.toInt()) },
                    LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 1))
            }
        }
        val dialog = show(context, title, content = list, buttons = listOf("取消" to null))
        dialogRef = dialog
        return dialog
    }
}
