package com.dpallesen.circle.ui

import android.animation.ValueAnimator
import android.annotation.SuppressLint
import android.content.Context
import android.content.res.ColorStateList
import android.content.res.Configuration
import android.graphics.Bitmap
import android.graphics.BlurMaskFilter
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.graphics.Shader
import android.graphics.drawable.Drawable
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.RippleDrawable
import android.os.SystemClock
import android.text.Editable
import android.text.InputType
import android.text.TextWatcher
import android.util.TypedValue
import android.view.Gravity
import android.view.HapticFeedbackConstants
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.VelocityTracker
import android.view.ViewConfiguration
import android.view.View
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.view.WindowInsets
import android.view.WindowInsetsAnimation
import android.view.animation.DecelerateInterpolator
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputMethodManager
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.HorizontalScrollView
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.TextView
import com.dpallesen.circle.R
import com.dpallesen.circle.text.Action
import com.dpallesen.circle.text.Box
import com.dpallesen.circle.text.TextSelection
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * Full-screen overlay: the frozen screenshot, word highlights drawn where the text is,
 * and a bottom sheet with the query, actions and search results that can be dragged or
 * flung between three sizes. The screenshot slides up when needed so the selection stays
 * visible above the sheet. Colours follow the system (Material You) palette.
 * Everything the listener receives is in screen pixels.
 */
@SuppressLint("ViewConstructor")
class CircleView(context: Context, private val listener: Listener) : FrameLayout(context) {

    interface Listener {
        /** A circle ([box] set) or a tap ([box] null, [tapX]/[tapY] set), in screen pixels. */
        fun onSelect(box: Box?, tapX: Int, tapY: Int)
        fun onQuerySubmitted(text: String)
        fun onCopy(text: String)
        fun onOpenInBrowser(text: String)
        fun onAction(action: Action)
        /** Translate the selection ([selectionOnly]) or the whole screen. */
        fun onTranslate(selectionOnly: Boolean)
        /** Reverse image search of the circled area. */
        fun onImageSearch()
        /** Leave image results for the text search (the Image chip reads "Search" then). */
        fun onBackToText()
        fun onTranslateCopy()
        fun onTranslateLanguage(anchor: View)
        fun onTranslateClose()
        fun onClose()
    }

    private var pal = Palette(context)
    private val shotView = ShotView(context)
    private val sheet = LinearLayout(context)
    private val handle = View(context)
    private val queryBox = FrameLayout(context)
    private val queryField = EditText(context)
    private val clearButton = ImageView(context)
    private val chipRow = LinearLayout(context)
    private val copyChip = TextView(context)
    private var actions: List<Action> = emptyList()
    private val actionChips = mutableListOf<TextView>()
    private val openChip = TextView(context)
    private val resultsArea = FrameLayout(context)
    private val pageProgress = ProgressBar(context, null, android.R.attr.progressBarStyleHorizontal)
    private val message = TextView(context)
    private val progress = ProgressBar(context)
    private val hint = TextView(context)
    private val hintRow = LinearLayout(context)       // the hint plus a Translate button
    private val translatePill = TextView(context)
    private val translateBar = LinearLayout(context)  // shown while the screen is translated
    private val translateStatus = TextView(context)
    private val translateBusy = ProgressBar(context)
    private val originalButton = TextView(context)
    private val translateCopy = ImageView(context)
    private val translateClose = ImageView(context)
    private val translateChip = TextView(context)
    private val imageChip = TextView(context)
    private var translating = false
    private var imageMode = false
    private var statusInset = 0

    /** The session puts the translation view in here (above the screenshot). */
    val translateHolder = FrameLayout(context)
    private val snack = TextView(context)

    /** The session puts the results view in here. */
    val resultsHolder = FrameLayout(context)

    /** Sheet background colour, for covering the results until they first paint. */
    val surfaceColor get() = pal.surface

    private var snapIndex = HALF       // size the sheet returns to while results are shown
    private var visible = 0f           // visible sheet height in pixels
    private var navInset = 0
    private var imeInset = 0
    private val spring = Spring()
    private var shiftAnim: ValueAnimator? = null

    init {
        addView(shotView, LayoutParams(MATCH_PARENT, MATCH_PARENT))

        hint.text = "Circle or tap text"
        hint.textSize = 15f
        hint.setPadding(dp(18), dp(10), dp(18), dp(10))
        hintRow.visibility = GONE
        hintRow.orientation = LinearLayout.HORIZONTAL
        hintRow.gravity = Gravity.CENTER_VERTICAL
        hintRow.addView(hint, LinearLayout.LayoutParams(WRAP_CONTENT, WRAP_CONTENT))
        translatePill.text = "Translate"
        translatePill.textSize = 15f
        translatePill.gravity = Gravity.CENTER_VERTICAL
        translatePill.compoundDrawablePadding = dp(8)
        translatePill.setPaddingRelative(dp(14), dp(10), dp(18), dp(10))
        translatePill.setOnClickListener { listener.onTranslate(selectionOnly = false) }
        hintRow.addView(translatePill, LinearLayout.LayoutParams(WRAP_CONTENT, WRAP_CONTENT).apply { marginStart = dp(8) })
        addView(hintRow, LayoutParams(WRAP_CONTENT, WRAP_CONTENT, Gravity.CENTER_HORIZONTAL or Gravity.BOTTOM).apply { bottomMargin = dp(48) })

        translateHolder.visibility = GONE
        addView(translateHolder, 1, LayoutParams(MATCH_PARENT, MATCH_PARENT))
        buildTranslateBar()

        message.textSize = 17f
        message.gravity = Gravity.CENTER
        message.setPadding(dp(24), dp(18), dp(24), dp(18))
        message.visibility = GONE
        message.setOnClickListener { listener.onClose() }
        addView(message, LayoutParams(WRAP_CONTENT, WRAP_CONTENT, Gravity.CENTER).apply { leftMargin = dp(32); rightMargin = dp(32) })

        progress.visibility = GONE
        addView(progress, LayoutParams(dp(48), dp(48), Gravity.CENTER))

        buildSheet()

        snack.textSize = 14f
        snack.setPadding(dp(18), dp(10), dp(18), dp(10))
        snack.visibility = GONE
        addView(snack, LayoutParams(WRAP_CONTENT, WRAP_CONTENT, Gravity.CENTER_HORIZONTAL or Gravity.BOTTOM))

        applyPalette()

        setOnApplyWindowInsetsListener { _, insets -> onInsets(insets); insets }
        // Follow the keyboard frame by frame as it slides in and out.
        setWindowInsetsAnimationCallback(object : WindowInsetsAnimation.Callback(DISPATCH_MODE_CONTINUE_ON_SUBTREE) {
            override fun onProgress(insets: WindowInsets, running: MutableList<WindowInsetsAnimation>): WindowInsets {
                onInsets(insets)
                return insets
            }
        })
    }

