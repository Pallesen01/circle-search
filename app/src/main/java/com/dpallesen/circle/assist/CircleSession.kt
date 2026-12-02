package com.dpallesen.circle.assist

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Color
import android.net.Uri
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.service.voice.VoiceInteractionSession
import android.util.Log
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import android.widget.Toast
import com.dpallesen.circle.Prefs
import com.dpallesen.circle.search.Engine
import com.dpallesen.circle.text.AssistReader
import com.dpallesen.circle.text.Box
import com.dpallesen.circle.text.Ocr
import com.dpallesen.circle.text.TextNode
import com.dpallesen.circle.text.TextSelection
import com.dpallesen.circle.ui.CircleView
import java.util.concurrent.Executors

/** One "circle" session: shown when the assistant gesture is used. */
class CircleSession(context: Context) : VoiceInteractionSession(context), CircleView.Listener {

    private val main = Handler(Looper.getMainLooper())
    private val worker = Executors.newSingleThreadExecutor()
    private lateinit var view: CircleView

    private var shot: Bitmap? = null
    private var nodes: List<TextNode> = emptyList()
    private var lastBox: Box? = null
    private var generation = 0

    override fun onCreate() {
        super.onCreate()
        window.window?.let { w ->
            w.setLayout(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT)
            w.setDecorFitsSystemWindows(false)
            w.attributes = w.attributes.apply {
                layoutInDisplayCutoutMode = WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_ALWAYS
            }
            w.statusBarColor = Color.TRANSPARENT
            w.navigationBarColor = Color.TRANSPARENT
            w.setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE)
        }
    }

    override fun onCreateContentView(): View {
        view = CircleView(context, this)
        view.setEngine(Prefs.engine(context))
        return view
    }

    override fun onShow(args: Bundle?, showFlags: Int) {
        super.onShow(args, showFlags)
        generation++
        shot = null
        nodes = emptyList()
        lastBox = null
        view.reset()
        view.setEngine(Prefs.engine(context))
        if (showFlags and SHOW_WITH_SCREENSHOT == 0) {
            view.showMessage("Turn on \"Use screenshot\" for the assistant app in Settings to circle the screen.")
            return
        }
        view.showProgress(true)
        val g = generation
        main.postDelayed({ if (g == generation && shot == null) view.showMessage("Couldn't capture the screen.") }, 2500)
    }

    override fun onHandleAssist(state: AssistState) {
        if (state.index == 0) nodes = AssistReader.collect(state.assistStructure)
    }

    override fun onHandleScreenshot(screenshot: Bitmap?) {
        // Copy to a normal bitmap so pixels can be read for the blank check and OCR.
        val b = screenshot?.let { runCatching { it.copy(Bitmap.Config.ARGB_8888, false) }.getOrNull() }
        if (b == null || looksBlank(b)) {
            view.showMessage("This app blocks screen capture.")
            return
        }
        shot = b
        view.showProgress(false)
        view.setScreenshot(b)
    }

    override fun onHide() {
        super.onHide()
        generation++
        shot = null
        nodes = emptyList()
    }

    override fun onDestroy() {
        worker.shutdownNow()
        super.onDestroy()
    }

    // --- selection ---

    override fun onSelect(box: Box?, tapX: Int, tapY: Int) {
        val region: Box
        val text: String
        if (box == null) {
            val node = TextSelection.nodeAt(nodes, tapX, tapY)
            region = node?.box ?: Box(tapX - 300, tapY - 80, tapX + 300, tapY + 80)
            text = node?.text?.trim().orEmpty()
        } else {
            region = box.padded(12)
            text = TextSelection.join(TextSelection.nodesIn(nodes, region))
        }
        lastBox = region
        view.highlight(region)
        if (text.isBlank()) runOcr(region) else showText(text)
    }

    override fun onOcr() {
        lastBox?.let { runOcr(it) } ?: Toast.makeText(context, "Circle something first", Toast.LENGTH_SHORT).show()
    }

    private fun runOcr(region: Box) {
        val b = shot ?: return
        view.showProgress(true)
        val g = generation
        worker.execute {
            val result = runCatching {
                val screenW = context.resources.displayMetrics.widthPixels.coerceAtLeast(1)
                val f = b.width.toFloat() / maxOf(screenW, b.width)
                val r = Box((region.left * f).toInt(), (region.top * f).toInt(), (region.right * f).toInt(), (region.bottom * f).toInt())
                    .clampTo(b.width, b.height)
                if (r.width < 8 || r.height < 8) "" else {
                    val crop = Bitmap.createBitmap(b, r.left, r.top, r.width, r.height)
                    try { Ocr.recognize(context, crop) } finally { if (crop !== b) crop.recycle() }
                }
            }
            main.post {
                if (g != generation) return@post
                result.onFailure { Log.e(TAG, "OCR failed", it) }
                showText(result.getOrDefault(""))
            }
        }
    }

    private fun showText(text: String) {
        if (text.isNotBlank() && Prefs.autoSearch(context)) {
            onSearch(text, Prefs.engine(context))
        } else {
            view.showResult(text)
        }
    }

    // --- actions ---

    override fun onSearch(text: String, engine: Engine) {
        val q = TextSelection.toQuery(text)
        if (q.isEmpty()) {
            Toast.makeText(context, "Nothing to search", Toast.LENGTH_SHORT).show()
            return
        }
        open(Intent(Intent.ACTION_VIEW, Uri.parse(engine.urlFor(q))).addCategory(Intent.CATEGORY_BROWSABLE))
    }

    override fun onCopy(text: String) {
        if (text.isBlank()) return
        context.getSystemService(ClipboardManager::class.java).setPrimaryClip(ClipData.newPlainText("Circle", text))
        Toast.makeText(context, "Copied", Toast.LENGTH_SHORT).show()
    }

    override fun onShare(text: String) {
        if (text.isBlank()) return
        val send = Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT, text)
        open(Intent.createChooser(send, null))
    }

    override fun onEngineChanged(engine: Engine) = Prefs.setEngine(context, engine)

    override fun onClose() = hide()

    private fun open(intent: Intent) {
        try {
            startAssistantActivity(intent)
            hide()
        } catch (e: Exception) {
            Log.e(TAG, "Could not open", e)
            Toast.makeText(context, "No app can open this", Toast.LENGTH_SHORT).show()
        }
    }

    /** Secure windows come back black (or a single colour). Samples a grid of pixels. */
    private fun looksBlank(b: Bitmap): Boolean {
        val first = b.getPixel(0, 0)
        for (yi in 1..15) for (xi in 1..9) {
            if (b.getPixel(b.width * xi / 10, b.height * yi / 16) != first) return false
        }
        return true
    }

    companion object {
        private const val TAG = "CircleSession"
    }
}
