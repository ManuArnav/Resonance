package com.resonance.core.soulseek

import com.resonance.core.soulseek.protocol.LittleEndianReader
import com.resonance.core.soulseek.protocol.LittleEndianWriter
import com.resonance.core.soulseek.protocol.ServerLoginResult
import com.resonance.core.soulseek.protocol.SlskBinaryCodec
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class SlskProtocolUnitTest {

    @Test
    fun `little endian login packet encodes and decodes cleanly`() {
        val packet = SlskBinaryCodec.encodeLogin("alice", "secret")
        val len = LittleEndianReader(packet.copyOfRange(0, 4)).readInt()
        assertEquals(packet.size - 4, len)

        val payload = packet.copyOfRange(4, packet.size)
        val r = LittleEndianReader(payload)
        assertEquals(SlskBinaryCodec.SVR_LOGIN, r.readInt())
        assertEquals("alice", r.readString())
        assertEquals("secret", r.readString())
        assertEquals(160, r.readInt())
        val md5 = r.readString()
        assertEquals(32, md5.length)
        assertEquals(1, r.readInt())
    }

    @Test
    fun `login response success decodes greeting and ip`() {
        val w = LittleEndianWriter()
        w.writeInt(SlskBinaryCodec.SVR_LOGIN)
        w.writeByte(1)
        w.writeString("Welcome")
        w.writeInt((127 shl 24) or 1)
        val decoded = SlskBinaryCodec.decodeLoginResponse(w.toByteArray())
        assertTrue(decoded is ServerLoginResult.Success)
        assertEquals("Welcome", (decoded as ServerLoginResult.Success).greeting)
        assertEquals("127.0.0.1", decoded.ipAddress)
    }

    @Test
    fun `peer search response decompresses safely and cleans untrusted paths`() {
        val inner = LittleEndianWriter()
        inner.writeString("peer_user")
        inner.writeInt(4242)
        inner.writeInt(1)
        inner.writeByte(1)
        inner.writeString("..\\..\\evil\\01 - Song.flac")
        inner.writeLong(25_000_000L)
        inner.writeString("flac")
        inner.writeInt(2)
        inner.writeInt(0); inner.writeInt(1000)
        inner.writeInt(1); inner.writeInt(240)
        inner.writeByte(1)
        inner.writeInt(512_000)
        inner.writeInt(0)

        val outer = LittleEndianWriter()
        outer.writeInt(SlskBinaryCodec.PEER_FILE_SEARCH_RESPONSE)
        outer.writeRawBytes(SlskBinaryCodec.compressZlib(inner.toByteArray()))

        val response = SlskBinaryCodec.decodePeerSearchResponse(outer.toByteArray())
        assertEquals("peer_user", response.username)
        assertEquals(4242, response.token)
        assertEquals(1, response.results.size)
        assertEquals("01 - Song.flac", response.results[0].fileName)
        assertTrue(response.hasFreeSlot)
        assertEquals(240, response.results[0].durationSec)
    }

    @Test(expected = IllegalArgumentException::class)
    fun `bounded zlib decompression rejects zip bomb exceeding limit`() {
        val huge = ByteArray(1024 * 128) { 0x41 }
        val compressed = SlskBinaryCodec.compressZlib(huge)
        SlskBinaryCodec.decompressZlibBounded(compressed, maxBytes = 1024)
    }
}
