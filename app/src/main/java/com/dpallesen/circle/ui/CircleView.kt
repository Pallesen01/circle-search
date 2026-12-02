package com.dpallesen.circle.ui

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
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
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
 * Full-screen overlay: the frozen screenshot, a finger-drawn selection, and a bottom sheet
 * with the recognised text. Works in screen coordinates; converts from view coordinates
 * using the view's position on screen.
 */
@SuppressLint("ViewConstructor")
class CircleView(context: Context, private val listener: Listener) : FrameLayout(context) {

    interface Listener {
        /** [box] is in screen pixels. For a tap, [tapX]/[tapY] are set and [box] is null. */
        fun onSelect(box: Box?, tapX: Int, tapY: Int)
        fun onSearch(text: String, engine: Engine)
        fun onCopy(text: String)
        fun onShare(text: String)
        fun onOcr()
        fun onEngineChanged(engine: Engine)
        fun onClose()
    }

    private val shotView = ShotView(context)
    private val sheet = LinearLayout(context)
    private val textField = EditText(context)
    private val searchButton = Button(context)
    private val engineButton = Button(context)
    private val message = TextView(context)
    private val progress = ProgressBar(context)
    private val hint = TextView(context)
    private var engine = Engine.DUCKDUCKGO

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

    private fun buildSheet() {
        sheet.orientation = LinearLayout.VERTICAL
        sheet.setPadding(dp(16), dp(16), dp(16), dp(24))
        sheet.background = GradientDrawable().apply {
            setColor(0xFF1F1F23.toInt())
            cornerRadii = floatArrayOf(dp(24f), dp(24f), dp(24f), dp(24f), 0f, 0f, 0f, 0f)
        }
        sheet.visibility = GONE
        sheet.isClickable = true // keep touches on the sheet from starting a new selection

        textField.setTextColor(Color.WHITE)
        textField.setHintTextColor(0xFF9AA0A6.toInt())
        textField.hint = "No text found — type to search"
        textField.textSize = 16f
        textField.maxLines = 5
        textField.inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_MULTI_LINE
        textField.background = pill(0xFF2D2E33.toInt())
        textField.setPadding(dp(14), dp(12), dp(14), dp(12))
        sheet.addView(textField, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT))

        val row = LinearLayout(context)
        row.orientation = LinearLayout.HORIZONTAL
        row.gravity = Gravity.CENTER_VERTICAL
        row.setPadding(0, dp(12), 0, 0)

