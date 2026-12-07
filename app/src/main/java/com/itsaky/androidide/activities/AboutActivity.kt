package com.itsaky.androidide.activities

import android.graphics.drawable.GradientDrawable
import android.os.Bundle
import android.view.Gravity
import android.view.View
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import com.itsaky.androidide.R
import com.itsaky.androidide.app.EdgeToEdgeIDEActivity
import com.itsaky.androidide.databinding.ActivityAboutBinding
import com.itsaky.androidide.utils.BasicBuildInfo

/**
 * About screen. This build is a merge of two open-source projects, so the page leads with what it
 * is and then credits both upstreams with their avatars and links -- no old developer identities
 * from either fork.
 */
class AboutActivity : EdgeToEdgeIDEActivity() {

	@Suppress("ktlint:standard:backing-property-naming")
	private var _binding: ActivityAboutBinding? = null
	private val binding: ActivityAboutBinding
		get() = checkNotNull(_binding) { "Activity has been destroyed" }

	override fun bindLayout(): View {
		_binding = ActivityAboutBinding.inflate(layoutInflater)
		return _binding!!.root
	}

	override fun onCreate(savedInstanceState: Bundle?) {
		super.onCreate(savedInstanceState)
		binding.aboutVersion?.text = BasicBuildInfo.formatVersion()
		binding.aboutContact?.setOnClickListener {
			runCatching {
				startActivity(
					android.content.Intent(
						android.content.Intent.ACTION_SENDTO,
						android.net.Uri.parse("mailto:1377188017@qq.com"),
					),
				)
			}
		}
		addUpstream(
			R.drawable.avatar_adfa,
			getString(R.string.about_upstream_cotg),
			getString(R.string.about_upstream_cotg_by),
			"https://github.com/appdevforall/CodeOnTheGo",
		)
		addUpstream(
			R.drawable.avatar_jackwener,
			getString(R.string.about_upstream_dsh),
			getString(R.string.about_upstream_dsh_by),
			"https://github.com/jackwener/DSH-Android",
		)
	}

	private fun openUrl(url: String) {
		runCatching {
			startActivity(android.content.Intent(android.content.Intent.ACTION_VIEW, android.net.Uri.parse(url)))
		}
	}

	/** One credit row: round avatar, project name, author, and the repository it links to. */
	private fun addUpstream(avatarRes: Int, title: String, subtitle: String, url: String) {
		val row = LinearLayout(this).apply {
			orientation = LinearLayout.HORIZONTAL
			gravity = Gravity.CENTER_VERTICAL
			setPadding(16, 14, 16, 14)
			background = GradientDrawable().apply {
				cornerRadius = 28f
				setColor(0xFFFFFFFF.toInt())
				setStroke(2, 0xFFE6E9EF.toInt())
			}
			setOnClickListener { openUrl(url) }
		}
		val avatar = ImageView(this).apply {
			setImageResource(avatarRes)
			contentDescription = title
		}
		row.addView(avatar, LinearLayout.LayoutParams(56, 56).apply { marginEnd = 16 })

		val texts = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
		texts.addView(TextView(this).apply {
			text = title
			textSize = 15f
			setTextColor(0xFF0B1F3A.toInt())
			setTypeface(typeface, android.graphics.Typeface.BOLD)
		})
		texts.addView(TextView(this).apply {
			text = subtitle
			textSize = 12.5f
			setTextColor(0xFF6B7280.toInt())
		})
		row.addView(texts, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))

		row.addView(TextView(this).apply {
			text = "›"
			textSize = 22f
			setTextColor(0xFF9CA3AF.toInt())
			setPadding(8, 0, 4, 0)
		})

		binding.aboutThanksContainer?.addView(row, LinearLayout.LayoutParams(
			LinearLayout.LayoutParams.MATCH_PARENT,
			LinearLayout.LayoutParams.WRAP_CONTENT,
		).apply { bottomMargin = 12 })
	}
}
