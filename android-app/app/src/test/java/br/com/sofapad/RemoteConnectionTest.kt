package br.com.sofapad

import java.security.MessageDigest
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.serialization.json.*
import okhttp3.*
import okhttp3.mockwebserver.*
import okhttp3.tls.HandshakeCertificates
import okhttp3.tls.HeldCertificate
import org.junit.Assert.*
import org.junit.Test

class RemoteConnectionTest {
    private val token = "a".repeat(64)
    private fun awaitState(states: LinkedBlockingQueue<LinkState>, expected: LinkState) {
        val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(8)
        while (System.nanoTime() < deadline) { if (states.poll(200, TimeUnit.MILLISECONDS) == expected) return }
        fail("Estado esperado: $expected")
    }

    @Test fun coalescingPreservesButtonBoundariesAndBoundsQueue() {
        val buffer = CommandBuffer()
        buffer.add(Command.Move(1f, 2f)); buffer.add(Command.Move(3f, 4f))
        buffer.add(Command.Button(MouseButton.LEFT, true)); buffer.add(Command.Move(1f, 0f))
        assertEquals(Command.Move(4f, 6f), buffer.poll())
        assertEquals(Command.Button(MouseButton.LEFT, true), buffer.poll())
        assertEquals(Command.Move(1f, 0f), buffer.poll())
        repeat(64) { assertTrue(buffer.add(Command.Key(Shortcut.ENTER))) }
        assertFalse(buffer.add(Command.Key(Shortcut.ENTER)))
    }

    @Test fun localAddressValidationAndSecretRedaction() {
        assertThrows(IllegalArgumentException::class.java) { ConnectionSettings("8.8.8.8", 443, token, token) }
        assertThrows(IllegalArgumentException::class.java) { ConnectionSettings("127.0.0.1", 0, token, token) }
        assertFalse(ConnectionSettings("127.0.0.1", 443, token, token).toString().contains(token))
    }

    @Test fun clientDisablesNagleSoSmallMovesAreNotBatched() {
        val client = pinnedClient(ConnectionSettings("127.0.0.1", 443, token, token))
        client.socketFactory.createSocket().use { assertTrue(it.tcpNoDelay) }
    }

    private fun tlsServer(): Pair<MockWebServer, String> {
        val cert = HeldCertificate.Builder().addSubjectAlternativeName("127.0.0.1").build()
        val tls = HandshakeCertificates.Builder().heldCertificate(cert).build()
        val server = MockWebServer()
        server.useHttps(tls.sslSocketFactory(), false)
        server.start()
        val fingerprint = MessageDigest.getInstance("SHA-256").digest(cert.certificate.encoded).joinToString("") { "%02x".format(it) }
        return server to fingerprint
    }

    @Test fun pinnedWssWaitsForAcknowledgementBeforeConfirmingText() {
        val (server, fingerprint) = tlsServer()
        val states = LinkedBlockingQueue<LinkState>()
        val acks = LinkedBlockingQueue<Command>()
        server.enqueue(MockResponse().withWebSocketUpgrade(object : WebSocketListener() {
            override fun onOpen(webSocket: WebSocket, response: Response) { webSocket.send("""{"v":1,"type":"hello","mode":"control","authorized":true}""") }
            override fun onMessage(webSocket: WebSocket, text: String) {
                val seq = Json.parseToJsonElement(text).jsonObject.getValue("seq").jsonPrimitive.long
                webSocket.send("""{"v":1,"type":"ack","seq":$seq,"mode":"control"}""")
            }
            override fun onClosing(webSocket: WebSocket, code: Int, reason: String) { webSocket.close(code, null) }
        }))
        val connection = RemoteConnection({ states.offer(it) }, { acks.offer(it) }, {})
        try {
            connection.connect(ConnectionSettings("127.0.0.1", server.port, fingerprint, token))
            awaitState(states, LinkState.READY)
            assertEquals("Bearer $token", server.takeRequest(5, TimeUnit.SECONDS)!!.getHeader("Authorization"))
            assertTrue(connection.submit(Command.Text("Olá, ação! 😀")))
            assertEquals(Command.Text("Olá, ação! 😀"), acks.poll(5, TimeUnit.SECONDS))
            connection.pause()
            awaitState(states, LinkState.PAUSED)
            assertFalse(connection.submit(Command.Key(Shortcut.ENTER)))
        } finally { connection.close(); server.close() }
    }

