package com.tosh.iptvplayer.remote

import java.io.BufferedInputStream
import java.io.ByteArrayOutputStream
import java.io.InputStream
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.Socket
import java.security.MessageDigest
import java.security.SecureRandom
import java.util.concurrent.Executors
import kotlin.concurrent.thread

/**
 * Tiny HTTP server behind "Configurar pelo telemóvel": serves one page to the phone's browser and
 * hands its requests to [handler]. Only the handful of things that page needs, so that the app
 * doesn't carry a whole web server library.
 *
 * It accepts credentials from the network, so: it only runs while that screen is open; every
 * request except the (empty) page itself needs the code shown on the TV, sent in a custom header,
 * which other web sites can't do; and a handful of wrong codes replaces the code with a new one.
 */
class RemoteConfigServer(
    private val page: ByteArray,
    private val onCodeChanged: (String) -> Unit,
    /** (path, body) -> JSON reply. Called on a worker thread; may block. */
    private val handler: (String, ByteArray) -> String
) {
    @Volatile var code: String = newCode()
        private set
    val port: Int get() = socket?.localPort ?: 0

    private var socket: ServerSocket? = null
    private val workers = Executors.newFixedThreadPool(4)
    private var wrongCodes = 0

    fun start() {
        val server = ServerSocket()
        server.reuseAddress = true
        // A fixed port keeps the address short and predictable; any free one if it's taken.
        try {
            server.bind(InetSocketAddress(PREFERRED_PORT))
        } catch (e: java.io.IOException) {
            server.bind(InetSocketAddress(0))
        }
        socket = server
        thread(name = "remote-config", isDaemon = true) {
            while (!server.isClosed) {
                val client = try {
                    server.accept()
                } catch (e: java.io.IOException) {
                    break
                }
                try {
                    workers.execute { client.use { runCatching { serve(it) } } }
                } catch (e: java.util.concurrent.RejectedExecutionException) {
                    client.close()
                }
            }
        }
    }

    /** A request already being handled (e.g. a playlist still downloading) is left to finish. */
    fun stop() {
        runCatching { socket?.close() }
        workers.shutdown()
    }

    private fun serve(client: Socket) {
        client.soTimeout = READ_TIMEOUT_MS
        val input = BufferedInputStream(client.getInputStream())
        val requestLine = readLine(input)?.split(" ") ?: return
        if (requestLine.size < 2) return
        val method = requestLine[0]
        val path = requestLine[1].substringBefore('?')
        val headers = HashMap<String, String>()
        while (true) {
            val line = readLine(input) ?: return
            if (line.isEmpty()) break
            if (headers.size >= MAX_HEADERS) return
            headers[line.substringBefore(':').trim().lowercase()] = line.substringAfter(':', "").trim()
        }

        if (method == "GET" && path == "/") return reply(client, 200, "text/html; charset=utf-8", page)
        if (method != "POST" || !path.startsWith("/api/")) return reply(client, 404, TEXT, ByteArray(0))
        if (!isCodeRight(headers["x-code"].orEmpty())) {
            return json(client, 403, "{\"ok\":false,\"message\":\"Código errado. Confirma o que está no ecrã da TV.\"}")
        }
        val length = headers["content-length"]?.toIntOrNull() ?: 0
        if (length < 0 || length > MAX_BODY_BYTES) {
            return json(client, 413, "{\"ok\":false,\"message\":\"Ficheiro demasiado grande (máximo 20 MB).\"}")
        }
        val body = ByteArray(length)
        var read = 0
        while (read < length) {
            val n = input.read(body, read, length - read)
            if (n < 0) return
            read += n
        }
        json(client, 200, handler(path, body))
    }

    @Synchronized
    private fun isCodeRight(sent: String): Boolean {
        if (MessageDigest.isEqual(sent.toByteArray(), code.toByteArray())) {
            wrongCodes = 0
            return true
        }
        if (sent.isNotEmpty() && ++wrongCodes >= MAX_WRONG_CODES) {
            wrongCodes = 0
            code = newCode()
            onCodeChanged(code)
        }
        return false
    }

    private fun json(client: Socket, status: Int, text: String) =
        reply(client, status, "application/json; charset=utf-8", text.toByteArray())

    private fun reply(client: Socket, status: Int, type: String, body: ByteArray) {
        val head = "HTTP/1.1 $status ${if (status == 200) "OK" else "Error"}\r\n" +
            "Content-Type: $type\r\nContent-Length: ${body.size}\r\nConnection: close\r\n" +
            "Cache-Control: no-store\r\nX-Content-Type-Options: nosniff\r\nX-Frame-Options: DENY\r\n" +
            "Referrer-Policy: no-referrer\r\n\r\n"
        client.getOutputStream().apply {
            write(head.toByteArray())
            write(body)
            flush()
        }
    }

    private fun readLine(input: InputStream): String? {
        val line = ByteArrayOutputStream()
        while (true) {
            val b = input.read()
            if (b < 0) return null
            if (b == '\n'.code) return line.toString("UTF-8").trimEnd('\r')
            if (line.size() >= MAX_LINE_BYTES) return null
            line.write(b)
        }
    }

    private companion object {
        const val PREFERRED_PORT = 8765
        const val READ_TIMEOUT_MS = 15_000
        const val MAX_BODY_BYTES = 20 * 1024 * 1024
        const val MAX_LINE_BYTES = 8 * 1024
        const val MAX_HEADERS = 60
        const val MAX_WRONG_CODES = 5
        const val TEXT = "text/plain"

        fun newCode(): String = "%06d".format(SecureRandom().nextInt(1_000_000))
    }
}
