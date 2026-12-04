package com.dpallesen.circle.translate

import android.util.Log
import java.io.BufferedInputStream
import java.io.ByteArrayOutputStream
import java.io.OutputStream
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.security.SecureRandom

/**
 * Serves one translation page to the in-app browser on 127.0.0.1, under a random path so
 * other apps can't fetch it. Nothing is written to disk. [onResult] receives the page's
 * translated text (a JSON array) on the server thread.
 */
class PageServer(private val onResult: (String) -> Unit) {
    val token: String = ByteArray(16).also { SecureRandom().nextBytes(it) }.joinToString("") { "%02x".format(it) }
    private val socket = ServerSocket(0, 8, InetAddress.getByName("127.0.0.1"))
    @Volatile private var page: ByteArray = ByteArray(0)
    @Volatile private var image: ByteArray = ByteArray(0)
    @Volatile private var open = true

    val url: String get() = "http://127.0.0.1:${socket.localPort}/$token/page.html"

    fun isOurs(uri: String) = uri.startsWith("http://127.0.0.1:${socket.localPort}/$token/")

    init {
        Thread({ while (open) runCatching { socket.accept() }.getOrNull()?.let { handle(it) } }, "circle-page-server").apply { isDaemon = true }.start()
    }

    fun set(html: String, jpeg: ByteArray) {
        page = html.toByteArray(Charsets.UTF_8)
        image = jpeg
    }

    fun close() {
        open = false
        page = ByteArray(0)
        image = ByteArray(0)
        runCatching { socket.close() }
    }

    private fun handle(s: Socket) {
        try {
            s.soTimeout = 5000
            val input = BufferedInputStream(s.getInputStream())
            val head = readHead(input) ?: return
            val requestLine = head.lineSequence().first().split(" ")
            if (requestLine.size < 2) return
            val (method, path) = requestLine[0] to requestLine[1]
            val out = s.getOutputStream()
            when {
                method == "GET" && path == "/$token/page.html" -> reply(out, 200, "text/html; charset=utf-8", page)
                method == "GET" && path == "/$token/shot.jpg" -> reply(out, 200, "image/jpeg", image)
                method == "POST" && path == "/$token/result" -> {
                    val len = Regex("(?im)^content-length:\\s*(\\d+)").find(head)?.groupValues?.get(1)?.toIntOrNull() ?: 0
                    val body = ByteArray(len.coerceAtMost(4_000_000))
                    var n = 0
                    while (n < body.size) { val r = input.read(body, n, body.size - n); if (r < 0) break; n += r }
                    reply(out, 204, "text/plain", ByteArray(0))
                    onResult(String(body, 0, n, Charsets.UTF_8))
                }
                else -> reply(out, 404, "text/plain", ByteArray(0))
            }
        } catch (e: Exception) {
            if (open) Log.w("PageServer", "request failed", e)
        } finally {
            runCatching { s.close() }
        }
    }

    private fun readHead(input: BufferedInputStream): String? {
        val buf = ByteArrayOutputStream()
        var last4 = 0
        while (buf.size() < 16_384) {
            val c = input.read()
            if (c < 0) return null
            buf.write(c)
            last4 = (last4 shl 8) or c
            if (last4 == 0x0D0A0D0A) return buf.toString(Charsets.ISO_8859_1.name())
        }
        return null
    }

    private fun reply(out: OutputStream, code: Int, type: String, body: ByteArray) {
        val reason = when (code) { 200 -> "OK"; 204 -> "No Content"; else -> "Not Found" }
        out.write("HTTP/1.1 $code $reason\r\nContent-Type: $type\r\nContent-Length: ${body.size}\r\nCache-Control: no-store\r\nConnection: close\r\n\r\n".toByteArray())
        out.write(body)
        out.flush()
    }
}
