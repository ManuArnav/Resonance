package com.resonance.core.soulseek

import com.resonance.core.soulseek.protocol.LittleEndianReader
import com.resonance.core.soulseek.protocol.LittleEndianWriter
import com.resonance.core.soulseek.protocol.SlskBinaryCodec
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Test
import java.io.BufferedInputStream
import java.io.BufferedOutputStream
import java.io.DataInputStream
import java.io.File
import java.io.RandomAccessFile
import java.net.ServerSocket
import java.net.Socket
import kotlin.concurrent.thread

class FakeSoulseekServerTest {

    @Test
    fun `native file transfer socket resumes from partial offset after dropped connection`() {
        val fullBytes = ByteArray(4096) { (it * 7 and 0xFF).toByte() }
        val partFile = File.createTempFile("slsk_native_resume_", ".part").apply {
            // Simulate 1500 bytes already downloaded before drop
            writeBytes(fullBytes.copyOfRange(0, 1500))
            deleteOnExit()
        }

        val serverSocket = ServerSocket(0)
        val serverThread = thread {
            serverSocket.use { ss ->
                val client = ss.accept()
                client.use { s ->
                    val inp = BufferedInputStream(s.getInputStream())
                    val out = BufferedOutputStream(s.getOutputStream())
                    // Send 4-byte ticket token
                    out.write(SlskBinaryCodec.encodeIntLe(77))
                    out.flush()
                    // Read 8-byte little-endian resume offset
                    val offsetBuf = ByteArray(8)
                    DataInputStream(inp).readFully(offsetBuf)
                    val startOffset = LittleEndianReader(offsetBuf).readLong().toInt()
                    assertEquals(1500, startOffset)
                    // Stream remaining bytes
                    out.write(fullBytes, startOffset, fullBytes.size - startOffset)
                    out.flush()
                }
            }
        }

        Socket("127.0.0.1", serverSocket.localPort).use { client ->
            val fIn = BufferedInputStream(client.getInputStream())
            val fOut = BufferedOutputStream(client.getOutputStream())
            val ticket = ByteArray(4)
            DataInputStream(fIn).readFully(ticket)
            val startOffset = partFile.length()
            fOut.write(SlskBinaryCodec.encodeLongLe(startOffset))
            fOut.flush()

            RandomAccessFile(partFile, "rw").use { raf ->
                raf.seek(startOffset)
                val buf = ByteArray(1024)
                while (true) {
                    val read = fIn.read(buf)
                    if (read <= 0) break
                    raf.write(buf, 0, read)
                }
            }
        }
        serverThread.join(5000)
        assertArrayEquals(fullBytes, partFile.readBytes())
    }

    @Test
    fun `shared file list response round-trips directory hierarchy safely`() {
        val encoded = SlskBinaryCodec.encodeSharedFileListResponse(
            mapOf(
                "Artist\\Album" to listOf(
                    com.resonance.core.soulseek.protocol.SharedFileMeta("01 - Track.flac", 32_000_000L, "flac")
                )
            )
        )
        val payload = encoded.copyOfRange(4, encoded.size)
        val decoded = SlskBinaryCodec.decodeSharedFileListResponse(payload)
        assertEquals(1, decoded.size)
        assertEquals(1, decoded[0].children.size)
        assertEquals("01 - Track.flac", decoded[0].children[0].name)
    }
}
