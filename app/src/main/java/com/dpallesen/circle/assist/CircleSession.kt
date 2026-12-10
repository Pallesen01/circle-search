package com.dpallesen.circle.assist

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Color
import android.net.Uri
import android.os.Build
import android.net.wifi.WifiNetworkSuggestion
import android.os.Bundle
import android.provider.Settings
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
import com.dpallesen.circle.search.ImageEngine
import com.dpallesen.circle.search.ResultsView
import com.dpallesen.circle.text.Action
import com.dpallesen.circle.text.Actions
import com.dpallesen.circle.text.AssistReader
import com.dpallesen.circle.text.Blocks
import com.dpallesen.circle.translate.Colors
import com.dpallesen.circle.translate.TranslatePage
import com.dpallesen.circle.translate.TranslateView
import android.widget.PopupMenu
import java.io.ByteArrayOutputStream
import java.util.Locale
import com.dpallesen.circle.text.Code
import com.dpallesen.circle.text.Codes
import com.dpallesen.circle.text.Box
import com.dpallesen.circle.text.Ocr
import com.dpallesen.circle.text.TextAlign
import com.dpallesen.circle.text.TextNode
import com.dpallesen.circle.text.TextSelection
import com.dpallesen.circle.ui.CircleView
import java.util.concurrent.Executors
import kotlin.math.roundToInt

/** One "circle" session: shown when the assistant gesture is used. */
class CircleSession(context: Context) : VoiceInteractionSession(context), CircleView.Listener, TranslateView.Listener {

    private val main = Handler(Looper.getMainLooper())
    private val worker = Executors.newSingleThreadExecutor()
    private val net = Executors.newSingleThreadExecutor() // image uploads, so OCR isn't held up
    private lateinit var view: CircleView
    private lateinit var results: ResultsView
    private var translator: TranslateView? = null
    private var translation: List<String> = emptyList()

    private var shot: Bitmap? = null
    private var nodes: List<TextNode> = emptyList()   // text the app reported (assist structure)
    private var candidates: List<TextNode> = emptyList() // words found in the current area
    private val selected = LinkedHashSet<TextNode>()
    private var region: Box? = null
    private var engine = Engine.DUCKDUCKGO
    private var imageEngine = ImageEngine.BING
    private var imageSeq = 0                 // bumped on each selection change, so stale uploads are dropped
    private var imageResultUrl: String? = null // the image results being shown, for Open
    private var imageMode = false              // image results (or an upload) are showing
    private var queryBeforeImage = ""          // the text search to go back to
    private var generation = 0
    private val searchRunnable = Runnable { search(currentQuery) }
    private var currentQuery = ""

    // Whole-screen OCR started as soon as the screenshot arrives, so selections are instant.
    private var allWords: List<TextNode>? = null
    private var allCodes: List<Code> = emptyList()    // QR codes and barcodes on screen
    private var fullOcrRunning = false
    private var pendingSelection: (() -> Unit)? = null // a selection made before it finished

