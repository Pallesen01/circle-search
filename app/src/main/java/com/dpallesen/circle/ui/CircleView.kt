package com.dpallesen.circle.ui

import android.animation.ValueAnimator
import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Bitmap
import android.graphics.BlurMaskFilter
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.graphics.drawable.GradientDrawable
import android.text.InputType
import android.util.TypedValue
import android.view.Gravity
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.view.animation.DecelerateInterpolator
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputMethodManager
import android.widget.Button
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.TextView
import com.dpallesen.circle.search.Engine
import com.dpallesen.circle.text.Box
import com.dpallesen.circle.text.TextSelection
import kotlin.math.abs

/**
 * Full-screen overlay: the frozen screenshot, word highlights drawn where the text is,
 * and a draggable bottom sheet with the query, actions and search results. The screenshot
 * slides up when needed so the selection stays visible above the sheet.
 * Everything the listener receives is in screen pixels.
 */
@SuppressLint("ViewConstructor")
class CircleView(context: Context, private val listener: Listener) : FrameLayout(context) {

    interface Listener {
        /** A circle ([box] set) or a tap ([box] null, [tapX]/[tapY] set), in screen pixels. */
        fun onSelect(box: Box?, tapX: Int, tapY: Int)
        fun onQuerySubmitted(text: String)
        fun onEngineToggle()
        fun onCopy(text: String)
        fun onOpenInBrowser(text: String)
        fun onClose()
    }

    private val shotView = ShotView(context)
    private val sheet = LinearLayout(context)
    private val queryField = EditText(context)
    private val engineButton = Button(context)
    private val message = TextView(context)
    private val progress = ProgressBar(context)
    private val hint = TextView(context)
    private var sheetFraction = DEFAULT_SHEET
    private var shiftAnim: ValueAnimator? = null

    /** The session puts the results view in here. */
    val resultsHolder = FrameLayout(context)

    init {
        setBackgroundColor(Color.BLACK)
        addView(shotView, LayoutParams(MATCH_PARENT, MATCH_PARENT))

        hint.text = "Circle or tap text"
        hint.setTextColor(Color.WHITE)
        hint.textSize = 15f
        hint.background = pill(0xCC202124.toInt())
        hint.setPadding(dp(16), dp(8), dp(16), dp(8))
        addView(hint, LayoutParams(WRAP_CONTENT, WRAP_CONTENT, Gravity.CENTER_HORIZONTAL or Gravity.BOTTOM).apply { bottomMargin = dp(48) })

        message.setTextColor(Color.WHITE)
        message.textSize = 17f
        message.gravity = Gravity.CENTER
        message.background = pill(0xEE202124.toInt())
        message.setPadding(dp(24), dp(16), dp(24), dp(16))
        message.visibility = GONE
        message.setOnClickListener { listener.onClose() }
        addView(message, LayoutParams(WRAP_CONTENT, WRAP_CONTENT, Gravity.CENTER).apply { leftMargin = dp(32); rightMargin = dp(32) })

        progress.visibility = GONE
        addView(progress, LayoutParams(dp(56), dp(56), Gravity.CENTER))

        buildSheet()
    }

    @SuppressLint("ClickableViewAccessibility")
    private fun buildSheet() {
        sheet.orientation = LinearLayout.VERTICAL
        sheet.setPadding(dp(12), 0, dp(12), 0)
        sheet.background = GradientDrawable().apply {
            setColor(0xFF1F1F23.toInt())
            cornerRadii = floatArrayOf(dp(24f), dp(24f), dp(24f), dp(24f), 0f, 0f, 0f, 0f)
        }
        sheet.visibility = GONE
        sheet.isClickable = true // touches on the sheet must not start a new selection

        // Drag strip: drag up or down to resize the sheet.
        val strip = FrameLayout(context)
        strip.addView(View(context).apply { background = pill(0xFF8E9196.toInt()) }, LayoutParams(dp(40), dp(5), Gravity.CENTER))
        strip.setOnTouchListener { _, e -> dragSheet(e) }
        sheet.addView(strip, LinearLayout.LayoutParams(MATCH_PARENT, dp(28)))

        queryField.setTextColor(Color.WHITE)
        queryField.setHintTextColor(0xFF9AA0A6.toInt())
        queryField.hint = "Search"
        queryField.textSize = 16f
        queryField.setSingleLine(true)
        queryField.inputType = InputType.TYPE_CLASS_TEXT
        queryField.imeOptions = EditorInfo.IME_ACTION_SEARCH
        queryField.background = pill(0xFF2D2E33.toInt())
        queryField.setPadding(dp(16), dp(10), dp(16), dp(10))
        queryField.setOnEditorActionListener { v, actionId, event ->
            val enter = event?.keyCode == KeyEvent.KEYCODE_ENTER && event.action == KeyEvent.ACTION_DOWN
            if (actionId == EditorInfo.IME_ACTION_SEARCH || enter) {
                hideKeyboard(v)
                listener.onQuerySubmitted(v.text.toString())
                true
            } else false
        }
        sheet.addView(queryField, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT))

