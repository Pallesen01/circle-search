package com.dpallesen.circle.translate

import com.dpallesen.circle.text.Action
import com.dpallesen.circle.text.Actions
import com.dpallesen.circle.text.Block
import java.lang.Character.UnicodeScript
import java.util.Locale

/**
 * The page Firefox's translation engine works on: the screenshot, with each paragraph laid
 * over its original position in the original's colours. The engine swaps the text for the
 * translation in place; the page's script shrinks text to fit and reports the result back.
 * Positions are in screen pixels and converted with the page's devicePixelRatio.
 */
object TranslatePage {

    data class Styled(val block: Block, val background: Int, val foreground: Int)

    fun html(blocks: List<Styled>, screenWidthPx: Int, token: String, target: String = Locale.getDefault().language): String {
        // A screen mixing scripts (an English article quoting a Japanese tweet) is translated
        // from the other script's language, and the paragraphs without it are left alone.
        val foreign = foreignLanguage(blocks.map { it.block.text }, target)
        val lang = if (foreign != null) " lang=\"${foreign.first}\"" else ""
        val sb = StringBuilder()
        sb.append("""<!doctype html><html$lang><head><meta charset="utf-8">
<meta name="viewport" content="width=device-width,initial-scale=1,maximum-scale=1,user-scalable=no">
<title>Circle translation</title>
<style>
html,body{margin:0;padding:0;overflow:hidden;background:#000;height:100%}
#shot{position:absolute;left:0;top:0;display:block}
.b{position:absolute;box-sizing:border-box;overflow:hidden;display:flex;align-items:center;
  line-height:1.18;font-family:sans-serif;border-radius:3px;padding:0 2px;word-break:break-word;hyphens:auto}
</style></head><body>
<img id="shot" src="shot.jpg" alt="" translate="no" data-w="$screenWidthPx">
""")
        for ((i, s) in blocks.withIndex()) {
            val b = s.block.box
            val skip = isLink(s.block.text) || (foreign != null && scriptChars(s.block.text, foreign.second) == 0)
            val keep = if (skip) " translate=\"no\"" else ""
            sb.append("<div class=\"b\"$keep data-i=\"$i\" data-l=\"${b.left}\" data-t=\"${b.top}\" data-w=\"${b.width}\" data-h=\"${b.height}\" ")
            sb.append("data-fs=\"${(s.block.lineHeight * 0.8f).toInt()}\" style=\"background:${css(s.background)};color:${css(s.foreground)}\">")
            sb.append(escape(s.block.text))
            sb.append("</div>\n")
        }
        sb.append("<script>\n").append(SCRIPT.replace("TOKEN", token)).append("\n</script></body></html>")
        return sb.toString()
    }

    /** Web addresses and other link-only text stay as they are. */
    fun isLink(text: String): Boolean =
        wordCount(text) <= 6 && Actions.find(text).any { it is Action.Link }

    /** Words split by spaces, with each character of scripts written without spaces counted as one. */
    fun wordCount(text: String): Int =
        text.split(' ').count { it.isNotBlank() } + text.count { unspaced(it) }

    private fun unspaced(c: Char) = c.isLetter() && when (UnicodeScript.of(c.code)) {
        UnicodeScript.HAN, UnicodeScript.HIRAGANA, UnicodeScript.KATAKANA, UnicodeScript.THAI,
        UnicodeScript.LAO, UnicodeScript.KHMER, UnicodeScript.MYANMAR -> true
        else -> false
    }

    /** Scripts that point to one language, best guess first; CJK is handled separately. */
    private val SCRIPT_LANG = mapOf(
        UnicodeScript.HANGUL to "ko", UnicodeScript.CYRILLIC to "ru", UnicodeScript.ARABIC to "ar",
        UnicodeScript.GREEK to "el", UnicodeScript.HEBREW to "he", UnicodeScript.THAI to "th",
        UnicodeScript.DEVANAGARI to "hi", UnicodeScript.BENGALI to "bn", UnicodeScript.TAMIL to "ta",
        UnicodeScript.GEORGIAN to "ka", UnicodeScript.ARMENIAN to "hy",
    )
    private val CJK = setOf(UnicodeScript.HAN, UnicodeScript.HIRAGANA, UnicodeScript.KATAKANA)

