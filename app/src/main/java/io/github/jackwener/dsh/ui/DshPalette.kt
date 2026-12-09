package io.github.jackwener.dsh.ui

import android.content.Context
import android.content.res.Configuration
import android.graphics.Typeface
import android.view.View
import android.view.ViewGroup
import android.widget.TextView
import androidx.core.content.res.ResourcesCompat

/**
 * The look the AI pages share with the IDE: the bundled Atkinson Hyperlegible font and a palette that
 * follows the system dark mode. The screens are built in code, so they cannot rely on a layout theme
 * alone — everything colour- and font-related goes through here.
 */
object DshPalette {

	/** True when the system (or the IDE's night setting) asks for dark surfaces. */
	fun dark(context: Context): Boolean =
		(context.resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK) ==
			Configuration.UI_MODE_NIGHT_YES

	fun bg(context: Context): Int = if (dark(context)) 0xFF0F1215.toInt() else 0xFFFFFFFF.toInt()
	fun surface(context: Context): Int = if (dark(context)) 0xFF171B20.toInt() else 0xFFFFFFFF.toInt()
	fun surfaceAlt(context: Context): Int = if (dark(context)) 0xFF1B2027.toInt() else 0xFFFAFBFC.toInt()
	fun text(context: Context): Int = if (dark(context)) 0xFFECEEF1.toInt() else 0xFF111418.toInt()
	fun textStrong(context: Context): Int = if (dark(context)) 0xFFF2F5F9.toInt() else 0xFF0B1F3A.toInt()
	fun textDim(context: Context): Int = if (dark(context)) 0xFF9BA3AE.toInt() else 0xFF6B7280.toInt()
	fun textFaint(context: Context): Int = if (dark(context)) 0xFF7E8792.toInt() else 0xFF8A9099.toInt()
	fun accentSoft(context: Context): Int = if (dark(context)) 0xFF23304F.toInt() else 0xFFF1F4FF.toInt()
	fun divider(context: Context): Int = if (dark(context)) 0xFF262C33.toInt() else 0xFFF0F2F5.toInt()
	fun error(context: Context): Int = if (dark(context)) 0xFFFF8A80.toInt() else 0xFFD93025.toInt()

	// Day → night remapping for the colours the screens were written with: the pages are built in code
	// from a handful of literals, so one pass over the finished tree beats touching every call site.
	private val TEXT_MAP = mapOf(
		0xFF111418.toInt() to 0xFFECEEF1.toInt(),
		0xFF0B1F3A.toInt() to 0xFFF2F5F9.toInt(),
		0xFF12161C.toInt() to 0xFFECEEF1.toInt(),
		0xFF1B2A41.toInt() to 0xFFE6E9EE.toInt(),
		0xFF6B7280.toInt() to 0xFF9BA3AE.toInt(),
		0xFF8A9099.toInt() to 0xFF7E8792.toInt(),
		0xFF9AA1AA.toInt() to 0xFF8B939D.toInt(),
		0xFF5B6472.toInt() to 0xFFA8B0BA.toInt(),
		0xFF4B5563.toInt() to 0xFFA8B0BA.toInt(),
		0xFF78808C.toInt() to 0xFF9BA3AE.toInt(),
		0xFFD93025.toInt() to 0xFFFF8A80.toInt(),
		0xFF7A5300.toInt() to 0xFFE7C069.toInt(),
		0xFF22A06B.toInt() to 0xFF3DD68C.toInt(),
	)

	private val FILL_MAP = mapOf(
		0xFFFFFFFF.toInt() to 0xFF171B20.toInt(),
		0xFFFAFBFC.toInt() to 0xFF1B2027.toInt(),
		0xFFF8F9FA.toInt() to 0xFF1B2027.toInt(),
		0xFFF1F3F5.toInt() to 0xFF232A32.toInt(),
		0xFFEDF2FF.toInt() to 0xFF23304F.toInt(),
		0xFFE6E9EF.toInt() to 0xFF262C33.toInt(),
		0xFFE3E5E8.toInt() to 0xFF262C33.toInt(),
		0xFFF0F2F5.toInt() to 0xFF262C33.toInt(),
		0xFFFFFBEB.toInt() to 0xFF2B2517.toInt(),
	)

	private fun font(context: Context, bold: Boolean): Typeface? = runCatching {
		ResourcesCompat.getFont(
			context,
			if (bold) com.itsaky.androidide.R.font.atkinson_hyperlegible_bold
			else com.itsaky.androidide.R.font.atkinson_hyperlegible_regular,
		)
	}.getOrNull()