    private fun buildTranslateBar() {
        translateBar.orientation = LinearLayout.HORIZONTAL
        translateBar.gravity = Gravity.CENTER_VERTICAL
        translateBar.setPaddingRelative(dp(14), dp(4), dp(4), dp(4))
        translateBar.elevation = dp(6f)
        translateBar.visibility = GONE
        translateBar.isClickable = true
        translateBusy.isIndeterminate = true
        translateBar.addView(translateBusy, LinearLayout.LayoutParams(dp(18), dp(18)).apply { marginEnd = dp(10) })
        translateStatus.textSize = 14f
        translateStatus.maxLines = 1
        translateStatus.setPadding(0, dp(10), dp(8), dp(10))
        translateStatus.contentDescription = "Change the language to translate from"
        translateStatus.setOnClickListener { listener.onTranslateLanguage(it) }
        translateBar.addView(translateStatus, LinearLayout.LayoutParams(WRAP_CONTENT, WRAP_CONTENT))
        originalButton.text = "Original"
        originalButton.textSize = 14f
        originalButton.setPadding(dp(12), dp(8), dp(12), dp(8))
        originalButton.setOnClickListener { toggleOriginal() }
        translateBar.addView(originalButton, LinearLayout.LayoutParams(WRAP_CONTENT, WRAP_CONTENT))
        translateCopy.setImageResource(R.drawable.ic_copy)
        translateCopy.contentDescription = "Copy translation"
        translateCopy.setPadding(dp(10), dp(10), dp(10), dp(10))
        translateCopy.setOnClickListener { listener.onTranslateCopy() }
        translateBar.addView(translateCopy, LinearLayout.LayoutParams(dp(40), dp(40)))
        translateClose.setImageResource(R.drawable.ic_close)
        translateClose.contentDescription = "Close translation"
        translateClose.setPadding(dp(10), dp(10), dp(10), dp(10))
        translateClose.setOnClickListener { listener.onTranslateClose() }
        translateBar.addView(translateClose, LinearLayout.LayoutParams(dp(40), dp(40)))
        addView(translateBar, LayoutParams(WRAP_CONTENT, WRAP_CONTENT, Gravity.CENTER_HORIZONTAL or Gravity.TOP).apply {
            leftMargin = dp(12); rightMargin = dp(12)
        })
    }

    private fun toggleOriginal() {
        val showOriginal = translateHolder.alpha > 0.5f
        translateHolder.animate().cancel()
        translateHolder.animate().alpha(if (showOriginal) 0f else 1f).setDuration(180).start()
        originalButton.text = if (showOriginal) "Translated" else "Original"
        tick()
    }

    /** Shows or hides the translated screen (the session has put its view in [translateHolder]). */
    fun showTranslation(on: Boolean) {
        if (on == translating) return
        translating = on
        if (on) {
            spring.cancel()
            hideKeyboard(queryField)
            sheet.visibility = GONE
            hintRow.visibility = GONE
            message.visibility = GONE
            translateHolder.alpha = 0f
            translateHolder.visibility = VISIBLE
            translateHolder.animate().alpha(1f).setDuration(220).start()
            originalButton.text = "Original"
            translateBar.alpha = 0f
            translateBar.visibility = VISIBLE
            translateBar.animate().alpha(1f).setDuration(220).start()
        } else {
            translateHolder.animate().cancel()
            translateHolder.visibility = GONE
            translateBar.visibility = GONE
            if (queryField.text.isNotEmpty() || actions.isNotEmpty()) {
                sheet.visibility = VISIBLE
                setVisible(0f)
                animateTo(stateHeight())
            } else if (shotView.hasShot) hintRow.visibility = VISIBLE
        }
    }

    fun setTranslateStatus(text: String, busy: Boolean) {
        translateStatus.text = if (busy) text else "$text  ▾"
        translateBusy.visibility = if (busy) VISIBLE else GONE
    }

