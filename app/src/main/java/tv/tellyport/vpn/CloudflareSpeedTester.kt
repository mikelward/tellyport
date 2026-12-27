package tv.tellyport.vpn

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import tv.tellyport.log.TellyportLog
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.coroutines.coroutineContext
import kotlin.math.abs
import kotlin.math.ceil

enum class SpeedTestStage {
    LATENCY,
    DOWNLOAD,
    UPLOAD
}

data class SpeedTestProgress(
    val stage: SpeedTestStage,
    val latencyMs: Double? = null,
    val jitterMs: Double? = null,
    val downloadMbps: Double? = null,
    val uploadMbps: Double? = null,
    /** Normalized progress within [stage] in `0f..1f`. */
    val phaseProgress: Float = 0f,
    /** Estimated seconds remaining for the full speed test, or null if unknown. */
    val estimatedRemainingSeconds: Int? = null
)

enum class SpeedQualityTier {
    EIGHT_K,
    FOUR_K,
    HD,
    SLOW
}

data class SpeedTestResult(
    val latencyMs: Double,
    val jitterMs: Double,
    val downloadMbps: Double,
    val uploadMbps: Double? = null
) {
    /** Recommended streaming thresholds (Netflix / Disney+ / Prime / YouTube): 5 / 25 / 50 Mbps. */
    val supportsHd: Boolean get() = downloadMbps >= HD_MIN_MBPS
    val supports4k: Boolean get() = downloadMbps >= FOUR_K_MIN_MBPS
    val supports8k: Boolean get() = downloadMbps >= EIGHT_K_MIN_MBPS

    val bestQuality: SpeedQualityTier
        get() = bestQualityForDownload(downloadMbps)

    companion object {
        const val HD_MIN_MBPS = 5.0
        const val FOUR_K_MIN_MBPS = 25.0
        const val EIGHT_K_MIN_MBPS = 50.0

        fun bestQualityForDownload(downloadMbps: Double): SpeedQualityTier = when {
            downloadMbps >= EIGHT_K_MIN_MBPS -> SpeedQualityTier.EIGHT_K
            downloadMbps >= FOUR_K_MIN_MBPS -> SpeedQualityTier.FOUR_K
            downloadMbps >= HD_MIN_MBPS -> SpeedQualityTier.HD
            else -> SpeedQualityTier.SLOW
        }
    }
}

sealed class SpeedTestState {
    data object Idle : SpeedTestState()
    data class Running(val progress: SpeedTestProgress) : SpeedTestState()
    data class Done(val result: SpeedTestResult) : SpeedTestState()
    data class Failed(val message: String) : SpeedTestState()
}

interface ConnectionSpeedTester {
    suspend fun run(onProgress: (SpeedTestProgress) -> Unit): SpeedTestResult
}

/**
 * Strictly on-demand HTTPS speed test against Cloudflare's global edge (`speed.cloudflare.com`),
 * using plain [HttpURLConnection] with zero extra dependencies. Measures median latency & jitter,
 * download Mbps, and upload Mbps over whichever connection is active (VPN tunnel or direct).
 *
 * Sends no profile data, keys, or device identifiers, and never logs the user's IP.
 */
