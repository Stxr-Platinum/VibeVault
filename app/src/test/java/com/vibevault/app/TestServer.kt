package com.vibevault.app

import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.net.URLDecoder
import java.util.Collections
import kotlin.concurrent.thread

/** A real HTTP server on this machine that writes down what it was asked. */
class TestServer(private val answer: (Request) -> Answer) {
    class Request(val method: String, val path: String, val query: Map<String, String>, val body: String)
    class Answer(val body: ByteArray, val status: Int = 200, val type: String = "application/json") {
        constructor(json: String, status: Int = 200) : this(json.toByteArray(), status)
    }

    val requests: MutableList<Request> = Collections.synchronizedList(mutableListOf())
    private val socket = ServerSocket(0, 50, InetAddress.getByName("127.0.0.1"))
    val url = "http://127.0.0.1:${socket.localPort}"

    init {
        thread(isDaemon = true) {
            while (!socket.isClosed) {
                val connection = runCatching { socket.accept() }.getOrNull() ?: break
                thread(isDaemon = true) { runCatching { connection.use(::serve) } }
            }
        }
    }

    private fun serve(connection: Socket) {
        val input = connection.getInputStream().buffered()
        fun line(): String {
            val text = StringBuilder()
            while (true) {
                val byte = input.read()
                if (byte < 0 || byte == '\n'.code) return text.toString().trimEnd('\r')
                text.append(byte.toChar())
            }
        }
        val (method, target) = line().split(' ')
        var length = 0
        while (true) {
            val header = line()
            if (header.isEmpty()) break
            if (header.startsWith("Content-Length:", ignoreCase = true)) length = header.substringAfter(':').trim().toInt()
        }
        val body = ByteArray(length)
        var read = 0
        while (read < length) read += input.read(body, read, length - read)
        val query = target.substringAfter('?', "").split('&').filter { '=' in it }
            .associate { decode(it.substringBefore('=')) to decode(it.substringAfter('=')) }
        val request = Request(method, target.substringBefore('?'), query, body.decodeToString())
        requests += request
        val reply = answer(request)
        connection.getOutputStream().apply {
            write("HTTP/1.1 ${reply.status} X\r\nContent-Type: ${reply.type}\r\nContent-Length: ${reply.body.size}\r\nConnection: close\r\n\r\n".toByteArray())
            write(reply.body)
            flush()
        }
    }

    private fun decode(text: String) = URLDecoder.decode(text, "UTF-8")

    fun stop() = socket.close()
}
