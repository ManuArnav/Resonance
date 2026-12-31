package com.resonance.core.soulseek.protocol

import com.resonance.core.data.model.RemoteShareEntry
import com.resonance.core.data.model.SeekSearchResult
import com.resonance.core.data.util.FilenameSanitizer
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.security.MessageDigest
import java.util.zip.DeflaterOutputStream
import java.util.zip.InflaterInputStream

/**
 * Little-endian binary codec for the Soulseek P2P protocol (Nicotine+ SLSKPROTOCOL spec).
 * Enforces strict bounds on message length, string length, array counts, and zlib decompression
 * so untrusted peer packets cannot trigger OOM or path traversal.
 */
object SlskBinaryCodec {
    const val MAX_MESSAGE_BYTES = 4 * 1024 * 1024
    const val MAX_DECOMPRESSED_BYTES = 16 * 1024 * 1024
    const val MAX_STRING_BYTES = 16_384
    const val MAX_FILE_ENTRIES = 10_000
    const val MAX_DIR_ENTRIES = 2_000

    // Server message codes
    const val SVR_LOGIN = 1
    const val SVR_SET_WAIT_PORT = 2
    const val SVR_GET_PEER_ADDRESS = 3
    const val SVR_CONNECT_TO_PEER = 18
    const val SVR_FILE_SEARCH = 26
    const val SVR_SHARED_FOLDERS_FILES = 35
    const val SVR_CANT_CONNECT_TO_PEER = 1001

    // Peer init codes (1-byte)
    const val PEER_INIT_PIERCE_FIREWALL: Byte = 0
    const val PEER_INIT_PEER: Byte = 1

    // Peer message codes (uint32)
    const val PEER_SHARED_FILE_LIST_REQUEST = 4
    const val PEER_SHARED_FILE_LIST_RESPONSE = 5
    const val PEER_FILE_SEARCH_RESPONSE = 9
    const val PEER_TRANSFER_REQUEST = 40
    const val PEER_TRANSFER_RESPONSE = 41
    const val PEER_QUEUE_UPLOAD = 43
    const val PEER_PLACE_IN_QUEUE_RESPONSE = 44
    const val PEER_UPLOAD_FAILED = 46
    const val PEER_UPLOAD_DENIED = 50

    fun frameMessage(payload: ByteArray): ByteArray {
        require(payload.size <= MAX_MESSAGE_BYTES) { "Message exceeds max size: ${payload.size}" }
        return ByteBuffer.allocate(4 + payload.size)
            .order(ByteOrder.LITTLE_ENDIAN)
            .putInt(payload.size)
            .put(payload)
            .array()
    }

    fun encodeLogin(username: String, password: String, version: Int = 160, minorVersion: Int = 1): ByteArray {
        val md5Input = "$username$password".toByteArray(Charsets.UTF_8)
        val md5Hex = MessageDigest.getInstance("MD5").digest(md5Input).joinToString("") { "%02x".format(it) }
        val w = LittleEndianWriter()
        w.writeInt(SVR_LOGIN)
        w.writeString(username)
        w.writeString(password)
        w.writeInt(version)
        w.writeString(md5Hex)
        w.writeInt(minorVersion)
        return frameMessage(w.toByteArray())
    }

    fun encodeSetWaitPort(port: Int): ByteArray {
        val w = LittleEndianWriter()
        w.writeInt(SVR_SET_WAIT_PORT)
        w.writeInt(port)
        return frameMessage(w.toByteArray())
    }

    fun encodeGetPeerAddress(username: String): ByteArray {
        val w = LittleEndianWriter()
        w.writeInt(SVR_GET_PEER_ADDRESS)
        w.writeString(username)
        return frameMessage(w.toByteArray())
    }

    fun encodeFileSearch(token: Int, query: String): ByteArray {
        val w = LittleEndianWriter()
        w.writeInt(SVR_FILE_SEARCH)
        w.writeInt(token)
        w.writeString(query)
        return frameMessage(w.toByteArray())
    }

    fun encodeConnectToPeer(token: Int, username: String, connectionType: String): ByteArray {
        val w = LittleEndianWriter()
        w.writeInt(SVR_CONNECT_TO_PEER)
        w.writeInt(token)
        w.writeString(username)
        w.writeString(connectionType)
        return frameMessage(w.toByteArray())
    }

    fun encodeSharedFoldersFiles(dirsCount: Int, filesCount: Int): ByteArray {
        val w = LittleEndianWriter()
        w.writeInt(SVR_SHARED_FOLDERS_FILES)
        w.writeInt(dirsCount)
        w.writeInt(filesCount)
        return frameMessage(w.toByteArray())
    }