    @Test fun sendsImmediatelyButStaysUnderAgentRateLimit() {
        val (server, fingerprint) = tlsServer()
        val arrivals = java.util.concurrent.ConcurrentLinkedQueue<Long>()
        server.enqueue(MockResponse().withWebSocketUpgrade(object : WebSocketListener() {
            override fun onOpen(webSocket: WebSocket, response: Response) { webSocket.send("""{"v":1,"type":"hello","mode":"control","authorized":true}""") }
            override fun onMessage(webSocket: WebSocket, text: String) {
                val value = Json.parseToJsonElement(text).jsonObject
                if (value.getValue("type").jsonPrimitive.content == "shortcut") arrivals.add(System.nanoTime())
                webSocket.send("""{"v":1,"type":"ack","seq":${value.getValue("seq")},"mode":"control"}""")
            }
            override fun onClosing(webSocket: WebSocket, code: Int, reason: String) { webSocket.close(code, null) }
        }))
        val states = LinkedBlockingQueue<LinkState>()
        val acks = LinkedBlockingQueue<Command>()
        val connection = RemoteConnection({ states.offer(it) }, { acks.offer(it) }, {})
        try {
            connection.connect(ConnectionSettings("127.0.0.1", server.port, fingerprint, token))
            awaitState(states, LinkState.READY)
            val started = System.nanoTime()
            assertTrue(connection.submit(Command.Key(Shortcut.ESC)))
            assertNotNull(acks.poll(5, TimeUnit.SECONDS))
            assertTrue("um comando isolado não espera um ciclo fixo", (System.nanoTime() - started) / 1_000_000 < 500)
            repeat(5) {
                repeat(50) { assertTrue(connection.submit(Command.Key(Shortcut.ESC))) }
                repeat(50) { assertNotNull(acks.poll(5, TimeUnit.SECONDS)) }
            }
            val times = arrivals.toList().sorted()
            assertEquals(251, times.size)
            val second = TimeUnit.SECONDS.toNanos(1)
            val busiest = times.indices.maxOf { i -> times.count { it >= times[i] && it - times[i] < second } }
            assertTrue("pico de $busiest comandos/s excede o limite do PC", busiest <= 240)
        } finally { connection.close(); server.close() }
    }

    @Test fun rejectsWrongCertificateAndRejectedAuthorization() {
        val (server, fingerprint) = tlsServer()
        server.enqueue(MockResponse().setResponseCode(403))
        val states = LinkedBlockingQueue<LinkState>()
        val connection = RemoteConnection({ states.offer(it) }, {}, {})
        try {
            connection.connect(ConnectionSettings("127.0.0.1", server.port, "0".repeat(64), token))
            awaitState(states, LinkState.REJECTED)
            connection.connect(ConnectionSettings("127.0.0.1", server.port, fingerprint, token))
            awaitState(states, LinkState.REJECTED)
        } finally { connection.close(); server.close() }
    }

    @Test fun reconnectDoesNotReplayUnconfirmedText() {
        val (server, fingerprint) = tlsServer()
        val received = AtomicInteger()
        val uncertain = LinkedBlockingQueue<Boolean>()
        val states = LinkedBlockingQueue<LinkState>()
        repeat(2) {
            server.enqueue(MockResponse().withWebSocketUpgrade(object : WebSocketListener() {
                override fun onOpen(webSocket: WebSocket, response: Response) { webSocket.send("""{"v":1,"type":"hello","mode":"control","authorized":true}""") }
                override fun onMessage(webSocket: WebSocket, text: String) {
                    val value = Json.parseToJsonElement(text).jsonObject
                    if (value.getValue("type").jsonPrimitive.content == "text_insert") { received.incrementAndGet(); webSocket.close(1001, "teste") }
                    else webSocket.send("""{"v":1,"type":"ack","seq":${value.getValue("seq")},"mode":"control"}""")
                }
                override fun onClosing(webSocket: WebSocket, code: Int, reason: String) { webSocket.close(code, null) }
            }))
        }
        val connection = RemoteConnection({ states.offer(it) }, {}, { uncertain.offer(true) })
        try {
            connection.connect(ConnectionSettings("127.0.0.1", server.port, fingerprint, token))
            awaitState(states, LinkState.READY)
            assertTrue(connection.submit(Command.Text("uma vez")))
            assertEquals(true, uncertain.poll(5, TimeUnit.SECONDS))
            awaitState(states, LinkState.RECONNECTING)
            awaitState(states, LinkState.READY)
            assertEquals(1, received.get())
        } finally { connection.close(); server.close() }
    }

