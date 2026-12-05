package com.dpallesen.circle.search

import java.io.ByteArrayOutputStream
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URI
import java.net.URL
import java.net.URLEncoder
import java.nio.charset.StandardCharsets
import java.security.SecureRandom
import java.util.Base64

/**
 * Reverse image search. None of these engines has a public upload API, so this posts the
 * image the way their own pages do and works out the results URL, which then loads in the
 * results sheet. The upload is made from the app, not from a web page: Bing refuses uploads
 * that carry an Origin header, which a browser form always sends.
 */
enum class ImageEngine(val label: String, val hosts: List<String>) {
    BING("Bing", listOf("bing.com")) {
        // 302 to a search for what Bing recognised, e.g. /search?q=Eiffel%20Tower&bcid=…
        override fun upload(jpeg: ByteArray): String {
            val b64 = Base64.getEncoder().encodeToString(jpeg)
            val c = post("https://www.bing.com/images/kblob", listOf(Part.Text("imageBin", b64), Part.Text("cbir", "sbi")))
            val location = c.getHeaderField("Location")
            val code = c.responseCode
            c.disconnect()
            if (code !in 300..399 || location.isNullOrBlank()) throw IOException("Bing: HTTP $code, no redirect")
            return URI("https://www.bing.com/images/kblob").resolve(location).toString()
        }
    },
    YANDEX("Yandex", listOf("yandex.com")) {
        override fun upload(jpeg: ByteArray): String {
            val request = """{"blocks":[{"block":"b-page_type_search-by-image__link"}]}"""
            val body = readOk(post("https://yandex.com/images/search?rpt=imageview&format=json&request=" + enc(request), listOf(Part.File("upfile", jpeg))))
            return yandexResultUrl(body) ?: throw IOException("Yandex: no image id in reply")
        }
    },
    TINEYE("TinEye", listOf("tineye.com")) {
        override fun upload(jpeg: ByteArray): String {
            val body = readOk(post("https://tineye.com/api/v1/result_json/?sort=score&order=desc", listOf(Part.File("image", jpeg))))
            return tinEyeResultUrl(body) ?: throw IOException("TinEye: no search id in reply")
        }
    };

    /** Uploads [jpeg] and returns the results page URL. Blocking: call off the main thread. */
    abstract fun upload(jpeg: ByteArray): String

    companion object {
        fun fromName(name: String?): ImageEngine = entries.firstOrNull { it.name == name } ?: BING

        /** Every image engine's hosts, so their result pages can load inside Circle. */
        val allHosts: List<String> get() = entries.flatMap { it.hosts }

        // A phone Firefox, like the results view, so the engines send their mobile pages.
        private const val USER_AGENT = "Mozilla/5.0 (Android 16; Mobile; rv:146.0) Gecko/146.0 Firefox/146.0"

        internal fun yandexResultUrl(json: String): String? {
            val id = jsonString(json, "cbirId") ?: return null
            val image = jsonString(json, "originalImageUrl")
            return "https://yandex.com/images/search?rpt=imageview&cbir_id=" + enc(id) + (image?.let { "&url=" + enc(it) } ?: "")
        }

        internal fun tinEyeResultUrl(json: String): String? =
            jsonString(json, "query_hash")?.takeIf { h -> h.all { it.isLetterOrDigit() } }?.let { "https://tineye.com/search/$it" }

        /** A string field from a JSON reply (only plain strings; `\/` unescaped). */
        internal fun jsonString(json: String, key: String): String? =
            Regex("\"" + Regex.escape(key) + "\"\\s*:\\s*\"((?:[^\"\\\\]|\\\\.)*)\"").find(json)?.groupValues?.get(1)?.replace("\\/", "/")

        private fun enc(s: String) = URLEncoder.encode(s, StandardCharsets.UTF_8)

        private sealed class Part(val name: String) {
            class Text(name: String, val value: String) : Part(name)
            class File(name: String, val jpeg: ByteArray) : Part(name)
        }

        private fun post(url: String, parts: List<Part>): HttpURLConnection {
            val boundary = "----circle" + ByteArray(12).also { SecureRandom().nextBytes(it) }.joinToString("") { "%02x".format(it) }
            val body = ByteArrayOutputStream()
            for (p in parts) {
                body.write("--$boundary\r\n".toByteArray())
                when (p) {
                    is Part.Text -> body.write("Content-Disposition: form-data; name=\"${p.name}\"\r\n\r\n${p.value}\r\n".toByteArray())
                    is Part.File -> {
                        body.write("Content-Disposition: form-data; name=\"${p.name}\"; filename=\"image.jpg\"\r\nContent-Type: image/jpeg\r\n\r\n".toByteArray())
                        body.write(p.jpeg)
                        body.write("\r\n".toByteArray())
                    }
                }
            }
            body.write("--$boundary--\r\n".toByteArray())
            val bytes = body.toByteArray()
            val c = URL(url).openConnection() as HttpURLConnection
            c.instanceFollowRedirects = false
            c.connectTimeout = 10_000
            c.readTimeout = 20_000
            c.requestMethod = "POST"
            c.doOutput = true
            c.setFixedLengthStreamingMode(bytes.size)
            c.setRequestProperty("User-Agent", USER_AGENT)
            c.setRequestProperty("Content-Type", "multipart/form-data; boundary=$boundary")
            c.outputStream.use { it.write(bytes) }
            return c
        }

        private fun readOk(c: HttpURLConnection): String = try {
            val code = c.responseCode
            if (code != 200) throw IOException("HTTP $code from ${c.url.host}")
            c.inputStream.use { String(it.readBytes(), StandardCharsets.UTF_8) }
        } finally {
            c.disconnect()
        }
    }
}