class CloudflareSpeedTester(
    private val baseUrl: String = DEFAULT_BASE_URL,
    private val timeoutMs: Int = DEFAULT_TIMEOUT_MS,
    private val latencySamples: Int = DEFAULT_LATENCY_SAMPLES,
    private val downloadBytesPlan: List<Long> = DEFAULT_DOWNLOAD_PLAN,
    private val uploadBytesPlan: List<Int> = DEFAULT_UPLOAD_PLAN,
    private val phaseBudgetMs: Long = DEFAULT_PHASE_BUDGET_MS,
    private val warmupMs: Long = DEFAULT_WARMUP_MS,
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
    private val nowNanos: () -> Long = System::nanoTime
) : ConnectionSpeedTester {

    override suspend fun run(onProgress: (SpeedTestProgress) -> Unit): SpeedTestResult = withContext(ioDispatcher) {
        TellyportLog.event("speedtest: started")
        val initialTransferEstimateMs = (phaseBudgetMs * 2L).coerceAtLeast(2_000L)
        onProgress(
            SpeedTestProgress(
                stage = SpeedTestStage.LATENCY,
                phaseProgress = 0f,
                estimatedRemainingSeconds = msToEtaSeconds(1_000L + initialTransferEstimateMs)
            )
        )
        val (latencyMs, jitterMs) = measureLatency { phaseFraction, remainingLatMs ->
            onProgress(
                SpeedTestProgress(
                    stage = SpeedTestStage.LATENCY,
                    phaseProgress = phaseFraction,
                    estimatedRemainingSeconds = msToEtaSeconds(remainingLatMs + initialTransferEstimateMs)
                )
            )
        }

        val downloadStartNanos = nowNanos()
        onProgress(
            SpeedTestProgress(
                stage = SpeedTestStage.DOWNLOAD,
                latencyMs = latencyMs,
                jitterMs = jitterMs,
                phaseProgress = 0f,
                estimatedRemainingSeconds = msToEtaSeconds(initialTransferEstimateMs)
            )
        )
        val downloadMbps = measureDownload { liveMbps, phaseFraction, remainingDlMs ->
            val elapsedDlMs = ((nowNanos() - downloadStartNanos) / 1_000_000L).coerceAtLeast(0L)
            val estUploadMs = (elapsedDlMs + remainingDlMs).coerceIn(2_000L, phaseBudgetMs)
            onProgress(
                SpeedTestProgress(
                    stage = SpeedTestStage.DOWNLOAD,
                    latencyMs = latencyMs,
                    jitterMs = jitterMs,
                    downloadMbps = liveMbps,
                    phaseProgress = phaseFraction,
                    estimatedRemainingSeconds = msToEtaSeconds(remainingDlMs + estUploadMs)
                )
            )
        }
        val downloadElapsedMs = ((nowNanos() - downloadStartNanos) / 1_000_000L).coerceIn(2_000L, phaseBudgetMs)

        onProgress(
            SpeedTestProgress(
                stage = SpeedTestStage.UPLOAD,
                latencyMs = latencyMs,
                jitterMs = jitterMs,
                downloadMbps = downloadMbps,
                phaseProgress = 0f,
                estimatedRemainingSeconds = msToEtaSeconds(downloadElapsedMs)
            )
        )
        val uploadMbps = try {
            measureUpload { liveMbps, phaseFraction, remainingUlMs ->
                onProgress(
                    SpeedTestProgress(
                        stage = SpeedTestStage.UPLOAD,
                        latencyMs = latencyMs,
                        jitterMs = jitterMs,
                        downloadMbps = downloadMbps,
                        uploadMbps = liveMbps,
                        phaseProgress = phaseFraction,
                        estimatedRemainingSeconds = msToEtaSeconds(remainingUlMs)
                    )
                )
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            TellyportLog.failure(e, "speedtest: upload phase failed; keeping download measurement")
            null
        }

        SpeedTestResult(
            latencyMs = latencyMs,
            jitterMs = jitterMs,
            downloadMbps = downloadMbps,
            uploadMbps = uploadMbps
        )
    }

    private suspend fun measureLatency(
        onSample: (phaseProgress: Float, remainingMs: Long) -> Unit
    ): Pair<Double, Double> {
        val url = "${baseUrl.trimEnd('/')}/__down?bytes=0"
        val totalSamples = latencySamples.coerceAtLeast(1)
        var forceFreshConnection = false
        // Warm up TCP/TLS once before sampling so handshake latency doesn't skew ping.
        // Continuing on failure is safe because the measured probes below will surface any persistent error.
        runCatching { pingOnce(url, forceFreshConnection = false) }.onFailure {
            if (it is CancellationException) throw it
            forceFreshConnection = true
            TellyportLog.failure(it, "speedtest: latency warm-up failed; continuing to measured probes")
        }

        val samples = mutableListOf<Double>()
        var consecutiveFailures = 0
        var lastError: IOException? = null
        repeat(totalSamples) { index ->
            coroutineContext.ensureActive()
            val sampleMs = try {
                pingOnce(url, forceFreshConnection = forceFreshConnection).also {
                    forceFreshConnection = false
                    consecutiveFailures = 0
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: IOException) {
                lastError = e
                consecutiveFailures++
                forceFreshConnection = true
                TellyportLog.failure(e, "speedtest: latency probe %d/%d failed", index + 1, totalSamples)
                if (samples.isEmpty() && consecutiveFailures >= MAX_INITIAL_LATENCY_FAILURES) {
                    throw e
                }
                null
            }
            if (sampleMs != null) {
                samples += sampleMs
            }
            val done = index + 1
            val avgMs = if (samples.isNotEmpty()) samples.average().coerceAtLeast(1.0) else 250.0
            val remainingMs = ((totalSamples - done) * avgMs).toLong().coerceAtLeast(0L)
            onSample(done.toFloat() / totalSamples.toFloat(), remainingMs)
        }
        if (samples.isEmpty()) {
            throw lastError ?: IOException("Speed test latency probes failed")
        }
        TellyportLog.event("speedtest: latency done (%d/%d samples)", samples.size, totalSamples)
        val sorted = samples.sorted()
        val median = if (sorted.size % 2 == 1) {
            sorted[sorted.size / 2]
        } else {
            (sorted[sorted.size / 2 - 1] + sorted[sorted.size / 2]) / 2.0
        }
        val jitter = if (samples.size < 2) {
            0.0
        } else {
            samples.zipWithNext { a, b -> abs(b - a) }.average()
        }
        return median to jitter
    }

    private suspend fun pingOnce(urlString: String, forceFreshConnection: Boolean = false): Double {
        var conn: HttpURLConnection? = null
        try {
            val start = nowNanos()
            conn = (URL(urlString).openConnection() as HttpURLConnection).apply {
                requestMethod = "GET"
                connectTimeout = timeoutMs
                readTimeout = timeoutMs
                instanceFollowRedirects = false
                setRequestProperty("Cache-Control", "no-store")
                if (forceFreshConnection) {
                    setRequestProperty("Connection", "close")
                }
            }
            val activeConn = conn
            return withConnectionWatchdog(activeConn, timeoutMs.toLong()) {
                val code = activeConn.responseCode
                if (code !in 200..299) {
                    throw IOException("Speed test latency probe returned HTTP $code")
                }
                activeConn.inputStream.use { input ->
                    val sink = ByteArray(1024)
                    while (input.read(sink) != -1) {
                        // Drain tiny response so keep-alive connection can be reused.
                    }
                }
                (nowNanos() - start) / 1_000_000.0
            }
        } finally {
            conn?.disconnect()
        }
    }

    private suspend fun measureDownload(
        onLiveProgress: (liveMbps: Double, phaseProgress: Float, remainingMs: Long) -> Unit
    ): Double {
        val buffer = ByteArray(BUFFER_SIZE)
        var phaseStart = nowNanos()
        val budgetNanos = phaseBudgetMs * 1_000_000L
        val warmupNanos = warmupMs.coerceAtLeast(0L) * 1_000_000L
        val plannedBytes = downloadBytesPlan.sum().coerceAtLeast(1L)
        var totalBytes = 0L
        var totalTransferNanos = 0L
        var steadyBytes = 0L
        var steadyTransferNanos = 0L
        var chunksCompleted = 0
        var lastEmitNanos = phaseStart
        var retriedZeroBytes = false
        var forceFreshConnection = false

        var chunkIndex = 0
        while (chunkIndex < downloadBytesPlan.size) {
            coroutineContext.ensureActive()
            if (nowNanos() - phaseStart >= budgetNanos && totalBytes > 0L) break

            val chunkBytes = downloadBytesPlan[chunkIndex]
            var conn: HttpURLConnection? = null
            var reqStart = 0L
            var reqBytes = 0L
            var reqSteadyStart = -1L
            var reqSteadyBytes = 0L
            var retrying = false
            try {
                val url = URL("${baseUrl.trimEnd('/')}/__down?bytes=$chunkBytes")
                conn = (url.openConnection() as HttpURLConnection).apply {
                    requestMethod = "GET"
                    connectTimeout = timeoutMs
                    readTimeout = timeoutMs
                    instanceFollowRedirects = false
                    setRequestProperty("Cache-Control", "no-store")
                    if (forceFreshConnection) {
                        setRequestProperty("Connection", "close")
                    }
                }
                val activeConn = conn
                val remainingBudgetMs = ((budgetNanos - (nowNanos() - phaseStart)) / 1_000_000L).coerceAtLeast(1L)
                withConnectionWatchdog(activeConn, remainingBudgetMs) {
                    val code = activeConn.responseCode
                    if (code !in 200..299) {
                        throw IOException("Speed test download returned HTTP $code")
                    }
                    reqStart = nowNanos()
                    activeConn.inputStream.use { input ->
                        while (true) {
                            coroutineContext.ensureActive()
                            val read = input.read(buffer)
                            if (read == -1) break
                            totalBytes += read
                            reqBytes += read
                            val now = nowNanos()
                            if (warmupNanos > 0L && now - reqStart >= warmupNanos) {
                                if (reqSteadyStart < 0L) {
                                    reqSteadyStart = now
                                } else {
                                    reqSteadyBytes += read
                                }
                            }
                            if (now - lastEmitNanos >= PROGRESS_INTERVAL_NANOS) {
                                val live = currentMbps(
                                    totalBytes = totalBytes,
                                    totalTransferNanos = totalTransferNanos + (now - reqStart),
                                    steadyBytes = steadyBytes + reqSteadyBytes,
                                    steadyTransferNanos = if (reqSteadyStart >= 0L) {
                                        steadyTransferNanos + (now - reqSteadyStart)
                                    } else {
                                        steadyTransferNanos
                                    }
                                )
                                val (frac, remMs) = estimatePhaseProgressAndRemainingMs(
                                    bytesDone = totalBytes,
                                    plannedBytes = plannedBytes,
                                    elapsedNanos = now - phaseStart,
                                    budgetNanos = budgetNanos
                                )
                                if (live > 0.0) onLiveProgress(live, frac, remMs)
                                lastEmitNanos = now
                            }
                            if (now - phaseStart >= budgetNanos) break
                        }
                    }
                }
                forceFreshConnection = false
                if (reqBytes > 0L) chunksCompleted++
            } catch (e: IOException) {
                if (totalBytes > 0L) {
                    TellyportLog.failure(e, "speedtest: download chunk %d failed; keeping partial measurement", chunkIndex + 1)
                    break
                }
                if (!retriedZeroBytes) {
                    retriedZeroBytes = true
                    forceFreshConnection = true
                    retrying = true
                    phaseStart = nowNanos()
                    lastEmitNanos = phaseStart
                    TellyportLog.failure(e, "speedtest: download chunk %d failed with 0 bytes; retrying on fresh connection", chunkIndex + 1)
                } else {
                    TellyportLog.failure(e, "speedtest: download chunk %d failed after retry", chunkIndex + 1)
                    throw e
                }
            } finally {
                if (reqBytes > 0L && reqStart > 0L) {
                    val reqEnd = nowNanos()
                    totalTransferNanos += (reqEnd - reqStart).coerceAtLeast(1L)
                    if (reqSteadyStart >= 0L && reqSteadyBytes > 0L) {
                        steadyBytes += reqSteadyBytes
                        steadyTransferNanos += (reqEnd - reqSteadyStart).coerceAtLeast(1L)
                    }
                    val (frac, remMs) = estimatePhaseProgressAndRemainingMs(
                        bytesDone = totalBytes,
                        plannedBytes = plannedBytes,
                        elapsedNanos = reqEnd - phaseStart,
                        budgetNanos = budgetNanos
                    )
                    val live = currentMbps(totalBytes, totalTransferNanos, steadyBytes, steadyTransferNanos)
                    if (live > 0.0) onLiveProgress(live, frac, remMs)
                }
                conn?.disconnect()
            }
            if (!retrying) {
                chunkIndex++
            }
        }

        if (totalBytes <= 0L || totalTransferNanos <= 0L) {
            throw IOException("Speed test download received no data")
        }
        TellyportLog.event("speedtest: download done (%d/%d chunks)", chunksCompleted, downloadBytesPlan.size)
        return currentMbps(totalBytes, totalTransferNanos, steadyBytes, steadyTransferNanos)
    }

    private suspend fun measureUpload(
        onLiveProgress: (liveMbps: Double, phaseProgress: Float, remainingMs: Long) -> Unit
    ): Double {
        val payload = ByteArray(BUFFER_SIZE)
        val phaseStart = nowNanos()
        val budgetNanos = phaseBudgetMs * 1_000_000L
        val plannedBytes = uploadBytesPlan.sumOf { it.toLong() }.coerceAtLeast(1L)
        var totalBytes = 0L
        var totalTransferNanos = 0L
        var steadyBytes = 0L
        var steadyTransferNanos = 0L
        var chunksCompleted = 0
        var lastEmitNanos = phaseStart

        for ((chunkIndex, chunkBytes) in uploadBytesPlan.withIndex()) {
            coroutineContext.ensureActive()
            if (nowNanos() - phaseStart >= budgetNanos && totalBytes > 0L) break

            var conn: HttpURLConnection? = null
            var reqStart = 0L
            var reqBytes = 0L
            var succeeded = false
            try {
                val url = URL("${baseUrl.trimEnd('/')}/__up")
                conn = (url.openConnection() as HttpURLConnection).apply {
                    requestMethod = "POST"
                    doOutput = true
                    connectTimeout = timeoutMs
                    readTimeout = timeoutMs
                    instanceFollowRedirects = false
                    // Chunked streaming lets us stop cleanly as soon as the upload phase budget
                    // expires, rather than stalling on a slow uplink until a full chunk completes.
                    setChunkedStreamingMode(BUFFER_SIZE)
                    setRequestProperty("Content-Type", "application/octet-stream")
                    setRequestProperty("Cache-Control", "no-store")
                }
                val activeConn = conn
                val remainingBudgetMs = ((budgetNanos - (nowNanos() - phaseStart)) / 1_000_000L).coerceAtLeast(1L)
                var budgetExceeded = false
                withConnectionWatchdog(activeConn, remainingBudgetMs) {
                    reqStart = nowNanos()
                    var remaining = chunkBytes
                    activeConn.outputStream.use { out ->
                        while (remaining > 0) {
                            coroutineContext.ensureActive()
                            val toWrite = minOf(remaining, payload.size)
                            out.write(payload, 0, toWrite)
                            remaining -= toWrite
                            reqBytes += toWrite
                            val now = nowNanos()
                            if (now - lastEmitNanos >= PROGRESS_INTERVAL_NANOS) {
                                val elapsed = totalTransferNanos + (now - reqStart)
                                val (frac, remMs) = estimatePhaseProgressAndRemainingMs(
                                    bytesDone = totalBytes + reqBytes,
                                    plannedBytes = plannedBytes,
                                    elapsedNanos = now - phaseStart,
                                    budgetNanos = budgetNanos
                                )
                                if (elapsed > 0L) {
                                    onLiveProgress(bytesToMbps(totalBytes + reqBytes, elapsed), frac, remMs)
                                }
                                lastEmitNanos = now
                            }
                            if (now - phaseStart >= budgetNanos) {
                                budgetExceeded = true
                                break
                            }
                        }
                        out.flush()
                    }
                    val code = activeConn.responseCode
                    if (code !in 200..299) {
                        throw IOException("Speed test upload returned HTTP $code")
                    }
                    runCatching { activeConn.inputStream.use { it.readBytes() } }
                        .onFailure { TellyportLog.event("speedtest: ignoring upload response drain error") }
                    succeeded = true
                }
                if (budgetExceeded) break
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                if (totalBytes > 0L) {
                    TellyportLog.failure(e, "speedtest: upload chunk failed; keeping partial measurement")
                    break
                }
                throw e
            } finally {
                if (succeeded && reqBytes > 0L && reqStart > 0L) {
                    val reqEnd = nowNanos()
                    val reqDuration = (reqEnd - reqStart).coerceAtLeast(1L)
                    totalBytes += reqBytes
                    totalTransferNanos += reqDuration
                    // Time uploads by whole chunks (write() buffers locally, so mid-write timestamps
                    // undercount bytes after warm-up). Exclude the first small chunk as warm-up once
                    // at least one larger steady-state chunk has also completed.
                    if (chunkIndex > 0) {
                        steadyBytes += reqBytes
                        steadyTransferNanos += reqDuration
                    }
                    chunksCompleted++
                    val (frac, remMs) = estimatePhaseProgressAndRemainingMs(
                        bytesDone = totalBytes,
                        plannedBytes = plannedBytes,
                        elapsedNanos = reqEnd - phaseStart,
                        budgetNanos = budgetNanos
                    )
                    onLiveProgress(
                        currentMbps(totalBytes, totalTransferNanos, steadyBytes, steadyTransferNanos),
                        frac,
                        remMs
                    )
                }
                conn?.disconnect()
            }
        }

        if (totalBytes <= 0L || totalTransferNanos <= 0L) {
            throw IOException("Speed test upload sent no data")
        }
        TellyportLog.event("speedtest: upload done (%d/%d chunks)", chunksCompleted, uploadBytesPlan.size)
        return if (chunksCompleted > 1 && steadyBytes > 0L && steadyTransferNanos > 0L) {
            bytesToMbps(steadyBytes, steadyTransferNanos)
        } else {
            bytesToMbps(totalBytes, totalTransferNanos)
        }
    }

    /**
     * Enforces [remainingBudgetMs] (plus [WATCHDOG_GRACE_MS] so an ordinary transfer hitting the
     * loop budget can close cleanly) and immediate disconnect when cancellation begins, unblocking
     * any stalled socket read or write.
     */
    private suspend fun <T> withConnectionWatchdog(
        conn: HttpURLConnection,
        remainingBudgetMs: Long,
        block: suspend () -> T
    ): T = coroutineScope {
        val completed = AtomicBoolean(false)
        val watchdogFired = AtomicBoolean(false)
        val watchdog = launch(Dispatchers.Default, start = CoroutineStart.UNDISPATCHED) {
            try {
                delay(remainingBudgetMs.coerceAtLeast(1L) + WATCHDOG_GRACE_MS)
                watchdogFired.set(true)
                // Safe to ignore disconnect errors on an already-closed socket; log for diagnostics.
                runCatching { conn.disconnect() }
                    .onFailure { TellyportLog.event("speedtest: disconnect on budget expiry failed") }
            } catch (e: CancellationException) {
                if (!completed.get()) {
                    // Parent was canceled while the blocking socket call is still running:
                    // disconnect immediately so the IO thread unblocks without waiting for timeout.
                    runCatching { conn.disconnect() }
                        .onFailure { TellyportLog.event("speedtest: disconnect on cancel failed") }
                }
                throw e
            }
        }
        try {
            block()
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            if (watchdogFired.get()) {
                throw IOException("Speed test transfer timed out", e)
            }
            throw e
        } finally {
            completed.set(true)
            watchdog.cancel()
        }
    }

    private fun currentMbps(
        totalBytes: Long,
        totalTransferNanos: Long,
        steadyBytes: Long,
        steadyTransferNanos: Long
    ): Double = if (steadyBytes > 0L && steadyTransferNanos > 0L) {
        bytesToMbps(steadyBytes, steadyTransferNanos)
    } else {
        bytesToMbps(totalBytes, totalTransferNanos)
    }

    private fun estimatePhaseProgressAndRemainingMs(
        bytesDone: Long,
        plannedBytes: Long,
        elapsedNanos: Long,
        budgetNanos: Long
    ): Pair<Float, Long> {
        val elapsedMs = (elapsedNanos / 1_000_000L).coerceAtLeast(1L)
        val budgetMs = (budgetNanos / 1_000_000L).coerceAtLeast(1L)
        val elapsedFrac = (elapsedMs.toFloat() / budgetMs.toFloat()).coerceIn(0f, 1f)
        val bytesFrac = (bytesDone.toFloat() / plannedBytes.coerceAtLeast(1L).toFloat()).coerceIn(0f, 1f)
        val progress = maxOf(elapsedFrac, bytesFrac).coerceIn(0f, 1f)
        val budgetRemMs = (budgetMs - elapsedMs).coerceAtLeast(0L)
        val bytesRemMs = if (bytesFrac >= 0.05f) {
            (((1f - bytesFrac) / bytesFrac) * elapsedMs).toLong().coerceAtLeast(0L)
        } else {
            budgetRemMs
        }
        return progress to minOf(budgetRemMs, bytesRemMs)
    }

    private fun msToEtaSeconds(remainingMs: Long): Int =
        ceil(remainingMs.coerceAtLeast(1L) / 1_000.0).toInt().coerceAtLeast(1)

    companion object {
        const val DEFAULT_BASE_URL = "https://speed.cloudflare.com"
        const val DEFAULT_TIMEOUT_MS = 8_000
        const val DEFAULT_LATENCY_SAMPLES = 6
        const val DEFAULT_PHASE_BUDGET_MS = 8_000L
        const val DEFAULT_WARMUP_MS = 1_000L
        private const val MAX_INITIAL_LATENCY_FAILURES = 2
        private const val WATCHDOG_GRACE_MS = 3_000L
        private const val BUFFER_SIZE = 64 * 1024
        private const val PROGRESS_INTERVAL_NANOS = 250_000_000L
        val DEFAULT_DOWNLOAD_PLAN: List<Long> = listOf(1_000_000L, 10_000_000L, 25_000_000L)
        val DEFAULT_UPLOAD_PLAN: List<Int> = listOf(1_000_000, 5_000_000, 10_000_000)

        internal fun bytesToMbps(bytes: Long, elapsedNanos: Long): Double {
            if (bytes <= 0L || elapsedNanos <= 0L) return 0.0
            val seconds = elapsedNanos / 1_000_000_000.0
            return (bytes * 8.0) / seconds / 1_000_000.0
        }
    }
}