    @Test fun transientInputErrorReconnectsInsteadOfRejectingIdentityWhileProtocolErrorRejects() {
        val (server, fingerprint) = tlsServer()
        val states = LinkedBlockingQueue<LinkState>()
        val uncertain = LinkedBlockingQueue<Boolean>()
        server.enqueue(MockResponse().withWebSocketUpgrade(object : WebSocketListener() {
            override fun onOpen(webSocket: WebSocket, response: Response) { webSocket.send("""{"v":1,"type":"hello","mode":"control","authorized":true}""") }
            override fun onMessage(webSocket: WebSocket, text: String) {
                webSocket.send("""{"v":1,"type":"error","code":"INPUT_ERROR"}""")
                webSocket.close(1000, null)
            }
            override fun onClosing(webSocket: WebSocket, code: Int, reason: String) { webSocket.close(code, null) }
        }))
        server.enqueue(MockResponse().withWebSocketUpgrade(object : WebSocketListener() {
            override fun onOpen(webSocket: WebSocket, response: Response) { webSocket.send("""{"v":1,"type":"hello","mode":"control","authorized":true}""") }
            override fun onMessage(webSocket: WebSocket, text: String) {
                webSocket.send("""{"v":1,"type":"error","code":"UNSUPPORTED_VERSION"}""")
                webSocket.close(1000, null)
            }
            override fun onClosing(webSocket: WebSocket, code: Int, reason: String) { webSocket.close(code, null) }
        }))
        val problems = LinkedBlockingQueue<LinkProblem>()
        val connection = RemoteConnection({ states.offer(it) }, {}, { uncertain.offer(true) }, { problems.offer(it) })
        try {
            connection.connect(ConnectionSettings("127.0.0.1", server.port, fingerprint, token))
            awaitState(states, LinkState.READY)
            assertTrue(connection.submit(Command.Text("em janela elevada")))
            assertEquals(true, uncertain.poll(5, TimeUnit.SECONDS))
            assertEquals("o motivo da recusa chega à interface", LinkProblem.INPUT, problems.poll(5, TimeUnit.SECONDS))
            awaitState(states, LinkState.RECONNECTING)
            awaitState(states, LinkState.READY)
            assertFalse(states.contains(LinkState.REJECTED))

            assertTrue(connection.submit(Command.Key(Shortcut.ESC)))
            // Comando que o PC não entende (agente antigo): para, sem culpar a identidade.
            awaitState(states, LinkState.BLOCKED)
            assertEquals(LinkProblem.PROTOCOL, problems.poll(5, TimeUnit.SECONDS))
        } finally { connection.close(); server.close() }
    }

    @Test fun repeatedRefusalsStopReconnectingAndManualRetryStartsOver() {
        val (server, fingerprint) = tlsServer()
        val states = LinkedBlockingQueue<LinkState>()
        val problems = LinkedBlockingQueue<LinkProblem>()
        fun refusing() = MockResponse().withWebSocketUpgrade(object : WebSocketListener() {
            override fun onOpen(webSocket: WebSocket, response: Response) { webSocket.send("""{"v":1,"type":"hello","mode":"control","authorized":true}""") }
            override fun onMessage(webSocket: WebSocket, text: String) {
                webSocket.send("""{"v":1,"type":"error","code":"INPUT_ERROR"}""")
                webSocket.close(1000, null)
            }
            override fun onClosing(webSocket: WebSocket, code: Int, reason: String) { webSocket.close(code, null) }
        })
        repeat(4) { server.enqueue(refusing()) }
        val agents = LinkedBlockingQueue<String>()
        val connection = RemoteConnection({ states.offer(it) }, {}, {}, { problems.offer(it) }, { agents.offer(it) })
        try {
            connection.connect(ConnectionSettings("127.0.0.1", server.port, fingerprint, token))
            assertEquals("hello sem versão: agente antigo", "", agents.poll(5, TimeUnit.SECONDS))
            repeat(3) {
                awaitState(states, LinkState.READY)
                assertTrue(connection.submit(Command.Key(Shortcut.ENTER)))
                assertEquals(LinkProblem.INPUT, problems.poll(5, TimeUnit.SECONDS))
            }
            // Três recusas seguidas: para em vez de reconectar em silêncio.
            awaitState(states, LinkState.BLOCKED)
            assertFalse(connection.submit(Command.Move(1f, 1f)))
            connection.reconnect()
            awaitState(states, LinkState.READY)
            assertTrue(connection.submit(Command.Key(Shortcut.ENTER)))
            awaitState(states, LinkState.RECONNECTING)
        } finally { connection.close(); server.close() }
    }

    private val hello = """{"v":1,"type":"hello","mode":"control","authorized":true,"agent":"0.3.11"}"""
    private fun ack(text: String) = """{"v":1,"type":"ack","seq":${Json.parseToJsonElement(text).jsonObject.getValue("seq")},"mode":"control"}"""