    fun encodePeerInit(username: String, connectionType: String, token: Int): ByteArray {
        val w = LittleEndianWriter()
        w.writeByte(PEER_INIT_PEER)
        w.writeString(username)
        w.writeString(connectionType)
        w.writeInt(token)
        return frameMessage(w.toByteArray())
    }

    fun encodePierceFirewall(token: Int): ByteArray {
        val w = LittleEndianWriter()
        w.writeByte(PEER_INIT_PIERCE_FIREWALL)
        w.writeInt(token)
        return frameMessage(w.toByteArray())
    }

    fun encodeSharedFileListRequest(): ByteArray {
        val w = LittleEndianWriter()
        w.writeInt(PEER_SHARED_FILE_LIST_REQUEST)
        return frameMessage(w.toByteArray())
    }

    fun encodeSharedFileListResponse(directories: Map<String, List<SharedFileMeta>>): ByteArray {
        val raw = LittleEndianWriter()
        raw.writeInt(directories.size)
        for ((dirName, files) in directories) {
            raw.writeString(dirName)
            raw.writeInt(files.size)
            for (f in files) {
                raw.writeByte(1)
                raw.writeString(f.fileName)
                raw.writeLong(f.sizeBytes)
                raw.writeString(f.extension)
                raw.writeInt(0) // attributes count
            }
        }
        val compressed = compressZlib(raw.toByteArray())
        val out = LittleEndianWriter()
        out.writeInt(PEER_SHARED_FILE_LIST_RESPONSE)
        out.writeRawBytes(compressed)
        return frameMessage(out.toByteArray())
    }

    fun encodeQueueUpload(filename: String): ByteArray {
        val w = LittleEndianWriter()
        w.writeInt(PEER_QUEUE_UPLOAD)
        w.writeString(filename)
        return frameMessage(w.toByteArray())
    }

    fun encodeTransferRequest(direction: Int, token: Int, filename: String, fileSize: Long? = null): ByteArray {
        val w = LittleEndianWriter()
        w.writeInt(PEER_TRANSFER_REQUEST)
        w.writeInt(direction)
        w.writeInt(token)
        w.writeString(filename)
        if (direction == 1 && fileSize != null) {
            w.writeLong(fileSize)
        }
        return frameMessage(w.toByteArray())
    }

    fun encodeTransferResponse(token: Int, allowed: Boolean, sizeOrReason: Long? = null, deniedReason: String? = null): ByteArray {
        val w = LittleEndianWriter()
        w.writeInt(PEER_TRANSFER_RESPONSE)
        w.writeInt(token)
        w.writeByte(if (allowed) 1 else 0)
        if (allowed && sizeOrReason != null) {
            w.writeLong(sizeOrReason)
        } else if (!allowed && deniedReason != null) {
            w.writeString(deniedReason)
        }
        return frameMessage(w.toByteArray())
    }

    fun encodeLongLe(value: Long): ByteArray =
        ByteBuffer.allocate(8).order(ByteOrder.LITTLE_ENDIAN).putLong(value).array()

    fun encodeIntLe(value: Int): ByteArray =
        ByteBuffer.allocate(4).order(ByteOrder.LITTLE_ENDIAN).putInt(value).array()

    fun decodeLoginResponse(payload: ByteArray): ServerLoginResult {
        val r = LittleEndianReader(payload)
        val code = r.readInt()
        require(code == SVR_LOGIN)
        val success = r.readBool()
        return if (success) {
            val greet = r.readString()
            val ipInt = r.readInt()
            val ip = "${(ipInt shr 24) and 0xFF}.${(ipInt shr 16) and 0xFF}.${(ipInt shr 8) and 0xFF}.${ipInt and 0xFF}"
            ServerLoginResult.Success(greet, ip)
        } else {
            val reason = r.readString()
            ServerLoginResult.Failure(reason)
        }
    }

    fun decodeGetPeerAddress(payload: ByteArray): PeerAddressResult {
        val r = LittleEndianReader(payload)
        val code = r.readInt()
        require(code == SVR_GET_PEER_ADDRESS)
        val username = r.readString()
        val ipInt = r.readInt()
        val ip = "${(ipInt shr 24) and 0xFF}.${(ipInt shr 16) and 0xFF}.${(ipInt shr 8) and 0xFF}.${ipInt and 0xFF}"
        val port = r.readInt()
        return PeerAddressResult(username, ip, port)
    }

    fun decodeConnectToPeer(payload: ByteArray): ConnectToPeerEvent {
        val r = LittleEndianReader(payload)
        val code = r.readInt()
        require(code == SVR_CONNECT_TO_PEER)
        val username = r.readString()
        val type = r.readString()
        val ipInt = r.readInt()
        val ip = "${(ipInt shr 24) and 0xFF}.${(ipInt shr 16) and 0xFF}.${(ipInt shr 8) and 0xFF}.${ipInt and 0xFF}"
        val port = r.readInt()
        val token = r.readInt()
        return ConnectToPeerEvent(username, type, ip, port, token)
    }

