package com.dpallesen.circle.text

import android.content.Context
import java.io.File
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import java.security.MessageDigest

/**
 * Extra OCR recognition models (PaddleOCR PP-OCR, Apache-2.0) the user can download for other
 * scripts. English is built in. Files come from a pinned revision of a public Hugging Face repo
 * and are checked against their SHA-256 before use.
 */
enum class ScriptPack(
    val id: String,
    val label: String,
    val languages: String,
    val bytes: Long,
    private val recSha: String,
    private val dictSha: String,
    /** Scripts the model's own output should mostly be in; empty for Latin (the main model). */
    val scripts: Set<Character.UnicodeScript>,
) {
    LATIN("latin", "Latin", "French, German, Spanish, Italian, Portuguese, Dutch, Māori, Vietnamese and 25 more", 7862832,
        "614ffc2d6d3902d360fad7f1b0dd455ee45e877069d14c4e51a99dc4ef144409", "3c0a8a79b612653c25f765271714f71281e4e955962c153e272b7b8c1d2b13ff",
        emptySet()),
    CHINESE("chinese", "Chinese & Japanese", "Simplified and Traditional Chinese, Japanese", 84468836,
        "26fa4f47060f58e25962b9af6beaee05c8182b90e026c4ecc6db165d9dfdc38a", "d1979e9f794c464c0d2e0b70a7fe14dd978e9dc644c0e71f14158cdf8342af1b",
        setOf(Character.UnicodeScript.HAN, Character.UnicodeScript.HIRAGANA, Character.UnicodeScript.KATAKANA)),
    KOREAN("korean", "Korean", "Korean (Hangul)", 13401252,
        "322f140154c820fcb83c3d24cfe42c9ec70dd1a1834163306a7338136e4f1eaa", "a88071c68c01707489baa79ebe0405b7beb5cca229f4fc94cc3ef992328802d7",
        setOf(Character.UnicodeScript.HANGUL)),
    CYRILLIC("eslav", "Cyrillic", "Russian, Ukrainian, Belarusian, Bulgarian", 7870092,
        "dc6bf0e855247decce214ba6dae5bc135fa0ad725a5918a7fcfb59fad6c9cdee", "3e95f1581557162870cacdba5af91a4c6be2890710d395b0c3c7578e7ee5e6eb",
        setOf(Character.UnicodeScript.CYRILLIC)),
    ARABIC("arabic", "Arabic", "Arabic, Persian, Urdu", 8978664,
        "7982d371612785238fd99080cff36354deaec84fdc6ff7da9c82af4243fa0c9a", "637c27c88512c22089bef927b34ada08f748dc132ac70facd68d8202384c2726",
        setOf(Character.UnicodeScript.ARABIC)),
    DEVANAGARI("hindi", "Devanagari", "Hindi, Marathi, Nepali, Sanskrit", 8980224,
        "43df175fa3c877fbf7bcc4e5bd1e203e24ec450cd3ea96c9e802c86e39a4d4cf", "b5f1be6d8bbff1a19fb96c5d4ca96a423380234bb7d2ce0e07b5838adb4d18ea",
        setOf(Character.UnicodeScript.DEVANAGARI)),
    THAI("thai", "Thai", "Thai", 7873480,
        "2b6e56b1872200349e227574c25aeb0e0f9af9b8356e9ff5f75ac543a535669a", "57f5406f94bb6688fb7077f7be65f08bbd71cecf48c01ea26c522cb5c4836b7a",
        setOf(Character.UnicodeScript.THAI)),
    GREEK("greek", "Greek", "Greek", 7791200,
        "13373f736dbb229e96945fc41c2573403d91503b0775c7b7294839e0c5f3a7a3", "31defc62c0c3ad3674a82da6192226a2ba98ef4ff014a7045cb88d59f9c3de31",
        setOf(Character.UnicodeScript.GREEK)),
    TAMIL("tamil", "Tamil", "Tamil", 8970084,
        "fba9a00af746c8f3ef4f091cf966880222cd7245a60f6a953670593630c0ca4f", "e93e694814afd9ff1e918b6f4bb4267fb4c65a9344ee5d7464f9135b90c0a270",
        setOf(Character.UnicodeScript.TAMIL)),
    TELUGU("telugu", "Telugu", "Telugu", 8976064,
        "669946d9ad4de93e8d1b13f7e72c59cc2cc2de91bb24e22aad7503a6cc5757ee", "ee9946a60d7701977474e89883694a4ca20eaa3868a23334bf7940dcd008f0f9",
        setOf(Character.UnicodeScript.TELUGU));

    /** Written right to left. */
    val rtl get() = this == ARABIC

    fun dir(context: Context) = File(context.filesDir, "ocr-packs/$id")
    fun recFile(context: Context) = File(dir(context), "rec.onnx")
    fun dictFile(context: Context) = File(dir(context), "dict.txt")
    fun isInstalled(context: Context) = recFile(context).isFile && dictFile(context).isFile

    /** Labels for CTC decoding: blank, the dictionary, then a space (same layout as the built-in model). */
    fun labels(context: Context): List<String> {
        val lines = dictFile(context).readText(Charsets.UTF_8).split("\n").let { if (it.lastOrNull() == "") it.dropLast(1) else it }
        return listOf("<blank>") + lines + " "
    }

    /**
     * Downloads and checks both files; [progress] gets bytes done and total. Throws on failure
     * or when [cancelled] turns true; nothing is left behind unless both files check out.
     */
    fun download(context: Context, progress: (Long, Long) -> Unit, cancelled: () -> Boolean) {
        val d = dir(context)
        d.mkdirs()
        try {
            fetch("dict.txt", dictSha, File(d, "dict.txt"), null, cancelled)
            fetch("rec.onnx", recSha, File(d, "rec.onnx"), progress, cancelled)
        } catch (e: Throwable) {
            delete(context)
            throw e
        }
    }

    fun delete(context: Context) {
        dir(context).deleteRecursively()
    }

    private fun fetch(name: String, sha: String, dest: File, progress: ((Long, Long) -> Unit)?, cancelled: () -> Boolean) {
        val part = File(dest.parentFile, "$name.part")
        val conn = URL("$BASE/$id/$name").openConnection() as HttpURLConnection
        conn.connectTimeout = 15_000
        conn.readTimeout = 30_000
        try {
            if (conn.responseCode != 200) throw IOException("HTTP ${conn.responseCode} for $name")
            val total = conn.contentLengthLong.takeIf { it > 0 } ?: bytes
            val digest = MessageDigest.getInstance("SHA-256")
            var done = 0L
            conn.inputStream.use { input ->
                part.outputStream().use { out ->
                    val buf = ByteArray(64 * 1024)
                    while (true) {
                        if (cancelled()) throw IOException("Cancelled")
                        val n = input.read(buf)
                        if (n < 0) break
                        out.write(buf, 0, n)
                        digest.update(buf, 0, n)
                        done += n
                        progress?.invoke(done, total)
                    }
                }
            }
            val got = digest.digest().joinToString("") { "%02x".format(it) }
            if (got != sha) throw IOException("$name failed its checksum")
            if (!part.renameTo(dest)) throw IOException("Could not save $name")
        } finally {
            conn.disconnect()
            part.delete()
        }
    }

    companion object {
        private const val BASE = "https://huggingface.co/monkt/paddleocr-onnx/resolve/7b02d0a30a07ba2b92ad1ff5a8941ae2c633de65/languages"

        fun installed(context: Context) = entries.filter { it.isInstalled(context) }
    }
}
