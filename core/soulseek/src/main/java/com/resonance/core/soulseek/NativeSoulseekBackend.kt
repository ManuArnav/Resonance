package com.resonance.core.soulseek

import android.content.Context
import com.resonance.core.data.db.LocalLibraryDao
import com.resonance.core.data.model.RemoteShareEntry
import com.resonance.core.data.model.SeekConnectionState
import com.resonance.core.data.model.SeekDownloadTask
import com.resonance.core.data.model.SeekSearchResult
import com.resonance.core.data.model.SoulseekMode
import com.resonance.core.data.prefs.UserPreferencesRepository
import com.resonance.core.data.seek.DownloadTransferCoordinator
import com.resonance.core.data.seek.SeekBackend
import com.resonance.core.data.seek.SeekResultRanker
import com.resonance.core.soulseek.protocol.ConnectToPeerEvent
import com.resonance.core.soulseek.protocol.LittleEndianReader
import com.resonance.core.soulseek.protocol.PeerAddressResult
import com.resonance.core.soulseek.protocol.ServerLoginResult
import com.resonance.core.soulseek.protocol.SharedFileMeta
import com.resonance.core.soulseek.protocol.SlskBinaryCodec
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import java.io.BufferedInputStream
import java.io.BufferedOutputStream
import java.io.DataInputStream
import java.io.File
import java.io.InputStream
import java.io.OutputStream
import java.io.RandomAccessFile
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.Socket
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicInteger
import javax.inject.Inject
import javax.inject.Singleton