        styleButton(searchButton, 0xFFDE5833.toInt())
        searchButton.setOnClickListener { listener.onSearch(textField.text.toString(), engine) }
        row.addView(searchButton, LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f))

        styleButton(engineButton, 0xFF2D2E33.toInt())
        engineButton.setOnClickListener {
            setEngine(engine.other())
            listener.onEngineChanged(engine)
        }
        row.addView(engineButton, small())

        val copy = Button(context).also { styleButton(it, 0xFF2D2E33.toInt()); it.text = "Copy" }
        copy.setOnClickListener { listener.onCopy(textField.text.toString()) }
        row.addView(copy, small())

        val share = Button(context).also { styleButton(it, 0xFF2D2E33.toInt()); it.text = "Share" }
        share.setOnClickListener { listener.onShare(textField.text.toString()) }
        row.addView(share, small())

        val ocr = Button(context).also { styleButton(it, 0xFF2D2E33.toInt()); it.text = "Scan" }
        ocr.setOnClickListener { listener.onOcr() }
        row.addView(ocr, small())

        sheet.addView(row)
        addView(sheet, LayoutParams(MATCH_PARENT, WRAP_CONTENT, Gravity.BOTTOM))
        setEngine(engine)
    }

    fun setEngine(e: Engine) {
        engine = e
        searchButton.text = "Search ${e.label}"
        engineButton.text = if (e == Engine.DUCKDUCKGO) "DDG" else "Brave"
    }

    fun reset() {
        shotView.setShot(null)
        shotView.clearSelection()
        sheet.visibility = GONE
        message.visibility = GONE
        progress.visibility = GONE
        hint.visibility = GONE
        textField.setText("")
    }

    fun setScreenshot(b: Bitmap) {
        message.visibility = GONE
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

    fun showResult(text: String) {
        progress.visibility = GONE
        hint.visibility = GONE
        textField.setText(text)
        textField.setSelection(textField.text.length)
        sheet.visibility = VISIBLE
    }

    fun currentText(): String = textField.text.toString()

    /** Shows the selected area, given in screen pixels. */
    fun highlight(box: Box) = shotView.highlight(box)

    private fun small() = LinearLayout.LayoutParams(WRAP_CONTENT, WRAP_CONTENT).apply { marginStart = dp(6) }

    private fun styleButton(b: Button, color: Int) {
        b.isAllCaps = false
        b.setTextColor(Color.WHITE)
        b.textSize = 14f
        b.background = pill(color)
        b.minWidth = 0
        b.minimumWidth = 0
        b.setPadding(dp(12), 0, dp(12), 0)
        b.stateListAnimator = null
    }

    private fun pill(color: Int) = GradientDrawable().apply { setColor(color); cornerRadius = dp(20f) }
    private fun dp(v: Int) = TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, v.toFloat(), resources.displayMetrics).toInt()
    private fun dp(v: Float) = TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, v, resources.displayMetrics)

    /** Draws the screenshot and the finger stroke, and turns touches into selections. */
    private inner class ShotView(context: Context) : View(context) {
        private var shot: Bitmap? = null
        private val path = Path()
        private val xs = mutableListOf<Float>()
        private val ys = mutableListOf<Float>()
        private var selected: RectF? = null
        private val loc = IntArray(2)

        private val dim = Paint().apply { color = 0x66000000 }
        private val dimOutside = Paint().apply { color = 0x99000000.toInt() }
        private val glow = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE; strokeWidth = dp(10f); strokeCap = Paint.Cap.ROUND; strokeJoin = Paint.Join.ROUND
            color = 0xAAFFFFFF.toInt(); maskFilter = BlurMaskFilter(dp(6f), BlurMaskFilter.Blur.NORMAL)
        }
        private val stroke = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE; strokeWidth = dp(4f); strokeCap = Paint.Cap.ROUND; strokeJoin = Paint.Join.ROUND; color = Color.WHITE
        }
        private val frame = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeWidth = dp(3f); color = Color.WHITE }

        fun setShot(b: Bitmap?) { shot = b; invalidate() }
        fun clearSelection() { path.reset(); xs.clear(); ys.clear(); selected = null; invalidate() }

        fun highlight(box: Box) {
            getLocationOnScreen(loc)
            selected = RectF((box.left - loc[0]).toFloat(), (box.top - loc[1]).toFloat(), (box.right - loc[0]).toFloat(), (box.bottom - loc[1]).toFloat())
            path.reset()
            invalidate()
        }

        override fun onDraw(canvas: Canvas) {
            val b = shot ?: return
            getLocationOnScreen(loc)
            val screenW = resources.displayMetrics.widthPixels.coerceAtLeast(1)
            val s = maxOf(screenW, width).toFloat() / b.width
            canvas.save()
            canvas.translate(-loc[0].toFloat(), -loc[1].toFloat())
            canvas.scale(s, s)
            canvas.drawBitmap(b, 0f, 0f, null)
            canvas.restore()
            val sel = selected
            if (sel == null) {
                canvas.drawRect(0f, 0f, width.toFloat(), height.toFloat(), dim)
            } else {
                canvas.drawRect(0f, 0f, width.toFloat(), sel.top, dimOutside)
                canvas.drawRect(0f, sel.bottom, width.toFloat(), height.toFloat(), dimOutside)
                canvas.drawRect(0f, sel.top, sel.left, sel.bottom, dimOutside)
                canvas.drawRect(sel.right, sel.top, width.toFloat(), sel.bottom, dimOutside)
                canvas.drawRoundRect(sel, dp(12f), dp(12f), frame)
            }
            canvas.drawPath(path, glow)
            canvas.drawPath(path, stroke)
        }

        @SuppressLint("ClickableViewAccessibility")
        override fun onTouchEvent(e: MotionEvent): Boolean {
            if (shot == null) return false
            when (e.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    clearSelection()
                    sheet.visibility = GONE
                    hint.visibility = GONE
                    path.moveTo(e.x, e.y); xs.add(e.x); ys.add(e.y)
                }
                MotionEvent.ACTION_MOVE -> {
                    for (h in 0 until e.historySize) { path.lineTo(e.getHistoricalX(h), e.getHistoricalY(h)) }
                    path.lineTo(e.x, e.y); xs.add(e.x); ys.add(e.y)
                }
                MotionEvent.ACTION_UP -> {
                    xs.add(e.x); ys.add(e.y)
                    getLocationOnScreen(loc)
                    val box = Box.around(xs, ys)
                    if (box == null || (abs(box.width) < TextSelection.TAP_SLOP && abs(box.height) < TextSelection.TAP_SLOP)) {
                        listener.onSelect(null, e.x.toInt() + loc[0], e.y.toInt() + loc[1])
                    } else {
                        listener.onSelect(Box(box.left + loc[0], box.top + loc[1], box.right + loc[0], box.bottom + loc[1]), 0, 0)
                    }
                }
                MotionEvent.ACTION_CANCEL -> clearSelection()
            }
            invalidate()
            return true
        }
    }
}
