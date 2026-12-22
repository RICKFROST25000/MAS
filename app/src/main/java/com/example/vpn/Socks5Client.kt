package com.example.vpn

import com.example.core.VpnErrorCode
import java.io.DataInputStream
import java.io.DataOutputStream
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.Socket

sealed class Socks5Result {
    data class HandshakeOk(
        val selectedMethod: Int,
        val latencyMs: Long,
        val boundAddress: String? = null,
        val boundPort: Int? = null,
    ) : Socks5Result()

    data class Failure(
        val errorCode: VpnErrorCode,
        val message: String,
    ) : Socks5Result()
}

/**
 * Real RFC 1928 / RFC 1929 SOCKS5 protocol client for listener readiness,
 * authentication negotiation, CONNECT verification, and UDP ASSOCIATE probing.
 */
object Socks5Client {
    private const val VER_SOCKS5: Byte = 0x05
    private const val VER_AUTH_USERPASS: Byte = 0x01
    const val METHOD_NO_AUTH: Int = 0x00
    const val METHOD_USER_PASS: Int = 0x02
    private const val METHOD_NO_ACCEPTABLE: Int = 0xFF
    private const val CMD_CONNECT: Byte = 0x01
    private const val CMD_UDP_ASSOCIATE: Byte = 0x03
    private const val ATYP_IPV4: Byte = 0x01
    private const val ATYP_DOMAIN: Byte = 0x03
    private const val ATYP_IPV6: Byte = 0x04

    fun isTcpListenerReachable(
        host: String,
        port: Int,
        timeoutMs: Int = 2_000,
    ): Boolean = runCatching {
        Socket().use { socket ->
            socket.connect(InetSocketAddress(host, port), timeoutMs)
            true
        }
    }.getOrDefault(false)

    fun verifyHandshake(
        host: String,
        port: Int,
        username: String? = null,
        password: String? = null,
        timeoutMs: Int = 3_000,
    ): Socks5Result {
        val start = System.currentTimeMillis()
        return runCatching {
            Socket().use { socket ->
                socket.soTimeout = timeoutMs
                socket.connect(InetSocketAddress(host, port), timeoutMs)
                val out = DataOutputStream(socket.getOutputStream())
                val inp = DataInputStream(socket.getInputStream())
                val selected = negotiateAndAuth(out, inp, username, password)
                    ?: return@use Socks5Result.Failure(
                        VpnErrorCode.SOCKS5_FAILURE,
                        "SOCKS5 server rejected authentication methods.",
                    )
                val elapsed = (System.currentTimeMillis() - start).coerceAtLeast(0L)
                Socks5Result.HandshakeOk(selectedMethod = selected, latencyMs = elapsed)
            }
        }.getOrElse { ex ->
            Socks5Result.Failure(
                VpnErrorCode.SOCKS5_FAILURE,
                "SOCKS5 handshake to $host:$port failed: ${ex.message ?: ex.javaClass.simpleName}",
            )
        }
    }

    fun probeConnect(
        proxyHost: String,
        proxyPort: Int,
        targetHost: String,
        targetPort: Int,
        username: String? = null,
        password: String? = null,
        timeoutMs: Int = 4_000,
    ): Socks5Result {
        val start = System.currentTimeMillis()
        return runCatching {
            Socket().use { socket ->
                socket.soTimeout = timeoutMs
                socket.connect(InetSocketAddress(proxyHost, proxyPort), timeoutMs)
                val out = DataOutputStream(socket.getOutputStream())
                val inp = DataInputStream(socket.getInputStream())
                val selected = negotiateAndAuth(out, inp, username, password)
                    ?: return@use Socks5Result.Failure(
                        VpnErrorCode.SOCKS5_FAILURE,
                        "SOCKS5 authentication failed before CONNECT.",
                    )

                val hostBytes = targetHost.toByteArray(Charsets.UTF_8)
                require(hostBytes.size in 1..255) { "Invalid target host length." }
                out.writeByte(VER_SOCKS5.toInt())
                out.writeByte(CMD_CONNECT.toInt())
                out.writeByte(0x00)
                out.writeByte(ATYP_DOMAIN.toInt())
                out.writeByte(hostBytes.size)
                out.write(hostBytes)
                out.writeShort(targetPort)
                out.flush()

                val ver = inp.readUnsignedByte()
                val rep = inp.readUnsignedByte()
                inp.readUnsignedByte() // RSV
                val atyp = inp.readUnsignedByte()
                val bndAddr = readAddress(inp, atyp)
                val bndPort = inp.readUnsignedShort()
                if (ver != 5 || rep != 0) {
                    return@use Socks5Result.Failure(
                        VpnErrorCode.SOCKS5_FAILURE,
                        "SOCKS5 CONNECT failed with reply code 0x${"%02X".format(rep)}.",
                    )
                }
                val elapsed = (System.currentTimeMillis() - start).coerceAtLeast(0L)
                Socks5Result.HandshakeOk(
                    selectedMethod = selected,
                    latencyMs = elapsed,
                    boundAddress = bndAddr,
                    boundPort = bndPort,
                )
            }
        }.getOrElse { ex ->
            Socks5Result.Failure(
                VpnErrorCode.SOCKS5_FAILURE,
                "SOCKS5 CONNECT probe failed: ${ex.message ?: ex.javaClass.simpleName}",
            )
        }
    }