    // The screen OCR reads lines with the main model only; selected lines are read again with
    // every installed script pack before searching.
    private var moreModels = false                 // script packs installed, so re-reading helps
    private val rereadLines = HashSet<Box>()       // lines already read with every model
    private var refineLines: Set<Box> = emptySet() // lines being re-read now
    private var refineSeq = 0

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
        // Load the OCR models early so the first circle feels quick. Gecko starts after the
        // screen OCR (see startScreenOcr) so it doesn't compete with it for the CPU.
        worker.execute { runCatching { Ocr.warmUp(context) }.onFailure { Log.e(TAG, "OCR warm-up failed", it) } }
    }

    override fun onCreateContentView(): View {
        view = CircleView(context, this)
        results = ResultsView(context, { url -> openUrl(url) }, { p -> view.setPageProgress(p) }, {
            view.toast("Results didn't load. Tap Open to try your browser")
        })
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
        imageEngine = Prefs.imageEngine(context)
        view.reset()
        results.coverColor = view.surfaceColor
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
            var start = System.nanoTime()
            val codes = runCatching { Codes.find(b, 1f / bitmapPerScreenPx(b)) }
                .onFailure { Log.e(TAG, "Code scan failed", it) }.getOrDefault(emptyList())
            Log.i(TAG, "Code scan: ${codes.size} codes in ${ms(start)} ms")
            start = System.nanoTime()
            val words = runCatching {
                Ocr.screenWords(context, b, 1f / bitmapPerScreenPx(b)) { g != generation }
            }.onFailure { Log.e(TAG, "Screen OCR failed", it) }.getOrNull()
            if (words != null) Log.i(TAG, "Screen OCR: ${words.size} words in ${ms(start)} ms")
            val more = runCatching { Ocr.hasMoreModels(context) }.getOrDefault(false)
            main.post {
                if (g != generation) return@post
                fullOcrRunning = false
                moreModels = more
                allWords = words
                allCodes = codes
                pendingSelection?.let { pendingSelection = null; it() }
                ResultsView.runtime(context) // warm up the results engine now the CPU is free
            }
        }
    }

    private fun resetOcr() {
        allWords = null
        allCodes = emptyList()
        fullOcrRunning = false
        pendingSelection = null
        moreModels = false
        rereadLines.clear()
        cancelRefine()
    }

    private fun ms(start: Long) = (System.nanoTime() - start) / 1_000_000

    /** Bitmap pixels per screen pixel (the screenshot can be smaller than the screen). */
    private fun bitmapPerScreenPx(b: Bitmap): Float {
        val screenW = context.resources.displayMetrics.widthPixels.coerceAtLeast(1)
        return b.width.toFloat() / maxOf(screenW, b.width)
    }

    override fun onHide() {
        super.onHide()
        closeTranslation()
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
        net.shutdownNow()
        super.onDestroy()
    }

    private fun clearSelection() {
        cancelRefine()
        candidates = emptyList()
        selected.clear()
        region = null
        currentQuery = ""
        imageSeq++
        imageResultUrl = null
        imageMode = false
        queryBeforeImage = ""
    }

    // --- selection ---

    override fun onSelect(box: Box?, tapX: Int, tapY: Int) {
        if (shot == null) return
        if (box == null) onTap(tapX, tapY) else onCircle(box.padded(16))
    }

    private fun onCircle(area: Box) {
        region = area
        val start = System.nanoTime()
        val waited = allWords == null
        findWords(area) { words ->
            candidates = words.ifEmpty { TextSelection.nodesIn(nodes, area) }
            selected.clear()
            selected.addAll(candidates)
            update()
            Log.i(TAG, "Circle → highlight in ${ms(start)} ms${if (waited) " (waited for screen OCR)" else ""}")
            // Nothing to read in the circled area (no text or code): search with the image instead.
            // A few stray letters on a photo (OCR noise) count as no text.
            if (TextSelection.looksLikePicture(selected.toList(), area) && allCodes.none { area.contains(it.box.centerX, it.box.centerY) }) imageSearch()
        }
    }

    private fun onTap(x: Int, y: Int) {
        // A tap on a QR code or barcode selects it.
        allCodes.firstOrNull { it.box.contains(x, y) }?.let { c ->
            region = c.box
            candidates = emptyList()
            selected.clear()
            update()
            return
        }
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
                words.mapNotNullTo(rereadLines) { it.line } // read with every model already
                done(words)
            }
        }
    }

    private fun update(searchDelay: Long = SEARCH_DELAY_MS) {
        imageSeq++
        imageResultUrl = null
        setImageMode(false)
        // Positions come from OCR; spelling comes from the app's own text where it reports it.
        val text = TextAlign.refine(selected.toList(), candidates, nodes)
        val codes = region?.let { r -> allCodes.filter { r.contains(it.box.centerX, it.box.centerY) } }.orEmpty()
        view.highlight(selected.map { it.box }, if (selected.isEmpty()) region else null)
        currentQuery = TextSelection.toQuery(text)
        // A code that isn't a link, number or Wi-Fi login (e.g. a product barcode) becomes the query.
        if (currentQuery.isEmpty()) codes.firstOrNull { Actions.fromCode(it.text) == null }?.let { currentQuery = TextSelection.toQuery(it.text) }
        val actions = (codes.mapNotNull { Actions.fromCode(it.text) } + Actions.find(text)).distinct().take(5)
        view.setActions(actions)
        view.showSheet(currentQuery, withResults = currentQuery.isNotEmpty())
        refine()
        main.removeCallbacks(searchRunnable)
        // While the selected lines are being re-read, the search waits for the better text.
        if (currentQuery.isNotEmpty() && refineLines.isEmpty()) main.postDelayed(searchRunnable, searchDelay)
    }

    /**
     * Re-reads the selected lines with every installed model (the screen OCR only used the main
     * one), then swaps the new words in and updates the selection.
     */
    private fun refine() {
        val b = shot ?: return cancelRefine()
        val lines = if (moreModels) selected.mapNotNullTo(HashSet()) { it.line } - rereadLines else emptySet()
        if (lines == refineLines) return // already being re-read
        cancelRefine()
        if (lines.isEmpty()) return
        refineLines = lines
        val seq = refineSeq
        val g = generation
        val start = System.nanoTime()
        worker.execute {
            val fresh = runCatching { Ocr.reread(context, b, lines, 1f / bitmapPerScreenPx(b)) }
                .onFailure { Log.e(TAG, "Re-reading lines failed", it) }.getOrDefault(emptyMap())
            Log.i(TAG, "Re-read ${lines.size} lines in ${ms(start)} ms")
            main.post {
                if (g != generation || seq != refineSeq) return@post
                refineLines = emptySet()
                rereadLines += lines // also on failure, so it isn't retried over and over
                allWords = allWords?.let { TextSelection.swapLines(it, emptyList(), fresh).first }
                val (words, sel) = TextSelection.swapLines(candidates, selected, fresh)
                candidates = words
                selected.clear()
                selected.addAll(sel)
                update(searchDelay = (SEARCH_DELAY_MS - ms(start)).coerceAtLeast(0))
            }
        }
    }

    private fun cancelRefine() {
        refineSeq++
        refineLines = emptySet()
    }

    private fun search(query: String) {
        if (query.isBlank()) return
        imageSeq++
        imageResultUrl = null
        setImageMode(false)
        view.showSheet(query, withResults = true)
        results.load(engine.urlFor(query, embedded = true))
    }

    // --- actions ---

    override fun onQuerySubmitted(text: String) {
        cancelRefine() // typed text wins over the re-read
        currentQuery = TextSelection.toQuery(text)
        main.removeCallbacks(searchRunnable)
        search(currentQuery)
    }


    override fun onCopy(text: String) {
        if (text.isBlank()) return
        context.getSystemService(ClipboardManager::class.java).setPrimaryClip(ClipData.newPlainText("Circle", text))
        view.confirm() // Android shows its own "Copied" note
    }

    override fun onOpenInBrowser(text: String) {
        val q = TextSelection.toQuery(text)
        if (q.isEmpty()) {
            imageResultUrl?.let { openUrl(it); return }
            view.toast("Nothing to search")
            return
        }
        openUrl(engine.urlFor(q))
    }

    override fun onAction(action: Action) {
        when (action) {
            is Action.Link -> openUrl(action.url)
            is Action.Phone -> start(Intent(Intent.ACTION_DIAL, Uri.parse("tel:" + Uri.encode(action.number.filter { it.isDigit() || it == '+' }))))
            is Action.Email -> start(Intent(Intent.ACTION_SENDTO, Uri.parse("mailto:" + action.address)))
            is Action.Place -> start(Intent(Intent.ACTION_VIEW, Uri.parse("geo:0,0?q=" + Uri.encode(action.query))))
            is Action.Wifi -> joinWifi(action)
        }
    }

    /** Offers the network to the system ("Save network?" dialog); the password is copied too. */
    private fun joinWifi(w: Action.Wifi) {
        w.password?.let {
            context.getSystemService(ClipboardManager::class.java).setPrimaryClip(ClipData.newPlainText("Wi-Fi password", it))
        }
        val suggestion = runCatching {
            WifiNetworkSuggestion.Builder().setSsid(w.ssid).apply { w.password?.let { setWpa2Passphrase(it) } }.build()
        }.getOrNull()
        if (suggestion == null) {
            view.toast("Wi-Fi password copied", confirm = true)
            return
        }
        val intent = Intent(Settings.ACTION_WIFI_ADD_NETWORKS)
            .putParcelableArrayListExtra(Settings.EXTRA_WIFI_NETWORK_LIST, arrayListOf(suggestion))
        start(intent)
    }

    /** Opens [intent] in another app and closes the overlay. */
    private fun start(intent: Intent) {
        try {
            startAssistantActivity(intent)
            hide()
        } catch (e: Exception) {
            Log.e(TAG, "Could not open", e)
            view.toast("No app can open this")
        }
    }

    override fun onClose() = hide()

    // --- image search ---

    override fun onImageSearch() = imageSearch()

    /** Back to the text search from before the image search, or an empty box to type in. */
    override fun onBackToText() {
        val q = queryBeforeImage
        setImageMode(false)
        imageSeq++ // drops an upload still running
        imageResultUrl = null
        currentQuery = q
        if (q.isNotBlank()) search(q) else {
            view.setPageProgress(100)
            view.showSheet("", withResults = false)
        }
    }

    private fun setImageMode(on: Boolean) {
        imageMode = on
        view.setImageMode(on)
    }

    /** Uploads the selected area to the image search engine and shows its results in the sheet. */
    private fun imageSearch() {
        val b = shot ?: return
        val area = region ?: run { view.toast("Circle something first"); return }
        val e = imageEngine
        if (e == ImageEngine.BING) ResultsView.useBingDarkTheme(context)
        val g = generation
        val seq = ++imageSeq
        cancelRefine() // its update() would leave the image results
        imageResultUrl = null
        if (!imageMode) queryBeforeImage = currentQuery
        setImageMode(true)
        currentQuery = ""
        main.removeCallbacks(searchRunnable)
        view.showSheet("", withResults = true, placeholder = "Searching image · ${e.label}…")
        view.setPageProgress(5)
        net.execute {
            val start = System.nanoTime()
            val url = runCatching { e.upload(cropJpeg(b, area)) }
                .onFailure { Log.e(TAG, "Image search failed (${e.label})", it) }.getOrNull()
            if (url != null) Log.i(TAG, "Image search (${e.label}) in ${(System.nanoTime() - start) / 1_000_000} ms")
            main.post {
                if (g != generation || seq != imageSeq) return@post
                if (url == null) {
                    view.setPageProgress(100)
                    view.toast("Image search failed")
                    onBackToText()
                    return@post
                }
                imageResultUrl = url
                view.showSheet("", withResults = true, placeholder = "Image search · ${e.label}")
                results.load(url)
            }
        }
    }

    /** [area] (screen pixels) cut from the screenshot, at most 1024 px on the long side, as JPEG. */
    private fun cropJpeg(b: Bitmap, area: Box): ByteArray {
        val f = bitmapPerScreenPx(b)
        val r = Box((area.left * f).toInt(), (area.top * f).toInt(), (area.right * f).toInt(), (area.bottom * f).toInt())
            .clampTo(b.width, b.height)
        require(r.width >= 16 && r.height >= 16) { "area too small: ${r.width}x${r.height}" }
        val crop = Bitmap.createBitmap(b, r.left, r.top, r.width, r.height)
        val scale = minOf(1f, 1024f / maxOf(r.width, r.height))
        val out = if (scale < 1f) {
            Bitmap.createScaledBitmap(crop, (r.width * scale).roundToInt().coerceAtLeast(1), (r.height * scale).roundToInt().coerceAtLeast(1), true)
        } else crop
        try {
            return ByteArrayOutputStream().also { out.compress(Bitmap.CompressFormat.JPEG, 85, it) }.toByteArray()
        } finally {
            if (out !== crop) out.recycle()
            if (crop !== b) crop.recycle()
        }
    }

    // --- translation ---

    override fun onTranslate(selectionOnly: Boolean) {
        val b = shot ?: return
        val run = {
            val words = if (selectionOnly && selected.isNotEmpty()) selected.toList()
            else allWords.orEmpty().filter { view.inContentArea(it.box) } // not the status or navigation bar
            if (words.isEmpty()) view.toast("No text to translate") else startTranslation(b, words)
        }
        if (allWords == null && fullOcrRunning) {
            view.showProgress(true)
            pendingSelection = { view.showProgress(false); run() }
        } else run()
    }

    /** Builds the page off the main thread (paragraphs, colours, JPEG), then translates it. */
    private fun startTranslation(b: Bitmap, picked: List<TextNode>) {
        val g = generation
        val lines = if (moreModels) picked.mapNotNullTo(HashSet()) { it.line } - rereadLines else emptySet()
        view.showProgress(true)
        worker.execute {
            val page = runCatching {
                val f = bitmapPerScreenPx(b)
                // Other scripts need every model: the screen OCR only used the main one.
                val words = if (lines.isEmpty()) picked
                else TextSelection.swapLines(picked, emptyList(), Ocr.reread(context, b, lines, 1f / f)).first
                val styled = Blocks.group(words).map { block ->
                    // Pad with the text size so big letters don't peek out from under the cover.
                    val box = block.box.padded(maxOf(3, block.lineHeight / 6))
                    val inBitmap = Box((box.left * f).toInt(), (box.top * f).toInt(), (box.right * f).toInt(), (box.bottom * f).toInt())
                    val (bg, fg) = Colors.sample(b, inBitmap)
                    TranslatePage.Styled(block.copy(box = box), bg, fg)
                }
                val jpeg = ByteArrayOutputStream().also { b.compress(Bitmap.CompressFormat.JPEG, 88, it) }.toByteArray()
                val screenW = context.resources.displayMetrics.widthPixels
                Triple(styled, jpeg, screenW)
            }.onFailure { Log.e(TAG, "Could not build translation page", it) }.getOrNull()
            main.post {
                if (g != generation) return@post
                view.showProgress(false)
                if (page == null || page.first.isEmpty()) {
                    view.toast("No text to translate")
                    return@post
                }
                val (styled, jpeg, screenW) = page
                translation = styled.map { it.block.text }
                val t = translator ?: TranslateView(context, this).also {
                    translator = it
                    view.translateHolder.addView(it, FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT))
                }
                t.coverUntilFirstPaint(Color.TRANSPARENT) // the screenshot underneath shows until the page paints
                view.setTranslateStatus("Detecting language…", true)
                view.showTranslation(true)
                val hint = TranslatePage.foreignLanguage(translation, Locale.getDefault().language)?.first
                t.start({ token -> TranslatePage.html(styled, screenW, token) }, jpeg, hint)
            }
        }
    }

    private fun closeTranslation() {
        translator?.close()
        translation = emptyList()
        view.showTranslation(false)
    }

    override fun onTranslateClose() = closeTranslation()

    override fun onTranslateCopy() {
        val text = translation.joinToString("\n\n").trim()
        if (text.isEmpty()) return
        context.getSystemService(ClipboardManager::class.java).setPrimaryClip(ClipData.newPlainText("Translation", text))
        view.confirm()
    }

    override fun onTranslateLanguage(anchor: View) {
        val t = translator ?: return
        t.sourceLanguages { langs ->
            if (langs.isEmpty()) return@sourceLanguages
            val menu = PopupMenu(context, anchor)
            menu.menu.add(0, -1, 0, "Translate from…").isEnabled = false
            langs.forEachIndexed { i, (code, name) -> menu.menu.add(0, i, i + 1, if (code == t.sourceLanguage) "✓ $name" else name) }
            menu.setOnMenuItemClickListener { item ->
                langs.getOrNull(item.itemId)?.let { t.retranslate(it.first) }
                true
            }
            menu.show()
        }
    }

    override fun onTranslateStatus(text: String, busy: Boolean) = view.setTranslateStatus(text, busy)

    override fun onTranslateError(message: String) {
        closeTranslation()
        view.toast(message)
    }

    override fun onTranslated(texts: List<String>) {
        translation = texts
    }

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
        // view.onBack() closes a translation first; then Back leaves image results.
        if (imageMode && !view.isTranslating) onBackToText()
        else if (!view.onBack()) hide()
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
        private const val SEARCH_DELAY_MS = 400L
    }
}