        val row = LinearLayout(context)
        row.orientation = LinearLayout.HORIZONTAL
        row.setPadding(0, dp(8), 0, dp(8))
        // The row also works as a drag handle.
        row.setOnTouchListener { _, e -> dragSheet(e) }
        styleChip(engineButton)
        engineButton.setOnClickListener { listener.onEngineToggle() }
        row.addView(engineButton, chip(first = true))
        row.addView(Button(context).also { styleChip(it); it.text = "Copy"; it.setOnClickListener { listener.onCopy(queryField.text.toString()) } }, chip())
        row.addView(Button(context).also { styleChip(it); it.text = "Open in browser"; it.setOnClickListener { listener.onOpenInBrowser(queryField.text.toString()) } }, chip())
        sheet.addView(row)

        resultsHolder.setBackgroundColor(Color.WHITE)
        sheet.addView(resultsHolder, LinearLayout.LayoutParams(MATCH_PARENT, 0, 1f))

        addView(sheet, LayoutParams(MATCH_PARENT, WRAP_CONTENT, Gravity.BOTTOM))
    }

    // --- sheet dragging ---

    private var dragStartY = 0f
    private var dragStartHeight = 0
    private var dragging = false

    private fun dragSheet(e: MotionEvent): Boolean {
        if (resultsHolder.visibility != VISIBLE) return false
        when (e.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                dragStartY = e.rawY
                dragStartHeight = sheet.height
                dragging = false
                return true
            }
            MotionEvent.ACTION_MOVE -> {
                val dy = e.rawY - dragStartY
                if (!dragging && abs(dy) > dp(6)) dragging = true
                if (dragging) {
                    val h = (dragStartHeight - dy).toInt().coerceIn(minSheet(), (heightPx() * MAX_SHEET).toInt())
                    sheet.layoutParams = (sheet.layoutParams as LayoutParams).apply { height = h }
                    sheetFraction = h.toFloat() / heightPx()
                    keepSelectionVisible(animate = false, sheetTop = heightPx() - h)
                }
                return true
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                if (!dragging) return false // let taps reach the chips
                dragging = false
                return true
            }
        }
        return false
    }

    /** Smallest sheet: drag strip, query and chips, with the results hidden below. */
    private fun minSheet() = dp(28 + 48 + 56)

    // --- public API ---

    fun setEngine(e: Engine) {
        engineButton.text = e.label
    }

    fun reset() {
        shotView.setShot(null)
        shotView.clear()
        shotView.setShift(0f)
        sheet.visibility = GONE
        message.visibility = GONE
        progress.visibility = GONE
        hint.visibility = GONE
        queryField.setText("")
        sheetFraction = DEFAULT_SHEET
    }

    fun setScreenshot(b: Bitmap) {
        message.visibility = GONE
        progress.visibility = GONE
        shotView.setShot(b)
        hint.visibility = VISIBLE
    }

    fun showMessage(text: String) {
        progress.visibility = GONE
        hint.visibility = GONE
        sheet.visibility = GONE
        message.text = "$text\n\nTap to close"
        message.visibility = VISIBLE
    }

    fun showProgress(on: Boolean) {
        progress.visibility = if (on) VISIBLE else GONE
    }

    /** Highlights [selected] words; [frame] outlines the circled area when no words were found. */
    fun highlight(selected: List<Box>, frame: Box?) = shotView.highlight(selected, frame)

    /** Shows the sheet with [query]; [withResults] makes room for the results panel. */
    fun showSheet(query: String, withResults: Boolean) {
        progress.visibility = GONE
        hint.visibility = GONE
        if (queryField.text.toString() != query) {
            queryField.setText(query)
            queryField.setSelection(queryField.text.length)
        }
        resultsHolder.visibility = if (withResults) VISIBLE else GONE
        val h = if (withResults) (heightPx() * sheetFraction).toInt().coerceAtLeast(minSheet()) else WRAP_CONTENT
        sheet.layoutParams = (sheet.layoutParams as LayoutParams).apply { height = h }
        sheet.visibility = VISIBLE
        val top = if (h > 0) heightPx() - h else heightPx() - dp(140)
        keepSelectionVisible(animate = true, sheetTop = top)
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

    private fun heightPx() = if (height > 0) height else resources.displayMetrics.heightPixels

    private fun hideKeyboard(v: View) {
        context.getSystemService(InputMethodManager::class.java).hideSoftInputFromWindow(v.windowToken, 0)
        v.clearFocus()
    }

    private fun chip(first: Boolean = false) = LinearLayout.LayoutParams(WRAP_CONTENT, dp(40)).apply { if (!first) marginStart = dp(8) }

    private fun styleChip(b: Button) {
        b.isAllCaps = false
        b.setTextColor(Color.WHITE)
        b.textSize = 14f
        b.background = pill(0xFF2D2E33.toInt())
        b.minWidth = 0
        b.minimumWidth = 0
        b.minHeight = 0
        b.minimumHeight = 0
        b.setPadding(dp(14), 0, dp(14), 0)
        b.stateListAnimator = null
    }

    private fun pill(color: Int) = GradientDrawable().apply { setColor(color); cornerRadius = dp(20f) }
    private fun dp(v: Int) = TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, v.toFloat(), resources.displayMetrics).toInt()
    private fun dp(v: Float) = TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, v, resources.displayMetrics)

    /**
     * Draws the screenshot (shifted up by [shift] pixels when needed), the finger stroke and
     * the word highlights; turns touches into selections in screen pixels.
     */
    private inner class ShotView(context: Context) : View(context) {
        private var shot: Bitmap? = null
        private val path = Path() // in view coordinates, as drawn by the finger
        private val xs = mutableListOf<Float>()
        private val ys = mutableListOf<Float>()
        private var words: List<RectF> = emptyList() // in unshifted view coordinates
        private var frame: RectF? = null
        private val loc = IntArray(2)
        var shift = 0f
            private set

        private val dim = Paint().apply { color = 0x55000000 }
        private val glow = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE; strokeWidth = dp(10f); strokeCap = Paint.Cap.ROUND; strokeJoin = Paint.Join.ROUND
            color = 0xAAFFFFFF.toInt(); maskFilter = BlurMaskFilter(dp(6f), BlurMaskFilter.Blur.NORMAL)
        }
        private val stroke = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE; strokeWidth = dp(4f); strokeCap = Paint.Cap.ROUND; strokeJoin = Paint.Join.ROUND; color = Color.WHITE
        }
        private val wordFill = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0x664C8DF6 }
        private val wordEdge = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeWidth = dp(1.5f); color = 0xFF8AB4F8.toInt() }
        private val frameEdge = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeWidth = dp(3f); color = Color.WHITE }

        fun setShot(b: Bitmap?) { shot = b; invalidate() }

        fun setShift(s: Float) { shift = s; invalidate() }

        fun clear() {
            path.reset(); xs.clear(); ys.clear(); words = emptyList(); frame = null; invalidate()
        }

        /** Bounds of the highlighted words (or frame), in unshifted view coordinates. */
        fun selectionBounds(): RectF? {
            val rects = if (words.isNotEmpty()) words else listOfNotNull(frame)
            if (rects.isEmpty()) return null
            return RectF(rects.minOf { it.left }, rects.minOf { it.top }, rects.maxOf { it.right }, rects.maxOf { it.bottom })
        }

        fun highlight(selected: List<Box>, f: Box?) {
            getLocationOnScreen(loc)
            val pad = dp(3f)
            words = selected.map { RectF(it.left - loc[0] - pad, it.top - loc[1] - pad, it.right - loc[0] + pad, it.bottom - loc[1] + pad) }
            frame = f?.let { RectF((it.left - loc[0]).toFloat(), (it.top - loc[1]).toFloat(), (it.right - loc[0]).toFloat(), (it.bottom - loc[1]).toFloat()) }
            path.reset()
            invalidate()
        }

        override fun onDraw(canvas: Canvas) {
            val b = shot ?: return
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
            canvas.drawRect(0f, -shift, width.toFloat(), height.toFloat() - shift, dim)
            val r = dp(6f)
            for (w in words) {
                canvas.drawRoundRect(w, r, r, wordFill)
                canvas.drawRoundRect(w, r, r, wordEdge)
            }
            frame?.let { canvas.drawRoundRect(it, dp(12f), dp(12f), frameEdge) }
            canvas.restore()
            canvas.drawPath(path, glow)
            canvas.drawPath(path, stroke)
        }

        @SuppressLint("ClickableViewAccessibility")
        override fun onTouchEvent(e: MotionEvent): Boolean {
            if (shot == null) return false
            when (e.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    path.reset(); xs.clear(); ys.clear()
                    hint.visibility = GONE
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
                        words = emptyList(); frame = null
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
        const val DEFAULT_SHEET = 0.55f
        const val MAX_SHEET = 0.92f
    }
}
