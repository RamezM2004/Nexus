package com.example.data

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.io.DataInputStream
import java.io.DataOutputStream
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.InetAddress
import java.net.InetSocketAddress
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.security.MessageDigest
import java.security.SecureRandom
import java.security.cert.CertificateException
import java.security.cert.X509Certificate
import java.util.concurrent.atomic.AtomicInteger
import javax.crypto.Mac
import javax.crypto.spec.SecretKeySpec
import javax.net.ssl.SSLContext
import javax.net.ssl.SSLSocket
import javax.net.ssl.TrustManager
import javax.net.ssl.X509TrustManager

data class QrPairingPayload(
    val host: String,
    val tcpPort: Int,
    val udpPort: Int,
    val fingerprint: String,
    val token: String
)

data class PairedHostRecord(
    val host: String,
    val tcpPort: Int,
    val udpPort: Int,
    val fingerprint: String,
    val sessionKeyHex: String,
    val deviceId: String,
    val deviceName: String
)

object LanProtocol {
    val UDP_MAGIC: ByteArray = "LINK".toByteArray(Charsets.US_ASCII)
    const val UDP_TYPE_MOUSE_MOVE: Int = 0x01
    const val UDP_TYPE_LASER_POS: Int = 0x02
    const val UDP_TYPE_MOUSE_CLICK: Int = 0x03
    const val UDP_TYPE_SCROLL: Int = 0x04

    fun parseQrPayload(raw: String): QrPairingPayload? {
        return try {
            val obj = JSONObject(raw.trim())
            val host = obj.optString("host", "").trim()
            val tcp = obj.optInt("tcp", 9443)
            val udp = obj.optInt("udp", 9444)
            val fp = obj.optString("fp", "").trim()
            val tok = obj.optString("tok", "").trim()
            if (host.isEmpty() || fp.isEmpty() || tok.isEmpty()) null
            else QrPairingPayload(host, tcp, udp, fp, tok)
        } catch (_: Exception) {
            null
        }
    }

    fun packUdpFrame(
        seq: Int,
        frameType: Int,
        x: Float,
        y: Float,
        sessionKey: ByteArray
    ): ByteArray {
        val header = ByteBuffer.allocate(20).order(ByteOrder.BIG_ENDIAN)
        header.put(UDP_MAGIC)
        header.putInt(seq)
        header.putInt(frameType)
        header.putFloat(x)
        header.putFloat(y)
        val headerBytes = header.array()

        val mac = Mac.getInstance("HmacSHA256")
        mac.init(SecretKeySpec(sessionKey, "HmacSHA256"))
        val fullTag = mac.doFinal(headerBytes)

        val frame = ByteArray(32)
        System.arraycopy(headerBytes, 0, frame, 0, 20)
        System.arraycopy(fullTag, 0, frame, 20, 12)
        return frame
    }

    fun hexToBytes(hex: String): ByteArray {
        val clean = hex.trim()
        val len = clean.length
        val out = ByteArray(len / 2)
        var i = 0
        while (i < len) {
            out[i / 2] = ((Character.digit(clean[i], 16) shl 4) + Character.digit(clean[i + 1], 16)).toByte()
            i += 2
        }
        return out
    }

    fun formatCertSha256(cert: X509Certificate): String {
        val digest = MessageDigest.getInstance("SHA-256").digest(cert.encoded)
        val hex = digest.joinToString(":") { "%02X".format(it) }
        return "SHA-256: $hex"
    }
}

/**
 * Dual-channel local LAN client:
 *  - Channel 1: TLS 1.3 TCP JSON-RPC with SHA-256 certificate pinning
 *  - Channel 2: HMAC-SHA256 authenticated 32-byte UDP input datagrams
 */
class LanTransportClient {

    private val rpcMutex = Mutex()
    private val rpcIdCounter = AtomicInteger(1)
    private val udpSeqCounter = AtomicInteger(1)

    @Volatile
    private var sslSocket: SSLSocket? = null
    private var dataIn: DataInputStream? = null
    private var dataOut: DataOutputStream? = null

    @Volatile
    private var udpSocket: DatagramSocket? = null
    @Volatile
    private var udpAddress: InetAddress? = null
    @Volatile
    private var udpPort: Int = 9444
    @Volatile
    private var sessionKeyBytes: ByteArray? = null

    val isConnected: Boolean
        get() = sslSocket?.let { !it.isClosed && it.isConnected } == true