    fun probeUdpAssociate(
        proxyHost: String,
        proxyPort: Int,
        username: String? = null,
        password: String? = null,
        timeoutMs: Int = 3_500,
    ): Socks5Result {
        val start = System.currentTimeMillis()
        return runCatching {
            Socket().use { socket ->
                socket.soTimeout = timeoutMs
                socket.connect(InetSocketAddress(proxyHost, proxyPort), timeoutMs)
                val out = DataOutputStream(socket.getOutputStream())
                val inp = DataInputStream(socket.getInputStream())
                val selected = negotiateAndAuth(out, inp, username, password)
                    ?: return@use Socks5Result.Failure(
                        VpnErrorCode.SOCKS5_FAILURE,
                        "SOCKS5 authentication failed before UDP ASSOCIATE.",
                    )

                // Request UDP ASSOCIATE with 0.0.0.0:0
                out.write(
                    byteArrayOf(
                        VER_SOCKS5,
                        CMD_UDP_ASSOCIATE,
                        0x00,
                        ATYP_IPV4,
                        0x00, 0x00, 0x00, 0x00,
                        0x00, 0x00,
                    )
                )
                out.flush()

                val ver = inp.readUnsignedByte()
                val rep = inp.readUnsignedByte()
                inp.readUnsignedByte() // RSV
                val atyp = inp.readUnsignedByte()
                val bndAddr = readAddress(inp, atyp)
                val bndPort = inp.readUnsignedShort()
                if (ver != 5 || rep != 0) {
                    return@use Socks5Result.Failure(
                        VpnErrorCode.UDP_FORWARDING_FAILURE,
                        "SOCKS5 UDP ASSOCIATE rejected (reply code 0x${"%02X".format(rep)}).",
                    )
                }
                val elapsed = (System.currentTimeMillis() - start).coerceAtLeast(0L)
                Socks5Result.HandshakeOk(
                    selectedMethod = selected,
                    latencyMs = elapsed,
                    boundAddress = bndAddr,
                    boundPort = bndPort,
                )
            }
        }.getOrElse { ex ->
            Socks5Result.Failure(
                VpnErrorCode.UDP_FORWARDING_FAILURE,
                "SOCKS5 UDP ASSOCIATE failed: ${ex.message ?: ex.javaClass.simpleName}",
            )
        }
    }

    private fun negotiateAndAuth(
        out: DataOutputStream,
        inp: DataInputStream,
        username: String?,
        password: String?,
    ): Int? {
        val useAuth = !username.isNullOrEmpty()
        if (useAuth) {
            out.write(byteArrayOf(VER_SOCKS5, 0x02, METHOD_NO_AUTH.toByte(), METHOD_USER_PASS.toByte()))
        } else {
            out.write(byteArrayOf(VER_SOCKS5, 0x01, METHOD_NO_AUTH.toByte()))
        }
        out.flush()

        val ver = inp.readUnsignedByte()
        val chosen = inp.readUnsignedByte()
        if (ver != 5 || chosen == METHOD_NO_ACCEPTABLE) return null

        if (chosen == METHOD_USER_PASS) {
            if (username.isNullOrEmpty() || password == null) return null
            val uBytes = username.toByteArray(Charsets.UTF_8)
            val pBytes = password.toByteArray(Charsets.UTF_8)
            if (uBytes.size > 255 || pBytes.size > 255) return null
            out.writeByte(VER_AUTH_USERPASS.toInt())
            out.writeByte(uBytes.size)
            out.write(uBytes)
            out.writeByte(pBytes.size)
            out.write(pBytes)
            out.flush()
            val authVer = inp.readUnsignedByte()
            val status = inp.readUnsignedByte()
            if (authVer != 1 || status != 0) return null
        }
        return chosen
    }

    private fun readAddress(inp: DataInputStream, atyp: Int): String = when (atyp) {
        ATYP_IPV4.toInt() -> {
            val bytes = ByteArray(4)
            inp.readFully(bytes)
            InetAddress.getByAddress(bytes).hostAddress ?: "0.0.0.0"
        }
        ATYP_IPV6.toInt() -> {
            val bytes = ByteArray(16)
            inp.readFully(bytes)
            InetAddress.getByAddress(bytes).hostAddress ?: "::"
        }
        ATYP_DOMAIN.toInt() -> {
            val len = inp.readUnsignedByte()
            val bytes = ByteArray(len)
            inp.readFully(bytes)
            String(bytes, Charsets.UTF_8)
        }
        else -> throw IllegalStateException("Unsupported SOCKS5 address type: $atyp")
    }
}
