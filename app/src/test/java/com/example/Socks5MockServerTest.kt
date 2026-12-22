package com.example

import com.example.core.VpnErrorCode
import com.example.vpn.Socks5Client
import com.example.vpn.Socks5Result
import java.io.DataInputStream
import java.io.DataOutputStream
import java.net.ServerSocket
import java.util.concurrent.Executors
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Isolated loopback mock SOCKS5 server verifying RFC 1928 / RFC 1929 handshake,
 * username/password authentication, CONNECT, and UDP ASSOCIATE compatibility.
 */
class Socks5MockServerTest {

    private fun startMockSocks5Server(
        requireAuth: Boolean = false,
        expectedUser: String = "master_dns_vpn",
        expectedPass: String = "secret",
        allowUdpAssociate: Boolean = true,
    ): Pair<ServerSocket, () -> Unit> {
        val server = ServerSocket(0)
        val executor = Executors.newSingleThreadExecutor()
        executor.submit {
            while (!server.isClosed) {
                runCatching {
                    val client = server.accept()
                    client.use { sock ->
                        val inp = DataInputStream(sock.getInputStream())
                        val out = DataOutputStream(sock.getOutputStream())
                        val ver = inp.readUnsignedByte()
                        val nMethods = inp.readUnsignedByte()
                        val methods = ByteArray(nMethods)
                        inp.readFully(methods)
                        if (ver != 5) return@use

                        if (requireAuth) {
                            if (methods.any { it.toInt() == 2 }) {
                                out.write(byteArrayOf(0x05, 0x02))
                                out.flush()
                                inp.readUnsignedByte() // auth ver
                                val uLen = inp.readUnsignedByte()
                                val u = ByteArray(uLen).also { inp.readFully(it) }.toString(Charsets.UTF_8)
                                val pLen = inp.readUnsignedByte()
                                val p = ByteArray(pLen).also { inp.readFully(it) }.toString(Charsets.UTF_8)
                                val ok = (u == expectedUser && p == expectedPass)
                                out.write(byteArrayOf(0x01, if (ok) 0x00 else 0x01))
                                out.flush()
                                if (!ok) return@use
                            } else {
                                out.write(byteArrayOf(0x05, 0xFF.toByte()))
                                out.flush()
                                return@use
                            }
                        } else {
                            out.write(byteArrayOf(0x05, 0x00))
                            out.flush()
                        }

                        // Optional command frame
                        if (inp.available() >= 0) {
                            val cmdVer = runCatching { inp.readUnsignedByte() }.getOrElse { return@use }
                            val cmd = inp.readUnsignedByte()
                            inp.readUnsignedByte() // RSV
                            val atyp = inp.readUnsignedByte()
                            when (atyp) {
                                1 -> inp.readFully(ByteArray(4))
                                3 -> {
                                    val len = inp.readUnsignedByte()
                                    inp.readFully(ByteArray(len))
                                }
                                4 -> inp.readFully(ByteArray(16))
                            }
                            inp.readUnsignedShort() // DST.PORT

                            when {
                                cmdVer == 5 && cmd == 1 -> {
                                    // CONNECT OK -> 127.0.0.1:443
                                    out.write(byteArrayOf(0x05, 0x00, 0x00, 0x01, 127, 0, 0, 1, 0x01, 0xBB.toByte()))
                                }
                                cmdVer == 5 && cmd == 3 && allowUdpAssociate -> {
                                    // UDP ASSOCIATE OK -> 127.0.0.1:45000
                                    out.write(byteArrayOf(0x05, 0x00, 0x00, 0x01, 127, 0, 0, 1, 0xAF.toByte(), 0xC8.toByte()))
                                }
                                else -> {
                                    out.write(byteArrayOf(0x05, 0x07, 0x00, 0x01, 0, 0, 0, 0, 0, 0))
                                }
                            }
                            out.flush()
                        }
                    }
                }
            }
        }
        val stop: () -> Unit = {
            runCatching { server.close() }
            executor.shutdownNow()
        }
        return server to stop
    }

    @Test
    fun `socks5 NO_AUTH handshake CONNECT and UDP ASSOCIATE succeed against mock server`() {
        val (server, stop) = startMockSocks5Server(requireAuth = false, allowUdpAssociate = true)
        try {
            assertTrue(Socks5Client.isTcpListenerReachable("127.0.0.1", server.localPort))

            val hs = Socks5Client.verifyHandshake("127.0.0.1", server.localPort)
            assertTrue(hs is Socks5Result.HandshakeOk)
            assertEquals(Socks5Client.METHOD_NO_AUTH, (hs as Socks5Result.HandshakeOk).selectedMethod)

            val conn = Socks5Client.probeConnect("127.0.0.1", server.localPort, "example.com", 443)
            assertTrue(conn is Socks5Result.HandshakeOk)
            assertEquals(443, (conn as Socks5Result.HandshakeOk).boundPort)

            val udp = Socks5Client.probeUdpAssociate("127.0.0.1", server.localPort)
            assertTrue(udp is Socks5Result.HandshakeOk)
            assertEquals(45000, (udp as Socks5Result.HandshakeOk).boundPort)
        } finally {
            stop()
        }
    }

    @Test
    fun `socks5 RFC 1929 auth passes with valid creds and fails with wrong creds`() {
        val (server, stop) = startMockSocks5Server(requireAuth = true, expectedUser = "u1", expectedPass = "p1")
        try {
            val ok = Socks5Client.verifyHandshake("127.0.0.1", server.localPort, "u1", "p1")
            assertTrue(ok is Socks5Result.HandshakeOk)
            assertEquals(Socks5Client.METHOD_USER_PASS, (ok as Socks5Result.HandshakeOk).selectedMethod)

            val bad = Socks5Client.verifyHandshake("127.0.0.1", server.localPort, "u1", "wrong")
            assertTrue(bad is Socks5Result.Failure)
            assertEquals(VpnErrorCode.SOCKS5_FAILURE, (bad as Socks5Result.Failure).errorCode)
        } finally {
            stop()
        }
    }

    @Test
    fun `socks5 UDP ASSOCIATE reports UDP_FORWARDING_FAILURE when unsupported`() {
        val (server, stop) = startMockSocks5Server(requireAuth = false, allowUdpAssociate = false)
        try {
            val udp = Socks5Client.probeUdpAssociate("127.0.0.1", server.localPort)
            assertTrue(udp is Socks5Result.Failure)
            assertEquals(VpnErrorCode.UDP_FORWARDING_FAILURE, (udp as Socks5Result.Failure).errorCode)
        } finally {
            stop()
        }
    }

    @Test
    fun `closed listener port reports unreachable cleanly`() {
        val probe = ServerSocket(0)
        val closedPort = probe.localPort
        probe.close()
        assertFalse(Socks5Client.isTcpListenerReachable("127.0.0.1", closedPort, timeoutMs = 400))
    }
}