    /** Script group a letter belongs to: one of SCRIPT_LANG's keys, HAN for all CJK, or null. */
    private fun group(c: Char): UnicodeScript? {
        if (!c.isLetter()) return null
        val s = UnicodeScript.of(c.code)
        return if (s in CJK) UnicodeScript.HAN else s.takeIf { it in SCRIPT_LANG }
    }

    private fun scriptChars(text: String, script: UnicodeScript) = text.count { group(it) == script }

    /**
     * When the target language is written in Latin letters and the screen has a fair amount of
     * text in another script, that script's likely language and the script; otherwise null.
     */
    fun foreignLanguage(texts: List<String>, target: String): Pair<String, UnicodeScript>? {
        if (target in SCRIPT_LANG.values || target in setOf("ja", "zh")) return null
        val counts = HashMap<UnicodeScript, Int>()
        for (t in texts) for (c in t) group(c)?.let { counts[it] = (counts[it] ?: 0) + 1 }
        val (script, n) = counts.maxByOrNull { it.value } ?: return null
        if (n < 4) return null // a stray symbol or OCR noise
        val lang = if (script == UnicodeScript.HAN) {
            val kana = texts.sumOf { t -> t.count { it.isLetter() && UnicodeScript.of(it.code).let { s -> s == UnicodeScript.HIRAGANA || s == UnicodeScript.KATAKANA } } }
            if (kana > 0) "ja" else "zh"
        } else SCRIPT_LANG.getValue(script)
        return lang to script
    }

    fun css(color: Int) = "#%06x".format(color and 0xFFFFFF)

    fun escape(s: String) = buildString {
        for (c in s) when (c) {
            '<' -> append("&lt;"); '>' -> append("&gt;"); '&' -> append("&amp;"); '"' -> append("&quot;")
            else -> append(c)
        }
    }

    private val SCRIPT = """
(function(){
  var dpr = window.devicePixelRatio || 1;
  var shot = document.getElementById('shot');
  shot.style.width = (shot.dataset.w / dpr) + 'px';
  var blocks = Array.prototype.slice.call(document.querySelectorAll('.b'));
  function fits(el){ return el.scrollHeight <= el.clientHeight + 1 && el.scrollWidth <= el.clientWidth + 1; }
  function fit(el){
    var hi = Math.max(6, el.dataset.fs / dpr), lo = 5;
    el.style.fontSize = hi + 'px';
    if (fits(el)) return;
    for (var k = 0; k < 9 && hi - lo > 0.4; k++){
      var m = (lo + hi) / 2; el.style.fontSize = m + 'px';
      if (fits(el)) lo = m; else hi = m;
    }
    el.style.fontSize = lo + 'px';
  }
  blocks.forEach(function(el){
    el.style.left = (el.dataset.l / dpr) + 'px'; el.style.top = (el.dataset.t / dpr) + 'px';
    el.style.width = (el.dataset.w / dpr) + 'px'; el.style.height = (el.dataset.h / dpr) + 'px';
    fit(el);
  });
  var fitTimer = 0, sendTimer = 0;
  function send(){
    var texts = blocks.map(function(el){ return el.innerText; });
    fetch('/TOKEN/result', {method: 'POST', body: JSON.stringify(texts)}).catch(function(){});
  }
  new MutationObserver(function(){
    clearTimeout(fitTimer); fitTimer = setTimeout(function(){ blocks.forEach(fit); }, 40);
    clearTimeout(sendTimer); sendTimer = setTimeout(send, 500);
  }).observe(document.body, {subtree: true, childList: true, characterData: true});
})();
"""
}
