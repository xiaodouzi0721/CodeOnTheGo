package io.github.jackwener.dsh.ui

import android.content.Intent
import android.graphics.drawable.GradientDrawable
import android.os.Bundle
import android.speech.tts.TextToSpeech
import android.text.format.DateFormat
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.EditText
import android.widget.ImageButton
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.core.app.ActivityCompat
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.padding
import androidx.compose.ui.draw.clip
import androidx.compose.ui.unit.dp
import androidx.lifecycle.lifecycleScope
import com.itsaky.androidide.R
import dagger.hilt.android.AndroidEntryPoint
import io.github.jackwener.dsh.core.data.SecretStore
import io.github.jackwener.dsh.core.engine.EngineManager
import io.github.jackwener.dsh.core.platform.DshLang
import io.github.jackwener.dsh.core.session.Block
import io.github.jackwener.dsh.core.session.Conversation
import io.github.jackwener.dsh.core.session.Projector
import io.github.jackwener.dsh.core.session.SessionModel
import io.github.jackwener.dsh.core.session.SessionStore
import io.github.jackwener.dsh.core.session.ToolState
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.firstOrNull
import kotlinx.coroutines.launch
import java.util.Locale
import javax.inject.Inject

/**
 * The assistant, modelled on the DeepSeek client: bare white canvas, a small header, the model row
 * above the composer (route + reasoning switch), and the conversation itself. All assistant
 * surfaces are drawn with plain views here; this screen is the only entry point to them.
 */
@AndroidEntryPoint
open class DshChatActivity : AppCompatActivity() {

	@Inject lateinit var sessions: SessionStore
	@Inject lateinit var engine: EngineManager
	@Inject lateinit var secrets: SecretStore

	private var sessionId: String? = null
	private var observing: Job? = null
	/** 上下文面板的弹窗，压缩按钮点完要自己关掉。 */
	private var contextPopup: android.widget.PopupWindow? = null
	private lateinit var messages: LinearLayout
	private lateinit var scroll: ScrollView
	private lateinit var input: EditText
	private lateinit var greeting: View
	private lateinit var drawer: androidx.drawerlayout.widget.DrawerLayout
	/** Per-turn stamps of what is on screen, and where the last turn's views start in [messages]. */
	private var lastTurnStamps: List<String> = emptyList()
	private var lastTurnStart = 0
	/** The prompt dsh has not logged yet: its bubble shows at once, not when the answer starts. */
	private var livePending: io.github.jackwener.dsh.core.session.PendingUser? = null
	/** Images of the last prompt taken here: dsh logs how many, not the bytes, so the bubble's thumbnails come from here. */
	private var lastSentImages: List<Pair<String, String>> = emptyList()
	private var lastSentText: String = ""
	/** Text blocks already shown in full: only a block that just arrived types itself out. */
	private val revealedBlocks = HashSet<String>()
	/** Forget what is on screen so the next state renders from scratch (after switching session). */
	private fun resetRenderState() {
		lastTurnStamps = emptyList()
		lastTurnStart = 0
		livePending = null
		revealedBlocks.clear()
		messages.removeAllViews()
	}
	/** The newest state's running flag; the send button becomes a stop button while a turn runs. */
	private var lastRunning = false
	/**
	 * Watchdog for a turn that keeps "running" without any new state: the engine keeps the process alive
	 * but stops answering, which has no timeout of its own (a long prompt is legitimately slow). Instead of
	 * guessing a timeout, the screen notices ten quiet minutes, logs it once, and tells the user.
	 */
	private var lastProgressAt = 0L
	private var stuckNoticed = false
	private val stuckCheck = object : Runnable {
		override fun run() {
			val quietFor = android.os.SystemClock.elapsedRealtime() - lastProgressAt
			if (lastRunning && lastProgressAt > 0 && quietFor > STUCK_TURN_MS && !stuckNoticed) {
				stuckNoticed = true
				android.util.Log.w("DshChat", "turn has been running for ${quietFor / 1000}s with no new events")
				addLine(DshLang.t("已经 ${STUCK_TURN_MS / 60_000} 分钟没有新进展。如果看着像卡住了，可以点「停止」再重发。", "No progress for ${STUCK_TURN_MS / 60_000} minutes. If it looks stuck, tap Stop and send again."), assistant = true, dim = true)
			}
			scroll.postDelayed(this, 60_000)
		}
	}

	// ---- 思考计时：让人一眼看出"还在思考 / 已经好了 / 有点卡" ----------------------------------------
	private var thinkHeader: TextView? = null
	private var thinkSteps = 0
	private var thinkStartedAt = 0L
	private var thinkFinishedAt = 0L
	/** Which live row the clock belongs to: a redraw of the same turn keeps counting instead of restarting. */
	private var thinkKey: String? = null

	/** Ticks once a second while a turn runs, so the header is a heartbeat, not a frozen label. */
	private val thinkTicker = object : Runnable {
		override fun run() {
			val header = thinkHeader ?: return
			header.text = thinkLiveLabel()
			if (lastRunning) scroll.postDelayed(this, 1_000)
		}
	}

	private fun thinkSeconds(): Int = if (thinkStartedAt <= 0) 0 else ((android.os.SystemClock.elapsedRealtime() - thinkStartedAt) / 1000).toInt()

	/** The live header: 思考中 12s · 3 步 (English: Thinking 12s · 3 steps). */
	private fun thinkLiveLabel(): String {
		val elapsed = thinkSeconds()
		return buildString {
			append(DshLang.t("思考中 ", "Thinking ")).append(elapsed).append('s')
			if (thinkSteps > 0) append(" · ").append(thinkSteps).append(DshLang.t(" 步", " steps"))
			if (elapsed >= 90) append(DshLang.t(" · 有点慢，可以点停止", " · taking a while — you can stop it"))
		}
	}

	/** Called when a turn starts or a fresh live header is drawn. [key] identifies that turn's clock. */
	private fun startThinkTimer(header: TextView?, steps: Int, key: String = "turn") {
		if (header == null) return
		thinkHeader = header
		thinkSteps = steps
		if (!lastRunning) return
		// The same turn redrawn (a new row, another block): keep the clock it already has.
		if (thinkKey != key || thinkStartedAt <= 0) {
			thinkKey = key
			thinkStartedAt = android.os.SystemClock.elapsedRealtime()
		}
		header.text = thinkLiveLabel()
		scroll.removeCallbacks(thinkTicker)
		scroll.post(thinkTicker)
	}

	/** Called when the turn ends: the last header keeps a one-line summary of how long it took. */
	private fun finishThinkTimer() {
		val header = thinkHeader ?: return
		scroll.removeCallbacks(thinkTicker)
		val took = if (thinkStartedAt > 0) ((android.os.SystemClock.elapsedRealtime() - thinkStartedAt) / 1000).toInt() else 0
		thinkFinishedAt = android.os.SystemClock.elapsedRealtime()
		header.text = buildString {
			append(DshLang.t("思考完成", "Thought"))
			if (took > 0) append(DshLang.t(" · 用时 ", " for ")).append(took).append("s")
			if (thinkSteps > 0) append(" · ").append(thinkSteps).append(DshLang.t(" 步", " steps"))
		}
		// 答案结束的位置留一行小字：完成时刻 + 这一轮总用时。用户问的「显示 AI 输出完成时间」就是它。
		val now = java.text.SimpleDateFormat("HH:mm", java.util.Locale.getDefault()).format(java.util.Date())
		val stamp = TextView(this).apply {
			text = buildString {
				append(DshLang.t("完成 · ", "Done · ")).append(now)
				if (took > 0) append(DshLang.t(" · 用时 ", " for ")).append(took).append("s")
			}
			textSize = 11f
			setTextColor(0xFF9AA1AA.toInt())
			setPadding((6 * resources.displayMetrics.density).toInt(), 2, 6, 8)
		}
		scroll.post {
			runCatching {
				messages.addView(stamp)
				scroll.postDelayed({ runCatching { scroll.fullScroll(View.FOCUS_DOWN) } }, 30)
			}
		}
	}
	/** Picked images, raw and uncompressed: (mime, base64) as the engine takes them. */
	private val pendingImages = mutableListOf<Pair<String, String>>()
	private var lastAssistantText: String? = null
	/**
	 * The conversation's own model, as last seen on its state: the model menu marks the same model
	 * and effort the chip shows (the engine route can lag behind a switch made in this chat).
	 */
	private var liveModel: SessionModel? = null

	override fun onCreate(savedInstanceState: Bundle?) {
		super.onCreate(savedInstanceState)
		DshLang.install(this)
		setContentView(R.layout.activity_dsh_chat)
		// The chat draws its own surfaces: give the finished screen the bundled font and night colours.
		DshPalette.apply(window.decorView)
		messages = findViewById(R.id.chat_messages)
		scroll = findViewById(R.id.chat_scroll)
		input = findViewById(R.id.chat_input)
		greeting = findViewById(R.id.chat_greeting)

		// AI 提的改动会以卡片出现在这里：只有点「应用」才写盘。
		observeProposals()
		findViewById<ImageButton>(R.id.chat_send).setOnClickListener { submit() }
		drawer = findViewById(R.id.chat_drawer)
		// Back: close the drawer first, then go to the IDE menu. The assistant belongs to the menu,
		// and a chat that is its own task root (app shortcut, notification, a restored task) would
		// otherwise drop the user straight onto the launcher.
		onBackPressedDispatcher.addCallback(this, object : androidx.activity.OnBackPressedCallback(true) {
			override fun handleOnBackPressed() {
				if (drawer.isDrawerOpen(androidx.core.view.GravityCompat.START)) {
					drawer.closeDrawers()
					return
				}
				if (isTaskRoot) {
					startActivity(
						Intent(this@DshChatActivity, com.itsaky.androidide.activities.MainActivity::class.java).apply {
							addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP)
						},
					)
				}
				finish()
			}
		})
		findViewById<ImageButton>(R.id.chat_sessions).setOnClickListener {
			buildDrawerSessions()
			drawer.openDrawer(androidx.core.view.GravityCompat.START)
		}
		findViewById<TextView>(R.id.drawer_new).setOnClickListener {
			drawer.closeDrawers()
			startNewSession()
		}
		findViewById<ImageButton>(R.id.chat_new).setOnClickListener { startNewSession() }
		findViewById<ImageButton>(R.id.chat_speak).setOnClickListener { speakLast() }
		findViewById<ImageButton>(R.id.chat_settings).setOnClickListener {
			startActivity(Intent(this, DshSettingsActivity::class.java))
		}
		findViewById<TextView>(R.id.chat_model_label).setOnClickListener { showModelMenu() }
		// the whole chip area (label + chevron) opens the same menu, so nothing is a dead zone
		findViewById<View>(R.id.chat_model_box).setOnClickListener { showModelMenu() }

