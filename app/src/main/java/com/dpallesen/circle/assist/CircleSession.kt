package com.dpallesen.circle.assist

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Color
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.service.voice.VoiceInteractionSession
import android.util.Log
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import android.widget.FrameLayout
import android.window.OnBackAnimationCallback
import android.window.OnBackInvokedCallback
import android.window.OnBackInvokedDispatcher
import android.window.BackEvent
import com.dpallesen.circle.Prefs
import com.dpallesen.circle.search.Engine
import com.dpallesen.circle.search.ResultsView
import com.dpallesen.circle.text.AssistReader
import com.dpallesen.circle.text.Box
import com.dpallesen.circle.text.Ocr
import com.dpallesen.circle.text.TextAlign
import com.dpallesen.circle.text.TextNode
import com.dpallesen.circle.text.TextSelection
import com.dpallesen.circle.ui.CircleView
import java.util.concurrent.Executors

/** One "circle" session: shown when the assistant gesture is used. */
class CircleSession(context: Context) : VoiceInteractionSession(context), CircleView.Listener {

    private val main = Handler(Looper.getMainLooper())
    private val worker = Executors.newSingleThreadExecutor()
    private lateinit var view: CircleView
    private lateinit var results: ResultsView

    private var shot: Bitmap? = null
    private var nodes: List<TextNode> = emptyList()   // text the app reported (assist structure)
    private var candidates: List<TextNode> = emptyList() // words found in the current area
    private val selected = LinkedHashSet<TextNode>()
    private var region: Box? = null
    private var engine = Engine.DUCKDUCKGO
    private var generation = 0
    private val searchRunnable = Runnable { search(currentQuery) }
    private var currentQuery = ""

