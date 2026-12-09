package io.github.jackwener.dsh.ui

import android.graphics.Bitmap
import android.graphics.drawable.GradientDrawable
import android.os.Bundle
import android.view.Gravity
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import androidx.appcompat.app.AppCompatActivity
import androidx.lifecycle.lifecycleScope
import com.itsaky.androidide.R
import dagger.hilt.android.AndroidEntryPoint
import io.github.jackwener.dsh.core.account.AccountRepository
import io.github.jackwener.dsh.core.account.Loaded
import io.github.jackwener.dsh.core.account.formatBalance
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import javax.inject.Inject

/**
 * DeepSeek account: who is signed in (avatar, name, contact) at the top, the wallet right under it,
 * then the actions. The profile and the wallet come from the engine's account projection, so they
 * are the same numbers the platform shows.
 */
@AndroidEntryPoint
class DshAccountActivity : AppCompatActivity() {

	@Inject lateinit var account: AccountRepository

	private lateinit var body: LinearLayout
	private lateinit var avatar: ImageView
	private lateinit var name: TextView
	private lateinit var contact: TextView
	private lateinit var status: TextView
	private lateinit var wallet: TextView

	override fun onCreate(savedInstanceState: Bundle?) {
		super.onCreate(savedInstanceState)
		val density = resources.displayMetrics.density
		fun dp(v: Int) = (v * density).toInt()

		val root = LinearLayout(this).apply {
			orientation = LinearLayout.VERTICAL
			setBackgroundColor(0xFFF7F8FA.toInt())
		}

		// ---- header: avatar + identity, the first thing the eye lands on ----------------------------
		val header = LinearLayout(this).apply {
			orientation = LinearLayout.HORIZONTAL
			gravity = Gravity.CENTER_VERTICAL
			setPadding(dp(20), dp(22), dp(20), dp(20))
			setBackgroundColor(0xFFFFFFFF.toInt())
		}
		avatar = ImageView(this).apply {
			scaleType = ImageView.ScaleType.CENTER_CROP
			background = GradientDrawable().apply {
				shape = GradientDrawable.OVAL
				setColor(0xFFE8EDFF.toInt())
			}
			clipToOutline = true
			setImageResource(R.drawable.ic_launcher_atom)
		}
		// Back arrow in the same place as the other assistant pages (this screen is opened from settings).
		header.addView(TextView(this).apply {
			text = "‹"
			textSize = 26f
			setTextColor(0xFF111418.toInt())
			setPadding(0, 0, dp(10), 0)
			setOnClickListener { finish() }
		})
		header.addView(avatar, LinearLayout.LayoutParams(dp(56), dp(56)))

		val identity = LinearLayout(this).apply {
			orientation = LinearLayout.VERTICAL
			setPadding(dp(14), 0, 0, 0)
			layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
		}
		name = TextView(this).apply {
			text = "DeepSeek"
			textSize = 17f
			setTextColor(0xFF12161C.toInt())
			setTypeface(typeface, android.graphics.Typeface.BOLD)
		}
		contact = TextView(this).apply {
			text = ""
			textSize = 12.5f
			setTextColor(0xFF78808C.toInt())
			setPadding(0, dp(3), 0, 0)
		}
		status = TextView(this).apply {
			text = ""
			textSize = 11.5f
			setTextColor(0xFF22A06B.toInt())
			setPadding(0, dp(4), 0, 0)
		}
		identity.addView(name)
		identity.addView(contact)
		identity.addView(status)
		header.addView(identity)
		root.addView(header)

		// ---- wallet ---------------------------------------------------------------------------------
		val walletCard = LinearLayout(this).apply {
			orientation = LinearLayout.VERTICAL
			setPadding(dp(18), dp(16), dp(18), dp(16))
			background = GradientDrawable().apply {
				cornerRadius = dp(20).toFloat()
				setColor(0xFFFFFFFF.toInt())
			}
		}
		walletCard.addView(TextView(this).apply {
			text = "账户余额"
			textSize = 12f
			setTextColor(0xFF8A9099.toInt())
		})
		wallet = TextView(this).apply {
			text = "—"
			textSize = 22f
			setTypeface(typeface, android.graphics.Typeface.BOLD)
			setTextColor(0xFF12161C.toInt())
			setPadding(0, dp(4), 0, 0)
		}
		walletCard.addView(wallet)
		val walletButtons = LinearLayout(this).apply {
			orientation = LinearLayout.HORIZONTAL
			setPadding(0, dp(12), 0, 0)
		}
		walletButtons.addView(pill("查看用量") {
			openUrl(account.state.value.usageUrl)
		})
		walletButtons.addView(pill("充值") {
			openUrl(account.state.value.topUpUrl)
		})
		walletCard.addView(walletButtons)
		root.addView(walletCard, LinearLayout.LayoutParams(
			LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT,
		).apply { setMargins(dp(16), dp(14), dp(16), 0) })

		body = LinearLayout(this).apply {
			orientation = LinearLayout.VERTICAL
			setPadding(dp(16), dp(4), dp(16), dp(16))
		}
		root.addView(android.widget.ScrollView(this).apply { addView(body) },
			LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f))
		setContentView(root)
		DshPalette.apply(root)