    suspend fun discoverLanPeers(timeoutMs: Int = 1800): List<com.example.model.DiscoveredPc> =
        withContext(Dispatchers.IO) {
            val found = linkedMapOf<String, com.example.model.DiscoveredPc>()
            var sock: DatagramSocket? = null
            try {
                sock = DatagramSocket().apply {
                    broadcast = true
                    soTimeout = 350
                }
                val probe = "NEXUS_DISCOVER".toByteArray(Charsets.US_ASCII)

                // Collect all active IPv4 subnet broadcast addresses (e.g. 192.168.178.255) + global 255.255.255.255
                val targets = linkedSetOf<InetAddress>()
                try {
                    val ifaces = java.net.NetworkInterface.getNetworkInterfaces()
                    while (ifaces.hasMoreElements()) {
                        val ni = ifaces.nextElement()
                        if (!ni.isUp || ni.isLoopback) continue
                        for (ia in ni.interfaceAddresses) {
                            ia.broadcast?.let { targets.add(it) }
                        }
                    }
                } catch (_: Exception) {
                }
                targets.add(InetAddress.getByName("255.255.255.255"))

                fun sendProbes() {
                    for (addr in targets) {
                        try {
                            sock.send(DatagramPacket(probe, probe.size, addr, 9445))
                        } catch (_: Exception) {
                        }
                    }
                }

                sendProbes()
                var resent = false
                val start = System.currentTimeMillis()
                val deadline = start + timeoutMs
                val buf = ByteArray(1024)
                while (System.currentTimeMillis() < deadline) {
                    if (!resent && System.currentTimeMillis() - start > 500) {
                        sendProbes()
                        resent = true
                    }
                    try {
                        val resp = DatagramPacket(buf, buf.size)
                        sock.receive(resp)
                        val json = JSONObject(String(resp.data, 0, resp.length, Charsets.UTF_8))
                        val host = json.optString("host", resp.address.hostAddress ?: "").trim()
                        val name = json.optString("name", "Windows PC").trim()
                        if (host.isNotEmpty()) {
                            found[host] = com.example.model.DiscoveredPc(
                                name = name,
                                host = host,
                                tcpPort = json.optInt("tcp", 9443),
                                udpPort = json.optInt("udp", 9444)
                            )
                        }
                    } catch (_: java.net.SocketTimeoutException) {
                        // Keep listening until deadline
                    }
                }
            } catch (_: Exception) {
            } finally {
                try {
                    sock?.close()
                } catch (_: Exception) {
                }
            }
            found.values.toList()
        }

    private fun buildPinnedSslContext(expectedFingerprint: String?): SSLContext {
        val normalizedExpected = expectedFingerprint?.trim()?.uppercase()
        val trustManager = object : X509TrustManager {
            override fun checkClientTrusted(chain: Array<out X509Certificate>?, authType: String?) {}
            override fun checkServerTrusted(chain: Array<out X509Certificate>?, authType: String?) {
                val leaf = chain?.firstOrNull()
                    ?: throw CertificateException("Server presented no certificate")
                if (!normalizedExpected.isNullOrEmpty()) {
                    val actual = LanProtocol.formatCertSha256(leaf).uppercase()
                    if (actual != normalizedExpected) {
                        throw CertificateException("TLS fingerprint mismatch! Expected $normalizedExpected, got $actual")
                    }
                }
            }
            override fun getAcceptedIssuers(): Array<X509Certificate> = emptyArray()
        }
        val ctx = SSLContext.getInstance("TLS")
        ctx.init(null, arrayOf<TrustManager>(trustManager), SecureRandom())
        return ctx
    }

    suspend fun connectAndPair(
        host: String,
        tcpPort: Int,
        udpPort: Int,
        expectedFingerprint: String?,
        token: String,
        pin: String,
        deviceId: String,
        deviceName: String
    ): Result<Pair<PairedHostRecord, JSONObject>> = withContext(Dispatchers.IO) {
        runCatching {
            disconnect()
            openTlsSocket(host, tcpPort, expectedFingerprint)
            val actualFp = expectedFingerprint?.takeIf { it.isNotBlank() } ?: run {
                val peerCert = sslSocket?.session?.peerCertificates?.firstOrNull() as? X509Certificate
                peerCert?.let { LanProtocol.formatCertSha256(it) } ?: ""
            }

            val params = JSONObject().apply {
                put("token", token)
                put("pin", pin)
                put("deviceId", deviceId)
                put("deviceName", deviceName)
            }
            val resp = callRpcLocked("pairing.verify", params)
            if (resp.has("error")) {
                disconnect()
                error(resp.getJSONObject("error").optString("message", "Pairing rejected"))
            }
            val result = resp.getJSONObject("result")
            val sessionKeyHex = result.getString("sessionKeyHex")
            val telemetry = result.getJSONObject("telemetry")

            initUdpChannel(host, udpPort, LanProtocol.hexToBytes(sessionKeyHex))

            val record = PairedHostRecord(
                host = host,
                tcpPort = tcpPort,
                udpPort = udpPort,
                fingerprint = actualFp,
                sessionKeyHex = sessionKeyHex,
                deviceId = deviceId,
                deviceName = telemetry.optString("deviceName", "WIN11-WORKSTATION")
            )
            record to telemetry
        }
    }