    fun decodePeerSearchResponse(payload: ByteArray): PeerSearchResponse {
        val r = LittleEndianReader(payload)
        val code = r.readInt()
        require(code == PEER_FILE_SEARCH_RESPONSE)
        val compressed = r.readRemaining()
        val decompressed = decompressZlibBounded(compressed, MAX_DECOMPRESSED_BYTES)
        val dr = LittleEndianReader(decompressed)
        val username = dr.readString()
        val token = dr.readInt()
        val fileCount = dr.readInt().coerceIn(0, MAX_FILE_ENTRIES)
        val results = ArrayList<SeekSearchResult>(fileCount)
        for (i in 0 until fileCount) {
            dr.readByte() // code = 1
            val rawPath = dr.readString()
            val size = dr.readLong().coerceAtLeast(0L)
            val extFromPacket = dr.readString()
            val attrCount = dr.readInt().coerceIn(0, 32)
            var bitrate: Int? = null
            var durationSec: Int? = null
            var sampleRate: Int? = null
            var bitDepth: Int? = null
            for (a in 0 until attrCount) {
                val attrType = dr.readInt()
                val attrVal = dr.readInt()
                when (attrType) {
                    0 -> bitrate = attrVal
                    1 -> durationSec = attrVal
                    4 -> sampleRate = attrVal
                    5 -> bitDepth = attrVal
                }
            }
            val safeName = FilenameSanitizer.sanitizeSegment(rawPath)
            val ext = extFromPacket.ifBlank { safeName.substringAfterLast('.', "") }.lowercase()
            if (FilenameSanitizer.isSafeAudioExtension(safeName) || FilenameSanitizer.isSafeAudioExtension("x.$ext")) {
                val folder = rawPath.substringBeforeLast('\\', rawPath.substringBeforeLast('/', ""))
                results += SeekSearchResult(
                    id = "$username:$rawPath",
                    username = username,
                    remotePath = rawPath,
                    fileName = safeName,
                    folderPath = folder,
                    fileSizeBytes = size,
                    extension = ext,
                    bitrateKbps = bitrate,
                    sampleRateHz = sampleRate,
                    bitDepth = bitDepth,
                    durationSec = durationSec,
                )
            }
        }
        val hasFreeSlot = dr.readBool()
        val uploadSpeed = dr.readInt().toLong() and 0xFFFFFFFFL
        val queueLength = dr.readInt().coerceAtLeast(0)
        val enriched = results.map {
            it.copy(
                hasFreeSlot = hasFreeSlot,
                uploadSpeedBytesPerSec = uploadSpeed,
                queueLength = queueLength,
            )
        }
        return PeerSearchResponse(username, token, enriched, hasFreeSlot, uploadSpeed, queueLength)
    }

    fun decodeSharedFileListResponse(payload: ByteArray): List<RemoteShareEntry> {
        val r = LittleEndianReader(payload)
        val code = r.readInt()
        require(code == PEER_SHARED_FILE_LIST_RESPONSE)
        val decompressed = decompressZlibBounded(r.readRemaining(), MAX_DECOMPRESSED_BYTES)
        val dr = LittleEndianReader(decompressed)
        val dirCount = dr.readInt().coerceIn(0, MAX_DIR_ENTRIES)
        val dirs = ArrayList<RemoteShareEntry>(dirCount)
        var totalFiles = 0
        for (d in 0 until dirCount) {
            val dirName = dr.readString()
            val fileCount = dr.readInt().coerceIn(0, MAX_FILE_ENTRIES)
            val children = ArrayList<RemoteShareEntry>()
            for (f in 0 until fileCount) {
                if (totalFiles >= MAX_FILE_ENTRIES) break
                totalFiles++
                dr.readByte() // code = 1
                val fileName = dr.readString()
                val size = dr.readLong().coerceAtLeast(0L)
                val ext = dr.readString()
                val attrCount = dr.readInt().coerceIn(0, 32)
                var bitrate: Int? = null
                var duration: Int? = null
                for (a in 0 until attrCount) {
                    val t = dr.readInt()
                    val v = dr.readInt()
                    if (t == 0) bitrate = v
                    if (t == 1) duration = v
                }
                val safeName = FilenameSanitizer.sanitizeSegment(fileName)
                if (FilenameSanitizer.isSafeAudioExtension(safeName) || FilenameSanitizer.isSafeAudioExtension("x.$ext")) {
                    val fullPath = if (dirName.endsWith("\\") || dirName.endsWith("/")) {
                        "$dirName$fileName"
                    } else {
                        "$dirName\\$fileName"
                    }
                    children += RemoteShareEntry(
                        path = fullPath,
                        name = safeName,
                        isDirectory = false,
                        sizeBytes = size,
                        extension = ext.ifBlank { safeName.substringAfterLast('.', "") }.lowercase(),
                        bitrateKbps = bitrate,
                        durationSec = duration,
                    )
                }
            }
            if (children.isNotEmpty()) {
                dirs += RemoteShareEntry(
                    path = dirName,
                    name = FilenameSanitizer.sanitizeSegment(dirName, "Folder"),
                    isDirectory = true,
                    children = children,
                )
            }
        }
        return dirs
    }

