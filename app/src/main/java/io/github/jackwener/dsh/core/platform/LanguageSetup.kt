package io.github.jackwener.dsh.core.platform

import android.app.Activity
import android.app.Dialog
import android.content.Context
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.util.TypedValue
import android.view.Gravity
import android.view.ViewGroup
import android.view.Window
import android.widget.LinearLayout
import android.widget.TextView
import androidx.core.content.edit

/**
 * 首次进入时选中文还是英文 (one dialog, before anything else is drawn); the choice is stored here and
 * applied through [AppLanguage], the same place 偏好设置 → 语言 writes. Android re-creates the activities
 * with the new locale, so the whole app — menus, settings, the update log — follows it from then on.
 */
object LanguageSetup {
	private const val PREFS = "app_language"
	private const val KEY_ASKED = "asked"

	/** The user answered the dialog once (the splash never asks again). */
	fun prompted(context: Context): Boolean =
		context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getBoolean(KEY_ASKED, false)

	/** The very first start of this install: nothing on screen yet. */
	fun needed(context: Context): Boolean = !prompted(context)

	/**
	 * The language the app runs in now: "zh" / "en", or null when following the system. Read from
	 * AppCompat, the same store 偏好设置 → 通用 → 语言 writes (autoStoreLocales is on), so the two
	 * switches can never disagree.
	 */
	fun current(context: Context): String? =
		androidx.appcompat.app.AppCompatDelegate.getApplicationLocales()
			.takeIf { !it.isEmpty }
			?.get(0)?.language

	/** The picker's own labels, the same order as [AppLanguage.supported]. */
	fun label(tag: String): String = when (java.util.Locale.forLanguageTag(tag).language) {
		"zh" -> "简体中文"
		"en" -> "English"
		else -> java.util.Locale.forLanguageTag(tag).getDisplayName(java.util.Locale.getDefault())
	}

	/**
	 * Chooses [tag] (null = follow the system). AppCompat stores it (autoStoreLocales) and re-creates
	 * the screens itself; every resource — the IDE's own strings and the DSH screens through
	 * [DshLang] — follows at once.
	 */
	fun choose(activity: Activity, tag: String?) {
		activity.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit(commit = true) { putBoolean(KEY_ASKED, true) }
		val locales = if (tag == null) androidx.core.os.LocaleListCompat.getEmptyLocaleList()
			else androidx.core.os.LocaleListCompat.forLanguageTags(tag)
		androidx.appcompat.app.AppCompatDelegate.setApplicationLocales(locales)
	}

	/** The first-start dialog. [onDone] runs after the choice (the caller re-creates itself). */
	fun show(activity: Activity, onDone: () -> Unit = {}) {
		val d = activity.resources.displayMetrics.density
		val card = LinearLayout(activity).apply {
			orientation = LinearLayout.VERTICAL
			setPadding((22 * d).toInt(), (20 * d).toInt(), (22 * d).toInt(), (16 * d).toInt())
		}
		card.addView(TextView(activity).apply {
			text = "选择语言 · Choose a language"
			setTextSize(TypedValue.COMPLEX_UNIT_SP, 17f)
			setTextColor(0xFF111418.toInt())
			setTypeface(typeface, Typeface.BOLD)
		})
		card.addView(TextView(activity).apply {
			text = "之后可以在「偏好设置 → 语言」里修改。\nYou can change this later in Preferences → Language."
			setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
			setTextColor(0xFF6B7280.toInt())
			setPadding(0, (6 * d).toInt(), 0, (14 * d).toInt())
		})
		val dialog = Dialog(activity).apply { requestWindowFeature(Window.FEATURE_NO_TITLE) }
		fun pick(tag: String) {
			runCatching { dialog.dismiss() }
			choose(activity, tag)
			runCatching { onDone() }
		}
		card.addView(option(activity, "简体中文", "Chinese (Simplified)") { pick("zh") })
		card.addView(option(activity, "English", "英语（English）") { pick("en") })
		dialog.setContentView(card, ViewGroup.LayoutParams(
			(280 * d).toInt(), ViewGroup.LayoutParams.WRAP_CONTENT,
		))
		dialog.setCancelable(false)
		runCatching {
			dialog.window?.setBackgroundDrawable(GradientDrawable().apply {
				cornerRadius = 18f * d
				setColor(Color.WHITE)
			})
		}
		dialog.show()
	}

	private fun option(activity: Activity, title: String, sub: String, onClick: () -> Unit): TextView {
		val d = activity.resources.displayMetrics.density
		return TextView(activity).apply {
			text = "$title\n$sub"
			setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f)
			setTextColor(0xFF111418.toInt())
			gravity = Gravity.CENTER_VERTICAL
			setPadding((14 * d).toInt(), (11 * d).toInt(), (14 * d).toInt(), (11 * d).toInt())
			background = GradientDrawable().apply {
				cornerRadius = 12f * d
				setColor(0xFFF4F6F8.toInt())
				setStroke(1, 0xFFE3E5E8.toInt())
			}
			isClickable = true
			setOnClickListener { onClick() }
			layoutParams = LinearLayout.LayoutParams(
				ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT,
			).apply { bottomMargin = (8 * d).toInt() }
		}
	}
}
