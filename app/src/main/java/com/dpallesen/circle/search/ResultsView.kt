package com.dpallesen.circle.search

import android.content.Context
import android.net.Uri
import android.util.Log
import java.util.Base64
import org.mozilla.geckoview.AllowOrDeny
import org.mozilla.geckoview.ContentBlocking
import org.mozilla.geckoview.GeckoResult
import org.mozilla.geckoview.GeckoRuntime
import org.mozilla.geckoview.GeckoRuntimeSettings
import org.mozilla.geckoview.GeckoSession
import org.mozilla.geckoview.GeckoSessionSettings
import org.mozilla.geckoview.GeckoView

/**
 * Search results shown inside the overlay, using Mozilla's GeckoView engine.
 * Only the search engines' own pages (text and image) load here; any result link is handed to [openExternal]
 * so it opens in the user's browser.
 */
class ResultsView(
    context: Context,
    private val openExternal: (String) -> Unit,
    private val onProgress: (Int) -> Unit,
    /** Called when results still haven't loaded after a retry. */
    private val onFailed: () -> Unit = {},
) : GeckoView(context) {

    private var session: GeckoSession? = null
    private var lastUrl: String? = null
    private var pageDone = false   // the page asked for by load() has finished loading
    private var retried = false
    private var painted = false    // the current session has drawn something
    private val watchdog = Runnable { stalled() }

    init {
        // Draw inside the overlay window. A SurfaceView is a hole through the (see-through)
        // window, so when Gecko didn't draw, the app underneath showed through the sheet.
        setViewBackend(BACKEND_TEXTURE_VIEW)
    }

    /** Shown instead of a white flash until the first results page paints. */
    var coverColor = 0

    fun load(url: String) {
        lastUrl = url
        retried = false
        start(url)
    }

    private fun start(url: String) {
        val s = session ?: newSession().also {
            session = it
            painted = false
            coverUntilFirstPaint(coverColor)
            setSession(it)
        }
        pageDone = false
        removeCallbacks(watchdog)
        postDelayed(watchdog, LOAD_TIMEOUT_MS)
        s.loadUri(url)
    }

    fun close() {
        removeCallbacks(watchdog)
        lastUrl = null
        dropSession()
    }

    private fun dropSession() {
        session?.let {
            releaseSession()
            it.close()
        }
        session = null
    }

    /** Throws the session away and loads the page again in a new one, once per load(). */
    private fun restart(reason: String) {
        val url = lastUrl ?: return dropSession()
        if (retried) {
            Log.w(TAG, "Results failed again ($reason)")
            removeCallbacks(watchdog)
            dropSession()
            onProgress(100)
            onFailed()
            return
        }
        Log.w(TAG, "Results: $reason, retrying in a new session")
        retried = true
        dropSession()
        start(url)
    }

    private fun painted(session: GeckoSession) {
        if (session !== this.session) return
        painted = true
        if (pageDone) removeCallbacks(watchdog)
    }

    private fun stalled() {
        when {
            !pageDone -> restart("no page after ${LOAD_TIMEOUT_MS / 1000} s")
            !painted -> restart("page loaded but nothing drawn after ${LOAD_TIMEOUT_MS / 1000} s")
        }
    }

    private fun newSession(): GeckoSession {
        val settings = GeckoSessionSettings.Builder()
            .usePrivateMode(true)
            .userAgentMode(GeckoSessionSettings.USER_AGENT_MODE_MOBILE)
            .viewportMode(GeckoSessionSettings.VIEWPORT_MODE_MOBILE)
            .build()
        return GeckoSession(settings).apply {
            navigationDelegate = object : GeckoSession.NavigationDelegate {
                override fun onLoadRequest(session: GeckoSession, request: GeckoSession.NavigationDelegate.LoadRequest): GeckoResult<AllowOrDeny> {
                    val target = externalTarget(request.uri)
                    return if (target == null) {
                        GeckoResult.fromValue(AllowOrDeny.ALLOW)
                    } else {
                        post { openExternal(target) }
                        GeckoResult.fromValue(AllowOrDeny.DENY)
                    }
                }

                override fun onNewSession(session: GeckoSession, uri: String): GeckoResult<GeckoSession>? {
                    post { openExternal(externalTarget(uri) ?: uri) }
                    return null
                }
            }
            progressDelegate = object : GeckoSession.ProgressDelegate {
                override fun onPageStart(session: GeckoSession, url: String) = onProgress(5)
                override fun onProgressChange(session: GeckoSession, progress: Int) = onProgress(progress)
                override fun onPageStop(session: GeckoSession, success: Boolean) {
                    onProgress(100)
                    if (success && session === this@ResultsView.session) {
                        pageDone = true
                        if (painted) removeCallbacks(watchdog)
                    }
                }
            }
            // The content process can crash or be killed (low memory); without this the sheet stays blank.
            contentDelegate = object : GeckoSession.ContentDelegate {
                override fun onFirstComposite(session: GeckoSession) = painted(session)
                override fun onFirstContentfulPaint(session: GeckoSession) = painted(session)

                override fun onPaintStatusReset(session: GeckoSession) {
                    if (session === this@ResultsView.session) painted = false
                }

                override fun onCrash(session: GeckoSession) {
                    if (session === this@ResultsView.session) post { restart("content process crashed") }
                }

                override fun onKill(session: GeckoSession) {
                    if (session === this@ResultsView.session) post { restart("content process killed") }
                }
            }
            open(runtime(context))
        }
    }

    companion object {
        private const val TAG = "ResultsView"
        private const val LOAD_TIMEOUT_MS = 15_000L
        private var runtime: GeckoRuntime? = null

        /** One engine per process; starting it early makes the first results appear sooner. */
        @Synchronized
        fun runtime(context: Context): GeckoRuntime = runtime ?: GeckoRuntime.create(
            context.applicationContext,
            GeckoRuntimeSettings.Builder()
                .contentBlocking(
                    ContentBlocking.Settings.Builder()
                        .antiTracking(ContentBlocking.AntiTracking.STRICT)
                        .cookieBehavior(ContentBlocking.CookieBehavior.ACCEPT_FIRST_PARTY_AND_ISOLATE_OTHERS)
                        .build()
                )
                .preferredColorScheme(GeckoRuntimeSettings.COLOR_SCHEME_SYSTEM) // dark results in dark mode
                .remoteDebuggingEnabled(false)
                .consoleOutput(false)
                .build()
        ).also { runtime = it }

        private var bingDark = false

        /**
         * Installs the built-in extension that gives Bing its dark theme in dark mode
         * (assets/bingdark). Only done before the first Bing search: it starts Gecko's extension
         * process, which would otherwise compete with OCR for the CPU.
         */
        @Synchronized
        fun useBingDarkTheme(context: Context) {
            if (bingDark) return
            bingDark = true
            val c = runtime(context).webExtensionController
            c.ensureBuiltIn("resource://android/assets/bingdark/", "bingdark@circle.dpallesen.com")
                .then { ext -> if (ext != null) c.setAllowedInPrivateBrowsing(ext, true) else GeckoResult.fromValue(null) }
                .exceptionally { e -> Log.w(TAG, "Bing dark theme extension not installed", e); GeckoResult.fromValue(null) }
        }

        private val searchHosts = listOf("duckduckgo.com", "search.brave.com") + ImageEngine.allHosts

        /**
         * Returns the URL to open in the browser, or null if [uri] is a search page that can
         * load in place. DuckDuckGo's redirect links (/l/?uddg=...) are unwrapped.
         */
        fun externalTarget(uri: String): String? {
            val u = runCatching { Uri.parse(uri) }.getOrNull() ?: return null
            val scheme = u.scheme?.lowercase()
            if (scheme == "about" || scheme == "data" || scheme == "blob" || scheme == "resource") return null
            val host = u.host?.lowercase().orEmpty()
            val isSearch = searchHosts.any { host == it || host.endsWith(".$it") }
            if (isSearch && u.path?.startsWith("/l/") == true) return u.getQueryParameter("uddg") ?: uri
            if (isSearch && u.path?.startsWith("/ck/a") == true) return bingTarget(u.getQueryParameter("u")) ?: uri
            return if (isSearch) null else uri
        }

        /** Bing's click-tracking links carry the target as u=a1<base64url>. */
        private fun bingTarget(u: String?): String? {
            if (u == null || !u.startsWith("a1")) return null
            return runCatching { String(Base64.getUrlDecoder().decode(u.substring(2).trimEnd('=')), Charsets.UTF_8) }
                .getOrNull()?.takeIf { it.startsWith("https://") || it.startsWith("http://") }
        }
    }
}
