package com.example

import com.example.data.LanProtocol
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.nio.ByteBuffer
import java.nio.ByteOrder

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class LanProtocolTest {

    @Test
    fun `udp frame matches 32-byte LINK HMAC wire specification`() {
        val key = ByteArray(32) { it.toByte() }
        val frame = LanProtocol.packUdpFrame(
            seq = 42,
            frameType = LanProtocol.UDP_TYPE_MOUSE_MOVE,
            x = 12.5f,
            y = -4.0f,
            sessionKey = key
        )
        assertEquals(32, frame.size)
        val buf = ByteBuffer.wrap(frame).order(ByteOrder.BIG_ENDIAN)
        val magic = ByteArray(4)
        buf.get(magic)
        assertArrayEquals("LINK".toByteArray(Charsets.US_ASCII), magic)
        assertEquals(42, buf.int)
        assertEquals(LanProtocol.UDP_TYPE_MOUSE_MOVE, buf.int)
        assertEquals(12.5f, buf.float, 0.001f)
        assertEquals(-4.0f, buf.float, 0.001f)
    }

    @Test
    fun `qr payload parser validates required fields`() {
        val valid = """{"v":1,"host":"192.168.1.42","tcp":9443,"udp":9444,"fp":"SHA-256: AA:BB","tok":"abc123"}"""
        val parsed = LanProtocol.parseQrPayload(valid)
        assertNotNull(parsed)
        assertEquals("192.168.1.42", parsed!!.host)
        assertEquals(9443, parsed.tcpPort)
        assertEquals(9444, parsed.udpPort)
        assertEquals("SHA-256: AA:BB", parsed.fingerprint)
        assertEquals("abc123", parsed.token)

        assertNull(LanProtocol.parseQrPayload("""{"v":1,"host":"192.168.1.42"}"""))
        assertNull(LanProtocol.parseQrPayload("not-json"))
    }
}