		lifecycleScope.launch {
			account.avatar.collect { bitmap -> showAvatar(bitmap) }
		}
		// render() asks for the wallet once it sees the signed-in state without a balance.
		reload()
	}

	private fun showAvatar(bitmap: Bitmap?) {
		if (bitmap != null) {
			avatar.setImageBitmap(bitmap)
			avatar.clipToOutline = true
		} else {
			avatar.setImageResource(R.drawable.ic_launcher_atom)
		}
	}

	/**
	 * Renders the engine's account state and keeps following it: the wallet arrives a moment after
	 * `account/details` answers, so a one-shot read left the card on "读取中…" forever.
	 */
	private var observing: Job? = null
	private var refreshAsked = false

	private fun reload() {
		observing?.cancel()
		observing = lifecycleScope.launch {
			account.state.collect { st -> render(st) }
		}
	}

	private fun render(st: io.github.jackwener.dsh.core.account.AccountUi) {
		if (isFinishing) return
		val signedIn = st.signedIn
		val profile = st.displayProfile
		name.text = profile?.name ?: if (signedIn) "DeepSeek 账号" else "未登录"
		contact.text = profile?.contact.orEmpty()
		contact.visibility = if (contact.text.isNullOrBlank()) android.view.View.GONE else android.view.View.VISIBLE
		status.text = when {
			signedIn -> "已登录 · 可用账号额度"
			else -> "登录后可查看余额，也可以在设置里用 API Key"
		}
		status.setTextColor(if (signedIn) 0xFF22A06B.toInt() else 0xFF8A9099.toInt())

		// wallet: only meaningful when signed in
		val bal = st.balance
		wallet.text = when {
			!signedIn -> "—"
			bal is Loaded.Ready -> bal.value.wallets.joinToString("  ") {
				formatBalance(it.balance, it.symbol)
			}.ifBlank { "0.00" }
			bal is Loaded.Failed -> "读取失败"
			else -> "读取中…"
		}
		// Ask once for the wallet when it is still unknown (signed in, nothing loaded yet).
		if (signedIn && bal == null && !refreshAsked) {
			refreshAsked = true
			runCatching { account.refresh() }
		}

		body.removeAllViews()
		if (signedIn) {
			actionRow("退出登录", profile?.name ?: "DeepSeek", primary = false) {
				lifecycleScope.launch {
					runCatching { account.signOut() }
					refreshAsked = false
					reload()
				}
			}
		} else {
			actionRow("登录 DeepSeek 账号", "用浏览器完成登录，回来后自动刷新", primary = true) {
				lifecycleScope.launch {
					runCatching { account.startSignIn() }
					runCatching {
						account.authorizeUrl()?.let { url ->
							startActivity(android.content.Intent(android.content.Intent.ACTION_VIEW, android.net.Uri.parse(url)))
						}
					}
					refreshAsked = false
					reload()
				}
			}
		}
		actionRow("刷新", "重新读取头像和余额", primary = false) {
			refreshAsked = true
			runCatching { account.refresh() }
		}
	}

	private fun openUrl(url: String) {
		runCatching {
			startActivity(android.content.Intent(android.content.Intent.ACTION_VIEW, android.net.Uri.parse(url)))
		}
	}

	/** A small filled/outlined button used in the wallet card. */
	private fun pill(label: String, onClick: () -> Unit): TextView {
		val density = resources.displayMetrics.density
		return TextView(this).apply {
			text = label
			textSize = 12.5f
			gravity = Gravity.CENTER
			setTextColor(0xFF4D6BFE.toInt())
			setPadding((14 * density).toInt(), (7 * density).toInt(), (14 * density).toInt(), (7 * density).toInt())
			background = GradientDrawable().apply {
				cornerRadius = 30f * density
				setColor(0xFFF1F4FF.toInt())
			}
			setOnClickListener { onClick() }
			layoutParams = LinearLayout.LayoutParams(
				LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT,
			).apply { marginEnd = (8 * density).toInt() }
		}
	}

	private fun actionRow(title: String, detail: String, primary: Boolean, onClick: () -> Unit) {
		val density = resources.displayMetrics.density
		val box = LinearLayout(this).apply {
			orientation = LinearLayout.VERTICAL
			gravity = Gravity.CENTER_HORIZONTAL
			setPadding((18 * density).toInt(), (14 * density).toInt(), (18 * density).toInt(), (14 * density).toInt())
			background = GradientDrawable().apply {
				cornerRadius = 18f * density
				setColor(if (primary) 0xFF4D6BFE.toInt() else 0xFFFFFFFF.toInt())
			}
			setOnClickListener { onClick() }
		}
		box.addView(TextView(this).apply {
			text = title
			textSize = 14.5f
			setTypeface(typeface, android.graphics.Typeface.BOLD)
			setTextColor(if (primary) 0xFFFFFFFF.toInt() else 0xFF12161C.toInt())
		})
		if (detail.isNotBlank()) box.addView(TextView(this).apply {
			text = detail
			textSize = 12f
			setTextColor(if (primary) 0xFFE4EAFF.toInt() else 0xFF78808C.toInt())
			setPadding(0, (3 * density).toInt(), 0, 0)
		})
		body.addView(box, LinearLayout.LayoutParams(
			LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT,
		).apply { bottomMargin = (8 * density).toInt() })
	}
}
