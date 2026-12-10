package com.dpallesen.circle.translate

import android.content.Context
import android.os.Handler
import android.os.Looper
import android.util.Log
import com.dpallesen.circle.search.ResultsView
import org.json.JSONArray
import org.mozilla.geckoview.AllowOrDeny
import org.mozilla.geckoview.GeckoResult
import org.mozilla.geckoview.GeckoSession
import org.mozilla.geckoview.GeckoSessionSettings
import org.mozilla.geckoview.GeckoView
import org.mozilla.geckoview.TranslationsController.RuntimeTranslation
import org.mozilla.geckoview.TranslationsController.SessionTranslation
import org.mozilla.geckoview.TranslationsController.TranslationsException
import java.util.Locale

/**
 * Shows a translated copy of the screen: a page of the screen's paragraphs over the
 * screenshot, translated in place by Firefox's on-device engine (Bergamot). Models download
 * from Mozilla the first time a language is used; text never leaves the phone.
 */
class TranslateView(context: Context, private val listener: Listener) : GeckoView(context) {

    interface Listener {
        /** Progress or result to show, e.g. "Downloading French…" or "French → English". */
        fun onTranslateStatus(text: String, busy: Boolean)
        fun onTranslateError(message: String)
        /** The translated paragraphs, in page order (updated as more arrive). */
        fun onTranslated(texts: List<String>)
    }

    private val main = Handler(Looper.getMainLooper())
    private var session: GeckoSession? = null
    private var server: PageServer? = null
    private var target = Locale.getDefault().language
    private var requested = false
    private var source: String? = null
    private var hint: String? = null
    private var generation = 0

    init {
        setViewBackend(BACKEND_TEXTURE_VIEW) // lets it fade and hide without a black flash
    }

    /**
     * Loads [html] (with [jpeg] as the screenshot) and translates it into the phone's language.
     * [hint] is the source language when it is known from the script, e.g. "ja" for Japanese
     * quoted in an English article, where the engine would detect English.
     */
    fun start(html: (token: String) -> String, jpeg: ByteArray, hint: String? = null) {
        close()
        val g = ++generation
        requested = false
        source = null
        this.hint = hint
        val srv = PageServer { json ->
            val texts = runCatching { JSONArray(json).let { a -> List(a.length()) { a.getString(it) } } }.getOrNull()
            if (texts != null) main.post { if (g == generation) listener.onTranslated(texts) }
        }
        srv.set(html(srv.token), jpeg)
        server = srv
        val s = newSession(srv, g)
        session = s
        setSession(s)
        listener.onTranslateStatus("Detecting language…", true)
        s.loadUri(srv.url)
        // If the engine never reports a language, say so instead of spinning forever.
        main.postDelayed({ if (g == generation && !requested) listener.onTranslateError("Couldn't tell what language this is") }, 10_000)
    }

    /** Translates again from [lang], e.g. after the user corrects the detected language. */
    fun retranslate(lang: String) {
        val s = session ?: return
        val g = generation
        val st = s.sessionTranslation ?: return
        st.restoreOriginalPage().accept({ translate(s, lang, g) }, { translate(s, lang, g) })
    }

    fun close() {
        generation++
        session?.let {
            releaseSession()
            it.close()
        }
        session = null
        server?.close()
        server = null
    }

    private fun newSession(srv: PageServer, g: Int): GeckoSession {
        val settings = GeckoSessionSettings.Builder()
            .usePrivateMode(true)
            .viewportMode(GeckoSessionSettings.VIEWPORT_MODE_MOBILE)
            .build()
        return GeckoSession(settings).apply {
            // Only our own page may load here.
            navigationDelegate = object : GeckoSession.NavigationDelegate {
                override fun onLoadRequest(session: GeckoSession, request: GeckoSession.NavigationDelegate.LoadRequest): GeckoResult<AllowOrDeny> =
                    GeckoResult.fromValue(if (srv.isOurs(request.uri)) AllowOrDeny.ALLOW else AllowOrDeny.DENY)

                override fun onNewSession(session: GeckoSession, uri: String): GeckoResult<GeckoSession>? = null
            }
            translationsSessionDelegate = object : SessionTranslation.Delegate {
                override fun onTranslationStateChange(session: GeckoSession, state: SessionTranslation.TranslationState?) {
                    if (state != null) main.post { onState(session, state, g) }
                }
            }
            open(ResultsView.runtime(context))
        }
    }

    private fun onState(s: GeckoSession, state: SessionTranslation.TranslationState, g: Int) {
        if (g != generation) return
        Log.d(TAG, "state: $state")
        state.error?.let { listener.onTranslateError("Translation failed: $it"); return }
        val detected = state.detectedLanguages
        if (!requested && detected != null) {
            requested = true
            detected.userLangTag?.let { target = it.substringBefore('-') }
            val doc = hint ?: detected.docLangTag?.substringBefore('-')
            when {
                doc == null -> listener.onTranslateError("Couldn't tell what language this is")
                doc == target -> listener.onTranslateError("This is already in ${name(target)}")
                hint == null && detected.isDocLangTagSupported == false -> listener.onTranslateError("${name(doc)} can't be translated on the phone yet")
                else -> translate(s, doc, g)
            }
            return
        }
        if (state.hasVisibleChange == true || state.isEngineReady == true) source?.let { listener.onTranslateStatus("${name(it)} → ${name(target)}", false) }
    }

    private fun translate(s: GeckoSession, from: String, g: Int) {
        if (g != generation) return
        source = from
        RuntimeTranslation.checkPairDownloadSize(from, target).accept({ size ->
            main.post {
                if (g != generation) return@post
                val mb = (size ?: 0L) / 1_000_000
                listener.onTranslateStatus(
                    if (mb > 0) "Downloading ${name(from)} ($mb MB)…" else "Translating ${name(from)}…", true,
                )
            }
        }, { })
        val options = SessionTranslation.TranslationOptions.Builder().downloadModel(true).build()
        val st = s.sessionTranslation ?: run { listener.onTranslateError("Translation isn't available"); return }
        st.translate(from, target, options).accept({
            main.post { if (g == generation) listener.onTranslateStatus("${name(from)} → ${name(target)}", false) }
        }, { e ->
            Log.e(TAG, "translate failed", e)
            main.post {
                if (g != generation) return@post
                val msg = when ((e as? TranslationsException)?.code) {
                    TranslationsException.ERROR_LANGUAGE_NOT_SUPPORTED -> "${name(from)} can't be translated on the phone yet"
                    TranslationsException.ERROR_MODEL_COULD_NOT_DOWNLOAD, TranslationsException.ERROR_MODEL_DOWNLOAD_REQUIRED ->
                        "Couldn't download the ${name(from)} language model. Check your connection."
                    TranslationsException.ERROR_ENGINE_NOT_SUPPORTED -> "Translation isn't supported on this phone"
                    else -> "Translation failed"
                }
                listener.onTranslateError(msg)
            }
        })
    }

    /** Languages the engine can translate from, as (code, name), for correcting the detection. */
    fun sourceLanguages(done: (List<Pair<String, String>>) -> Unit) {
        RuntimeTranslation.listSupportedLanguages().accept({ support ->
            val list = support?.fromLanguages.orEmpty().map { it.code to (it.localizedDisplayName ?: name(it.code)) }.sortedBy { it.second }
            main.post { done(list) }
        }, { main.post { done(emptyList()) } })
    }

    val sourceLanguage: String? get() = source

    companion object {
        private const val TAG = "TranslateView"
        fun name(tag: String): String = Locale.forLanguageTag(tag).getDisplayLanguage(Locale.getDefault()).ifEmpty { tag }
    }
}
