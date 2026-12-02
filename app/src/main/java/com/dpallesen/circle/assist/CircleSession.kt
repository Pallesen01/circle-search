package com.dpallesen.circle.assist

import android.content.ClipData
import android.content.ClipboardManager
import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Color
import android.net.Uri
import android.os.Bundle
import android.os.Environment
import android.os.Handler
import android.os.Looper
import android.provider.MediaStore
import android.service.voice.VoiceInteractionSession
import android.util.Log
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import android.widget.FrameLayout
import android.widget.Toast
import com.dpallesen.circle.Prefs
import com.dpallesen.circle.search.Engine
import com.dpallesen.circle.search.ResultsView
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
        // Start the slow parts early so the first circle feels quick.
        ResultsView.runtime(context)
        worker.execute { runCatching { Ocr.warmUp(context) }.onFailure { Log.e(TAG, "OCR warm-up failed", it) } }
    }

    override fun onCreateContentView(): View {
        view = CircleView(context, this)
        results = ResultsView(context) { url -> openUrl(url) }
        view.resultsHolder.addView(results, FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT))
        return view
    }

    override fun onShow(args: Bundle?, showFlags: Int) {
        super.onShow(args, showFlags)
        generation++
        shot = null
        nodes = emptyList()
        clearSelection()
        engine = Prefs.engine(context)
        view.reset()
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
    }

    override fun onHide() {
        super.onHide()
        generation++
        main.removeCallbacks(searchRunnable)
        results.close()
        shot = null
        nodes = emptyList()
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

    /** Runs OCR on [area] in the background and calls [done] on the main thread. */
    private fun findWords(area: Box, done: (List<TextNode>) -> Unit) {
        val b = shot ?: return
        view.showProgress(true)
        val g = generation
        worker.execute {
            val words = runCatching {
                val screenW = context.resources.displayMetrics.widthPixels.coerceAtLeast(1)
                val f = b.width.toFloat() / maxOf(screenW, b.width)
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
        val text = TextSelection.join(selected.toList())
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
        Toast.makeText(context, "Copied", Toast.LENGTH_SHORT).show()
    }

    override fun onSaveImage() {
        val b = shot ?: return
        val area = region
        worker.execute {
            val ok = runCatching {
                val screenW = context.resources.displayMetrics.widthPixels.coerceAtLeast(1)
                val f = b.width.toFloat() / maxOf(screenW, b.width)
                val r = area?.let { Box((it.left * f).toInt(), (it.top * f).toInt(), (it.right * f).toInt(), (it.bottom * f).toInt()).clampTo(b.width, b.height) }
                val img = if (r == null || r.width < 8 || r.height < 8) b else Bitmap.createBitmap(b, r.left, r.top, r.width, r.height)
                saveToPictures(img)
            }.onFailure { Log.e(TAG, "Save failed", it) }.isSuccess
            main.post { Toast.makeText(context, if (ok) "Saved to Pictures/Circle" else "Couldn't save the image", Toast.LENGTH_SHORT).show() }
        }
    }

    private fun saveToPictures(img: Bitmap) {
        val resolver = context.contentResolver
        val values = ContentValues().apply {
            put(MediaStore.Images.Media.DISPLAY_NAME, "Circle_${System.currentTimeMillis()}.png")
            put(MediaStore.Images.Media.MIME_TYPE, "image/png")
            put(MediaStore.Images.Media.RELATIVE_PATH, Environment.DIRECTORY_PICTURES + "/Circle")
            put(MediaStore.Images.Media.IS_PENDING, 1)
        }
        val uri = resolver.insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, values) ?: error("insert failed")
        try {
            resolver.openOutputStream(uri)?.use { img.compress(Bitmap.CompressFormat.PNG, 100, it) } ?: error("no stream")
            resolver.update(uri, ContentValues().apply { put(MediaStore.Images.Media.IS_PENDING, 0) }, null, null)
        } catch (e: Exception) {
            resolver.delete(uri, null, null)
            throw e
        }
    }

    override fun onOpenInBrowser(text: String) {
        val q = TextSelection.toQuery(text)
        if (q.isEmpty()) {
            Toast.makeText(context, "Nothing to search", Toast.LENGTH_SHORT).show()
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
