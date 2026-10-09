package com.playchess2earn.chess.notification

import com.sun.net.httpserver.HttpServer
import java.net.InetSocketAddress
import java.util.concurrent.atomic.AtomicInteger

/**
 * A gorush that counts what it is sent: the real [com.playchess2earn.chess.notification.push.PushService]
 * posts to it over HTTP, so a push counted here is one a device would have
 * shown, wherever in the code it was made.
 */
class FakeGorush : AutoCloseable {
    private val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
    private val received = AtomicInteger()

    init {
        server.createContext("/api/push") { exchange ->
            exchange.requestBody.use { it.readAllBytes() }
            received.incrementAndGet()
            exchange.sendResponseHeaders(200, -1)
            exchange.close()
        }
        server.start()
    }

    val url: String get() = "http://127.0.0.1:${server.address.port}"

    /** Pushes received so far. */
    val pushes: Int get() = received.get()

    override fun close() = server.stop(0)
}
