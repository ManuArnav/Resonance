package com.resonance.core.data.network

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.sync.withPermit
import java.util.PriorityQueue
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicLong
import javax.inject.Inject
import javax.inject.Singleton
import kotlin.math.min

enum class ApiProvider(val minIntervalMs: Long, val maxConcurrency: Int) {
    MUSICBRAINZ(minIntervalMs = 1050L, maxConcurrency = 1),       // Max 1 req/sec per MusicBrainz rules
    COVER_ART_ARCHIVE(minIntervalMs = 250L, maxConcurrency = 2),  // Internet Archive polite spacing
    WIKIDATA_WIKIPEDIA(minIntervalMs = 200L, maxConcurrency = 2), // Wikimedia REST/EntityData
    DEEZER(minIntervalMs = 250L, maxConcurrency = 2),             // Keyless public metadata
    ITUNES(minIntervalMs = 3050L, maxConcurrency = 1),            // Max 1 req/3s per Apple ~20 rpm rule
    INTERNET_ARCHIVE(minIntervalMs = 400L, maxConcurrency = 2),   // Archive.org polite spacing
}

enum class RequestPriority(val rank: Int) {
    INTERACTIVE(0), // Currently open screen goes first
    USER_ACTION(1), // Explicit user refresh / search
    BACKGROUND(2),  // Background enrichment
}

class ApiRateLimitedException(
    val provider: ApiProvider,
    val statusCode: Int,
    val retryAfterSeconds: Long? = null,
    message: String = "HTTP $statusCode from $provider",
) : Exception(message)

@Singleton
class ApiRateLimiter @Inject constructor() {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val seqGenerator = AtomicLong(0L)
    private val inFlight = ConcurrentHashMap<String, CompletableDeferred<Any?>>()
    private val providerStates = ApiProvider.entries.associateWith { ProviderQueueState(it) }

    private data class QueuedJob(
        val priority: RequestPriority,
        val seq: Long,
        val signalReady: CompletableDeferred<Unit>,
    ) : Comparable<QueuedJob> {
        override fun compareTo(other: QueuedJob): Int {
            val pCmp = priority.rank.compareTo(other.priority.rank)
            return if (pCmp != 0) pCmp else seq.compareTo(other.seq)
        }
    }

    private inner class ProviderQueueState(val provider: ApiProvider) {
        val mutex = Mutex()
        val semaphore = Semaphore(provider.maxConcurrency)
        val queue = PriorityQueue<QueuedJob>()
        var nextAllowedAtMs = 0L
        var consecutiveErrors = 0
        var workerRunning = false

        fun enqueue(priority: RequestPriority): CompletableDeferred<Unit> {
            val ready = CompletableDeferred<Unit>()
            scope.launch {
                val shouldStart = mutex.withLock {
                    queue.add(QueuedJob(priority, seqGenerator.incrementAndGet(), ready))
                    if (!workerRunning) {
                        workerRunning = true
                        true
                    } else {
                        false
                    }
                }
                if (shouldStart) {
                    drainQueue()
                }
            }
            return ready
        }

        private fun drainQueue() {
            scope.launch {
                while (true) {
                    val waitMs = mutex.withLock {
                        if (queue.isEmpty()) {
                            workerRunning = false
                            return@launch
                        }
                        val now = System.currentTimeMillis()
                        (nextAllowedAtMs - now).coerceAtLeast(0L)
                    }
                    if (waitMs > 0L) delay(waitMs)

                    val nextJob = mutex.withLock {
                        if (queue.isEmpty()) {
                            workerRunning = false
                            null
                        } else {
                            val now = System.currentTimeMillis()
                            nextAllowedAtMs = maxOf(now, nextAllowedAtMs) + provider.minIntervalMs
                            queue.poll()
                        }
                    } ?: break

                    nextJob.signalReady.complete(Unit)
                }
            }
        }

        suspend fun recordSuccess() {
            mutex.withLock { consecutiveErrors = 0 }
        }

        suspend fun recordRateLimitOrError(retryAfterSec: Long?): Long {
            return mutex.withLock {
                consecutiveErrors = (consecutiveErrors + 1).coerceAtMost(5)
                val backoffMs = if (retryAfterSec != null && retryAfterSec > 0) {
                    retryAfterSec * 1000L
                } else {
                    min(30_000L, provider.minIntervalMs * (1L shl consecutiveErrors))
                }
                val target = System.currentTimeMillis() + backoffMs
                if (target > nextAllowedAtMs) nextAllowedAtMs = target
                backoffMs
            }
        }
    }

    /**
     * Executes [block] under [provider]'s rate-limited priority queue, coalescing duplicate
     * in-flight requests sharing [dedupeKey] and automatically backing off on 429/503 errors.
     */
    @Suppress("UNCHECKED_CAST")
    suspend fun <T> execute(
        provider: ApiProvider,
        dedupeKey: String,
        priority: RequestPriority = RequestPriority.INTERACTIVE,
        maxRetries: Int = 2,
        block: suspend () -> T,
    ): T {
        val fullKey = "${provider.name}:$dedupeKey"
        val existing = inFlight[fullKey]
        if (existing != null) {
            return existing.await() as T
        }

        val deferred = CompletableDeferred<Any?>()
        val raced = inFlight.putIfAbsent(fullKey, deferred)
        if (raced != null) {
            return raced.await() as T
        }

        try {
            val state = providerStates.getValue(provider)
            var attempt = 0
            while (true) {
                state.enqueue(priority).await()
                try {
                    val result = state.semaphore.withPermit {
                        block()
                    }
                    state.recordSuccess()
                    deferred.complete(result)
                    return result
                } catch (e: ApiRateLimitedException) {
                    if (attempt >= maxRetries) throw e
                    attempt++
                    state.recordRateLimitOrError(e.retryAfterSeconds)
                }
            }
        } catch (t: Throwable) {
            deferred.completeExceptionally(t)
            throw t
        } finally {
            inFlight.remove(fullKey, deferred)
        }
    }
}