@Singleton
class NativeSoulseekBackend @Inject constructor(
    @ApplicationContext private val context: Context,
    private val preferencesRepository: UserPreferencesRepository,
    private val localLibraryDao: LocalLibraryDao,
    coordinator: DownloadTransferCoordinator,
) : SeekBackend {

    override val mode: SoulseekMode = SoulseekMode.NATIVE_P2P

    internal var serverHost: String = "server.slsknet.org"
    internal var serverPort: Int = 2242

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val writeMutex = Mutex()
    private val connectMutex = Mutex()
    private val tokenGen = AtomicInteger(1000)

    private val _connectionState = MutableStateFlow<SeekConnectionState>(SeekConnectionState.Disconnected)
    override val connectionState: StateFlow<SeekConnectionState> = _connectionState.asStateFlow()

    private var serverSocket: Socket? = null
    private var serverOut: OutputStream? = null
    private var listenServerSocket: ServerSocket? = null
    private var listenPort: Int = 0
    private var currentUsername: String = ""

    private var loginDeferred: CompletableDeferred<ServerLoginResult>? = null
    private val pendingPeerAddresses = ConcurrentHashMap<String, CompletableDeferred<PeerAddressResult>>()
    private val activeSearchCollectors = ConcurrentHashMap<Int, MutableList<SeekSearchResult>>()
    private val pendingIncomingSockets = ConcurrentHashMap<Int, CompletableDeferred<Socket>>()
    private val activeTransferRequests = ConcurrentHashMap<String, CompletableDeferred<IncomingTransferOffer>>()

    private data class IncomingTransferOffer(
        val token: Int,
        val filename: String,
        val sizeBytes: Long,
        val peerSocket: Socket,
        val peerOut: OutputStream,
    )

    init {
        coordinator.registerNativeBackend(this)
    }

    override suspend fun connect() = connectMutex.withLock {
        if (_connectionState.value is SeekConnectionState.Connected && serverSocket?.isConnected == true) {
            return@withLock
        }
        val prefs = preferencesRepository.preferences.first()
        if (prefs.soulseekUsername.isBlank() || prefs.soulseekPassword.isBlank()) {
            _connectionState.value = SeekConnectionState.Error("Soulseek username and password are required")
            return@withLock
        }
        _connectionState.value = SeekConnectionState.Connecting
        runCatching {
            startPeerListenerIfNeeded()
            val socket = Socket()
            socket.connect(InetSocketAddress(serverHost, serverPort), 12_000)
            serverSocket = socket
            val out = BufferedOutputStream(socket.getOutputStream())
            serverOut = out
            val inp = BufferedInputStream(socket.getInputStream())

            val deferred = CompletableDeferred<ServerLoginResult>()
            loginDeferred = deferred

            scope.launch { readServerLoop(inp) }

            writeServerPacket(SlskBinaryCodec.encodeLogin(prefs.soulseekUsername, prefs.soulseekPassword))
            val loginResult = withTimeout(15_000L) { deferred.await() }
            when (loginResult) {
                is ServerLoginResult.Failure -> {
                    closeServerSocket()
                    _connectionState.value = SeekConnectionState.Error("Login rejected: ${loginResult.reason}")
                }
                is ServerLoginResult.Success -> {
                    currentUsername = prefs.soulseekUsername
                    if (listenPort > 0) {
                        writeServerPacket(SlskBinaryCodec.encodeSetWaitPort(listenPort))
                    }
                    val (dirs, files) = if (prefs.shareEnabled) countSharedFiles() else (0 to 0)
                    writeServerPacket(SlskBinaryCodec.encodeSharedFoldersFiles(dirs, files))
                    _connectionState.value = SeekConnectionState.Connected(
                        identity = "${prefs.soulseekUsername} (P2P)",
                        listeningPort = listenPort,
                    )
                }
            }
        }.onFailure { err ->
            closeServerSocket()
            _connectionState.value = SeekConnectionState.Error(err.message ?: "Failed to connect to Soulseek")
        }
    }

    override fun search(queryText: String, targetDurationSec: Int?): Flow<List<SeekSearchResult>> = flow {
        val clean = queryText.trim()
        if (clean.isBlank()) {
            emit(emptyList())
            return@flow
        }
        connect()
        if (_connectionState.value !is SeekConnectionState.Connected) {
            throw IllegalStateException("Not connected to Soulseek network")
        }
        val prefs = preferencesRepository.preferences.first()
        val token = tokenGen.incrementAndGet()
        val bucket = java.util.Collections.synchronizedList(mutableListOf<SeekSearchResult>())
        activeSearchCollectors[token] = bucket

        try {
            writeServerPacket(SlskBinaryCodec.encodeFileSearch(token, clean))
            repeat(15) {
                delay(1000L)
                val snapshot = synchronized(bucket) { bucket.toList() }
                emit(SeekResultRanker.rankAll(snapshot, prefs.preferredFormat, targetDurationSec))
            }
        } finally {
            activeSearchCollectors.remove(token)
        }
    }

    override suspend fun browseUserShares(username: String): Result<List<RemoteShareEntry>> =
        withContext(Dispatchers.IO) {
            runCatching {
                connect()
                val conn = openPeerConnection(username, "P")
                try {
                    val out = BufferedOutputStream(conn.getOutputStream())
                    out.write(SlskBinaryCodec.encodeSharedFileListRequest())
                    out.flush()
                    val inp = BufferedInputStream(conn.getInputStream())
                    while (true) {
                        val payload = readFramedPayload(inp) ?: throw IllegalStateException("Peer closed connection")
                        val r = LittleEndianReader(payload)
                        val code = r.readInt()
                        if (code == SlskBinaryCodec.PEER_SHARED_FILE_LIST_RESPONSE) {
                            return@runCatching SlskBinaryCodec.decodeSharedFileListResponse(payload)
                        }
                    }
                    @Suppress("UNREACHABLE_CODE")
                    emptyList()
                } finally {
                    runCatching { conn.close() }
                }
            }
        }

    override suspend fun downloadToLocalFile(
        task: SeekDownloadTask,
        destinationPartFile: File,
        onProgress: suspend (downloadedBytes: Long, totalBytes: Long, queuePosition: Int?) -> Unit,
    ): Result<File> = withContext(Dispatchers.IO) {
        runCatching {
            connect()
            if (_connectionState.value !is SeekConnectionState.Connected) {
                throw IllegalStateException("Soulseek not connected")
            }

            val peerSocket = openPeerConnection(task.username, "P")
            val peerOut = BufferedOutputStream(peerSocket.getOutputStream())
            val peerIn = BufferedInputStream(peerSocket.getInputStream())

            val offerKey = "${task.username}:${task.remotePath}"
            val offerDeferred = CompletableDeferred<IncomingTransferOffer>()
            activeTransferRequests[offerKey] = offerDeferred

            val readerJob = scope.launch {
                runCatching {
                    while (isActive) {
                        val payload = readFramedPayload(peerIn) ?: break
                        handlePeerMessage(task.username, payload, peerSocket, peerOut, onQueueUpdate = { pos ->
                            scope.launch {
                                val curBytes = if (destinationPartFile.exists()) destinationPartFile.length() else 0L
                                onProgress(curBytes, task.totalBytes, pos)
                            }
                        })
                    }
                }
            }

            try {
                peerOut.write(SlskBinaryCodec.encodeQueueUpload(task.remotePath))
                peerOut.flush()

                val offer = withTimeout(90_000L) { offerDeferred.await() }
                offer.peerOut.write(
                    SlskBinaryCodec.encodeTransferResponse(
                        token = offer.token,
                        allowed = true,
                        sizeOrReason = null,
                    )
                )
                offer.peerOut.flush()

                val fileToken = tokenGen.incrementAndGet()
                val fileSocket = openPeerConnection(task.username, "F", overrideToken = fileToken)
                try {
                    val fIn = BufferedInputStream(fileSocket.getInputStream())
                    val fOut = BufferedOutputStream(fileSocket.getOutputStream())

                    val ticketBuf = ByteArray(4)
                    DataInputStream(fIn).readFully(ticketBuf)

                    val startOffset = if (destinationPartFile.exists()) destinationPartFile.length() else 0L
                    fOut.write(SlskBinaryCodec.encodeLongLe(startOffset))
                    fOut.flush()

                    val totalExpected = if (offer.sizeBytes > 0L) offer.sizeBytes else task.totalBytes
                    destinationPartFile.parentFile?.mkdirs()

                    RandomAccessFile(destinationPartFile, "rw").use { raf ->
                        raf.seek(startOffset)
                        val buf = ByteArray(32 * 1024)
                        var received = startOffset
                        while (received < totalExpected || totalExpected == 0L) {
                            val read = fIn.read(buf)
                            if (read <= 0) break
                            raf.write(buf, 0, read)
                            received += read
                            onProgress(received, totalExpected, null)
                        }
                    }

                    if (totalExpected > 0L && destinationPartFile.length() < totalExpected) {
                        throw IllegalStateException(
                            "Connection dropped at ${destinationPartFile.length()}/$totalExpected bytes (resumable)"
                        )
                    }
                } finally {
                    runCatching { fileSocket.close() }
                }
            } finally {
                activeTransferRequests.remove(offerKey)
                readerJob.cancel()
                runCatching { peerSocket.close() }
            }
            destinationPartFile
        }
    }

    override suspend fun cancelRemoteTransfer(task: SeekDownloadTask) {
        activeTransferRequests.remove("${task.username}:${task.remotePath}")?.cancel()
    }

    private suspend fun openPeerConnection(
        username: String,
        type: String,
        overrideToken: Int? = null,
    ): Socket {
        val addrDeferred = CompletableDeferred<PeerAddressResult>()
        pendingPeerAddresses[username] = addrDeferred
        writeServerPacket(SlskBinaryCodec.encodeGetPeerAddress(username))
        val addr = withTimeout(10_000L) { addrDeferred.await() }

        val token = overrideToken ?: tokenGen.incrementAndGet()
        if (addr.port > 0 && addr.ip != "0.0.0.0") {
            val direct = runCatching {
                val s = Socket()
                s.connect(InetSocketAddress(addr.ip, addr.port), 6_000)
                val out = BufferedOutputStream(s.getOutputStream())
                out.write(SlskBinaryCodec.encodePeerInit(currentUsername, type, token))
                out.flush()
                s
            }.getOrNull()
            if (direct != null) return direct
        }

        val incomingDeferred = CompletableDeferred<Socket>()
        pendingIncomingSockets[token] = incomingDeferred
        writeServerPacket(SlskBinaryCodec.encodeConnectToPeer(token, username, type))
        return try {
            withTimeout(15_000L) { incomingDeferred.await() }
        } finally {
            pendingIncomingSockets.remove(token)
        }
    }

    private fun startPeerListenerIfNeeded() {
        if (listenServerSocket != null && !listenServerSocket!!.isClosed) return
        val ss = ServerSocket(0)
        listenServerSocket = ss
        listenPort = ss.localPort
        scope.launch {
            while (isActive && !ss.isClosed) {
                val client = runCatching { ss.accept() }.getOrNull() ?: break
                scope.launch { handleIncomingPeerSocket(client) }
            }
        }
    }

    private suspend fun handleIncomingPeerSocket(socket: Socket) {
        runCatching {
            val inp = BufferedInputStream(socket.getInputStream())
            val out = BufferedOutputStream(socket.getOutputStream())
            val initPayload = readFramedPayload(inp) ?: run {
                socket.close()
                return
            }
            val r = LittleEndianReader(initPayload)
            when (r.readByte()) {
                SlskBinaryCodec.PEER_INIT_PIERCE_FIREWALL -> {
                    val token = r.readInt()
                    val waiter = pendingIncomingSockets.remove(token)
                    if (waiter != null) {
                        waiter.complete(socket)
                    } else {
                        socket.close()
                    }
                }
                SlskBinaryCodec.PEER_INIT_PEER -> {
                    val username = r.readString()
                    val type = r.readString()
                    r.readInt() // token
                    if (type == "P") {
                        while (true) {
                            val payload = readFramedPayload(inp) ?: break
                            handlePeerMessage(username, payload, socket, out)
                        }
                    }
                    socket.close()
                }
                else -> socket.close()
            }
        }
    }

    private suspend fun handlePeerMessage(
        username: String,
        payload: ByteArray,
        socket: Socket,
        out: OutputStream,
        onQueueUpdate: ((Int) -> Unit)? = null,
    ) {
        if (payload.size < 4) return
        val r = LittleEndianReader(payload)
        when (r.readInt()) {
            SlskBinaryCodec.PEER_FILE_SEARCH_RESPONSE -> {
                val parsed = SlskBinaryCodec.decodePeerSearchResponse(payload)
                activeSearchCollectors[parsed.token]?.addAll(parsed.results)
            }
            SlskBinaryCodec.PEER_SHARED_FILE_LIST_REQUEST -> {
                val prefs = preferencesRepository.preferences.first()
                val dirs = if (prefs.shareEnabled) buildSharedDirMap() else emptyMap()
                out.write(SlskBinaryCodec.encodeSharedFileListResponse(dirs))
                out.flush()
            }
            SlskBinaryCodec.PEER_TRANSFER_REQUEST -> {
                val direction = r.readInt()
                val token = r.readInt()
                val filename = r.readString()
                val size = if (direction == 1 && r.remaining() >= 8) r.readLong() else 0L
                if (direction == 1) {
                    val key = "$username:$filename"
                    activeTransferRequests[key]?.complete(
                        IncomingTransferOffer(token, filename, size, socket, out)
                    )
                }
            }
            SlskBinaryCodec.PEER_PLACE_IN_QUEUE_RESPONSE -> {
                r.readString()
                val place = r.readInt()
                onQueueUpdate?.invoke(place)
            }
            SlskBinaryCodec.PEER_UPLOAD_DENIED -> {
                val filename = r.readString()
                val reason = r.readString()
                activeTransferRequests["$username:$filename"]?.completeExceptionally(
                    IllegalStateException("Upload denied: $reason")
                )
            }
            SlskBinaryCodec.PEER_UPLOAD_FAILED -> {
                val filename = r.readString()
                activeTransferRequests["$username:$filename"]?.completeExceptionally(
                    IllegalStateException("Peer upload failed")
                )
            }
            else -> Unit
        }
    }

    private suspend fun readServerLoop(inp: InputStream) {
        try {
            while (true) {
                val payload = readFramedPayload(inp) ?: break
                if (payload.size < 4) continue
                when (LittleEndianReader(payload).readInt()) {
                    SlskBinaryCodec.SVR_LOGIN -> {
                        val res = SlskBinaryCodec.decodeLoginResponse(payload)
                        loginDeferred?.complete(res)
                    }
                    SlskBinaryCodec.SVR_GET_PEER_ADDRESS -> {
                        val res = SlskBinaryCodec.decodeGetPeerAddress(payload)
                        pendingPeerAddresses.remove(res.username)?.complete(res)
                    }
                    SlskBinaryCodec.SVR_CONNECT_TO_PEER -> {
                        val ev = SlskBinaryCodec.decodeConnectToPeer(payload)
                        scope.launch { handleReverseConnectToPeer(ev) }
                    }
                    SlskBinaryCodec.SVR_CANT_CONNECT_TO_PEER -> {
                        val r = LittleEndianReader(payload)
                        r.readInt()
                        val token = r.readInt()
                        pendingIncomingSockets.remove(token)?.completeExceptionally(
                            IllegalStateException("Peer unreachable (CantConnectToPeer)")
                        )
                    }
                }
            }
        } catch (_: Throwable) {
            if (_connectionState.value is SeekConnectionState.Connected) {
                _connectionState.value = SeekConnectionState.Disconnected
            }
        }
    }

    private suspend fun handleReverseConnectToPeer(ev: ConnectToPeerEvent) {
        if (ev.ip == "0.0.0.0" || ev.port <= 0) return
        runCatching {
            val s = Socket()
            s.connect(InetSocketAddress(ev.ip, ev.port), 6_000)
            val out = BufferedOutputStream(s.getOutputStream())
            out.write(SlskBinaryCodec.encodePierceFirewall(ev.token))
            out.flush()
            if (ev.connectionType == "P") {
                val inp = BufferedInputStream(s.getInputStream())
                while (true) {
                    val payload = readFramedPayload(inp) ?: break
                    handlePeerMessage(ev.username, payload, s, out)
                }
            }
            s.close()
        }
    }

    private suspend fun writeServerPacket(packet: ByteArray) = writeMutex.withLock {
        val out = serverOut ?: throw IllegalStateException("Server stream not open")
        out.write(packet)
        out.flush()
    }

    private fun readFramedPayload(inp: InputStream): ByteArray? {
        val dis = DataInputStream(inp)
        val lenBytes = ByteArray(4)
        val firstRead = inp.read(lenBytes)
        if (firstRead < 0) return null
        var filled = firstRead
        while (filled < 4) {
            val r = inp.read(lenBytes, filled, 4 - filled)
            if (r < 0) return null
            filled += r
        }
        val length = LittleEndianReader(lenBytes).readInt()
        require(length in 1..SlskBinaryCodec.MAX_MESSAGE_BYTES) {
            "Rejected Soulseek packet with unsafe length: $length"
        }
        val payload = ByteArray(length)
        dis.readFully(payload)
        return payload
    }

    private suspend fun countSharedFiles(): Pair<Int, Int> {
        val dirs = buildSharedDirMap()
        return dirs.size to dirs.values.sumOf { it.size }
    }

    private suspend fun buildSharedDirMap(): Map<String, List<SharedFileMeta>> {
        val tracks = localLibraryDao.getAllTracksSnapshot()
        return tracks.groupBy { "${it.albumArtist}\\${it.album}" }
            .mapValues { (_, list) ->
                list.map { tr ->
                    val ext = tr.formatLabel.substringBefore(' ').lowercase().ifBlank { "mp3" }
                    SharedFileMeta(
                        fileName = "${tr.title}.$ext",
                        sizeBytes = tr.fileSizeBytes,
                        extension = ext,
                    )
                }
            }
    }

    private fun closeServerSocket() {
        runCatching { serverSocket?.close() }
        serverSocket = null
        serverOut = null
    }
}