    // Whole-screen OCR started as soon as the screenshot arrives, so selections are instant.
    private var allWords: List<TextNode>? = null
    private var fullOcrRunning = false
    private var pendingSelection: (() -> Unit)? = null // a selection made before it finished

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
        // Back collapses the sheet a step at a time before closing.
        window.onBackInvokedDispatcher.registerOnBackInvokedCallback(OnBackInvokedDispatcher.PRIORITY_DEFAULT, backCallback)
        // Start the slow parts early so the first circle feels quick.
        ResultsView.runtime(context)
        worker.execute { runCatching { Ocr.warmUp(context) }.onFailure { Log.e(TAG, "OCR warm-up failed", it) } }
    }

    override fun onCreateContentView(): View {
        view = CircleView(context, this)
        results = ResultsView(context, { url -> openUrl(url) }, { p -> view.setPageProgress(p) })
        view.resultsHolder.addView(results, FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT))
        return view
    }

    override fun onShow(args: Bundle?, showFlags: Int) {
        super.onShow(args, showFlags)
        generation++
        shot = null
        nodes = emptyList()
        resetOcr()
        clearSelection()
        engine = Prefs.engine(context)
        view.reset()
        results.coverColor = view.surfaceColor
        view.setEngine(engine)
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
        if (shot != null) return // Android sometimes delivers it twice
        // Copy to a normal bitmap so pixels can be read for the blank check and OCR.
        val b = screenshot?.let { runCatching { it.copy(Bitmap.Config.ARGB_8888, false) }.getOrNull() }
        if (b == null || looksBlank(b)) {
            view.showMessage("This app blocks screen capture.")
            return
        }
        shot = b
        view.setScreenshot(b)
        startScreenOcr(b)
    }

    /** OCRs the whole screen in the background; only runs while the overlay is open. */
    private fun startScreenOcr(b: Bitmap) {
        val g = generation
        fullOcrRunning = true
        worker.execute {
            val start = System.nanoTime()
            val words = runCatching {
                Ocr.screenWords(context, b, 1f / bitmapPerScreenPx(b)) { g != generation }
            }.onFailure { Log.e(TAG, "Screen OCR failed", it) }.getOrNull()
            if (words != null) Log.i(TAG, "Screen OCR: ${words.size} words in ${(System.nanoTime() - start) / 1_000_000} ms")
            main.post {
                if (g != generation) return@post
                fullOcrRunning = false
                allWords = words
                pendingSelection?.let { pendingSelection = null; it() }
            }
        }
    }

    private fun resetOcr() {
        allWords = null
        fullOcrRunning = false
        pendingSelection = null
    }

    /** Bitmap pixels per screen pixel (the screenshot can be smaller than the screen). */
    private fun bitmapPerScreenPx(b: Bitmap): Float {
        val screenW = context.resources.displayMetrics.widthPixels.coerceAtLeast(1)
        return b.width.toFloat() / maxOf(screenW, b.width)
    }

    override fun onHide() {
        super.onHide()
        generation++
        main.removeCallbacks(searchRunnable)
        results.close()
        shot = null
        nodes = emptyList()
        resetOcr()
        clearSelection()
    }

    override fun onDestroy() {
        worker.shutdownNow()
        super.onDestroy()
    }

    private fun clearSelection() {
        candidates = emptyList()
        selected.clear()
        region = null
        currentQuery = ""
    }

    // --- selection ---

    override fun onSelect(box: Box?, tapX: Int, tapY: Int) {
        if (shot == null) return
        if (box == null) onTap(tapX, tapY) else onCircle(box.padded(16))
    }

    private fun onCircle(area: Box) {
        region = area
        findWords(area) { words ->
            candidates = words.ifEmpty { TextSelection.nodesIn(nodes, area) }
            selected.clear()
            selected.addAll(candidates)
            update()
        }
    }

    private fun onTap(x: Int, y: Int) {
        // Tapping a word in the current area toggles it.
        TextSelection.wordNear(candidates, x, y)?.let { w ->
            if (!selected.remove(w)) selected.add(w)
            view.tick()
            update()
            return
        }
        // Otherwise select the word under the finger.
        val band = Box(x - 400, y - 120, x + 400, y + 120)
        findWords(band) { words ->
            val word = TextSelection.wordNear(words, x, y)
            val node = if (word == null) TextSelection.nodeAt(nodes, x, y) else null
            region = word?.box ?: node?.box ?: band
            candidates = words.ifEmpty { listOfNotNull(node) }
            selected.clear()
            (word ?: node)?.let { selected.add(it) }
            update()
        }
    }

    /**
     * Finds the words in [area] and calls [done] on the main thread: straight from the
     * whole-screen OCR when it's ready, after it if it's still running, otherwise by OCRing
     * just this area.
     */
    private fun findWords(area: Box, done: (List<TextNode>) -> Unit) {
        val b = shot ?: return
        allWords?.let { done(TextSelection.wordsIn(it, area)); return }
        if (fullOcrRunning) {
            view.showProgress(true, area)
            pendingSelection = { view.showProgress(false); findWords(area, done) }
            return
        }
        view.showProgress(true, area)
        val g = generation
        worker.execute {
            val words = runCatching {
                val f = bitmapPerScreenPx(b)
                val r = Box((area.left * f).toInt(), (area.top * f).toInt(), (area.right * f).toInt(), (area.bottom * f).toInt())
                    .clampTo(b.width, b.height)
                if (r.width < 8 || r.height < 8) emptyList() else {
                    val crop = Bitmap.createBitmap(b, r.left, r.top, r.width, r.height)
                    try {
                        Ocr.words(context, crop, (r.left / f).toInt(), (r.top / f).toInt(), 1f / f)
                    } finally {
                        if (crop !== b) crop.recycle()
                    }
                }
            }.onFailure { Log.e(TAG, "OCR failed", it) }.getOrDefault(emptyList())
            main.post {
                if (g != generation) return@post
                view.showProgress(false)
                done(words)
            }
        }
    }

    private fun update() {
        // Positions come from OCR; spelling comes from the app's own text where it reports it.
        val text = TextAlign.refine(selected.toList(), candidates, nodes)
        view.highlight(selected.map { it.box }, if (selected.isEmpty()) region else null)
        currentQuery = TextSelection.toQuery(text)
        view.showSheet(currentQuery, withResults = currentQuery.isNotEmpty())
        main.removeCallbacks(searchRunnable)
        if (currentQuery.isNotEmpty()) main.postDelayed(searchRunnable, 400)
    }

    private fun search(query: String) {
        if (query.isBlank()) return
        view.showSheet(query, withResults = true)
        results.load(engine.urlFor(query))
    }

    // --- actions ---

    override fun onQuerySubmitted(text: String) {
        currentQuery = TextSelection.toQuery(text)
        main.removeCallbacks(searchRunnable)
        search(currentQuery)
    }

    override fun onEngineToggle() {
        engine = engine.other()
        Prefs.setEngine(context, engine)
        view.setEngine(engine)
        if (currentQuery.isNotEmpty()) search(currentQuery)
    }

    override fun onCopy(text: String) {
        if (text.isBlank()) return
        context.getSystemService(ClipboardManager::class.java).setPrimaryClip(ClipData.newPlainText("Circle", text))
        view.toast("Copied", confirm = true)
    }

    override fun onOpenInBrowser(text: String) {
        val q = TextSelection.toQuery(text)
        if (q.isEmpty()) {
            view.toast("Nothing to search")
            return
        }
        openUrl(engine.urlFor(q))
    }

    override fun onClose() = hide()

    private fun openUrl(url: String) {
        try {
            startAssistantActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url)).addCategory(Intent.CATEGORY_BROWSABLE))
            hide()
        } catch (e: Exception) {
            Log.e(TAG, "Could not open", e)
            view.toast("No app can open this")
        }
    }

    private fun onBack() {
        if (!view.onBack()) hide()
    }

    private val backCallback: OnBackInvokedCallback =
        if (Build.VERSION.SDK_INT >= 34) object : OnBackAnimationCallback {
            override fun onBackProgressed(e: BackEvent) = view.onBackProgress(e.progress)
            override fun onBackCancelled() = view.onBackCancelled()
            override fun onBackInvoked() = onBack()
        } else OnBackInvokedCallback { onBack() }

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