    fun compressZlib(data: ByteArray): ByteArray {
        val baos = ByteArrayOutputStream()
        DeflaterOutputStream(baos).use { it.write(data) }
        return baos.toByteArray()
    }

    fun decompressZlibBounded(compressed: ByteArray, maxBytes: Int): ByteArray {
        val out = ByteArrayOutputStream()
        val buf = ByteArray(8192)
        var total = 0
        InflaterInputStream(ByteArrayInputStream(compressed)).use { inf ->
            while (true) {
                val read = inf.read(buf)
                if (read <= 0) break
                total += read
                require(total <= maxBytes) { "Decompressed Soulseek payload exceeded $maxBytes bytes limit" }
                out.write(buf, 0, read)
            }
        }
        return out.toByteArray()
    }
}

data class SharedFileMeta(
    val fileName: String,
    val sizeBytes: Long,
    val extension: String,
)

sealed interface ServerLoginResult {
    data class Success(val greeting: String, val ipAddress: String) : ServerLoginResult
    data class Failure(val reason: String) : ServerLoginResult
}

data class PeerAddressResult(val username: String, val ip: String, val port: Int)

data class ConnectToPeerEvent(
    val username: String,
    val connectionType: String,
    val ip: String,
    val port: Int,
    val token: Int,
)

data class PeerSearchResponse(
    val username: String,
    val token: Int,
    val results: List<SeekSearchResult>,
    val hasFreeSlot: Boolean,
    val uploadSpeedBytesPerSec: Long,
    val queueLength: Int,
)

class LittleEndianWriter {
    private val out = ByteArrayOutputStream()

    fun writeByte(v: Byte) {
        out.write(v.toInt())
    }

    fun writeInt(v: Int) {
        out.write(v and 0xFF)
        out.write((v ushr 8) and 0xFF)
        out.write((v ushr 16) and 0xFF)
        out.write((v ushr 24) and 0xFF)
    }

    fun writeLong(v: Long) {
        for (i in 0 until 8) {
            out.write(((v ushr (i * 8)) and 0xFF).toInt())
        }
    }

    fun writeString(s: String) {
        val bytes = s.toByteArray(Charsets.UTF_8)
        require(bytes.size <= SlskBinaryCodec.MAX_STRING_BYTES)
        writeInt(bytes.size)
        out.write(bytes)
    }

    fun writeRawBytes(bytes: ByteArray) {
        out.write(bytes)
    }

    fun toByteArray(): ByteArray = out.toByteArray()
}

class LittleEndianReader(private val data: ByteArray) {
    private var offset = 0

    fun remaining(): Int = data.size - offset

    fun readByte(): Byte {
        require(offset + 1 <= data.size) { "Unexpected EOF reading byte" }
        return data[offset++]
    }

    fun readBool(): Boolean = readByte().toInt() != 0

    fun readInt(): Int {
        require(offset + 4 <= data.size) { "Unexpected EOF reading int" }
        val b0 = data[offset++].toInt() and 0xFF
        val b1 = data[offset++].toInt() and 0xFF
        val b2 = data[offset++].toInt() and 0xFF
        val b3 = data[offset++].toInt() and 0xFF
        return b0 or (b1 shl 8) or (b2 shl 16) or (b3 shl 24)
    }

    fun readLong(): Long {
        require(offset + 8 <= data.size) { "Unexpected EOF reading long" }
        var result = 0L
        for (i in 0 until 8) {
            result = result or ((data[offset++].toLong() and 0xFFL) shl (i * 8))
        }
        return result
    }

    fun readString(): String {
        val len = readInt()
        require(len in 0..SlskBinaryCodec.MAX_STRING_BYTES) { "Unsafe string length: $len" }
        require(offset + len <= data.size) { "Unexpected EOF reading string of $len bytes" }
        val str = String(data, offset, len, Charsets.UTF_8)
        offset += len
        return str
    }

    fun readRemaining(): ByteArray {
        val copy = data.copyOfRange(offset, data.size)
        offset = data.size
        return copy
    }
}