		findViewById<ImageButton>(R.id.chat_attach).setOnClickListener { pickImages() }
		findViewById<ImageButton>(R.id.chat_voice).setOnClickListener { startVoice() }
		findViewById<ImageButton>(R.id.chat_file).setOnClickListener { pickFile() }
		findViewById<TextView>(R.id.chat_preset).setOnClickListener { showPresetMenu() }
		findViewById<TextView>(R.id.chat_mode).setOnClickListener { showModeMenu() }
		findViewById<View>(R.id.chat_context).setOnClickListener { showContextPanel() }
		// upstream rule: the button stops only while a turn runs AND the composer is empty; typing
		// something turns it back into send, which steers into the run (or queues behind it)
		input.addTextChangedListener(object : android.text.TextWatcher {
			override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) = Unit
			override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) = refreshSendButton()
			override fun afterTextChanged(s: android.text.Editable?) = Unit
		})

		// reopen the last conversation; a new one only when nothing is stored
		val stored = savedInstanceState?.getString(KEY_SESSION)
			?: getSharedPreferences("dsh_chat", MODE_PRIVATE).getString(KEY_SESSION, null)
		openSession(stored)
		refreshModelRow()
		// a fresh conversation has no model of its own yet, so the chip follows the engine route
		// as soon as the engine reports it (and again after every route change)
		lifecycleScope.launch {
			engine.route.collect {
				refreshModelRow()
				refreshPresetChip()
			}
		}
	}

	override fun onSaveInstanceState(outState: Bundle) {
		super.onSaveInstanceState(outState)
		sessionId?.let { outState.putString(KEY_SESSION, it) }
	}

	override fun onDestroy() {
		// the todo dock hides through a delayed runnable on its own view: drop it with the window
		findViewById<View>(R.id.chat_todo)?.removeCallbacks(hideTodoDock)
		scroll.removeCallbacks(stuckCheck)
		scroll.removeCallbacks(thinkTicker)
		runCatching { tts?.stop(); tts?.shutdown() }
		tts = null
		observing?.cancel()
		runCatching { stopVoice() }
		// Left on purpose (back / another screen): the note only says "the process died in a chat".
		if (isFinishing) runCatching { getSharedPreferences(PREFS, MODE_PRIVATE).edit().remove(KEY_IN_CHAT).apply() }
		super.onDestroy()
	}

	/**
	 * The phone kills this process when RAM runs out; remembering that the chat was the last screen lets
	 * the next launch land back in it instead of on the menu.
	 */
	override fun onStop() {
		super.onStop()
		runCatching {
			getSharedPreferences(PREFS, MODE_PRIVATE).edit()
				.putBoolean(KEY_IN_CHAT, true)
				.putLong(KEY_AT, System.currentTimeMillis())
				.apply()
		}
	}

	private fun openSession(existing: String?) {
		val id = existing ?: sessions.newSessionId()
		sessionId = id
		getSharedPreferences("dsh_chat", MODE_PRIVATE).edit().putString(KEY_SESSION, id).apply()
		// A different conversation is on screen from here on: the turn stamps of the previous one must not
		// be diffed against it.
		resetRenderState()
		observing?.cancel()
		observing = lifecycleScope.launch {
			sessions.state(id).collect { live ->
				render(Projector.conversation(live.events, live.running), live.running, live.pendingUser)
				addPendingCards(live)
				refreshModelRow()
				refreshPresetChip()
				refreshQueue(live.queue)
			}
		}
		lastProgressAt = android.os.SystemClock.elapsedRealtime()
		stuckNoticed = false
		scroll.removeCallbacks(stuckCheck)
		scroll.removeCallbacks(thinkTicker)
		scroll.postDelayed(stuckCheck, 60_000)
	}

	private fun startNewSession() = openSession(null)

	/** Opens the system photo picker; the bytes are sent as they are (no re-encoding). */
	private fun pickImages() {
		runCatching {
			val intent = android.content.Intent(android.content.Intent.ACTION_GET_CONTENT).apply {
				type = "image/*"
				addCategory(android.content.Intent.CATEGORY_OPENABLE)
				putExtra(android.content.Intent.EXTRA_ALLOW_MULTIPLE, true)
			}
			startActivityForResult(android.content.Intent.createChooser(intent, getString(R.string.dsh_chat_attach)), REQ_IMAGES)
		}.onFailure { addLine(DshLang.t("打不开相册：", "Cannot open the gallery: ") + (it.message ?: ""), assistant = true, dim = true) }
	}

	override fun onRequestPermissionsResult(requestCode: Int, permissions: Array<out String>, grantResults: IntArray) {
		super.onRequestPermissionsResult(requestCode, permissions, grantResults)
		if (requestCode == REQ_MIC && grantResults.firstOrNull() == android.content.pm.PackageManager.PERMISSION_GRANTED) {
			startVoice()
		}
	}

	override fun onActivityResult(requestCode: Int, resultCode: Int, data: android.content.Intent?) {
		super.onActivityResult(requestCode, resultCode, data)
		if (resultCode != RESULT_OK || data == null) return
		when (requestCode) {
			REQ_VOICE -> {
				val heard = data.getStringArrayListExtra(android.speech.RecognizerIntent.EXTRA_RESULTS)?.firstOrNull()
				if (!heard.isNullOrBlank()) input.setText(input.text.toString() + heard)
				return
			}
			REQ_FILE -> {
				data.data?.let { readPickedFile(it) }
				return
			}
			REQ_IMAGES -> Unit
			else -> return
		}
		val uris = buildList {
			data.clipData?.let { clip -> for (i in 0 until clip.itemCount) clip.getItemAt(i)?.uri?.let(::add) }
			data.data?.let(::add)
		}
		lifecycleScope.launch {
			uris.forEach { uri ->
				// Raw bytes, straight from the provider: no decode, no resize, no re-encode. Reading and
				// base64-encoding a photo is real work, so it happens off the main thread, with a cap: a
				// handful of 12 MP originals would otherwise freeze the screen or run the app out of memory.
				try {
					val image = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
						val resolver = contentResolver
						val mime = resolver.getType(uri) ?: "image/png"
						val bytes = resolver.openInputStream(uri)?.use { input -> readCapped(input, MAX_IMAGE_BYTES) }
						bytes?.let { mime to android.util.Base64.encodeToString(it, android.util.Base64.NO_WRAP) }
					}
					if (image == null) {
						addLine(DshLang.t("读不到这张图片（$uri）", "Cannot read this image ($uri)"), assistant = true, dim = true)
					} else if (pendingImages.size >= MAX_IMAGES) {
						addLine(DshLang.t("一条消息最多带 ${MAX_IMAGES} 张图片，这张没有加进去", "A message carries at most ${MAX_IMAGES} images; this one was not added"), assistant = true, dim = true)
					} else {
						pendingImages += image
					}
				} catch (e: Throwable) {
					addLine(DshLang.t("图片读取失败：", "Could not read the image: ") + (e.message ?: e.javaClass.simpleName), assistant = true, dim = true)
				}
			}
			// the thumbnails above the input are the confirmation; no extra line in the conversation
			refreshAttachStrip()
		}
	}

	/**
	 * Reads at most [cap] bytes: the picked file is sent as-is, so the point is to refuse a huge one with a
	 * clear message instead of reading gigabytes into memory first.
	 */
	private fun readCapped(input: java.io.InputStream, cap: Int): ByteArray {
		val out = java.io.ByteArrayOutputStream()
		val buffer = ByteArray(64 * 1024)
		var total = 0
		while (true) {
			val n = input.read(buffer)
			if (n <= 0) break
			total += n
			if (total > cap) throw java.io.IOException(DshLang.t("图片超过 ${cap / (1024 * 1024)} MB，太大了", "the image is larger than ${cap / (1024 * 1024)} MB"))
			out.write(buffer, 0, n)
		}
		return out.toByteArray()
	}

	/** Small anchored menu (same surface as the model menu) for chips with a short list. */
	private fun showMenu(title: String, rows: List<Pair<String, () -> Unit>>) {
		val anchorView = findViewById<TextView>(R.id.chat_preset)
		val card = LinearLayout(this).apply {
			orientation = LinearLayout.VERTICAL
			background = GradientDrawable().apply {
				cornerRadius = 16f * resources.displayMetrics.density
				setColor(0xFFF8F9FA.toInt())
				setStroke(1, 0xFFE3E5E8.toInt())
			}
			elevation = 8f * resources.displayMetrics.density
			setPadding(4, 4, 4, 4)
		}
		card.addView(TextView(this).apply {
			text = title
			textSize = 11f
			setTypeface(typeface, android.graphics.Typeface.BOLD)
			setTextColor(0xFF8A9099.toInt())
			setPadding(8, 8, 8, 2)
		})
		var dismissMenu: () -> Unit = {}
		rows.forEach { (label, action) ->
			card.addView(TextView(this).apply {
				text = label
				textSize = 12f
				setTextColor(0xFF111418.toInt())
				minimumHeight = (40 * resources.displayMetrics.density).toInt()
				gravity = Gravity.CENTER_VERTICAL
				setPadding(8, 6, 8, 6)
				setOnClickListener { action(); dismissMenu() }
			})
		}
		val width = (200 * resources.displayMetrics.density).toInt()
		val popup = android.widget.PopupWindow(card, width, ViewGroup.LayoutParams.WRAP_CONTENT, true).apply {
			isOutsideTouchable = true
			elevation = 8f * resources.displayMetrics.density
			setBackgroundDrawable(android.graphics.drawable.ColorDrawable(android.graphics.Color.TRANSPARENT))
		}
		dismissMenu = { popup.dismiss() }
		card.measure(
			android.view.View.MeasureSpec.makeMeasureSpec(width, android.view.View.MeasureSpec.EXACTLY),
			android.view.View.MeasureSpec.makeMeasureSpec(0, android.view.View.MeasureSpec.UNSPECIFIED),
		)
		val metrics = resources.displayMetrics
		val loc = IntArray(2)
		anchorView.getLocationOnScreen(loc)
		val menuHeight = card.measuredHeight
		val spaceBelow = metrics.heightPixels - (loc[1] + anchorView.height)
		val yoff = if (spaceBelow < menuHeight + (24 * metrics.density).toInt()) {
			-(anchorView.height + menuHeight + (8 * metrics.density).toInt())
		} else {
			(8 * metrics.density).toInt()
		}
		popup.showAsDropDown(anchorView, 0, yoff)
	}

	/** Minimal markdown: **bold**, `code`, # headings, - bullets. Rendered with spans, no library. */
	private fun addMarkdown(text: String, key: String = "", live: Boolean = false) {
		val full = markdown(text)
		val tv = TextView(this).apply {
			this.text = full
			textSize = 14f
			setTextIsSelectable(true)
			setLineSpacing(0f, 1.18f)
			setPadding(4, 5, 4, 5)
			setTextColor(0xFF111418.toInt())
		}
		messages.addView(tv, LinearLayout.LayoutParams(
			ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT,
		).apply {
			topMargin = 5
			gravity = Gravity.START
		})
		// A block that just arrived types itself out, so an answer is read as it is written instead of
		// landing as one wall of text. Blocks already on screen (a redraw) keep their full text.
		if (live && key.isNotEmpty() && revealedBlocks.add(key)) reveal(tv, full)
	}

	/** Types [full] into [tv] over a few frames: the visible half of streaming, done in the client. */
	private fun reveal(tv: TextView, full: CharSequence) {
		val total = full.length
		if (total <= 0) return
		val step = (total / 20).coerceAtLeast(8)
		var shown = 0
		val tick = object : Runnable {
			override fun run() {
				shown = (shown + step).coerceAtMost(total)
				runCatching { tv.text = full.subSequence(0, shown) }
				if (shown < total) {
					tv.postDelayed(this, 16)
					scroll.post { runCatching { scroll.fullScroll(View.FOCUS_DOWN) } }
				}
			}
		}
		runCatching { tv.text = full.subSequence(0, 0) }
		tv.post(tick)
	}

	/** The user's own message: a pale blue pill plus its thumbnails when it carried images. */
	private fun addUserBubble(text: String, images: Int, files: Int, thumbs: List<String>) {
		val label = buildString {
			append(text)
			if (images > 0 && thumbs.isEmpty()) {
				if (isNotEmpty()) append(' ')
				append(DshLang.t("图片 ×$images", if (images == 1) "1 image" else "$images images"))
			}
			if (files > 0) {
				if (isNotEmpty()) append(' ')
				append(DshLang.t("📎 文件 ×$files", "📎 " + (if (files == 1) "1 file" else "$files files")))
			}
		}
		if (label.isNotBlank()) addLine(label, assistant = false)
		if (thumbs.isEmpty()) return
		val d = resources.displayMetrics.density
		val row = LinearLayout(this).apply {
			orientation = LinearLayout.HORIZONTAL
			setPadding(0, (5 * d).toInt(), (4 * d).toInt(), (2 * d).toInt())
		}
		val size = (88 * d).toInt()
		thumbs.take(6).forEach { base64 ->
			val thumb = android.widget.ImageView(this).apply {
				scaleType = android.widget.ImageView.ScaleType.CENTER_CROP
				clipToOutline = true
				outlineProvider = android.view.ViewOutlineProvider.BACKGROUND
				background = GradientDrawable().apply {
					cornerRadius = 12f * d
					setColor(0xFFF1F3F5.toInt())
				}
			}
			row.addView(thumb, LinearLayout.LayoutParams(size, size).apply { marginStart = (8 * d).toInt() })
			// decode off the main thread: these are the untouched originals, so they can be big
			lifecycleScope.launch {
				val bitmap = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) { decodeThumbnail(base64, size * 2) }
				if (bitmap != null) thumb.setImageBitmap(bitmap)
			}
		}
		messages.addView(row, LinearLayout.LayoutParams(
			ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT,
		).apply { gravity = Gravity.END })
	}

	private fun markdown(text: String): android.text.SpannableStringBuilder {
		val out = android.text.SpannableStringBuilder()
		text.lineSequence().forEach { raw ->
			val line = raw.trimEnd()
			val heading = line.startsWith("#")
			val bullet = line.trimStart().startsWith("- ") || line.trimStart().startsWith("* ")
			val body = when {
				heading -> line.trimStart('#').trimStart()
				bullet -> "• " + line.trimStart().removePrefix("- ").removePrefix("* ")
				else -> line
			}
			val start = out.length
			out.append(body)
			out.append("\n")
			if (heading) out.setSpan(android.text.style.StyleSpan(android.graphics.Typeface.BOLD), start, start + body.length, 0)
			applyInline(out, start, start + body.length)
		}
		return out
	}

	private fun applyInline(out: android.text.SpannableStringBuilder, from: Int, to: Int) {
		var i = from
		// Removing a marker pair shortens the line before `to`, so the bound has to follow it.
		var end = to
		while (i < end) {
			val boldStart = out.indexOf("**", i)
			val codeStart = out.indexOf("`", i)
			val next = when {
				boldStart >= 0 && (codeStart < 0 || boldStart <= codeStart) -> boldStart to 2
				codeStart >= 0 -> codeStart to 1
				else -> break
			}
			val (pos, marker) = next
			if (pos >= end) break
			val closePos = if (marker == 2) out.indexOf("**", pos + 2) else out.indexOf("`", pos + 1)
			if (closePos < 0 || closePos > end) break
			out.delete(closePos, closePos + marker)
			out.delete(pos, pos + marker)
			val spanEnd = closePos - marker
			if (marker == 2) {
				out.setSpan(android.text.style.StyleSpan(android.graphics.Typeface.BOLD), pos, spanEnd, 0)
			} else {
				out.setSpan(
					android.text.style.TypefaceSpan("monospace"), pos, spanEnd, 0,
				)
				out.setSpan(
					android.text.style.BackgroundColorSpan(0xFFF1F3F5.toInt()), pos, spanEnd, 0,
				)
			}
			// Keep going: a line may carry several bold/code runs, not only the first one.
			i = spanEnd
			end -= marker * 2
		}
	}

	/** The in-app recognizer while voice input is running (null when idle). */
	private var recognizer: android.speech.SpeechRecognizer? = null

	/**
	 * Voice input without the system recognizer's own screens: `SpeechRecognizer` drives the service
	 * while this app owns the UI. Launching ACTION_RECOGNIZE_SPEECH used to hand the whole flow to
	 * whatever app answered it, which on this phone is a platform dialog that says
	 * "似乎出错了呢 (2)" and cannot be restyled.
	 */
	private fun startVoice() {
		if (androidx.core.content.ContextCompat.checkSelfPermission(
				this, android.Manifest.permission.RECORD_AUDIO,
			) != android.content.pm.PackageManager.PERMISSION_GRANTED
		) {
			ActivityCompat.requestPermissions(this, arrayOf(android.Manifest.permission.RECORD_AUDIO), REQ_MIC)
			return
		}
		if (!android.speech.SpeechRecognizer.isRecognitionAvailable(this)) {
			DshDialogs.show(
				this,
				DshLang.t("没有语音识别服务", "No speech recognition service"),
				DshLang.t("这台手机没有可用的语音识别服务（系统里缺语音转写组件）。可以用键盘输入，或者在系统设置里给「语音识别」配一个服务商。", "This phone has no speech recognition service. Type with the keyboard, or install a recognizer in the system settings."),
			)
			return
		}
		if (recognizer != null) {
			stopVoice()
			return
		}
		val created = runCatching { android.speech.SpeechRecognizer.createSpeechRecognizer(this) }.getOrNull()
		if (created == null) {
			DshDialogs.show(this, DshLang.t("语音输入打不开", "Voice input does not start"), DshLang.t("系统语音识别服务无法启动。可以重启手机后再试，或用键盘输入。", "The system speech service cannot start. Restart the phone and try again, or use the keyboard."))
			return
		}
		recognizer = created
		created.setRecognitionListener(object : android.speech.RecognitionListener {
			override fun onReadyForSpeech(params: android.os.Bundle?) { voiceStatus(DshLang.t("正在听…", "Listening…")) }
			override fun onBeginningOfSpeech() { voiceStatus(DshLang.t("正在听…", "Listening…")) }
			override fun onRmsChanged(rmsdB: Float) = Unit
			override fun onBufferReceived(buffer: ByteArray?) = Unit
			override fun onEndOfSpeech() { voiceStatus(DshLang.t("正在识别…", "Recognising…")) }
			override fun onPartialResults(partialResults: android.os.Bundle?) { showHeard(partialResults, partial = true) }
			override fun onResults(results: android.os.Bundle?) {
				val text = showHeard(results, partial = false)
				stopVoice()
				if (text.isNullOrBlank()) {
					voiceStatus(DshLang.t("没有听清，点麦克风再试", "Did not catch that — tap the microphone again"))
				}
			}
			override fun onError(error: Int) {
				stopVoice()
				voiceStatus(voiceErrorText(error))
			}
			override fun onEvent(eventType: Int, params: android.os.Bundle?) = Unit
		})
		val intent = android.content.Intent(android.speech.RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
			putExtra(
				android.speech.RecognizerIntent.EXTRA_LANGUAGE_MODEL,
				android.speech.RecognizerIntent.LANGUAGE_MODEL_FREE_FORM,
			)
			putExtra(android.speech.RecognizerIntent.EXTRA_LANGUAGE, "zh-CN")
			putExtra(android.speech.RecognizerIntent.EXTRA_PARTIAL_RESULTS, true)
			putExtra(android.speech.RecognizerIntent.EXTRA_MAX_RESULTS, 1)
		}
		runCatching { created.startListening(intent) }
			.onFailure {
				stopVoice()
				voiceStatus(DshLang.t("语音输入启动失败：", "Voice input failed to start: ") + (it.message ?: it.javaClass.simpleName))
			}
	}

	/** Puts the heard text into the composer (partials replace, the final result appends once). */
	private fun showHeard(bundle: android.os.Bundle?, partial: Boolean): String? {
		val text = bundle?.getStringArrayList(android.speech.SpeechRecognizer.RESULTS_RECOGNITION)
			?.firstOrNull()?.trim().orEmpty()
		if (text.isEmpty()) return null
		if (partial) {
			input.setText(baseVoiceText + text)
		} else {
			input.setText((baseVoiceText + text).trim())
			baseVoiceText = ""
		}
		input.setSelection(input.text.length)
		return text
	}

	private var baseVoiceText: String = ""

	private fun voiceStatus(message: String) {
		runCatching { android.widget.Toast.makeText(this, message, android.widget.Toast.LENGTH_SHORT).show() }
	}

	private fun voiceErrorText(error: Int): String = when (error) {
		android.speech.SpeechRecognizer.ERROR_NETWORK,
		android.speech.SpeechRecognizer.ERROR_NETWORK_TIMEOUT,
		-> DshLang.t("语音识别需要联网，而且这台手机的识别服务连不上（错误 $error）。可以在系统设置里换一个语音服务，或直接用键盘。", "Speech recognition needs the network and this phone's service is unreachable (error $error). Choose another speech service in the system settings, or use the keyboard.")
		android.speech.SpeechRecognizer.ERROR_INSUFFICIENT_PERMISSIONS -> DshLang.t("没有麦克风权限，去系统设置里给本应用开启录音权限。", "No microphone permission: allow recording for this app in the system settings.")
		android.speech.SpeechRecognizer.ERROR_AUDIO -> DshLang.t("录音失败，麦克风可能被别的应用占用了。", "Recording failed — another app may be using the microphone.")
		android.speech.SpeechRecognizer.ERROR_NO_MATCH -> DshLang.t("没有听清，再说一次。", "Did not catch that — say it again.")
		android.speech.SpeechRecognizer.ERROR_SPEECH_TIMEOUT -> DshLang.t("没有听到声音，再说一次。", "Heard nothing — say it again.")
		android.speech.SpeechRecognizer.ERROR_RECOGNIZER_BUSY -> DshLang.t("语音识别正忙，稍后再试。", "Speech recognition is busy — try again in a moment.")
		android.speech.SpeechRecognizer.ERROR_CLIENT -> DshLang.t("语音识别客户端出错，再试一次。", "The speech client failed — try again.")
		android.speech.SpeechRecognizer.ERROR_SERVER,
		android.speech.SpeechRecognizer.ERROR_SERVER_DISCONNECTED,
		-> DshLang.t("语音服务出错了（错误 $error），稍后再试。", "The speech service failed (error $error) — try again later.")
		else -> DshLang.t("语音识别出错（错误 $error）。", "Speech recognition failed (error $error).")
	}

	/** Stops listening and releases the recognizer (also from onDestroy). */
	private fun stopVoice() {
		runCatching { recognizer?.stopListening() }
		runCatching { recognizer?.cancel() }
		runCatching { recognizer?.destroy() }
		recognizer = null
	}


	/** Any document as text; binary files are refused with a hint. */
	private fun pickFile() {
		runCatching {
			val intent = android.content.Intent(android.content.Intent.ACTION_OPEN_DOCUMENT).apply {
				addCategory(android.content.Intent.CATEGORY_OPENABLE)
				type = "*/*"
				// images go through the "+" button; this picker is for documents
				putExtra(android.content.Intent.EXTRA_MIME_TYPES, arrayOf("text/*", "application/*"))
			}
			startActivityForResult(intent, REQ_FILE)
		}
	}

	private fun readPickedFile(uri: android.net.Uri) {
		lifecycleScope.launch {
			runCatching {
				val name = contentResolver.query(uri, null, null, null, null)?.use { c ->
					val idx = c.getColumnIndex(android.provider.OpenableColumns.DISPLAY_NAME)
					if (c.moveToFirst() && idx >= 0) c.getString(idx) else null
				} ?: "file"
				// Only text files make sense here, and 200k characters is the limit: read at most that many
				// bytes off the main thread instead of pulling a whole (possibly huge) file into memory.
				val bytes = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
					runCatching { contentResolver.openInputStream(uri)?.use { readCapped(it, MAX_FILE_BYTES + 1) } }.getOrNull()
				} ?: return@runCatching
				val text = runCatching { String(bytes, Charsets.UTF_8) }.getOrNull()
				if (text != null && text.none { it.code == 0 } && bytes.size <= MAX_FILE_BYTES) {
					input.setText(input.text.toString() + "\n\n[文件 $name]\n" + text)
				} else {
					addLine(DshLang.t("「$name」太大了或不是文本文件（${bytes.size} 字节），暂时只能附加 200KB 以内的文本", "$name is too large or not a text file (${bytes.size} bytes); only text under 200 KB can be attached"), assistant = true, dim = true)
				}
			}
		}
	}

	private fun presetLabel(preset: io.github.jackwener.dsh.core.model.PermissionPreset): String = when (preset) {
		io.github.jackwener.dsh.core.model.PermissionPreset.ReadOnly -> getString(R.string.dsh_preset_readonly)
		io.github.jackwener.dsh.core.model.PermissionPreset.Ask -> getString(R.string.dsh_preset_ask)
		io.github.jackwener.dsh.core.model.PermissionPreset.Full -> getString(R.string.dsh_preset_full)
	}

	// ---- context meter, queue, attachments -------------------------------------------------

	/** Tokens of the latest request, for the ring's detail panel. */
	private var contextTokens = 0L

	/**
	 * dsh ContextMeter: ring + percentage next to the model chip, hidden until the conversation has
	 * a request to measure. The window is the upstream one (DeepSeek: 1M) unless the model says
	 * otherwise, and the ring fills with the latest prompt's share of it.
	 */
	private fun refreshContextRing(tokens: Long) {
		contextTokens = tokens
		val box = findViewById<View>(R.id.chat_context) ?: return
		if (tokens <= 0L) {
			box.visibility = View.GONE
			return
		}
		val modelId = liveModel?.model ?: engine.currentRoute?.model ?: "deepseek-flash"
		val window = io.github.jackwener.dsh.core.provider.ModelChoice(null, modelId).contextWindow
		val fraction = (tokens.toDouble() / window.toDouble()).coerceIn(0.0, 1.0).toFloat()
		findViewById<ContextRingView>(R.id.chat_context_ring)?.fractionOfWindow = fraction
		findViewById<TextView>(R.id.chat_context_pct)?.text = "${(fraction * 100f).toInt().coerceAtLeast(1)}%"
		box.visibility = View.VISIBLE
	}

	private fun tokenText(value: Long): String = when {
		value >= 1_000_000 -> String.format(java.util.Locale.US, "%.1fM", value / 1_000_000.0)
		value >= 1_000 -> String.format(java.util.Locale.US, "%.1fk", value / 1_000.0)
		else -> value.toString()
	}

	/** Tap on the ring: what the percentage is made of, like the upstream occupancy panel. */
	private fun showContextPanel() {
		val d = resources.displayMetrics.density
		val modelId = liveModel?.model ?: engine.currentRoute?.model ?: "deepseek-flash"
		val window = io.github.jackwener.dsh.core.provider.ModelChoice(null, modelId).contextWindow
		val card = LinearLayout(this).apply {
			orientation = LinearLayout.VERTICAL
			background = GradientDrawable().apply {
				cornerRadius = 16f * d
				setColor(0xFFF8F9FA.toInt())
				setStroke(1, 0xFFE3E5E8.toInt())
			}
			elevation = 8f * d
			setPadding((4 * d).toInt(), (4 * d).toInt(), (4 * d).toInt(), (6 * d).toInt())
		}
		fun line(text: String, size: Float, color: Int, top: Int = 4) = card.addView(TextView(this).apply {
			this.text = text
			textSize = size
			setTextColor(color)
			setPadding((10 * d).toInt(), (top * d).toInt(), (10 * d).toInt(), (2 * d).toInt())
		})
		val pct = ((contextTokens.toDouble() / window.toDouble()).coerceIn(0.0, 1.0) * 100).toInt()
		line(DshLang.t("上下文已用 $pct%", "Context used $pct%"), 12.5f, 0xFF111418.toInt(), top = 8)
		line("~${tokenText(contextTokens)} / ${tokenText(window)} tokens", 12f, 0xFF6B7280.toInt())
		// 立即压缩：/compact 由引擎的 dsh-command-compact 插件处理。
		val compactPill = TextView(this).apply {
			text = DshLang.t("立即压缩上下文", "Compact now")
			textSize = 12.5f
			setTextColor(0xFF4D6BFE.toInt())
			setPadding((10 * d).toInt(), (10 * d).toInt(), (10 * d).toInt(), (4 * d).toInt())
			setOnClickListener {
				val id = sessionId ?: return@setOnClickListener
				lifecycleScope.launch {
					runCatching { sessions.send(id, "/compact", emptyList()) }
						.onFailure { addLine(DshLang.t("压缩失败：", "Compaction failed: ") + (it.message ?: ""), assistant = true, dim = true) }
				}
				contextPopup?.dismiss()
			}
		}
		card.addView(compactPill)
		line(DshLang.t("每次请求后更新；压缩后自动回落", "Updated after every request; drops again after a compaction"), 11.5f, 0xFF9AA1AA.toInt(), top = 8)

		val width = (200 * d).toInt()
		card.measure(
			android.view.View.MeasureSpec.makeMeasureSpec(width, android.view.View.MeasureSpec.EXACTLY),
			android.view.View.MeasureSpec.makeMeasureSpec(0, android.view.View.MeasureSpec.UNSPECIFIED),
		)
		val popup = android.widget.PopupWindow(card, width, ViewGroup.LayoutParams.WRAP_CONTENT, true).apply {
			isOutsideTouchable = true
			elevation = 8f * d
			setBackgroundDrawable(android.graphics.drawable.ColorDrawable(android.graphics.Color.TRANSPARENT))
		}
		val anchor = findViewById<View>(R.id.chat_context) ?: return
		val location = IntArray(2)
		anchor.getLocationOnScreen(location)
		val metrics = resources.displayMetrics
		val menuHeight = card.measuredHeight
		val spaceBelow = metrics.heightPixels - (location[1] + anchor.height)
		val yoff = if (spaceBelow < menuHeight + (24 * metrics.density).toInt()) {
			-(anchor.height + menuHeight + (8 * metrics.density).toInt())
		} else {
			(6 * metrics.density).toInt()
		}
		contextPopup = popup
		popup.showAsDropDown(anchor, (anchor.width - width).coerceAtMost(0), yoff)
	}

	/** Messages waiting behind the running turn: 立即发送 (steer) / 删除, as upstream's queue rows. */
	private fun refreshQueue(queue: List<io.github.jackwener.dsh.core.session.QueuedMessage>) {
		val box = findViewById<android.widget.LinearLayout>(R.id.chat_queue) ?: return
		box.removeAllViews()
		if (queue.isEmpty()) {
			box.visibility = View.GONE
			return
		}
		box.visibility = View.VISIBLE
		val d = resources.displayMetrics.density
		val id = sessionId
		queue.forEach { q ->
			val row = LinearLayout(this).apply {
				orientation = LinearLayout.HORIZONTAL
				gravity = Gravity.CENTER_VERTICAL
			}
			row.addView(TextView(this).apply {
				text = DshLang.t("排队中 · ", "Queued · ") + q.text.replace('\n', ' ')
				textSize = 11.5f
				maxLines = 1
				ellipsize = android.text.TextUtils.TruncateAt.END
				setTextColor(0xFF5B6472.toInt())
			}, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
			row.addView(TextView(this).apply {
				text = DshLang.t("立即发送", "Send now")
				textSize = 12f
				setTextColor(0xFF4D6BFE.toInt())
				setPadding((10 * d).toInt(), (6 * d).toInt(), (6 * d).toInt(), (6 * d).toInt())
				setOnClickListener {
					val sid = id ?: return@setOnClickListener
					lifecycleScope.launch { runCatching { sessions.sendQueuedNow(sid, q.id) } }
				}
			})
			row.addView(TextView(this).apply {
				text = "✕"
				textSize = 12f
				setTextColor(0xFF9AA1AA.toInt())
				setPadding((6 * d).toInt(), (6 * d).toInt(), (10 * d).toInt(), (6 * d).toInt())
				setOnClickListener { id?.let { sid -> sessions.removeQueued(sid, q.id) } }
			})
			box.addView(row, LinearLayout.LayoutParams(
				ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT,
			))
		}
	}

	/** Picked images, shown before they are sent: a thumbnail each, tap the badge to drop one. */
	private fun refreshAttachStrip() {
		val strip = findViewById<View>(R.id.chat_attach_strip) ?: return
		val list = findViewById<LinearLayout>(R.id.chat_attach_list) ?: return
		val hint = findViewById<TextView>(R.id.chat_attach_hint)
		val picked = pendingImages.toList()
		// a text-only model never receives the bytes: say so before the message goes out
		val modelId = liveModel?.model ?: engine.currentRoute?.model ?: "deepseek-flash"
		val seesImages = runCatching {
			io.github.jackwener.dsh.core.provider.ModelChoice(null, modelId).acceptsImages
		}.getOrDefault(true)
		val warn = picked.isNotEmpty() && !seesImages
		hint?.visibility = if (warn) View.VISIBLE else View.GONE
		hint?.text = getString(R.string.images_text_only_deepseek, modelDisplayName(modelId))
		list.removeAllViews()
		if (picked.isEmpty()) {
			strip.visibility = View.GONE
			return
		}
		strip.visibility = View.VISIBLE
		val d = resources.displayMetrics.density
		val size = (56 * d).toInt()
		val badge = (18 * d).toInt()
		picked.forEachIndexed { index, image ->
			val cell = android.widget.FrameLayout(this)
			val thumb = android.widget.ImageView(this).apply {
				scaleType = android.widget.ImageView.ScaleType.CENTER_CROP
				clipToOutline = true
				outlineProvider = android.view.ViewOutlineProvider.BACKGROUND
				background = GradientDrawable().apply {
					cornerRadius = 12f * d
					setColor(0xFFF1F3F5.toInt())
				}
			}
			cell.addView(thumb, android.widget.FrameLayout.LayoutParams(size, size))
			cell.addView(TextView(this).apply {
				text = "✕"
				textSize = 10f
				gravity = Gravity.CENTER
				setTextColor(0xFFFFFFFF.toInt())
				background = GradientDrawable().apply {
					shape = GradientDrawable.OVAL
					setColor(0xCC000000.toInt())
				}
				setOnClickListener {
					if (index < pendingImages.size) pendingImages.removeAt(index)
					refreshAttachStrip()
				}
			}, android.widget.FrameLayout.LayoutParams(badge, badge).apply {
				gravity = Gravity.TOP or Gravity.END
				topMargin = (2 * d).toInt()
				marginEnd = (2 * d).toInt()
			})
			list.addView(cell, LinearLayout.LayoutParams(size, size).apply {
				marginEnd = (8 * d).toInt()
			})
			// decode off the main thread: the bytes are the untouched originals, so they can be big
			lifecycleScope.launch {
				val bitmap = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
					decodeThumbnail(image.second, (size * 2))
				}
				if (bitmap != null) thumb.setImageBitmap(bitmap)
			}
		}
	}

	private fun decodeThumbnail(base64: String, targetPx: Int): android.graphics.Bitmap? = runCatching {
		val bytes = android.util.Base64.decode(base64, android.util.Base64.DEFAULT)
		val probe = android.graphics.BitmapFactory.Options().apply { inJustDecodeBounds = true }
		android.graphics.BitmapFactory.decodeByteArray(bytes, 0, bytes.size, probe)
		var sample = 1
		while (probe.outWidth >= targetPx * sample * 2 && probe.outHeight >= targetPx * sample * 2) sample *= 2
		val options = android.graphics.BitmapFactory.Options().apply { inSampleSize = sample }
		android.graphics.BitmapFactory.decodeByteArray(bytes, 0, bytes.size, options)
	}.getOrNull()

	/** Upstream PresetUi: each preset has its own glyph, full access wears the warn tone. */
	private fun presetIcon(preset: io.github.jackwener.dsh.core.model.PermissionPreset): Int = when (preset) {
		io.github.jackwener.dsh.core.model.PermissionPreset.ReadOnly -> R.drawable.dsw_perm_read_only
		io.github.jackwener.dsh.core.model.PermissionPreset.Ask -> R.drawable.dsw_perm_workspace_write
		io.github.jackwener.dsh.core.model.PermissionPreset.Full -> R.drawable.dsw_perm_full_access
	}

	/** Built-in modes ship with an empty name, so the id is named here in Chinese. */
	private fun modeLabel(mode: io.github.jackwener.dsh.core.model.SessionMode): String = when (mode.id) {
		io.github.jackwener.dsh.core.model.SessionModes.DEFAULT_ID -> DshLang.t("默认", "Default")
		io.github.jackwener.dsh.core.model.SessionModes.PHONE_ID -> DshLang.t("手机", "Phone")
		io.github.jackwener.dsh.core.model.SessionModes.CODE_ID -> DshLang.t("编程", "Code")
		io.github.jackwener.dsh.core.model.SessionModes.CHAT_ID -> DshLang.t("只聊", "Chat only")
		else -> mode.name.ifBlank { mode.id }
	}

	private fun chipDrawable(id: Int, color: Int): android.graphics.drawable.Drawable? =
		androidx.core.content.ContextCompat.getDrawable(this, id)?.mutate()?.apply {
			androidx.core.graphics.drawable.DrawableCompat.setTint(this, color)
		}

	private fun showPresetMenu() {
		val id = sessionId ?: return
		lifecycleScope.launch {
			val live = runCatching { sessions.state(id).value }.getOrNull()
			val current = live?.preset ?: io.github.jackwener.dsh.core.model.PermissionPreset.Full
			val rows = io.github.jackwener.dsh.core.model.PermissionPreset.entries.map { preset ->
				presetLabel(preset) to {
					lifecycleScope.launch { runCatching { sessions.setPreset(id, preset) }; refreshPresetChip() }
					Unit
				}
			}
			showMenu(getString(R.string.dsh_preset_title), rows)
		}
	}

	private fun showModeMenu() {
		val id = sessionId ?: return
		val modes = listOf(
			io.github.jackwener.dsh.core.model.SessionModes.Default,
			io.github.jackwener.dsh.core.model.SessionModes.Phone,
			io.github.jackwener.dsh.core.model.SessionModes.Code,
			io.github.jackwener.dsh.core.model.SessionModes.Chat,
		)
		val rows = modes.map { mode ->
			modeLabel(mode) to {
				lifecycleScope.launch { runCatching { sessions.setMode(id, mode.id) }; refreshPresetChip() }
				Unit
			}
		}
		showMenu(getString(R.string.dsh_mode_title), rows)
	}

	private fun refreshPresetChip() {
		val id = sessionId ?: return
		lifecycleScope.launch {
			runCatching {
				val live = sessions.state(id).value
				val preset = live.preset
				// Full access is marked by the warn tone; the other presets stay blue.
				val full = preset == io.github.jackwener.dsh.core.model.PermissionPreset.Full
				val tint = if (full) 0xFFB45309.toInt() else 0xFF4D6BFE.toInt()
				findViewById<TextView>(R.id.chat_preset)?.apply {
					text = presetLabel(preset)
					setTextColor(tint)
					setBackgroundResource(if (full) R.drawable.bg_chip_warn else R.drawable.bg_chip)
					setCompoundDrawablesRelativeWithIntrinsicBounds(chipDrawable(presetIcon(preset), tint), null, null, null)
					compoundDrawablePadding = (4 * resources.displayMetrics.density).toInt()
				}
				val modeChip = findViewById<TextView>(R.id.chat_mode)
				val mode = io.github.jackwener.dsh.core.model.SessionModes
					.all(emptyList())
					.firstOrNull { it.id == live.modeId }
					?: io.github.jackwener.dsh.core.model.SessionModes.Default
				modeChip.text = modeLabel(mode)
				modeChip.visibility = View.VISIBLE
			}
		}
	}

	/** Pending engine requests: approval, permission, question. */
	private fun addPendingCards(live: io.github.jackwener.dsh.core.session.SessionLive) {
		if (live.waitingForNetwork) {
			addCard(
				getString(R.string.dsh_wait_network),
				"",
				listOf(getString(R.string.dsh_wait_resume) to {
					lifecycleScope.launch { runCatching { sessionId?.let { sessions.send(it, "", now = true) } } }
				}),
			)
		}
		live.approval?.let { a ->
			addCard(
				getString(R.string.dsh_approval_title) + " · " + a.toolName,
				a.reason ?: a.arguments.orEmpty().take(300),
				listOf(
					getString(R.string.dsh_approval_allow) to { sessions.answerApproval(a.requestKey, io.github.jackwener.dsh.core.session.ApprovalOutcome.AllowOnce) },
					getString(R.string.dsh_approval_always) to { sessions.answerApproval(a.requestKey, io.github.jackwener.dsh.core.session.ApprovalOutcome.AllowSession) },
					getString(R.string.dsh_approval_reject) to { sessions.answerApproval(a.requestKey, io.github.jackwener.dsh.core.session.ApprovalOutcome.Reject) },
				),
			)
		}
		live.permission?.let { perm ->
			addCard(
				getString(R.string.dsh_permission_title) + " · " + perm.toolName,
				perm.what,
				listOf(
					getString(R.string.dsh_permission_allow) to { sessions.answerPermission(perm.requestKey, true) },
					getString(R.string.dsh_permission_deny) to { sessions.answerPermission(perm.requestKey, false) },
				),
			)
		}
		live.question?.let { q ->
			q.questions.forEach { question ->
				val options = question.options.take(4).map { opt ->
					opt.label to {
						sessions.answerQuestion(q.requestKey, mapOf(question.id to (listOf(opt.label) to null)))
					}
				}
				addCard(getString(R.string.dsh_question_title), question.header ?: question.text, options)
			}
		}
	}

	/** Rounded warning card with a title and buttons. */
	private fun addCard(title: String, detail: String, buttons: List<Pair<String, () -> Unit>>) {
		val box = LinearLayout(this).apply {
			orientation = LinearLayout.VERTICAL
			setPadding(16, 12, 16, 10)
			background = GradientDrawable().apply {
				cornerRadius = 36f
				setColor(0xFFFFFBEB.toInt())
				setStroke(2, 0xFFF3D18A.toInt())
			}
		}
		box.addView(TextView(this).apply {
			text = title
			textSize = 14f
			setTypeface(typeface, android.graphics.Typeface.BOLD)
			setTextColor(0xFF7A5300.toInt())
		})
		if (detail.isNotBlank()) box.addView(TextView(this).apply {
			text = detail
			textSize = 12f
			setTextColor(0xFF7A5300.toInt())
			setPadding(0, 4, 0, 0)
		})
		val row = LinearLayout(this).apply {
			orientation = LinearLayout.HORIZONTAL
			gravity = Gravity.END
			setPadding(0, 8, 0, 0)
		}
		buttons.forEach { (label, action) ->
			row.addView(TextView(this).apply {
				text = label
				textSize = 13.5f
				setTextColor(0xFF4D6BFE.toInt())
				setPadding(12, 6, 12, 6)
				setOnClickListener { action() }
			})
		}
		box.addView(row)
		messages.addView(box, LinearLayout.LayoutParams(
			ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT,
		).apply { topMargin = 8; bottomMargin = 4 })
	}

	// ---- 改动建议：AI 提的改动在这里点「应用」才落盘 ------------------------------------------------

	private val proposalCards = mutableMapOf<String, View>()

	/** Keeps one card per pending proposal, removing it when 应用/放弃 resolves the proposal. */
	private fun observeProposals() {
		lifecycleScope.launch {
			io.github.jackwener.dsh.core.ide.EditProposals.pending.collect { list ->
				val ids = list.map { it.id }.toSet()
				proposalCards.keys.filter { it !in ids }.forEach { id ->
					proposalCards.remove(id)?.let { view -> runCatching { messages.removeView(view) } }
				}
				list.filter { it.id !in proposalCards.keys }.forEach { proposal ->
					runCatching { proposalCards[proposal.id] = addProposalCard(proposal) }
				}
			}
		}
	}

	private fun addProposalCard(proposal: io.github.jackwener.dsh.core.ide.EditProposals.Proposal): View {
		val box = LinearLayout(this).apply {
			orientation = LinearLayout.VERTICAL
			setPadding(16, 12, 16, 10)
			background = GradientDrawable().apply {
				cornerRadius = 36f
				setColor(0xFFFFFBEB.toInt())
				setStroke(2, 0xFFF3D18A.toInt())
			}
		}
		box.addView(TextView(this).apply {
			text = DshLang.t("AI 想修改 ${proposal.displayPath}", "The AI wants to change ${proposal.displayPath}")
			textSize = 13f
			setTypeface(typeface, android.graphics.Typeface.BOLD)
			setTextColor(0xFF7A5300.toInt())
		})
		box.addView(TextView(this).apply {
			text = buildString {
				proposal.summary?.takeIf { it.isNotBlank() }?.let { append(it).append('\n') }
				append("+").append(proposal.added).append(" / -").append(proposal.removed).append(DshLang.t(" 行", " lines"))
			}
			textSize = 11.5f
			setTextColor(0xFF7A5300.toInt())
			setPadding(0, 4, 0, 8)
		})
		// The actual diff, collapsed by default: enough to judge the change without leaving the chat.
		val diff = io.github.jackwener.dsh.core.ide.EditProposals.diff(proposal)
		if (diff.isNotBlank()) {
			box.addView(TextView(this).apply {
				text = DshLang.t("查看逐行改动", "Show the diff")
				textSize = 12f
				setTextColor(0xFF4D6BFE.toInt())
				setPadding(0, 0, 0, 4)
				setOnClickListener { v ->
					val tv = v as TextView
					if (tv.tag == null) {
						tv.tag = "open"
						tv.text = diff
						tv.setTextColor(0xFF5B6472.toInt())
						tv.setBackgroundColor(0xFFF7F8FA.toInt())
						tv.setPadding(12, 8, 12, 8)
						tv.setTextIsSelectable(true)
					} else {
						tv.tag = null
						tv.text = DshLang.t("查看逐行改动", "Show the diff")
						tv.setTextColor(0xFF4D6BFE.toInt())
						tv.setBackgroundColor(0x00000000)
						tv.setPadding(0, 0, 0, 4)
					}
				}
			})
		}
		val row = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
		row.addView(pill(DshLang.t("应用", "Apply")) {
			val result = io.github.jackwener.dsh.core.ide.EditProposals.accept(proposal.id)
			result.onSuccess { addLine(DshLang.t("已应用到 ${proposal.displayPath}（原文件备份为 .dsh-bak）", "Applied to ${proposal.displayPath} (the original is kept as .dsh-bak)"), assistant = true, dim = true) }
				.onFailure { addLine(DshLang.t("应用失败：", "Apply failed: ") + "${it.message}", assistant = true, dim = true) }
		})
		row.addView(pill(DshLang.t("放弃", "Discard")) { io.github.jackwener.dsh.core.ide.EditProposals.reject(proposal.id) })
		box.addView(row)
		messages.addView(box, LinearLayout.LayoutParams(
			ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT,
		).apply { topMargin = 8; bottomMargin = 4 })
		return box
	}

	/** A small outlined action for the proposal card. */
	private fun pill(label: String, onClick: () -> Unit): TextView = TextView(this).apply {
		text = label
		textSize = 12.5f
		gravity = Gravity.CENTER
		setTextColor(0xFF7A5300.toInt())
		setPadding(34, 14, 34, 14)
		background = GradientDrawable().apply {
			cornerRadius = 30f
			setColor(0xFFFFF4DB.toInt())
			setStroke(1, 0xFFF3D18A.toInt())
		}
		setOnClickListener { onClick() }
		setPaddingRelative(20, 8, 20, 8)
		layoutParams = LinearLayout.LayoutParams(
			LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT,
		).apply { marginEnd = 12 }
	}

	private fun submit() {
		val id = sessionId ?: return
		val text = input.text?.toString()?.trim().orEmpty()
		// stop only when there is nothing to send (upstream: stop = running && empty)
		if (lastRunning && text.isEmpty() && pendingImages.isEmpty()) {
			lifecycleScope.launch { runCatching { sessions.stop(id) } }
			return
		}
		// images alone are a message too (upstream sends them without text)
		if (text.isEmpty() && pendingImages.isEmpty()) return
		input.setText("")
		val images = pendingImages.toList()
		pendingImages.clear()
		refreshAttachStrip()
		// dsh logs the count, not the bytes: the bubble's thumbnails come from this copy.
		lastSentImages = images
		lastSentText = text
		lifecycleScope.launch {
			runCatching { sessions.send(id, text, images) }
				.onFailure { addLine(DshLang.t("发送失败：", "Send failed: ") + (it.message ?: ""), assistant = true, dim = true) }
		}
	}

	/** Send arrow, or the stop square while a turn runs and the composer is empty (upstream rule). */
	private fun refreshSendButton() {
		val stop = lastRunning && (input.text?.toString()?.trim().isNullOrEmpty())
		(findViewById<ImageButton>(R.id.chat_send))?.apply {
			setImageResource(if (stop) R.drawable.ic_line_stop else R.drawable.ic_line_arrow_up)
			contentDescription = getString(if (stop) R.string.dsh_chat_stop else R.string.dsh_chat_send)
		}
	}

	// ---- todo dock ----------------------------------------------------------------------

	/** Which todo rows are open (the upstream dock starts collapsed, header tap expands it). */
	private var todoOpen = false
	private var lastTodos: List<io.github.jackwener.dsh.core.session.TodoItem>? = null
	private var lastTodosWritten = false
	/** The turn just ended: keep the finished checklist up for [TODO_DOCK_GRACE_MS] (our addition). */
	private var todoGrace = false
	private var todoWasRunning = false
	private val hideTodoDock = Runnable {
		todoGrace = false
		findViewById<View>(R.id.chat_todo)?.visibility = View.GONE
	}

	/**
	 * Upstream TodoPanel: the running turn's checklist sits above the composer while the turn runs.
	 * [refreshTodoDock] remembers the list, [rebuildTodoDock] draws it, so the header tap does not
	 * need the conversation again. After the turn the finished list stays for a moment, so 全部完成
	 * is readable without scrolling the stream.
	 */
	private fun refreshTodoDock(conversation: Conversation, running: Boolean) {
		val box = findViewById<View>(R.id.chat_todo) ?: return
		lastTodos = conversation.todos
		lastTodosWritten = conversation.turns.lastOrNull()
			?.let { it.status == io.github.jackwener.dsh.core.session.TurnStatus.Running && it.todos != null } == true
		if (running) {
			todoWasRunning = true
			todoGrace = false
			box.removeCallbacks(hideTodoDock)
			rebuildTodoDock()
			return
		}
		if (!todoWasRunning) return
		todoWasRunning = false
		todoOpen = false
		todoGrace = true
		rebuildTodoDock()
		if (box.visibility == View.VISIBLE) {
			box.removeCallbacks(hideTodoDock)
			box.postDelayed(hideTodoDock, TODO_DOCK_GRACE_MS)
		}
	}

	private fun rebuildTodoDock() {
		val box = findViewById<LinearLayout>(R.id.chat_todo) ?: return
		box.removeAllViews()
		val todos = lastTodos
		val d = resources.displayMetrics.density
		// upstream todoDockMode(): nothing to show, and a finished list only for this very turn
		if (todos.isNullOrEmpty()) {
			box.visibility = View.GONE
			return
		}
		val allDone = todos.all { it.status == "completed" }
		if (allDone && !lastTodosWritten && !todoGrace) {
			box.visibility = View.GONE
			return
		}
		box.visibility = View.VISIBLE
		val done = todos.count { it.status == "completed" }
		val active = todos.count { it.status == "in_progress" }
		val pending = todos.size - done - active

		val header = LinearLayout(this).apply {
			orientation = LinearLayout.HORIZONTAL
			gravity = Gravity.CENTER_VERTICAL
			setPadding(0, (5 * d).toInt(), 0, (5 * d).toInt())
		}
		header.addView(android.widget.ImageView(this).apply {
			setImageResource(R.drawable.dsw_checklist_outline)
			imageTintList = android.content.res.ColorStateList.valueOf(0xFF6B7280.toInt())
			contentDescription = getString(R.string.todos)
		}, LinearLayout.LayoutParams((16 * d).toInt(), (16 * d).toInt()).apply { marginEnd = (6 * d).toInt() })
		header.addView(TextView(this).apply {
			text = getString(R.string.todos)
			textSize = 12f
			setTextColor(0xFF111418.toInt())
		})
		header.addView(TextView(this).apply {
			text = if (allDone) {
				getString(R.string.todos_all_done) + " · " + todos.size + "/" + todos.size
			} else {
				getString(R.string.todo_progress, done, active, pending)
			}
			textSize = 11.5f
			maxLines = 1
			ellipsize = android.text.TextUtils.TruncateAt.END
			setTextColor(0xFF9AA1AA.toInt())
			setPadding((8 * d).toInt(), 0, (4 * d).toInt(), 0)
		}, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
		if (!allDone) {
			header.addView(android.widget.ImageView(this).apply {
				setImageResource(R.drawable.ic_line_chevron_down)
				imageTintList = android.content.res.ColorStateList.valueOf(0xFF9AA1AA.toInt())
				rotation = if (todoOpen) 180f else 0f
			}, LinearLayout.LayoutParams((14 * d).toInt(), (14 * d).toInt()))
			header.isClickable = true
			header.setOnClickListener {
				todoOpen = !todoOpen
				rebuildTodoDock()
			}
		}
		box.addView(header, LinearLayout.LayoutParams(
			ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT,
		))

		if (allDone || !todoOpen) return
		val list = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
		todos.forEach { item ->
			val row = LinearLayout(this).apply {
				orientation = LinearLayout.HORIZONTAL
				gravity = Gravity.CENTER_VERTICAL
				setPadding(0, (3 * d).toInt(), 0, (3 * d).toInt())
			}
			row.addView(View(this).apply {
				background = GradientDrawable().apply {
					shape = GradientDrawable.OVAL
					setColor(
						when (item.status) {
							"completed" -> 0xFF12B76A.toInt()
							"in_progress" -> 0xFF4D6BFE.toInt()
							else -> 0xFFD0D5DD.toInt()
						},
					)
				}
			}, LinearLayout.LayoutParams((7 * d).toInt(), (7 * d).toInt()).apply {
				marginStart = (4 * d).toInt()
				marginEnd = (11 * d).toInt()
			})
			row.addView(TextView(this).apply {
				text = item.content
				textSize = 11.5f
				maxLines = 2
				ellipsize = android.text.TextUtils.TruncateAt.END
				setTextColor(
					when (item.status) {
						"completed" -> 0xFF9AA1AA.toInt()
						"in_progress" -> 0xFF111418.toInt()
						else -> 0xFF5B6472.toInt()
					},
				)
			}, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
			list.addView(row)
		}
		val scroll = android.widget.ScrollView(this).apply { addView(list) }
		box.addView(scroll, LinearLayout.LayoutParams(
			ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT,
		).apply { bottomMargin = (4 * d).toInt() })
		// upstream caps the checklist at 180 dp; anything longer scrolls inside the dock
		scroll.post {
			val cap = (180 * d).toInt()
			if (scroll.height > cap) {
				scroll.layoutParams.height = cap
				scroll.requestLayout()
			}
		}
	}

	// ---- render -------------------------------------------------------------------------

	private fun render(conversation: Conversation, running: Boolean, pending: io.github.jackwener.dsh.core.session.PendingUser? = null) {
		// the context meter and the todo dock follow the conversation even when the message list
		// itself is unchanged (dsh logs todo writes without adding a block)
		refreshContextRing(conversation.contextTokens)
		refreshTodoDock(conversation, running)
		livePending = pending
		// Per-turn stamps instead of one big string: while a turn streams only its own stamp changes,
		// so only that turn is rebuilt. The stamp counts the characters of every block as well, so a
		// text or reasoning block that keeps growing is redrawn as it arrives instead of at the end.
		val stamps = conversation.turns.map { turn -> turn.key + "|" + turn.status.name + "|" + turn.blocks.size + "|" + turn.blocks.sumOf { blockChars(it) } } +
			listOfNotNull(pending?.let { "u|" + it.text.length + "|" + it.images })
		val runningChanged = running != lastRunning
		if (!runningChanged && stamps == lastTurnStamps) return
		lastRunning = running
		// A turn that just ended leaves its duration on the header: "思考完成 · 用时 42s".
		if (runningChanged && !running) finishThinkTimer()
		// Every new state is progress: the stuck-turn check counts from here.
		lastProgressAt = android.os.SystemClock.elapsedRealtime()
		stuckNoticed = false
		refreshSendButton()
		greeting.visibility = if (conversation.turns.isEmpty() && pending == null) View.VISIBLE else View.GONE
		lastAssistantText = conversation.turns.asReversed().asSequence()
			.flatMap { it.blocks.asReversed().asSequence() }
			.filterIsInstance<Block.Text>()
			.map { it.text }
			.firstOrNull { it.isNotBlank() }

		val tailOnly = !runningChanged && stamps.isNotEmpty() && stamps.size == lastTurnStamps.size &&
			stamps.subList(0, stamps.size - 1) == lastTurnStamps.subList(0, lastTurnStamps.size - 1)
		if (tailOnly && lastTurnStart in 0..messages.childCount) {
			// Only the last turn changed: drop its views and build them again.
			while (messages.childCount > lastTurnStart) messages.removeViewAt(messages.childCount - 1)
			renderTurn(conversation, conversation.turns.lastIndex, running)
		} else {
			messages.removeAllViews()
			lastTurnStart = 0
			conversation.turns.forEachIndexed { index, _ ->
				lastTurnStart = messages.childCount
				renderTurn(conversation, index, running)
			}
			// A conversation with no turn yet: the message the composer just took is the first thing on screen.
			if (conversation.turns.isEmpty() && pending != null) {
				addUserBubble(pending.text, pending.images, 0, thumbsFor(pending))
				if (running) addThinkingRow("new")
			}
		}
		lastTurnStamps = stamps
		scroll.post { scroll.fullScroll(View.FOCUS_DOWN) }
	}

	/** Characters a block contributes to its turn's stamp: a growing text/reasoning block must redraw. */
	private fun blockChars(b: Block): Int = when (b) {
		is Block.Text -> b.text.length
		is Block.Reasoning -> b.text.length
		is Block.Tool -> (b.result?.length ?: 0) + b.state.name.length
		else -> 0
	}

	/** Thumbnails for a pending prompt: the images this screen took, when the counts match. */
	private fun thumbsFor(pending: io.github.jackwener.dsh.core.session.PendingUser): List<String> =
		if (pending.images > 0 && pending.images == lastSentImages.size) lastSentImages.map { it.second } else emptyList()

	/** Renders one turn (user bubble, process rows, texts, notices) at the end of [messages]. */
	private fun renderTurn(conversation: Conversation, index: Int, running: Boolean) {
		val turn = conversation.turns.getOrNull(index) ?: return
		val live = running && index == conversation.turns.lastIndex
		val pending = livePending
		val user = turn.user
		if (user != null) {
			// upstream shows the attachments inside the user's message; the log only carries counts, so
			// the bubble names them and, for a message this screen sent, shows its own thumbnails
			val thumbs = when {
				live && pending != null && pending.text == user.text && pending.images == user.images -> thumbsFor(pending)
				lastSentText == user.text && user.images == lastSentImages.size -> lastSentImages.map { it.second }
				else -> emptyList()
			}
			addUserBubble(user.text, user.images, user.files, thumbs)
		} else if (live && pending != null && pending.text.isNotBlank()) {
			// dsh has not logged this turn's prompt yet: the composer's own copy keeps the bubble on screen.
			addUserBubble(pending.text, pending.images, 0, thumbsFor(pending))
		}
		val process = turn.blocks.filter { it is Block.Reasoning || it is Block.Tool }
		val texts = turn.blocks.filterIsInstance<Block.Text>()
		val notices = turn.blocks.filter { it is Block.Notice || it is Block.Compaction }
		if (process.isNotEmpty()) addProcessBlocks(index, process, live, turn.key)
		texts.forEach { b -> if (b.text.isNotBlank()) addMarkdown(b.text, b.key, live) }
		notices.forEach { b ->
			when (b) {
				is Block.Notice -> addLine(b.text, assistant = true, dim = true)
				is Block.Compaction -> addLine(DshLang.t("上下文已压缩", "Context compacted"), assistant = true, dim = true)
				else -> Unit
			}
		}
		// The live turn has nothing to show yet: say 思考中 and keep the seconds moving, so the screen
		// never looks frozen while the model works (rows take over as soon as they arrive).
		if (live && process.isEmpty() && texts.none { it.text.isNotBlank() } && notices.isEmpty()) addThinkingRow(turn.key)
	}

	/** The live turn's placeholder: 💭 思考中 Ns, whose clock the ticker keeps running until the turn ends. */
	private fun addThinkingRow(key: String) {
		val row = LinearLayout(this).apply {
			orientation = LinearLayout.HORIZONTAL
			gravity = Gravity.CENTER_VERTICAL
			minimumHeight = (32 * resources.displayMetrics.density).toInt()
			setPadding(2, 0, 2, 0)
		}
		row.addView(TextView(this).apply { text = "💭"; textSize = 11f; setPadding(0, 0, 6, 0) })
		val header = TextView(this).apply {
			text = DshLang.t("思考中…", "Thinking…")
			textSize = 12f
			setTextColor(0xFF8A9099.toInt())
		}
		row.addView(header)
		messages.addView(row)
		startThinkTimer(header, 0, key)
	}

	/** Thinking row, as upstream: icon + 思考 + first-line preview, tap to expand the full text. */
	private fun addReasoningRow(text: String, live: Boolean, key: String = "turn") {
		val preview = text.lineSequence().map { it.trim().trimStart('#', '*', '-', ' ') }
			.firstOrNull { it.isNotBlank() }.orEmpty()
		val body = TextView(this).apply {
			this.text = text
			textSize = 12f
			setTextColor(0xFF6B7280.toInt())
			setPadding((22 * resources.displayMetrics.density).toInt(), 4, 8, 6)
			setLineSpacing(0f, 1.15f)
			visibility = View.GONE
		}
		val row = LinearLayout(this).apply {
			orientation = LinearLayout.HORIZONTAL
			gravity = Gravity.CENTER_VERTICAL
			minimumHeight = (32 * resources.displayMetrics.density).toInt()
			setPadding(2, 0, 2, 0)
			setOnClickListener { body.visibility = if (body.visibility == View.VISIBLE) View.GONE else View.VISIBLE }
		}
		row.addView(TextView(this).apply { this.text = "💭"; textSize = 11f; setPadding(0, 0, 6, 0) })
		// 这个 label 就是计时器写入的位置：live 时每秒显示「思考中 Ns」，结束变「思考完成 · 用时 Ns」。
		val header = TextView(this).apply {
			this.text = getString(R.string.dsh_think)
			textSize = 12f
			setTextColor(0xFF8A9099.toInt())
		}
		row.addView(header)
		if (preview.isNotBlank()) row.addView(TextView(this).apply {
			this.text = "  · " + preview
			textSize = 12f
			setTextColor(0xFF9AA1AA.toInt())
			maxLines = 1
			ellipsize = android.text.TextUtils.TruncateAt.END
		}, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
		messages.addView(row)
		messages.addView(body)
		// 只有正在跑的这一行才计时（历史行保持静态标签）。
		if (live) startThinkTimer(header, 0, key)
	}

	/** Tool row, as upstream: icon + tool title + summary, tap to expand. */
	private fun addToolRow(name: String, state: ToolState) {
		val mark = when (state) {
			ToolState.Running -> "…"
			ToolState.Done -> "✓"
			ToolState.Error -> "✕"
			else -> "·"
		}
		val row = LinearLayout(this).apply {
			orientation = LinearLayout.HORIZONTAL
			gravity = Gravity.CENTER_VERTICAL
			minimumHeight = (32 * resources.displayMetrics.density).toInt()
			setPadding(2, 0, 2, 0)
		}
		row.addView(TextView(this).apply { this.text = "🔧"; textSize = 11f; setPadding(0, 0, 6, 0) })
		row.addView(TextView(this).apply {
			this.text = name
			textSize = 12f
			setTextColor(0xFF8A9099.toInt())
		})
		row.addView(TextView(this).apply {
			this.text = "  · " + mark
			textSize = 12f
			setTextColor(0xFF9AA1AA.toInt())
		})
		messages.addView(row)
	}

	/** Tool calls collapse into a group only from two up, as upstream does. */
	private fun addProcessBlocks(index: Int, blocks: List<Block>, live: Boolean, key: String = "turn") {
		val tools = blocks.filterIsInstance<Block.Tool>()
		if (tools.size < 2) {
			blocks.forEach { b ->
				when (b) {
					is Block.Reasoning -> if (b.text.isNotBlank()) addReasoningRow(b.text, live, key)
					is Block.Tool -> addToolRow(b.name, b.state)
					else -> Unit
				}
			}
			return
		}
		val body = LinearLayout(this).apply {
			orientation = LinearLayout.VERTICAL
			visibility = View.GONE
		}
		blocks.forEach { b ->
			when (b) {
				is Block.Reasoning -> if (b.text.isNotBlank()) body.addView(TextView(this).apply {
					text = b.text
					textSize = 12f
					setTextColor(0xFF6B7280.toInt())
					setPadding((22 * resources.displayMetrics.density).toInt(), 4, 8, 6)
				})
				is Block.Tool -> body.addView(TextView(this).apply {
					text = "🔧 " + b.name
					textSize = 11.5f
					setTextColor(0xFF8A9099.toInt())
					setPadding((22 * resources.displayMetrics.density).toInt(), 3, 8, 3)
				})
				else -> Unit
			}
		}
		val header = LinearLayout(this).apply {
			orientation = LinearLayout.HORIZONTAL
			gravity = Gravity.CENTER_VERTICAL
			minimumHeight = (32 * resources.displayMetrics.density).toInt()
			setPadding(2, 0, 2, 0)
			setOnClickListener { body.visibility = if (body.visibility == View.VISIBLE) View.GONE else View.VISIBLE }
		}
		header.addView(TextView(this).apply { text = "▾"; textSize = 11f; setTextColor(0xFF8A9099.toInt()); setPadding(0, 0, 6, 0) })
		val label = TextView(this).apply {
			text = getString(if (live) R.string.dsh_thinking_now else R.string.dsh_think) + " · " + tools.size + DshLang.t(" 步", " steps")
			textSize = 12f
			setTextColor(0xFF8A9099.toInt())
		}
		header.addView(label)
		// The live header is the heartbeat: it counts the seconds so "thinking" never looks like "stuck".
		if (live) startThinkTimer(label, tools.size, key)
		messages.addView(header)
		messages.addView(body)
	}

	/** Assistant prose on the bare canvas; the user speaks in a pale blue pill. */
	private fun addLine(text: String, assistant: Boolean, dim: Boolean = false) {
		val tv = TextView(this).apply {
			this.text = text
			textSize = if (dim) 12f else 14f
			setTextIsSelectable(true)
			setLineSpacing(0f, 1.15f)
			setPadding(4, 5, 4, 5)
			setTextColor(
				when {
					dim -> 0xFF8A9099.toInt()
					assistant -> 0xFF111418.toInt()
					else -> 0xFF1B2A41.toInt()
				},
			)
			if (!assistant) {
				background = GradientDrawable().apply {
					cornerRadius = 36f
					setColor(0xFFEDF2FF.toInt())
				}
				setPadding(16, 10, 16, 10)
			}
		}
		// Dynamic content arrives after the one-shot pass, so each new line is recoloured on its own.
		DshPalette.recolorForNight(tv)
		messages.addView(tv, LinearLayout.LayoutParams(
			ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT,
		).apply {
			topMargin = 5
			gravity = if (assistant) Gravity.START else Gravity.END
		})
	}

	// ---- sessions -----------------------------------------------------------------------

	/** Conversation picker: a white rounded card, one row per conversation. */
	/** Conversation list inside the drawer, newest first. */
	private fun buildDrawerSessions() {
		lifecycleScope.launch {
			val container = findViewById<LinearLayout>(R.id.drawer_sessions) ?: return@launch
			container.removeAllViews()
			val rows = sessions.topLevelSessions().firstOrNull()
				?.filter { io.github.jackwener.dsh.core.session.SessionVisibility.listed(it) }
				.orEmpty()
			if (rows.isEmpty()) {
				container.addView(TextView(this@DshChatActivity).apply {
					text = getString(R.string.dsh_chat_untitled)
					textSize = 12f
					setTextColor(0xFF8A9099.toInt())
					setPadding(14, 16, 14, 16)
				})
				return@launch
			}
			rows.forEach { row ->
				container.addView(TextView(this@DshChatActivity).apply {
					text = row.title.ifBlank { getString(R.string.dsh_chat_untitled) }
					textSize = 14f
					setTextColor(0xFF111418.toInt())
					maxLines = 1
					ellipsize = android.text.TextUtils.TruncateAt.END
					setPadding(14, 14, 14, 14)
					setOnClickListener {
						resetRenderState()
						messages.removeAllViews()
						openSession(row.id)
						drawer.closeDrawers()
					}
				})
			}
		}
	}

	private fun showSessions() {
		lifecycleScope.launch {
			val rows = sessions.topLevelSessions().firstOrNull()
				?.filter { io.github.jackwener.dsh.core.session.SessionVisibility.listed(it) }
				.orEmpty()
			val dialog = android.app.Dialog(this@DshChatActivity)
			val card = LinearLayout(this@DshChatActivity).apply {
				orientation = LinearLayout.VERTICAL
				background = GradientDrawable().apply {
					cornerRadius = 56f
					setColor(0xFFFFFFFF.toInt())
				}
				setPadding(0, 12, 0, 8)
			}
			card.addView(TextView(this@DshChatActivity).apply {
				text = getString(R.string.dsh_chat_sessions)
				textSize = 17f
				setTypeface(typeface, android.graphics.Typeface.BOLD)
				setTextColor(0xFF111418.toInt())
				setPadding(28, 18, 28, 10)
			})
			card.addView(TextView(this@DshChatActivity).apply {
				text = DshLang.t("长按某一条可以删除", "Long-press a row to delete it")
				textSize = 11.5f
				setTextColor(0xFF8A9099.toInt())
				setPadding(28, 0, 28, 8)
			})
			val list = LinearLayout(this@DshChatActivity).apply {
				orientation = LinearLayout.VERTICAL
				setPadding(12, 0, 12, 0)
			}
			if (rows.isEmpty()) {
				list.addView(TextView(this@DshChatActivity).apply {
					text = getString(R.string.dsh_chat_untitled)
					textSize = 14f
					setTextColor(0xFF8A9099.toInt())
					setPadding(24, 20, 24, 20)
				})
			} else {
				rows.forEach { row ->
					val item = LinearLayout(this@DshChatActivity).apply {
						orientation = LinearLayout.VERTICAL
						setPadding(20, 14, 20, 14)
						background = GradientDrawable().apply {
							cornerRadius = 36f
							setColor(0x00FFFFFF)
						}
						setOnClickListener {
							resetRenderState()
							messages.removeAllViews()
							openSession(row.id)
							dialog.dismiss()
						}
						setOnLongClickListener {
							androidx.appcompat.app.AlertDialog.Builder(this@DshChatActivity)
								.setMessage(getString(R.string.dsh_chat_delete_hint))
								.setPositiveButton(R.string.dsh_automation_delete) { _, _ ->
									lifecycleScope.launch {
										runCatching { sessions.deleteSession(row.id) }
										dialog.dismiss()
										// Reopen so the deleted entry is really gone from the list.
										delay(120)
										showSessions()
									}
								}
								.setNegativeButton(R.string.dsh_chat_key_cancel, null)
								.show()
							true
						}
					}
					item.addView(TextView(this@DshChatActivity).apply {
						text = row.title.ifBlank { getString(R.string.dsh_chat_untitled) }
						textSize = 15.5f
						setTextColor(0xFF111418.toInt())
					})
					item.addView(TextView(this@DshChatActivity).apply {
						text = DateFormat.format("MM-dd HH:mm", row.updatedAt)
						textSize = 12f
						setTextColor(0xFF8A9099.toInt())
						setPadding(0, 3, 0, 0)
					})
					list.addView(item)
				}
			}
			card.addView(list, LinearLayout.LayoutParams(
				ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f,
			))
			val actions = LinearLayout(this@DshChatActivity).apply {
				orientation = LinearLayout.HORIZONTAL
				gravity = Gravity.END
				setPadding(20, 8, 20, 10)
			}
			actions.addView(TextView(this@DshChatActivity).apply {
				text = getString(R.string.dsh_chat_new)
				textSize = 14.5f
				setTextColor(0xFF4D6BFE.toInt())
				setPadding(16, 12, 16, 12)
				setOnClickListener { startNewSession(); dialog.dismiss() }
			})
			actions.addView(TextView(this@DshChatActivity).apply {
				text = getString(R.string.dsh_chat_close)
				textSize = 14.5f
				setTextColor(0xFF5B6472.toInt())
				setPadding(16, 12, 16, 12)
				setOnClickListener { dialog.dismiss() }
			})
			card.addView(actions)
			dialog.setContentView(card)
			dialog.window?.setBackgroundDrawableResource(android.R.color.transparent)
			dialog.window?.setLayout(
				(resources.displayMetrics.widthPixels * 0.88f).toInt(),
				(resources.displayMetrics.heightPixels * 0.62f).toInt(),
			)
			dialog.show()
		}
	}

	// ---- model row ----------------------------------------------------------------------


	/**
	 * The row shows the conversation's own model (what the next message will run), falling back to
	 * the engine's live route before the first message. The engine catalog stays empty on this
	 * build, so nothing here depends on it.
	 */
	private fun refreshModelRow() {
		val id = sessionId
		lifecycleScope.launch {
			val sessionModel = id?.let { runCatching { sessions.state(it).value.model }.getOrNull() }
			liveModel = sessionModel
			val modelId = sessionModel?.model ?: engine.currentRoute?.model ?: "deepseek-flash"
			val effort = sessionModel?.effort ?: engine.currentRoute?.effort.orEmpty()
			val label = modelDisplayName(modelId).removePrefix("DeepSeek-").removePrefix("deepseek-") +
				if (!effort.isNullOrBlank()) " · " + effort else ""
			findViewById<TextView>(R.id.chat_model_label)?.text = label
			// the attachment warning names the model, so refresh it when the model changes
			refreshAttachStrip()
		}
	}

	/** The full name this app shows for a model id (the chip drops the vendor prefix). */
	private fun modelDisplayName(modelId: String?): String = when (modelId) {
		null -> getString(R.string.dsh_chat_model_default)
		"deepseek-flash" -> "DeepSeek-V4.1-Flash"
		"deepseek-v4-pro" -> "DeepSeek-V4-Pro"
		else -> modelId
	}

	/**
	 * Model menu, laid out like the original Composer's DMenu: a DeepSeek section with the two
	 * DeepSeek models, then the reasoning effort section, then a hint line. One menu, not two.
	 */
	/**
	 * The model menu, rendered with the upstream Compose primitives (DshTheme + DMenu's own
	 * MenuItem/MenuSectionTitle/MenuDivider), inside a ComposeView hosted by the View screen.
	 */
	private fun showComposeModelMenu() {
		val route = engine.currentRoute
		val provider = route?.provider ?: "deepseek-official"
		val currentModel = route?.model ?: "deepseek-flash"
		val currentEffort = route?.effort.orEmpty()
		// ComponentDialog supplies a ViewTreeLifecycleOwner, without which a ComposeView inside a
		// plain Dialog cannot create its recomposer.
		val dialog = androidx.activity.ComponentDialog(this)
		val compose = androidx.compose.ui.platform.ComposeView(this).apply {
			setContent {
				io.github.jackwener.dsh.designsystem.DshTheme {
					val models = listOf(
						"deepseek-flash" to "DeepSeek-V4.1-Flash",
						"deepseek-v4-pro" to "DeepSeek-V4-Pro",
					)
					val efforts = listOf(
						"" to getString(R.string.dsh_effort_off),
						"low" to getString(R.string.dsh_effort_low),
						"high" to getString(R.string.dsh_effort_high),
						"max" to getString(R.string.dsh_effort_max),
					)
					androidx.compose.foundation.layout.Column(
						androidx.compose.ui.Modifier
							.padding(12.dp)
							.clip(io.github.jackwener.dsh.designsystem.Radius.lg)
							.background(io.github.jackwener.dsh.designsystem.Dsh.colors.bgLayer2)
							.padding(6.dp),
					) {
						io.github.jackwener.dsh.designsystem.MenuSectionTitle(getString(R.string.dsh_menu_models))
						models.forEach { (id, label) ->
							io.github.jackwener.dsh.designsystem.MenuItem(
								text = label,
								onClick = {
									dialog.dismiss()
									val session = sessionId ?: return@MenuItem
									lifecycleScope.launch {
										runCatching { sessions.setModel(session, SessionModel(provider, id, currentEffort.ifBlank { null })) }
										refreshModelRow()
									}
								},
								selected = id == currentModel,
							)
						}
						io.github.jackwener.dsh.designsystem.MenuDivider()
						io.github.jackwener.dsh.designsystem.MenuSectionTitle(getString(R.string.dsh_menu_effort))
						efforts.forEach { (effort, label) ->
							io.github.jackwener.dsh.designsystem.MenuItem(
								text = label,
								onClick = {
									dialog.dismiss()
									val session = sessionId ?: return@MenuItem
									lifecycleScope.launch {
										runCatching { sessions.setModel(session, SessionModel(provider, currentModel, effort.ifBlank { null })) }
										refreshModelRow()
									}
								},
								selected = effort == currentEffort,
							)
						}
					}
				}
			}
		}
		dialog.setContentView(compose)
		dialog.window?.setBackgroundDrawableResource(android.R.color.transparent)
		dialog.window?.setLayout(
			(280 * resources.displayMetrics.density).toInt(),
			android.view.ViewGroup.LayoutParams.WRAP_CONTENT,
		)
		dialog.show()
	}

	private fun showModelMenu() {
		val route = engine.currentRoute
		// the menu shows (and keeps) what this conversation runs: same values as the chip
		val sessionModel = liveModel
		val provider = sessionModel?.provider ?: route?.provider ?: "deepseek-official"
		val currentModel = sessionModel?.model ?: route?.model ?: "deepseek-flash"
		val currentEffort = sessionModel?.effort ?: route?.effort.orEmpty()
		val models = listOf(
			"deepseek-flash" to "DeepSeek-V4.1-Flash",
			"deepseek-v4-pro" to "DeepSeek-V4-Pro",
		)
		val efforts = listOf(
			"off" to getString(R.string.dsh_effort_off),
			"low" to getString(R.string.dsh_effort_low),
			"high" to getString(R.string.dsh_effort_high),
			"max" to getString(R.string.dsh_effort_max),
		)

		var dismissMenu: () -> Unit = {}
		val card = LinearLayout(this).apply {
			orientation = LinearLayout.VERTICAL
			// upstream DMenu: menu fill #F8F9FA, 16dp corners, hairline outline, 8dp shadow
			background = GradientDrawable().apply {
				cornerRadius = 16f * resources.displayMetrics.density
				setColor(0xFFF8F9FA.toInt())
				setStroke(1, 0xFFE3E5E8.toInt())
			}
			elevation = 8f * resources.displayMetrics.density
			setPadding(4, 4, 4, 4)
		}
		fun section(text: String) {
			card.addView(TextView(this).apply {
				this.text = text
				textSize = 11f
				setTypeface(typeface, android.graphics.Typeface.BOLD)
				setTextColor(0xFF8A9099.toInt())
				setPadding(8, 8, 8, 2)
			})
		}
		fun item(label: String, selected: Boolean, onClick: () -> Unit) {
			val row = LinearLayout(this).apply {
				orientation = LinearLayout.HORIZONTAL
				gravity = Gravity.CENTER_VERTICAL
				minimumHeight = (40 * resources.displayMetrics.density).toInt()
				setPadding(8, 6, 8, 6)
				setOnClickListener { onClick(); dismissMenu() }
			}
			row.addView(TextView(this).apply {
				text = label
				textSize = 12f
				setTextColor(0xFF111418.toInt())
			}, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
			if (selected) row.addView(TextView(this).apply {
				text = "✓"
				textSize = 14f
				setTextColor(0xFF111418.toInt())
			})
			card.addView(row)
		}
		fun divider() {
			card.addView(View(this).apply {
				setBackgroundColor(0xFFE3E5E8.toInt())
			}, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 1).apply {
				topMargin = (4 * resources.displayMetrics.density).toInt()
				bottomMargin = (4 * resources.displayMetrics.density).toInt()
				leftMargin = (8 * resources.displayMetrics.density).toInt()
				rightMargin = (8 * resources.displayMetrics.density).toInt()
			})
		}

		section(getString(R.string.dsh_menu_models))
		models.forEach { (id, label) ->
			item(label, id == currentModel) {
				val session = sessionId ?: return@item
				lifecycleScope.launch {
					runCatching { sessions.setModel(session, SessionModel(provider, id, currentEffort.ifBlank { null })) }
					refreshModelRow()
				}
			}
		}
		divider()
		section(getString(R.string.dsh_menu_effort))
		efforts.forEach { (effort, label) ->
			item(label, effort == currentEffort) {
				val session = sessionId ?: return@item
				lifecycleScope.launch {
					runCatching { sessions.setModel(session, SessionModel(provider, currentModel, effort.ifBlank { null })) }
					refreshModelRow()
				}
			}
		}
		divider()
		card.addView(TextView(this).apply {
			text = getString(R.string.dsh_menu_model_hint)
			textSize = 11.5f
			setTextColor(0xFF9AA1AA.toInt())
			setPadding(16, 8, 16, 4)
		})

		// Anchored to the chip like upstream DropdownMenu: measured first, then flipped above the
		// anchor when the space below is too small (the chip sits at the bottom of the screen).
		val anchor = findViewById<TextView>(R.id.chat_model_label)
		val width = (240 * resources.displayMetrics.density).toInt()
		val popup = android.widget.PopupWindow(card, width, ViewGroup.LayoutParams.WRAP_CONTENT, true).apply {
			isOutsideTouchable = true
			elevation = 8f * resources.displayMetrics.density
			setBackgroundDrawable(android.graphics.drawable.ColorDrawable(android.graphics.Color.TRANSPARENT))
		}
		dismissMenu = { popup.dismiss() }
		card.measure(
			android.view.View.MeasureSpec.makeMeasureSpec(width, android.view.View.MeasureSpec.EXACTLY),
			android.view.View.MeasureSpec.makeMeasureSpec(0, android.view.View.MeasureSpec.UNSPECIFIED),
		)
		val menuHeight = card.measuredHeight
		val metrics = resources.displayMetrics
		val location = IntArray(2)
		anchor.getLocationOnScreen(location)
		val spaceBelow = metrics.heightPixels - (location[1] + anchor.height)
		val flip = spaceBelow < menuHeight + (24 * metrics.density).toInt()
		// right-align the menu with the chip
		val anchorRight = location[0] + anchor.width
		val xoff = ((anchorRight - width)).coerceAtLeast((8 * metrics.density).toInt()) -
			location[0]
		if (flip) {
			popup.showAsDropDown(anchor, xoff, -(anchor.height + menuHeight + (8 * metrics.density).toInt()))
		} else {
			popup.showAsDropDown(anchor, xoff, (4 * metrics.density).toInt())
		}
	}

	private fun toggleReasoning() {
		val route = engine.currentRoute
		val provider = route?.provider ?: "deepseek-official"
		val model = route?.model ?: "deepseek-chat"
		val next = when (route?.effort) {
			null, "" -> "high"
			"high" -> "max"
			else -> ""
		}
		val id = sessionId ?: return
		lifecycleScope.launch {
			runCatching { sessions.setModel(id, SessionModel(provider, model, next.ifBlank { null })) }
			refreshModelRow()
		}
	}

	// ---- speech -------------------------------------------------------------------------

	/** One engine for the screen: a new TextToSpeech per tap leaked a bound service each time. */
	private var tts: TextToSpeech? = null
	private var ttsReady = false
	private var pendingSpeak: String? = null

	private fun speakLast() {
		val text = lastAssistantText
		if (text.isNullOrBlank()) {
			addLine(getString(R.string.dsh_chat_nothing_to_speak), assistant = true, dim = true)
			return
		}
		val spoken = text.take(4000)
		if (tts == null) {
			ttsReady = false
			pendingSpeak = spoken
			tts = runCatching {
				TextToSpeech(this) { status ->
					ttsReady = status == TextToSpeech.SUCCESS
					if (ttsReady) {
						tts?.language = Locale.CHINA
						pendingSpeak?.let { queued -> speak(queued) }
						pendingSpeak = null
					} else {
						addLine(getString(R.string.dsh_chat_tts_failed), assistant = true, dim = true)
					}
				}
			}.onFailure { addLine(getString(R.string.dsh_chat_tts_failed), assistant = true, dim = true) }.getOrNull()
			return
		}
		if (ttsReady) speak(spoken) else pendingSpeak = spoken
	}

	private fun speak(text: String) {
		runCatching { tts?.speak(text, TextToSpeech.QUEUE_FLUSH, null, "dsh-reply") }
			.onFailure { addLine(getString(R.string.dsh_chat_tts_failed), assistant = true, dim = true) }
	}

	companion object {
		const val KEY_SESSION = "dsh.chat.session"
		/** Shared with MainActivity: where the "user was in a chat" note lives. */
		const val PREFS = "dsh_resume"
		const val KEY_IN_CHAT = "in_chat"
		const val KEY_AT = "at"
		const val REQ_IMAGES = 0x11
		const val REQ_VOICE = 0x12
		const val REQ_FILE = 0x13
		const val REQ_MIC = 0x14
		/** How long the finished todo list stays above the composer after a turn ends. */
		const val TODO_DOCK_GRACE_MS = 20_000L
		/** Picked images are sent as-is (no re-encode), so they get a size and count cap, not compression. */
		const val MAX_IMAGES = 8
		const val MAX_IMAGE_BYTES = 12 * 1024 * 1024
		/** A text file is typed into the composer, so it stays small. */
		const val MAX_FILE_BYTES = 200_000
		/** How long a turn may run without any new state before the screen says it looks stuck. */
		const val STUCK_TURN_MS = 10 * 60_000L
	}
}
