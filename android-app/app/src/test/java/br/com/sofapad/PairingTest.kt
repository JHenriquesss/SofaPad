package br.com.sofapad

import java.net.ServerSocket
import java.security.MessageDigest
import java.util.concurrent.TimeUnit
import kotlinx.serialization.json.*
import okhttp3.*
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.tls.HandshakeCertificates
import okhttp3.tls.HeldCertificate
import org.junit.Assert.*
import org.junit.Test

class PairingTest {
    private val fakeToken = "b".repeat(64)
    private fun server(hostname: String = "sofapad.local"): Pair<MockWebServer, ConnectionSettings> {
        val cert = HeldCertificate.Builder().addSubjectAlternativeName(hostname).build()
        val tls = HandshakeCertificates.Builder().heldCertificate(cert).build()
        val server = MockWebServer()
        server.useHttps(tls.sslSocketFactory(), false); server.start()
        val pin = MessageDigest.getInstance("SHA-256").digest(cert.certificate.encoded).joinToString("") { "%02x".format(it) }
        return server to ConnectionSettings("127.0.0.1", server.port, pin, "0".repeat(64), true)
    }
    @Test fun pairsUsingPinnedStableHostnameAndOneTimeCode() {
        val (server, config) = server()
        server.enqueue(MockResponse().withWebSocketUpgrade(object : WebSocketListener() {
            override fun onMessage(webSocket: WebSocket, text: String) {
                val request = Json.parseToJsonElement(text).jsonObject
                assertEquals("pair", request.getValue("type").jsonPrimitive.content)
                assertEquals("Meu celular", request.getValue("name").jsonPrimitive.content)
                webSocket.send("""{"v":1,"type":"paired","token":"$fakeToken"}""")
            }
        }))
        try {
            val stages = java.util.concurrent.CopyOnWriteArrayList<PairingStage>()
            PairingClient { stages.add(it) }.use { client ->
                val saved = client.pair(config, "1234abcd", "Meu celular")
                assertEquals(fakeToken, saved.token)
                assertTrue(saved.stableIdentity)
                assertEquals(config.fingerprint, saved.at("192.168.1.21", 49375).fingerprint)
                assertEquals("wss://sofapad.local:${server.port}/v1/control", saved.url)
            }
            assertEquals(listOf(PairingStage.CONNECTING, PairingStage.WAITING_PC), stages.toList())
            val request = server.takeRequest(3, TimeUnit.SECONDS)!!
            assertEquals("/v1/pair", request.path)
            assertEquals("Bearer 1234abcd", request.getHeader("Authorization"))
        } finally { server.close() }
    }
    @Test fun probeReadsThePresentedIdentityWithoutSendingAnything() {
        val (server, config) = server()
        try {
            assertEquals(config.fingerprint, IdentityProbe.fetch("127.0.0.1", server.port))
            assertEquals("o aperto de mão TLS basta: nenhum pedido chega ao PC", 0, server.requestCount)
            assertEquals(config.fingerprint.take(16).uppercase().chunked(4).joinToString(" "), IdentityProbe.checkCode(config.fingerprint))
            assertEquals("AB12 CD34 EF56 7890", IdentityProbe.checkCode("ab12cd34ef567890" + "0".repeat(48)))
        } finally { server.close() }
    }
    @Test fun probeRefusesPublicAddressesAndReportsClosedPorts() {
        assertThrows(IllegalArgumentException::class.java) { IdentityProbe.fetch("8.8.8.8", 443) }
        val port = java.net.ServerSocket(0).use { it.localPort }
        assertThrows(java.io.IOException::class.java) { IdentityProbe.fetch("127.0.0.1", port, 1_000) }
    }
    @Test fun rejectsWrongHostnameEvenWhenFingerprintMatches() {
        val (server, config) = server("another.local")
        server.enqueue(MockResponse().setResponseCode(403))
        try { PairingClient().use { client ->
            assertEquals(PairingFailure.IDENTITY, assertThrows(PairingException::class.java) { client.pair(config, "1234abcd", "Celular") }.failure)
        } }
        finally { server.close() }
    }
    @Test fun rejectedCodeAndInvalidReplyNeverProduceCredential() {
        val (server, config) = server()
        server.enqueue(MockResponse().setResponseCode(403))
        server.enqueue(MockResponse().withWebSocketUpgrade(object : WebSocketListener() {
            override fun onMessage(webSocket: WebSocket, text: String) { webSocket.send("""{"v":1,"type":"paired","token":"invalid"}""") }
        }))
        try {
            listOf(PairingFailure.CODE, PairingFailure.INVALID_REPLY).forEach { expected ->
                PairingClient().use { client -> assertEquals(expected, assertThrows(PairingException::class.java) { client.pair(config, "1234abcd", "Celular") }.failure) }
            }
        } finally { server.close() }
    }
    @Test fun connectionDroppedDuringTheHandshakeIsANetworkFailureNotAnotherIdentity() {
        ServerSocket(0).use { server ->
            Thread { runCatching { server.accept().use { it.getInputStream().read(ByteArray(64)) } } }.apply { isDaemon = true; start() }
            val config = ConnectionSettings("127.0.0.1", server.localPort, "a".repeat(64), "0".repeat(64), true)
            PairingClient().use { client ->
                assertEquals(PairingFailure.NETWORK, assertThrows(PairingException::class.java) { client.pair(config, "1234abcd", "Celular") }.failure)
            }
        }
    }
    @Test fun anotherCertificateIsStillAnIdentityFailure() {
        val (server, config) = server()
        try { PairingClient().use { client ->
            val other = ConnectionSettings(config.host, config.port, "0".repeat(64), "0".repeat(64), true)
            assertEquals(PairingFailure.IDENTITY, assertThrows(PairingException::class.java) { client.pair(other, "1234abcd", "Celular") }.failure)
        } } finally { server.close() }
    }
    @Test fun closedPortReportsNetworkFailureWithoutLeakingTheCode() {
        val port = ServerSocket(0).use { it.localPort }
        val config = ConnectionSettings("127.0.0.1", port, "a".repeat(64), "0".repeat(64), true)
        PairingClient().use { client ->
            val error = assertThrows(PairingException::class.java) { client.pair(config, "1234abcd", "Celular") }
            assertEquals(PairingFailure.NETWORK, error.failure)
            assertFalse(error.toString().contains("1234abcd"))
        }
    }
    @Test fun pcClosingWithoutTokenIsDifferentFromNetworkAndStorageFailure() {
        val (server, config) = server()
        server.enqueue(MockResponse().withWebSocketUpgrade(object : WebSocketListener() {
            override fun onMessage(webSocket: WebSocket, text: String) { webSocket.close(1000, null) }
        }))
        try { PairingClient().use { client ->
            assertEquals(PairingFailure.PC_CLOSED, assertThrows(PairingException::class.java) { client.pair(config, "1234abcd", "Celular") }.failure)
        } } finally { server.close() }
    }
    @Test fun stalledTlsHasItsOwnShortDeadlineAndCancelsTheSocket() {
        ServerSocket(0).use { server ->
            val accepted = java.util.concurrent.CountDownLatch(1)
            val worker = Thread {
                server.accept().use { socket ->
                    socket.soTimeout = 3_000
                    accepted.countDown()
                    socket.getInputStream().readBytes()
                }
            }.apply { isDaemon = true; start() }
            val config = ConnectionSettings("127.0.0.1", server.localPort, "a".repeat(64), "0".repeat(64), true)
            val began = System.nanoTime()
            PairingClient(connectionTimeoutMillis = 500).use { client ->
                val error = assertThrows(PairingException::class.java) { client.pair(config, "1234abcd", "Celular") }
                assertEquals(PairingFailure.CONNECTION_TIMEOUT, error.failure)
                assertFalse(error.toString().contains("1234abcd"))
            }
            assertTrue(accepted.await(1, TimeUnit.SECONDS))
            worker.join(2_000)
            assertFalse(worker.isAlive)
            assertTrue(TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - began) < 3_000)
        }
    }
    @Test fun confirmationGetsItsOwnDeadlineAfterTheConnectionOpens() {
        val (server, config) = server()
        server.enqueue(MockResponse().withWebSocketUpgrade(object : WebSocketListener() {
            override fun onMessage(webSocket: WebSocket, text: String) {
                Thread.sleep(800)
                webSocket.send("""{"v":1,"type":"paired","token":"$fakeToken"}""")
            }
        }))
        try { PairingClient(connectionTimeoutMillis = 500, confirmationTimeoutMillis = 2_000).use { client ->
            assertEquals(fakeToken, client.pair(config, "1234abcd", "Celular").token)
        } } finally { server.close() }
    }
    @Test fun missingPcConfirmationReportsConfirmationTimeout() {
        val (server, config) = server()
        server.enqueue(MockResponse().withWebSocketUpgrade(object : WebSocketListener() {}))
        try { PairingClient(confirmationTimeoutMillis = 100).use { client ->
            assertEquals(PairingFailure.CONFIRMATION_TIMEOUT, assertThrows(PairingException::class.java) { client.pair(config, "1234abcd", "Celular") }.failure)
        } } finally { server.close() }
    }
}