	/**
	 * Font + night colours for a finished screen. Call once the content view exists.
	 */
	/**
	 * The assistant's screens follow the IDE's palette (Material 3 colours from the resources module)
	 * rather than their own hand-picked greys: 设置/扩展/自动化/轨迹 then look like the rest of
	 * Code on the Go. The literal colours the screens were written with are mapped onto the theme
	 * colours here, in one pass, so no call site has to change. Runs for day and night alike — the
	 * resources themselves are night-aware.
	 */
	fun apply(root: View) {
		applyFont(root)
		applyIdeColors(root)
		if (dark(root.context)) recolorForNight(root)
	}

	private fun ide(context: Context, name: String): Int? = runCatching {
		val id = context.resources.getIdentifier(name, "color", context.packageName)
		if (id == 0) null else androidx.core.content.ContextCompat.getColor(context, id)
	}.getOrNull()

	/** literal the screens use → Material 3 colour name in the IDE theme */
	private val IDE_MAP = mapOf(
		0xFFFFFFFF.toInt() to "md_theme_light_surface",
		0xFFFAFBFC.toInt() to "md_theme_light_background",
		// Page backgrounds stay near-white: surfaceVariant in this theme is a pale lavender (#E7E0EC)
		// and made whole screens look purple.
		0xFFF7F8FA.toInt() to "md_theme_light_background",
		0xFFF1F3F5.toInt() to "md_theme_light_surfaceVariant",
		0xFFF0F2F5.toInt() to "md_theme_light_outlineVariant",
		0xFFE6E9EF.toInt() to "md_theme_light_outlineVariant",
		0xFFE9EDF2.toInt() to "md_theme_light_outlineVariant",
		0xFF0B1F3A.toInt() to "md_theme_light_onSurface",
		0xFF111418.toInt() to "md_theme_light_onSurface",
		// Secondary text: the theme's own greys (#79747E outline / #49454F onSurfaceVariant) read as
		// purple-grey next to the rest of the IDE, which is exactly the tone the IDE itself uses.
		0xFF6B7280.toInt() to "md_theme_light_outline",
		0xFF8A9099.toInt() to "md_theme_light_outline",
		0xFF4D6BFE.toInt() to "md_theme_light_primary",
		// Status colours keep their meaning (green done, red failed); only the chrome follows the theme.
		0xFFEDF2FF.toInt() to "md_theme_light_primaryContainer",
	)

	private fun applyIdeColors(root: View) {
		fun visit(view: View) {
			if (view is TextView) {
				IDE_MAP[view.currentTextColor]?.let { name -> ide(view.context, name)?.let { view.setTextColor(it) } }
			}
			when (val bg = view.background) {
				is android.graphics.drawable.ColorDrawable ->
					IDE_MAP[bg.color]?.let { name -> ide(view.context, name)?.let { view.setBackgroundColor(it) } }
				is android.graphics.drawable.GradientDrawable -> runCatching {
					val day = bg.color?.defaultColor ?: return@runCatching
					IDE_MAP[day]?.let { name -> ide(view.context, name)?.let { bg.setColor(it) } }
				}
				else -> Unit
			}
			if (view is ViewGroup) {
				for (i in 0 until view.childCount) visit(view.getChildAt(i))
			}
		}
		visit(root)
	}

	/**
	 * Sets the bundled font on every text view under [root], keeping the weight the screen asked for
	 * (a bold title stays bold).
	 */
	fun applyFont(root: View) {
		val context = root.context
		val regular = font(context, bold = false)
		val bold = font(context, bold = true)
		fun visit(view: View) {
			if (view is TextView) {
				val wantBold = (view.typeface?.style ?: Typeface.NORMAL) and Typeface.BOLD != 0
				val face = if (wantBold) bold else regular
				if (face != null) {
					view.typeface = Typeface.create(face, if (wantBold) Typeface.BOLD else Typeface.NORMAL)
				}
			}
			if (view is ViewGroup) {
				for (i in 0 until view.childCount) visit(view.getChildAt(i))
			}
		}
		visit(root)
	}

	/** Night colours for a view tree — for content added after the screen is built. */
	fun recolorForNight(root: View) {
		if (!dark(root.context)) return
		fun visit(view: View) {
			if (view is TextView) TEXT_MAP[view.currentTextColor]?.let { view.setTextColor(it) }
			recolorBackground(view)
			if (view is ViewGroup) {
				for (i in 0 until view.childCount) visit(view.getChildAt(i))
			}
		}
		visit(root)
	}

	private fun recolorBackground(view: View) {
		when (val bg = view.background) {
			is android.graphics.drawable.ColorDrawable -> {
				val night = FILL_MAP[bg.color] ?: return
				view.setBackgroundColor(night)
			}
			is android.graphics.drawable.GradientDrawable -> {
				val day = runCatching { bg.color?.defaultColor }.getOrNull() ?: return
				val night = FILL_MAP[day] ?: return
				runCatching { bg.setColor(night) }
			}
			else -> Unit
		}
	}
}