    @Test fun connectionDroppedDuringTheHandshakeIsRetriedInsteadOfBlamingTheIdentity() {
        val accepted = AtomicInteger()
        java.net.ServerSocket(0).use { server ->
            Thread { runCatching { while (true) server.accept().use { accepted.incrementAndGet(); it.getInputStream().read(ByteArray(64)) } } }.apply { isDaemon = true; start() }
            val states = LinkedBlockingQueue<LinkState>()
            val problems = LinkedBlockingQueue<LinkProblem>()
            val connection = RemoteConnection({ states.offer(it) }, {}, {}, { problems.offer(it) })
            try {
                connection.connect(ConnectionSettings("127.0.0.1", server.localPort, token, token))
                assertEquals("a pessoa fica sabendo do motivo", LinkProblem.UNREACHABLE, problems.poll(8, TimeUnit.SECONDS))
                assertTrue("tentou de novo sozinho", accepted.get() >= 3)
                assertFalse(states.contains(LinkState.REJECTED))
            } finally { connection.close() }
        }
    }

    @Test fun unconfirmedKeysThatChangeTheTextAreReportedOnce() {
        for ((key, expected) in listOf(Shortcut.BACKSPACE to 1, Shortcut.ENTER to 1, Shortcut.CTRL_C to 0)) {
            val (server, fingerprint) = tlsServer()
            server.enqueue(MockResponse().withWebSocketUpgrade(object : WebSocketListener() {
                override fun onOpen(webSocket: WebSocket, response: Response) { webSocket.send(hello) }
                override fun onMessage(webSocket: WebSocket, text: String) { webSocket.cancel() }
            }))
            val states = LinkedBlockingQueue<LinkState>()
            val texts = AtomicInteger()
            val keys = AtomicInteger()
            val connection = RemoteConnection({ states.offer(it) }, {}, { texts.incrementAndGet() }, onUncertainKey = { keys.incrementAndGet() })
            try {
                connection.connect(ConnectionSettings("127.0.0.1", server.port, fingerprint, token))
                awaitState(states, LinkState.READY)
                assertTrue(connection.submit(Command.Key(key)))
                awaitState(states, LinkState.RECONNECTING)
                assertEquals(key.name, expected, keys.get())
                assertEquals(0, texts.get())
            } finally { connection.close(); server.close() }
        }
    }

    private fun waitUntil(what: String, condition: () -> Boolean) {
        val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(8)
        while (System.nanoTime() < deadline) { if (condition()) return; Thread.sleep(10) }
        fail(what)
    }

    @Test fun footerFollowsTheConnectionAndLostBackspaceRestartsTheLiveField() {
        val (server, fingerprint) = tlsServer()
        val release = java.util.concurrent.CountDownLatch(1)
        server.enqueue(MockResponse().withWebSocketUpgrade(object : WebSocketListener() {
            override fun onOpen(webSocket: WebSocket, response: Response) { release.await(5, TimeUnit.SECONDS); webSocket.send(hello) }
            override fun onMessage(webSocket: WebSocket, text: String) {
                if ("BACKSPACE" in text) webSocket.cancel() else webSocket.send(ack(text))
            }
        }))
        val simulator = Simulator()
        // Uma thread só, como a principal do Android.
        val main = java.util.concurrent.Executors.newSingleThreadExecutor()
        fun <T> onMain(block: () -> T): T = main.submit(java.util.concurrent.Callable { block() }).get(5, TimeUnit.SECONDS)
        try {
            onMain { simulator.connect(ConnectionSettings("127.0.0.1", server.port, fingerprint, token)) { main.execute(it) } }
            assertFalse(onMain { simulator.state.event }.contains("simulado"))
            onMain { simulator.releaseAll() }
            assertFalse("soltar botões sozinho não é aviso", onMain { simulator.state.event }.contains("Sem conexão"))
            onMain { simulator.dispatch(Command.Move(1f, 1f)) }
            assertTrue(onMain { simulator.state.event }.contains("Sem conexão"))
            release.countDown()
            waitUntil("não conectou") { onMain { simulator.state.link } == LinkState.READY }
            assertEquals("Deslize para mover o cursor do PC.", onMain { simulator.state.event })

            onMain { simulator.show(Screen.TYPING); simulator.setLiveTyping(true); simulator.liveEdit("abc") }
            Thread.sleep(300)
            onMain { assertTrue(simulator.liveEdit("ab")) }
            waitUntil("o espelho não recomeçou") { onMain { simulator.state.liveWarning.isNotEmpty() && simulator.state.liveText.isEmpty() } }
        } finally { onMain { simulator.simulation() }; main.shutdown(); server.close() }
    }
}