    suspend fun resumeSession(record: PairedHostRecord): Result<JSONObject> = withContext(Dispatchers.IO) {
        runCatching {
            disconnect()
            openTlsSocket(record.host, record.tcpPort, record.fingerprint)
            val params = JSONObject().apply {
                put("deviceId", record.deviceId)
                put("sessionKeyHex", record.sessionKeyHex)
            }
            val resp = callRpcLocked("session.resume", params)
            if (resp.has("error")) {
                disconnect()
                error(resp.getJSONObject("error").optString("message", "Session resume rejected"))
            }
            initUdpChannel(record.host, record.udpPort, LanProtocol.hexToBytes(record.sessionKeyHex))
            resp.getJSONObject("result").getJSONObject("telemetry")
        }
    }

    suspend fun sendRpc(method: String, params: JSONObject = JSONObject()): Result<JSONObject> =
        withContext(Dispatchers.IO) {
            runCatching {
                val resp = callRpcLocked(method, params)
                if (resp.has("error")) {
                    error(resp.getJSONObject("error").optString("message", "RPC error"))
                }
                resp.getJSONObject("result")
            }
        }

    fun sendUdpFireAndForget(frameType: Int, x: Float, y: Float) {
        val sock = udpSocket ?: return
        val addr = udpAddress ?: return
        val key = sessionKeyBytes ?: return
        val seq = udpSeqCounter.getAndIncrement()
        val payload = LanProtocol.packUdpFrame(seq, frameType, x, y, key)
        try {
            sock.send(DatagramPacket(payload, payload.size, addr, udpPort))
        } catch (_: Exception) {
            // Loss-tolerant high-rate input channel
        }
    }

    fun disconnect() {
        try {
            sslSocket?.close()
        } catch (_: Exception) {
        }
        try {
            udpSocket?.close()
        } catch (_: Exception) {
        }
        sslSocket = null
        dataIn = null
        dataOut = null
        udpSocket = null
        udpAddress = null
        sessionKeyBytes = null
    }

    private fun openTlsSocket(host: String, port: Int, expectedFingerprint: String?) {
        val ctx = buildPinnedSslContext(expectedFingerprint)
        val sock = ctx.socketFactory.createSocket() as SSLSocket
        sock.connect(InetSocketAddress(host, port), 5000)
        sock.soTimeout = 10000
        sock.startHandshake()
        sslSocket = sock
        dataIn = DataInputStream(sock.inputStream)
        dataOut = DataOutputStream(sock.outputStream)
    }

    private fun initUdpChannel(host: String, port: Int, key: ByteArray) {
        udpSocket?.close()
        udpSocket = DatagramSocket()
        udpAddress = InetAddress.getByName(host)
        udpPort = port
        sessionKeyBytes = key
        udpSeqCounter.set(1)
    }

    private suspend fun callRpcLocked(method: String, params: JSONObject): JSONObject {
        return rpcMutex.withLock {
            val out = dataOut ?: error("Not connected to Windows companion")
            val inp = dataIn ?: error("Not connected to Windows companion")
            val req = JSONObject().apply {
                put("jsonrpc", "2.0")
                put("id", rpcIdCounter.getAndIncrement())
                put("method", method)
                put("params", params)
            }
            val bytes = req.toString().toByteArray(Charsets.UTF_8)
            out.writeInt(bytes.size)
            out.write(bytes)
            out.flush()

            val respLen = inp.readInt()
            if (respLen <= 0 || respLen > 4 * 1024 * 1024) {
                error("Invalid RPC response length: $respLen")
            }
            val respBytes = ByteArray(respLen)
            inp.readFully(respBytes)
            JSONObject(String(respBytes, Charsets.UTF_8))
        }
    }
}