    @SuppressLint("ClickableViewAccessibility")
    private fun buildSheet() {
        sheet.orientation = LinearLayout.VERTICAL
        sheet.setPadding(dp(12), 0, dp(12), 0)
        sheet.visibility = GONE
        sheet.isClickable = true // touches on the sheet must not start a new selection
        sheet.elevation = dp(6f)

        // Drag strip: drag or fling to resize the sheet.
        val strip = FrameLayout(context)
        strip.addView(handle, LayoutParams(dp(36), dp(4), Gravity.CENTER))
        strip.setOnTouchListener { _, e -> dragSheet(e) }
        sheet.addView(strip, LinearLayout.LayoutParams(MATCH_PARENT, dp(28)))

        queryField.hint = "Search"
        queryField.textSize = 16f
        queryField.setSingleLine(true)
        queryField.inputType = InputType.TYPE_CLASS_TEXT
        queryField.imeOptions = EditorInfo.IME_ACTION_SEARCH
        queryField.background = null
        queryField.compoundDrawablePadding = dp(12)
        queryField.setPaddingRelative(dp(16), 0, dp(44), 0)
        queryField.setOnEditorActionListener { v, actionId, event ->
            val enter = event?.keyCode == KeyEvent.KEYCODE_ENTER && event.action == KeyEvent.ACTION_DOWN
            if (actionId == EditorInfo.IME_ACTION_SEARCH || enter) {
                hideKeyboard(v)
                listener.onQuerySubmitted(v.text.toString())
                true
            } else false
        }
        queryField.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) {}
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {}
            override fun afterTextChanged(s: Editable?) {
                clearButton.visibility = if (s.isNullOrEmpty()) GONE else VISIBLE
            }
        })
        queryBox.addView(queryField, LayoutParams(MATCH_PARENT, MATCH_PARENT))

        clearButton.setImageResource(R.drawable.ic_close)
        clearButton.contentDescription = "Clear"
        clearButton.setPadding(dp(12), dp(12), dp(12), dp(12))
        clearButton.visibility = GONE
        clearButton.setOnClickListener {
            queryField.setText("")
            queryField.requestFocus()
            context.getSystemService(InputMethodManager::class.java).showSoftInput(queryField, 0)
        }
        queryBox.addView(clearButton, LayoutParams(dp(44), dp(44), Gravity.END or Gravity.CENTER_VERTICAL))
        sheet.addView(queryBox, LinearLayout.LayoutParams(MATCH_PARENT, dp(48)))

        // Chips scroll sideways; a vertical drag on them still moves the sheet.
        chipRow.orientation = LinearLayout.HORIZONTAL
        chipRow.gravity = Gravity.CENTER_VERTICAL
        chipRow.setOnTouchListener { _, e -> dragSheet(e) }
        copyChip.text = "Copy"
        copyChip.setOnClickListener { listener.onCopy(queryField.text.toString()) }
        openChip.text = "Open"
        openChip.setOnClickListener { listener.onOpenInBrowser(queryField.text.toString()) }
        translateChip.text = "Translate"
        translateChip.setOnClickListener { listener.onTranslate(selectionOnly = true) }
        chipRow.addView(copyChip, chip(first = true))
        imageChip.text = "Image"
        imageChip.setOnClickListener { if (imageMode) listener.onBackToText() else listener.onImageSearch() }
        chipRow.addView(translateChip, chip())
        chipRow.addView(imageChip, chip())
        chipRow.addView(openChip, chip())
        val scroller = ChipScroller(context)
        scroller.isHorizontalScrollBarEnabled = false
        scroller.addView(chipRow, LayoutParams(WRAP_CONTENT, MATCH_PARENT))
        sheet.addView(scroller, LinearLayout.LayoutParams(MATCH_PARENT, dp(ROW_DP)))

        resultsArea.addView(resultsHolder, LayoutParams(MATCH_PARENT, MATCH_PARENT))
        pageProgress.max = 100
        pageProgress.visibility = GONE
        resultsArea.addView(pageProgress, LayoutParams(MATCH_PARENT, dp(3), Gravity.TOP))
        sheet.addView(resultsArea, LinearLayout.LayoutParams(MATCH_PARENT, 0, 1f))

        addView(sheet, LayoutParams(MATCH_PARENT, sheetH(), Gravity.BOTTOM))
    }

    /** Re-reads the system colours (wallpaper and light/dark mode may have changed). */
    private fun applyPalette() {
        pal = Palette(context)
        sheet.background = GradientDrawable().apply {
            setColor(pal.surface)
            val r = dp(28f)
            cornerRadii = floatArrayOf(r, r, r, r, 0f, 0f, 0f, 0f)
        }
        handle.background = pill(pal.outline)
        queryBox.background = pill(pal.surfaceHigh, dp(24f))
        queryField.setTextColor(pal.onSurface)
        queryField.setHintTextColor(pal.onSurfaceVariant)
        queryField.setCompoundDrawablesRelative(icon(R.drawable.ic_search, pal.onSurfaceVariant, 20), null, null, null)
        clearButton.imageTintList = ColorStateList.valueOf(pal.onSurfaceVariant)
        clearButton.background = RippleDrawable(ColorStateList.valueOf(withAlpha(pal.onSurface, 0x33)), null, null)
        styleChips()
        resultsArea.setBackgroundColor(pal.surface)
        pageProgress.progressTintList = ColorStateList.valueOf(pal.accent)
        pageProgress.progressBackgroundTintList = ColorStateList.valueOf(Color.TRANSPARENT)
        progress.indeterminateTintList = ColorStateList.valueOf(pal.highlight)
        styleChip(translatePill, R.drawable.ic_translate, pal.accentContainer, pal.onAccentContainer)
        translatePill.textSize = 15f
        translatePill.setPaddingRelative(dp(14), dp(10), dp(18), dp(10))
        translateBar.background = pill(pal.surface, dp(24f))
        translateStatus.setTextColor(pal.onSurface)
        translateBusy.indeterminateTintList = ColorStateList.valueOf(pal.accent)
        originalButton.setTextColor(pal.onAccentContainer)
        originalButton.background = RippleDrawable(ColorStateList.valueOf(withAlpha(pal.onSurface, 0x33)), pill(pal.accentContainer, dp(16f)), null)
        for (b in listOf(translateCopy, translateClose)) {
            b.imageTintList = ColorStateList.valueOf(pal.onSurfaceVariant)
            b.background = RippleDrawable(ColorStateList.valueOf(withAlpha(pal.onSurface, 0x33)), null, null)
        }
        hint.setTextColor(pal.onInverseSurface)
        hint.background = pill(withAlpha(pal.inverseSurface, 0xE6))
        message.setTextColor(pal.onSurface)
        message.background = pill(pal.surface, dp(24f))
        snack.setTextColor(pal.onInverseSurface)
        snack.background = pill(pal.inverseSurface)
        shotView.applyPalette()
    }

    /** Action chips go first and get the accent colour; otherwise Copy does. */
    private fun styleChips() {
        for ((i, c) in actionChips.withIndex()) styleChip(c, iconFor(actions[i]), pal.accentContainer, pal.onAccentContainer)
        if (actionChips.isEmpty()) styleChip(copyChip, R.drawable.ic_copy, pal.accentContainer, pal.onAccentContainer)
        else styleChip(copyChip, R.drawable.ic_copy, pal.surfaceHigh, pal.onSurface)
        styleChip(translateChip, R.drawable.ic_translate, pal.surfaceHigh, pal.onSurface)
        styleChip(imageChip, if (imageMode) R.drawable.ic_search else R.drawable.ic_image_search, pal.surfaceHigh, pal.onSurface)
        styleChip(openChip, R.drawable.ic_open, pal.surfaceHigh, pal.onSurface)
    }

    private fun iconFor(a: Action) = when (a) {
        is Action.Link -> R.drawable.ic_link
        is Action.Phone -> R.drawable.ic_call
        is Action.Email -> R.drawable.ic_mail
        is Action.Place -> R.drawable.ic_place
        is Action.Wifi -> R.drawable.ic_wifi
    }

    private fun labelFor(a: Action) = when (a) {
        is Action.Link -> android.net.Uri.parse(a.url).host?.removePrefix("www.")?.take(28) ?: "Open link"
        is Action.Phone -> "Call ${a.number}"
        is Action.Email -> "Email"
        is Action.Place -> "Map"
        is Action.Wifi -> "Join ${a.ssid.take(20)}"
    }

    /** While image results show, the Image chip becomes "Search" (back to the text search). */
    fun setImageMode(on: Boolean) {
        if (on == imageMode) return
        imageMode = on
        imageChip.text = if (on) "Search" else "Image"
        imageChip.contentDescription = if (on) "Back to text search" else "Search with the image"
        styleChips()
    }

    val isTranslating get() = translating

    /** Shows chips for [list] (links, numbers, addresses, codes) before Copy and Open. */
    fun setActions(list: List<Action>) {
        if (list == actions) return
        actions = list
        actionChips.forEach { chipRow.removeView(it) }
        actionChips.clear()
        for ((i, a) in list.withIndex()) {
            val c = TextView(context)
            c.text = labelFor(a)
            c.maxLines = 1
            c.setOnClickListener { listener.onAction(a) }
            chipRow.addView(c, i, chip(first = i == 0))
            actionChips += c
        }
        copyChip.layoutParams = chip(first = list.isEmpty())
        styleChips()
        (chipRow.parent as? HorizontalScrollView)?.scrollTo(0, 0)
    }

    /** Scrolls the chips sideways but hands vertical drags to the sheet. */
    private inner class ChipScroller(context: Context) : HorizontalScrollView(context) {
        private val slop = ViewConfiguration.get(context).scaledTouchSlop
        private var downX = 0f
        private var downY = 0f
        private var vertical = false

        override fun onInterceptTouchEvent(e: MotionEvent): Boolean {
            when (e.actionMasked) {
                MotionEvent.ACTION_DOWN -> { downX = e.rawX; downY = e.rawY; vertical = false }
                MotionEvent.ACTION_MOVE -> {
                    val dx = abs(e.rawX - downX)
                    val dy = abs(e.rawY - downY)
                    if (!vertical && dy > slop && dy > dx * 1.2f) {
                        if (resultsArea.visibility != VISIBLE) return false
                        vertical = true
                        beginDrag(downY) // from where the finger went down
                        return true
                    }
                }
            }
            return vertical || super.onInterceptTouchEvent(e)
        }

        @SuppressLint("ClickableViewAccessibility")
        override fun onTouchEvent(e: MotionEvent): Boolean {
            if (vertical) {
                dragSheet(e)
                if (e.actionMasked == MotionEvent.ACTION_UP || e.actionMasked == MotionEvent.ACTION_CANCEL) vertical = false
                return true
            }
            return super.onTouchEvent(e)
        }
    }

    // --- insets ---

    private fun onInsets(insets: WindowInsets) {
        statusInset = maxOf(insets.getInsets(WindowInsets.Type.statusBars()).top, insets.getInsets(WindowInsets.Type.displayCutout()).top)
        (translateBar.layoutParams as LayoutParams).topMargin = statusInset + dp(8)
        translateBar.requestLayout()
        val nav = insets.getInsets(WindowInsets.Type.navigationBars()).bottom
        val ime = insets.getInsets(WindowInsets.Type.ime()).bottom
        if (nav == navInset && ime == imeInset) return
        navInset = nav
        imeInset = ime
        hintRow.translationY = -navInset.toFloat()
        if (sheet.visibility == VISIBLE && !dragging) {
            spring.cancel()
            setVisible(stateHeight())
            settle()
        } else placeSnack()
    }

    // --- sheet sizes and motion ---

    /** The sheet is laid out at its largest size and slid down; only [visible] pixels show. */
    private fun sheetH() = (heightPx() * MAX_SHEET).toInt()

    /** Smallest sheet: drag strip, query and chips, with the results hidden below. */
    private fun minSheet() = dp(28 + 48 + ROW_DP)

    /** Visible heights to settle at: peek, half and full (shorter while the keyboard is up). */
    private fun snapHeights(): FloatArray {
        val room = (heightPx() - imeInset - dp(56)).toFloat()
        val peek = (minSheet() + if (imeInset > 0) 0 else navInset).toFloat().coerceAtMost(room)
        val full = minOf(sheetH().toFloat(), room).coerceAtLeast(peek)
        val half = (heightPx() * DEFAULT_SHEET).coerceIn(peek, full)
        return floatArrayOf(peek, half, full)
    }

    /** The height the sheet should be at right now. */
    private fun stateHeight(): Float = snapHeights()[if (resultsArea.visibility == VISIBLE) snapIndex else PEEK]

    private fun sheetTop() = heightPx() - imeInset - visible.toInt()

    private fun setVisible(v: Float) {
        visible = v
        sheet.translationY = sheetH() - v - imeInset
        keepSelectionVisible(animate = false, sheetTop = sheetTop())
        placeSnack()
    }

    /** Once the sheet stops: fit the results into the part that's on screen. */
    private fun settle() {
        val hidden = (sheetH() - visible).toInt().coerceAtLeast(0)
        resultsArea.setPadding(0, 0, 0, hidden + if (imeInset > 0) 0 else navInset)
    }

    private fun animateTo(target: Float, velocity: Float = 0f) {
        if (!spring.running && abs(visible - target) < 1f) {
            setVisible(target)
            settle()
            return
        }
        spring.animateTo(target, velocity)
    }

    private var dragStartY = 0f
    private var dragStartVisible = 0f
    private var dragging = false
    private var tracker: VelocityTracker? = null

    /** Starts a sheet drag from a finger at [rawY] (screen pixels). */
    private fun beginDrag(rawY: Float) {
        spring.cancel()
        dragStartY = rawY
        dragStartVisible = visible
        dragging = false
        tracker?.recycle()
        tracker = VelocityTracker.obtain()
    }

    private fun dragSheet(e: MotionEvent): Boolean {
        if (resultsArea.visibility != VISIBLE) return false
        // Track in screen coordinates: the touched view moves with the sheet.
        val raw = MotionEvent.obtain(e).apply { setLocation(e.rawX, e.rawY) }
        try {
            when (e.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    beginDrag(e.rawY)
                    tracker?.addMovement(raw)
                    return true
                }
                MotionEvent.ACTION_MOVE -> {
                    tracker?.addMovement(raw)
                    val dy = e.rawY - dragStartY
                    if (!dragging && abs(dy) > dp(6)) dragging = true
                    if (dragging) {
                        val snaps = snapHeights()
                        setVisible((dragStartVisible - dy).coerceIn(snaps[PEEK] * 0.5f, snaps[FULL]))
                    }
                    return true
                }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                    val t = tracker
                    tracker = null
                    var v = 0f
                    if (t != null) {
                        t.addMovement(raw)
                        t.computeCurrentVelocity(1000)
                        v = -t.yVelocity
                        t.recycle()
                    }
                    if (!dragging) v = 0f
                    dragging = false
                    release(v)
                    return true
                }
            }
            return false
        } finally {
            raw.recycle()
        }
    }

    private fun release(velocity: Float) {
        val snaps = snapHeights()
        val i = SheetSnap.target(visible, velocity, snaps, dp(500f))
        if (i < 0) {
            listener.onClose()
            return
        }
        if (i != snapIndex) performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
        snapIndex = i
        animateTo(snaps[i], velocity)
    }

    /** A damped spring on the sheet's visible height; settles quickly with a slight overshoot. */
    private inner class Spring {
        var running = false
            private set
        private var target = 0f
        private var velocity = 0f
        private var last = 0L
        private val tick = Runnable { step() }

        fun animateTo(t: Float, v0: Float) {
            target = t
            velocity = v0
            if (!running) {
                running = true
                last = 0L
                postOnAnimation(tick)
            }
        }

        fun cancel() {
            running = false
            removeCallbacks(tick)
        }

        private fun step() {
            if (!running) return
            val now = System.nanoTime()
            val dt = if (last == 0L) 1f / 120f else ((now - last) / 1e9f).coerceIn(0.001f, 1f / 30f)
            last = now
            var x = visible
            val h = dt / 4
            repeat(4) {
                val a = -STIFFNESS * (x - target) - DAMPING * velocity
                velocity += a * h
                x += velocity * h
            }
            if (abs(x - target) < 0.5f && abs(velocity) < dp(20f)) {
                running = false
                setVisible(target)
                settle()
            } else {
                setVisible(x)
                postOnAnimation(tick)
            }
        }
    }

    // --- public API ---

    fun reset() {
        spring.cancel()
        shiftAnim?.cancel()
        applyPalette()
        shotView.setShot(null)
        shotView.clear()
        shotView.setShift(0f)
        sheet.visibility = GONE
        visible = 0f
        snapIndex = HALF
        message.visibility = GONE
        progress.visibility = GONE
        hintRow.visibility = GONE
        translating = false
        translateHolder.visibility = GONE
        translateBar.visibility = GONE
        snack.visibility = GONE
        pageProgress.visibility = GONE
        queryField.setText("")
        setActions(emptyList())
        setImageMode(false)
    }

    fun setScreenshot(b: Bitmap) {
        message.visibility = GONE
        progress.visibility = GONE
        shotView.setShot(b)
        hintRow.alpha = 0f
        hintRow.visibility = VISIBLE
        hintRow.animate().alpha(1f).setStartDelay(250).setDuration(200).start()
    }

    fun showMessage(text: String) {
        progress.visibility = GONE
        hintRow.visibility = GONE
        sheet.visibility = GONE
        message.text = "$text\n\nTap to close"
        message.visibility = VISIBLE
    }

    /**
     * Shows that text is being found: a pulsing outline around [area] (screen pixels) or,
     * without an area, a spinner.
     */
    fun showProgress(on: Boolean, area: Box? = null) {
        if (!on) {
            progress.visibility = GONE
            shotView.setPending(null)
        } else if (area != null) {
            shotView.setPending(area)
        } else {
            progress.visibility = VISIBLE
        }
    }

    /** Page load progress of the results, 0-100; hidden when done. */
    fun setPageProgress(p: Int) {
        pageProgress.visibility = if (p in 0..99) VISIBLE else GONE
        pageProgress.setProgress(p, true)
    }

    /** Highlights [selected] words; [frame] outlines the circled area when no words were found. */
    fun highlight(selected: List<Box>, frame: Box?) = shotView.highlight(selected, frame)

    /**
     * Shows the sheet with [query]; [withResults] makes room for the results panel.
     * [placeholder] is shown in the empty search box (e.g. "Image search · Bing").
     */
    fun showSheet(query: String, withResults: Boolean, placeholder: String = "Search") {
        progress.visibility = GONE
        hintRow.visibility = GONE
        queryField.hint = placeholder
        if (queryField.text.toString() != query) {
            queryField.setText(query)
            queryField.setSelection(queryField.text.length)
        }
        resultsArea.visibility = if (withResults) VISIBLE else GONE
        if (sheet.visibility != VISIBLE) {
            sheet.visibility = VISIBLE
            setVisible(0f) // slide in from below
        }
        if (dragging) return
        val target = stateHeight()
        if (!spring.running && abs(visible - target) < 1f) {
            keepSelectionVisible(animate = true, sheetTop = sheetTop())
            settle()
        } else animateTo(target)
    }

    /** Back: collapses the sheet one size; false when the overlay should close instead. */
    fun onBack(): Boolean {
        if (translating) {
            listener.onTranslateClose()
            return true
        }
        if (sheet.visibility != VISIBLE || resultsArea.visibility != VISIBLE || snapIndex == PEEK) return false
        snapIndex--
        animateTo(snapHeights()[snapIndex])
        return true
    }

    /** Predictive back: the sheet follows the gesture a little. */
    fun onBackProgress(p: Float) {
        if (sheet.visibility != VISIBLE || dragging) return
        spring.cancel()
        setVisible(stateHeight() - p * dp(48f))
    }

    fun onBackCancelled() {
        if (sheet.visibility == VISIBLE) animateTo(stateHeight())
    }

    /** Haptic confirmation (e.g. after copying, where Android shows its own note). */
    fun confirm() = performHapticFeedback(HapticFeedbackConstants.CONFIRM)

    /** True when [b] (screen pixels) is below the status bar and above the navigation bar. */
    fun inContentArea(b: Box): Boolean = b.top >= statusInset && b.bottom <= heightPx() - navInset

    /** Light tick, e.g. when a word is added or removed. */
    fun tick() = performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)

    /** A short note that floats above the sheet, instead of a Toast. */
    fun toast(text: String, confirm: Boolean = false) {
        if (confirm) performHapticFeedback(HapticFeedbackConstants.CONFIRM)
        snack.text = text
        snack.visibility = VISIBLE
        placeSnack()
        snack.animate().cancel()
        snack.alpha = 0f
        snack.scaleX = 0.92f
        snack.scaleY = 0.92f
        snack.animate().alpha(1f).scaleX(1f).scaleY(1f).setStartDelay(0).setDuration(160).start()
        removeCallbacks(hideSnack)
        postDelayed(hideSnack, 1600)
    }

    private val hideSnack = Runnable {
        snack.animate().alpha(0f).setDuration(200).withEndAction { snack.visibility = GONE }.start()
    }

    private fun placeSnack() {
        val above = if (sheet.visibility == VISIBLE) visible + imeInset else (navInset + dp(96)).toFloat()
        snack.translationY = -above - dp(12)
    }

    /** Slides the screenshot up so the selection sits just above the sheet (never below its start). */
    private fun keepSelectionVisible(animate: Boolean, sheetTop: Int) {
        val sel = shotView.selectionBounds() ?: return
        val margin = dp(16)
        val topLimit = dp(56) // keep clear of the status bar
        var target = (sheetTop - margin - sel.bottom).coerceAtMost(0f)
        target = target.coerceAtLeast(topLimit - sel.top).coerceAtMost(0f)
        shiftAnim?.cancel()
        if (!animate) {
            shotView.setShift(target)
            return
        }
        shiftAnim = ValueAnimator.ofFloat(shotView.shift, target).apply {
            duration = 220
            interpolator = DecelerateInterpolator()
            addUpdateListener { shotView.setShift(it.animatedValue as Float) }
            start()
        }
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        post {
            sheet.layoutParams = (sheet.layoutParams as LayoutParams).apply { height = sheetH() }
            if (sheet.visibility == VISIBLE) {
                spring.cancel()
                setVisible(stateHeight())
                settle()
            }
        }
    }

    private fun heightPx() = if (height > 0) height else resources.displayMetrics.heightPixels

    private fun hideKeyboard(v: View) {
        context.getSystemService(InputMethodManager::class.java).hideSoftInputFromWindow(v.windowToken, 0)
        v.clearFocus()
    }

    // --- styling helpers ---

    private fun chip(first: Boolean = false) = LinearLayout.LayoutParams(WRAP_CONTENT, dp(40)).apply { if (!first) marginStart = dp(8) }

    private fun styleChip(c: TextView, iconRes: Int, bg: Int, fg: Int) {
        c.isAllCaps = false
        c.textSize = 14f
        c.setTextColor(fg)
        c.gravity = Gravity.CENTER_VERTICAL
        c.setPaddingRelative(dp(12), 0, dp(16), 0)
        c.compoundDrawablePadding = dp(8)
        c.setCompoundDrawablesRelative(icon(iconRes, fg, 18), null, null, null)
        c.background = RippleDrawable(ColorStateList.valueOf(withAlpha(fg, 0x33)), pill(bg), null)
        c.isClickable = true
        c.isFocusable = true
    }

    private fun icon(res: Int, tint: Int, sizeDp: Int): Drawable =
        context.getDrawable(res)!!.mutate().apply { setTint(tint); setBounds(0, 0, dp(sizeDp), dp(sizeDp)) }

    private fun pill(color: Int, radius: Float = dp(20f)) = GradientDrawable().apply { setColor(color); cornerRadius = radius }
    private fun dp(v: Int) = TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, v.toFloat(), resources.displayMetrics).toInt()
    private fun dp(v: Float) = TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, v, resources.displayMetrics)

    /** Material You colours from the system palette, for light or dark mode. */
    private class Palette(ctx: Context) {
        val night = ctx.resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK == Configuration.UI_MODE_NIGHT_YES
        private val c = { day: Int, dark: Int -> ctx.getColor(if (night) dark else day) }
        val surface = c(android.R.color.system_neutral1_10, android.R.color.system_neutral1_900)
        val surfaceHigh = c(android.R.color.system_neutral2_100, android.R.color.system_neutral2_800)
        val onSurface = c(android.R.color.system_neutral1_900, android.R.color.system_neutral1_50)
        val onSurfaceVariant = c(android.R.color.system_neutral2_700, android.R.color.system_neutral2_200)
        val outline = c(android.R.color.system_neutral2_400, android.R.color.system_neutral2_500)
        val accent = c(android.R.color.system_accent1_600, android.R.color.system_accent1_200)
        val accentContainer = c(android.R.color.system_accent1_100, android.R.color.system_accent1_700)
        val onAccentContainer = c(android.R.color.system_accent1_900, android.R.color.system_accent1_100)
        val inverseSurface = c(android.R.color.system_neutral1_800, android.R.color.system_neutral1_100)
        val onInverseSurface = c(android.R.color.system_neutral1_50, android.R.color.system_neutral1_800)

        // Drawn over the dimmed screenshot, so always light tones.
        val highlight = ctx.getColor(android.R.color.system_accent1_200)
        val stroke = intArrayOf(
            ctx.getColor(android.R.color.system_accent1_100),
            ctx.getColor(android.R.color.system_accent3_200),
            ctx.getColor(android.R.color.system_accent2_100),
        )
    }

    /**
     * Draws the screenshot (shifted up by [shift] pixels when needed), the finger stroke and
     * the word highlights; turns touches into selections in screen pixels. Animations are
     * driven by the time since each event, redrawn every frame while any is running.
     */
    private inner class ShotView(context: Context) : View(context) {
        private var shot: Bitmap? = null
        val hasShot get() = shot != null
        private val path = Path() // in view coordinates, as drawn by the finger
        private val pathBounds = RectF()
        private val xs = mutableListOf<Float>()
        private val ys = mutableListOf<Float>()
        private val loc = IntArray(2)
        var shift = 0f
            private set

        /** A highlighted word (unshifted view coordinates) fading in, or out once [died] is set. */
        private inner class Hl(val rect: RectF, val born: Long, var died: Long = 0L)
        private val hls = mutableListOf<Hl>()
        private var frame: RectF? = null
        private var pending: RectF? = null
        private var openedAt = 0L
        private var strokeDone = false     // finger lifted; waiting for the highlights
        private var strokeEndedAt = 0L     // stroke shrinking away since then
        private var strokeTarget: RectF? = null

        private val dim = Paint().apply { color = Color.BLACK }
        private val glow = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE; strokeWidth = dp(12f); strokeCap = Paint.Cap.ROUND; strokeJoin = Paint.Join.ROUND
            maskFilter = BlurMaskFilter(dp(8f), BlurMaskFilter.Blur.NORMAL)
        }
        private val stroke = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE; strokeWidth = dp(5f); strokeCap = Paint.Cap.ROUND; strokeJoin = Paint.Join.ROUND
        }
        private val wordFill = Paint(Paint.ANTI_ALIAS_FLAG)
        private val wordEdge = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeWidth = dp(1.5f) }
        private val frameEdge = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeWidth = dp(3f); color = Color.WHITE }
        private val pendingEdge = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeWidth = dp(2.5f) }
        private val sweep = Paint()
        private val sweepMatrix = Matrix()
        private var sweepShader: LinearGradient? = null

        fun applyPalette() {
            wordFill.color = withAlpha(pal.highlight, WORD_FILL_ALPHA)
            wordEdge.color = pal.highlight
            pendingEdge.color = pal.highlight
            sweepShader = null
        }

        fun setShot(b: Bitmap?) {
            shot = b
            if (b != null) openedAt = SystemClock.uptimeMillis()
            invalidate()
        }

        fun setShift(s: Float) { shift = s; invalidate() }

        fun clear() {
            path.reset(); xs.clear(); ys.clear(); hls.clear(); frame = null; pending = null
            strokeDone = false; strokeEndedAt = 0L; strokeTarget = null
            invalidate()
        }

        private fun toView(b: Box) = RectF((b.left - loc[0]).toFloat(), (b.top - loc[1]).toFloat(), (b.right - loc[0]).toFloat(), (b.bottom - loc[1]).toFloat())

        fun setPending(b: Box?) {
            getLocationOnScreen(loc)
            pending = b?.let { toView(it) }
            invalidate()
        }

        /** Bounds of the highlighted words (or frame), in unshifted view coordinates. */
        fun selectionBounds(): RectF? {
            val live = hls.filter { it.died == 0L }.map { it.rect }
            val rects = live.ifEmpty { listOfNotNull(frame) }
            if (rects.isEmpty()) return null
            return RectF(rects.minOf { it.left }, rects.minOf { it.top }, rects.maxOf { it.right }, rects.maxOf { it.bottom })
        }

        fun highlight(selected: List<Box>, f: Box?) {
            getLocationOnScreen(loc)
            val pad = dp(3f)
            val now = SystemClock.uptimeMillis()
            val rects = selected.map { toView(it).apply { inset(-pad, -pad) } }
            for (h in hls) if (h.died == 0L && rects.none { it == h.rect }) h.died = now
            for (r in rects) if (hls.none { it.died == 0L && it.rect == r }) hls += Hl(r, now)
            frame = f?.let { toView(it) }
            pending = null
            if (strokeDone) {
                strokeDone = false
                strokeEndedAt = now
                strokeTarget = selectionBounds()
            }
            invalidate()
        }

        override fun onDraw(canvas: Canvas) {
            val b = shot ?: return
            val now = SystemClock.uptimeMillis()
            var animating = false
            getLocationOnScreen(loc)
            val screenW = resources.displayMetrics.widthPixels.coerceAtLeast(1)
            val s = maxOf(screenW, width).toFloat() / b.width
            canvas.save()
            canvas.translate(0f, shift)
            canvas.save()
            canvas.translate(-loc[0].toFloat(), -loc[1].toFloat())
            canvas.scale(s, s)
            canvas.drawBitmap(b, 0f, 0f, null)
            canvas.restore()

            // Dim fades in as the overlay opens.
            val open = ((now - openedAt) / DIM_MS.toFloat()).coerceIn(0f, 1f)
            if (open < 1f) animating = true
            dim.alpha = (DIM_ALPHA * open).toInt()
            canvas.drawRect(0f, -shift, width.toFloat(), height.toFloat() - shift, dim)

            // Word highlights grow and fade in; removed ones fade out.
            val r = dp(6f)
            val iter = hls.iterator()
            while (iter.hasNext()) {
                val h = iter.next()
                val tin = ease(((now - h.born) / WORD_IN_MS.toFloat()).coerceIn(0f, 1f))
                val tout = if (h.died == 0L) 0f else ((now - h.died) / WORD_OUT_MS.toFloat()).coerceIn(0f, 1f)
                if (h.died != 0L && tout >= 1f) { iter.remove(); continue }
                if (tin < 1f || h.died != 0L) animating = true
                val a = tin * (1f - tout)
                val sc = 0.85f + 0.15f * tin
                canvas.save()
                canvas.scale(sc, sc, h.rect.centerX(), h.rect.centerY())
                wordFill.alpha = (WORD_FILL_ALPHA * a).toInt()
                wordEdge.alpha = (255 * a).toInt()
                canvas.drawRoundRect(h.rect, r, r, wordFill)
                canvas.drawRoundRect(h.rect, r, r, wordEdge)
                canvas.restore()
            }
            frame?.let { canvas.drawRoundRect(it, dp(12f), dp(12f), frameEdge) }

            // Pulsing outline while the words in it are being found.
            pending?.let {
                val phase = (now % PULSE_MS) / PULSE_MS.toFloat()
                pendingEdge.alpha = (255 * (0.35f + 0.65f * (0.5f + 0.5f * sin(2 * PI * phase).toFloat()))).toInt()
                canvas.drawRoundRect(it, dp(12f), dp(12f), pendingEdge)
                animating = true
            }
            canvas.restore()

            // A soft band of light sweeps across once when the overlay opens.
            val st = (now - openedAt) / SWEEP_MS.toFloat()
            if (st < 1f) {
                animating = true
                val band = (width + height) * 0.35f
                val shader = sweepShader ?: LinearGradient(
                    0f, 0f, band, 0f,
                    intArrayOf(Color.TRANSPARENT, withAlpha(pal.highlight, 0x30), withAlpha(Color.WHITE, 0x38), withAlpha(pal.highlight, 0x30), Color.TRANSPARENT),
                    floatArrayOf(0f, 0.35f, 0.5f, 0.65f, 1f), Shader.TileMode.CLAMP,
                ).also { sweepShader = it }
                val travel = width + height + band
                sweepMatrix.setRotate(-20f)
                sweepMatrix.postTranslate(-band - height * 0.4f + ease(st) * travel, 0f)
                shader.setLocalMatrix(sweepMatrix)
                sweep.shader = shader
                canvas.drawRect(0f, 0f, width.toFloat(), height.toFloat(), sweep)
            }

            // The finger stroke; after the selection is made it shrinks onto it and fades.
            if (!path.isEmpty) {
                var alpha = 1f
                canvas.save()
                path.computeBounds(pathBounds, true)
                if (strokeEndedAt != 0L) {
                    val t = ((now - strokeEndedAt) / STROKE_OUT_MS.toFloat()).coerceIn(0f, 1f)
                    if (t >= 1f) {
                        path.reset()
                        strokeEndedAt = 0L
                    } else {
                        animating = true
                        val e = ease(t)
                        strokeTarget?.let { tg -> canvas.translate((tg.centerX() - pathBounds.centerX()) * e, (tg.centerY() + shift - pathBounds.centerY()) * e) }
                        canvas.scale(1f - 0.25f * e, 1f - 0.25f * e, pathBounds.centerX(), pathBounds.centerY())
                        alpha = 1f - e
                    }
                }
                if (!path.isEmpty) {
                    stroke.shader = LinearGradient(
                        pathBounds.left, pathBounds.top, pathBounds.right.coerceAtLeast(pathBounds.left + 1f), pathBounds.bottom,
                        pal.stroke, null, Shader.TileMode.CLAMP,
                    )
                    glow.color = withAlpha(pal.stroke[0], (0xAA * alpha).toInt())
                    stroke.alpha = (255 * alpha).toInt()
                    canvas.drawPath(path, glow)
                    canvas.drawPath(path, stroke)
                }
                canvas.restore()
            }

            if (animating) postInvalidateOnAnimation()
        }

        @SuppressLint("ClickableViewAccessibility")
        override fun onTouchEvent(e: MotionEvent): Boolean {
            if (shot == null) return false
            when (e.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    path.reset(); xs.clear(); ys.clear()
                    strokeDone = false; strokeEndedAt = 0L
                    hintRow.animate().cancel()
                    hintRow.visibility = GONE
                    path.moveTo(e.x, e.y); xs.add(e.x); ys.add(e.y)
                }
                MotionEvent.ACTION_MOVE -> {
                    for (h in 0 until e.historySize) path.lineTo(e.getHistoricalX(h), e.getHistoricalY(h))
                    path.lineTo(e.x, e.y); xs.add(e.x); ys.add(e.y)
                }
                MotionEvent.ACTION_UP -> {
                    xs.add(e.x); ys.add(e.y)
                    getLocationOnScreen(loc)
                    // Convert from what's drawn (shifted) back to the screenshot's screen position.
                    val dy = loc[1] - shift.toInt()
                    val box = Box.around(xs, ys)
                    if (box == null || (abs(box.width) < TextSelection.TAP_SLOP && abs(box.height) < TextSelection.TAP_SLOP)) {
                        path.reset()
                        listener.onSelect(null, e.x.toInt() + loc[0], e.y.toInt() + dy)
                    } else {
                        val now = SystemClock.uptimeMillis()
                        for (h in hls) if (h.died == 0L) h.died = now
                        frame = null
                        strokeDone = true
                        performHapticFeedback(HapticFeedbackConstants.GESTURE_END)
                        listener.onSelect(Box(box.left + loc[0], box.top + dy, box.right + loc[0], box.bottom + dy), 0, 0)
                    }
                }
                MotionEvent.ACTION_CANCEL -> path.reset()
            }
            invalidate()
            return true
        }
    }

    private companion object {
        const val PEEK = 0
        const val HALF = 1
        const val FULL = 2
        const val DEFAULT_SHEET = 0.55f
        const val MAX_SHEET = 0.92f
        const val ROW_DP = 56
        const val STIFFNESS = 600f
        val DAMPING = 2f * 0.82f * sqrt(STIFFNESS) // a little under critical damping

        const val DIM_ALPHA = 0x66
        const val DIM_MS = 260L
        const val SWEEP_MS = 750L
        const val WORD_IN_MS = 220L
        const val WORD_OUT_MS = 160L
        const val STROKE_OUT_MS = 280L
        const val PULSE_MS = 900L
        const val WORD_FILL_ALPHA = 0x55

        fun withAlpha(color: Int, alpha: Int) = (color and 0x00FFFFFF) or (alpha.coerceIn(0, 255) shl 24)
        fun ease(t: Float) = 1f - (1f - t) * (1f - t)
    }
}
