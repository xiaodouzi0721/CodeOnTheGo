package io.github.jackwener.dsh.ui

import android.os.Bundle
import android.view.Gravity
import android.widget.LinearLayout
import android.widget.TextView
import androidx.appcompat.app.AppCompatActivity
import androidx.lifecycle.lifecycleScope
import com.itsaky.androidide.R
import dagger.hilt.android.AndroidEntryPoint
import io.github.jackwener.dsh.core.account.AccountRepository
import kotlinx.coroutines.flow.firstOrNull
import kotlinx.coroutines.launch
import javax.inject.Inject

/**
 * DeepSeek account screen: sign in through the browser flow the engine hosts, or sign out. The
 * profile (name, wallet credits) comes from the account projection the engine publishes.
 */
@AndroidEntryPoint
class DshAccountActivity : AppCompatActivity() {

	@Inject lateinit var account: AccountRepository

	private lateinit var body: LinearLayout

	override fun onCreate(savedInstanceState: Bundle?) {
		super.onCreate(savedInstanceState)
		val root = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setBackgroundColor(0xFFFAFBFC.toInt()) }
		val header = LinearLayout(this).apply {
			orientation = LinearLayout.HORIZONTAL
			gravity = Gravity.CENTER_VERTICAL
			setBackgroundColor(0xFF0B1F3A.toInt())
		}
		header.addView(TextView(this).apply {
			text = getString(R.string.dsh_account_title)
			textSize = 17f
			setTextColor(0xFFFFFFFF.toInt())
			setTypeface(typeface, android.graphics.Typeface.BOLD)
			setPadding(18, 18, 18, 18)
		})
		root.addView(header)
		body = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(16, 16, 16, 16) }
		root.addView(android.widget.ScrollView(this).apply { addView(body) },
			LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f))
		setContentView(root)
		account.refresh()
		reload()
	}

	private fun reload() {
		lifecycleScope.launch {
			val st = account.state.firstOrNull()
			body.removeAllViews()
			val signedIn = st?.signedIn == true
			actionRow(
				if (signedIn) getString(R.string.dsh_account_sign_out) else getString(R.string.dsh_account_sign_in),
				if (signedIn) getString(R.string.dsh_account_signed_in_as, st?.cached?.name ?: "DeepSeek")
				else getString(R.string.dsh_account_hint),
			) {
				lifecycleScope.launch {
					if (signedIn) {
						runCatching { account.signOut() }
					} else {
						runCatching { account.startSignIn() }
						runCatching { account.authorizeUrl()?.let { url ->
							startActivity(android.content.Intent(android.content.Intent.ACTION_VIEW, android.net.Uri.parse(url)))
						} }
					}
					reload()
				}
			}
			if (signedIn) {
				st?.cached?.let { a ->
					actionRow(getString(R.string.dsh_account_profile), a.name ?: "", null)
				}
			}
		}
	}

	private fun actionRow(title: String, detail: String, onClick: (() -> Unit)?) {
		val box = LinearLayout(this).apply {
			orientation = LinearLayout.VERTICAL
			setPadding(18, 16, 18, 16)
			background = android.graphics.drawable.GradientDrawable().apply {
				cornerRadius = 26f
				setColor(0xFFFFFFFF.toInt())
				setStroke(2, 0xFFE6E9EF.toInt())
			}
			if (onClick != null) setOnClickListener { onClick() }
		}
		box.addView(TextView(this).apply {
			text = title
			textSize = 15.5f
			setTextColor(0xFF0B1F3A.toInt())
			setTypeface(typeface, android.graphics.Typeface.BOLD)
		})
		if (detail.isNotBlank()) box.addView(TextView(this).apply {
			text = detail
			textSize = 13f
			setTextColor(0xFF6B7280.toInt())
			setPadding(0, 6, 0, 0)
		})
		body.addView(box, LinearLayout.LayoutParams(
			LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT,
		).apply { bottomMargin = 12 })
	}
}
