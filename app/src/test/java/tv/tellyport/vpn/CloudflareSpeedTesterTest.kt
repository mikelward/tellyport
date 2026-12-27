package tv.tellyport.vpn

import com.sun.net.httpserver.HttpServer
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.io.IOException
import java.net.InetSocketAddress
import java.util.concurrent.atomic.AtomicInteger

class CloudflareSpeedTesterTest {

    private lateinit var server: HttpServer
    private lateinit var baseUrl: String
    private val downCalls = AtomicInteger(0)
    private val upCalls = AtomicInteger(0)
    private val nextStatus = AtomicInteger(200)
    private val nextUploadStatus = AtomicInteger(200)
    private val failDownAfterCalls = AtomicInteger(Int.MAX_VALUE)
    private val failDownOnCalls = java.util.Collections.synchronizedSet(mutableSetOf<Int>())
    private val recordedDownConnectionHeaders = java.util.Collections.synchronizedList(mutableListOf<String?>())

    @Before
    fun setUp() {
        server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        server.createContext("/__down") { exchange ->
            val call = downCalls.incrementAndGet()
            recordedDownConnectionHeaders += exchange.requestHeaders.getFirst("Connection")
            val status = if (call > failDownAfterCalls.get() || call in failDownOnCalls) 503 else nextStatus.get()
            if (status != 200) {
                exchange.sendResponseHeaders(status, 0)
                exchange.close()
                return@createContext
            }
            val requested = exchange.requestURI.rawQuery
                ?.substringAfter("bytes=", "0")
                ?.toIntOrNull()
                ?.coerceIn(0, 1024 * 1024)
                ?: 0
            val payload = ByteArray(requested)
            exchange.sendResponseHeaders(200, payload.size.toLong())
            exchange.responseBody.use { it.write(payload) }
        }
        server.createContext("/__up") { exchange ->
            upCalls.incrementAndGet()
            val status = if (nextUploadStatus.get() != 200) nextUploadStatus.get() else nextStatus.get()
            exchange.requestBody.use { input ->
                val sink = ByteArray(16 * 1024)
                while (input.read(sink) != -1) {
                    // Drain upload body
                }
            }
            val reply = "ok".toByteArray(Charsets.UTF_8)
            exchange.sendResponseHeaders(status, if (status == 200) reply.size.toLong() else 0L)
            exchange.responseBody.use { if (status == 200) it.write(reply) }
        }
        server.start()
        baseUrl = "http://127.0.0.1:${server.address.port}"
    }

    @After
    fun tearDown() {
        server.stop(0)
    }

    @Test
    fun streamingResolutionThresholdsMatchHd4k8k() {
        val slow = SpeedTestResult(latencyMs = 20.0, jitterMs = 2.0, downloadMbps = 3.5, uploadMbps = 2.0)
        assertFalse(slow.supportsHd)
        assertFalse(slow.supports4k)
        assertFalse(slow.supports8k)
        assertEquals(SpeedQualityTier.SLOW, slow.bestQuality)

        val hdOnly = SpeedTestResult(latencyMs = 20.0, jitterMs = 2.0, downloadMbps = 12.0, uploadMbps = 5.0)
        assertTrue(hdOnly.supportsHd)
        assertFalse(hdOnly.supports4k)
        assertFalse(hdOnly.supports8k)
        assertEquals(SpeedQualityTier.HD, hdOnly.bestQuality)

        val upTo4k = SpeedTestResult(latencyMs = 20.0, jitterMs = 2.0, downloadMbps = 35.0, uploadMbps = 10.0)
        assertTrue(upTo4k.supportsHd)
        assertTrue(upTo4k.supports4k)
        assertFalse(upTo4k.supports8k)
        assertEquals(SpeedQualityTier.FOUR_K, upTo4k.bestQuality)

        val upTo8k = SpeedTestResult(latencyMs = 20.0, jitterMs = 2.0, downloadMbps = 65.0, uploadMbps = 20.0)
        assertTrue(upTo8k.supportsHd)
        assertTrue(upTo8k.supports4k)
        assertTrue(upTo8k.supports8k)
        assertEquals(SpeedQualityTier.EIGHT_K, upTo8k.bestQuality)
    }

    @Test
    fun runMeasuresLatencyDownloadAndUploadAndReportsStages() = runTest {
        val updates = mutableListOf<SpeedTestProgress>()
        val tester = CloudflareSpeedTester(
            baseUrl = baseUrl,
            latencySamples = 3,
            downloadBytesPlan = listOf(64 * 1024L, 128 * 1024L),
            uploadBytesPlan = listOf(64 * 1024, 128 * 1024)
        )

        val result = tester.run { progress -> updates += progress }

        assertTrue(result.latencyMs >= 0.0)
        assertTrue(result.jitterMs >= 0.0)
        assertTrue(result.downloadMbps > 0.0)
        assertTrue((result.uploadMbps ?: 0.0) > 0.0)
        assertEquals(
            listOf(SpeedTestStage.LATENCY, SpeedTestStage.DOWNLOAD, SpeedTestStage.UPLOAD),
            updates.map { it.stage }.distinct()
        )
        assertTrue(updates.all { it.phaseProgress in 0f..1f })
        assertTrue(updates.all { (it.estimatedRemainingSeconds ?: 0) >= 1 })
        assertTrue(updates.any { it.stage == SpeedTestStage.LATENCY && it.phaseProgress >= 1f })
        assertTrue(updates.any { it.stage == SpeedTestStage.DOWNLOAD && it.phaseProgress > 0f && it.jitterMs != null })
        assertTrue(updates.any { it.stage == SpeedTestStage.UPLOAD && it.phaseProgress > 0f && it.jitterMs != null })
        // 1 warm-up + 3 latency samples + 2 download chunks = 6
        assertEquals(6, downCalls.get())
        assertEquals(2, upCalls.get())
    }

    @Test
    fun runKeepsDownloadWhenUploadFails() = runTest {
        nextUploadStatus.set(429)
        val tester = CloudflareSpeedTester(
            baseUrl = baseUrl,
            latencySamples = 2,
            downloadBytesPlan = listOf(64 * 1024L),
            uploadBytesPlan = listOf(64 * 1024)
        )

        val result = tester.run { }

        assertTrue(result.downloadMbps > 0.0)
        assertNull(result.uploadMbps)
    }

    @Test
    fun runKeepsPartialDownloadWhenLaterChunkFails() = runTest {
        // 1 warm-up + 2 latency + 1st download chunk = 4 succeed; 2nd download chunk fails with 503.
        failDownAfterCalls.set(4)
        val tester = CloudflareSpeedTester(
            baseUrl = baseUrl,
            latencySamples = 2,
            downloadBytesPlan = listOf(64 * 1024L, 128 * 1024L),
            uploadBytesPlan = listOf(64 * 1024)
        )

        val result = tester.run { }

        assertTrue(result.downloadMbps > 0.0)
        assertTrue((result.uploadMbps ?: 0.0) > 0.0)
    }

    @Test
    fun runToleratesSingleDroppedLatencyProbe() = runTest {
        // Call 1 = warm-up, call 2 = probe 1 (ok), call 3 = probe 2 (fails), call 4 = another
        // warm-up, call 5 = probe 3 (ok), call 6 = download.
        failDownOnCalls += 3
        val tester = CloudflareSpeedTester(
            baseUrl = baseUrl,
            latencySamples = 3,
            downloadBytesPlan = listOf(64 * 1024L),
            uploadBytesPlan = listOf(64 * 1024)
        )

        val result = tester.run { }

        assertTrue(result.latencyMs >= 0.0)
        assertTrue(result.downloadMbps > 0.0)
        assertTrue((result.uploadMbps ?: 0.0) > 0.0)
        assertEquals(6, downCalls.get())
    }

    @Test
    fun runLeavesReconnectingOutOfJitterAfterDroppedLatencyProbe() = runTest {
        // Call 3 = probe 2 (fails), so call 4 opens a new connection: 2 seconds on this fake clock,
        // where every other ping takes 1 ms.
        failDownOnCalls += 3
        var clockNanos = 1_000_000_000L
        var reconnected = false
        val tester = CloudflareSpeedTester(
            baseUrl = baseUrl,
            latencySamples = 6,
            downloadBytesPlan = listOf(64 * 1024L),
            uploadBytesPlan = listOf(64 * 1024),
            nowNanos = {
                clockNanos += if (downCalls.get() == 4 && !reconnected) {
                    reconnected = true
                    2_000_000_000L
                } else {
                    1_000_000L
                }
                clockNanos
            }
        )

        val result = tester.run { }

        assertTrue(reconnected)
        assertEquals(1.0, result.latencyMs, 0.0)
        assertEquals(0.0, result.jitterMs, 0.0)
        assertTrue(recordedDownConnectionHeaders.take(8).none { it.equals("close", ignoreCase = true) })
    }

    @Test
    fun runStopsProbingLatencyOnceConnectionIsLost() = runTest {
        // Call 1 = warm-up, call 2 = probe 1 (ok), and nothing after that works.
        failDownAfterCalls.set(2)
        val tester = CloudflareSpeedTester(
            baseUrl = baseUrl,
            latencySamples = 6,
            downloadBytesPlan = listOf(64 * 1024L),
            uploadBytesPlan = listOf(64 * 1024)
        )

        var failed = false
        try {
            tester.run { }
        } catch (_: IOException) {
            failed = true
        }

        assertTrue(failed)
        // Two more probes, then the download and its one retry.
        assertEquals(6, downCalls.get())
    }

    @Test
    fun runRetriesFirstDownloadChunkOnZeroBytesFailure() = runTest {
        // Call 1 = warm-up, calls 2-3 = latency, call 4 = 1st download attempt (fails with 0 bytes),
        // call 5 = retry of 1st download chunk (succeeds).
        failDownOnCalls += 4
        val tester = CloudflareSpeedTester(
            baseUrl = baseUrl,
            latencySamples = 2,
            downloadBytesPlan = listOf(64 * 1024L),
            uploadBytesPlan = listOf(64 * 1024)
        )

        val result = tester.run { }

        assertTrue(result.downloadMbps > 0.0)
        assertTrue((result.uploadMbps ?: 0.0) > 0.0)
        assertEquals(5, downCalls.get())
        assertEquals("close", recordedDownConnectionHeaders[4]?.lowercase())
    }

    @Test(expected = IOException::class)
    fun runFailsWhenFirstDownloadChunkFailsAfterRetry() = runTest {
        // Calls 4 and 5 are both attempts for the 1st download chunk.
        failDownOnCalls += setOf(4, 5)
        val tester = CloudflareSpeedTester(
            baseUrl = baseUrl,
            latencySamples = 2,
            downloadBytesPlan = listOf(64 * 1024L),
            uploadBytesPlan = listOf(64 * 1024)
        )

        tester.run { }
    }

    @Test
    fun runExcludesSlowStartWarmupFromSteadyStateSpeed() = runTest {
        // Simulate a 1-second slow-start ramp followed by a faster steady-state phase using a fake clock.
        var clockNanos = 1_000_000_000L
        var downloadReadTicks = 0
        val tester = CloudflareSpeedTester(
            baseUrl = baseUrl,
            latencySamples = 1,
            downloadBytesPlan = listOf(512 * 1024L),
            uploadBytesPlan = listOf(64 * 1024),
            warmupMs = 1_000L,
            nowNanos = {
                // During download reads (after 2 latency calls), first read advances 1s (slow start),
                // subsequent reads advance 10ms each (fast steady state).
                if (downCalls.get() == 3) {
                    downloadReadTicks++
                    clockNanos += when {
                        downloadReadTicks == 3 -> 1_000_000_000L
                        downloadReadTicks > 3 -> 10_000_000L
                        else -> 1_000_000L
                    }
                } else {
                    clockNanos += 1_000_000L
                }
                clockNanos
            }
        )

        val result = tester.run { }

        // Whole-transfer average over >1s for 512 KB would be < 4.1 Mbps; excluding the 1s warmup
        // yields steady-state speed well above 10 Mbps.
        assertTrue(
            "Expected steady-state download > 10 Mbps after excluding 1s warmup, got ${result.downloadMbps}",
            result.downloadMbps > 10.0
        )
    }

    @Test
    fun runFailsFastOnPersistentLatencyHttpFailure() = runTest {
        nextStatus.set(503)
        val tester = CloudflareSpeedTester(
            baseUrl = baseUrl,
            latencySamples = 6,
            downloadBytesPlan = listOf(64 * 1024L),
            uploadBytesPlan = listOf(64 * 1024)
        )
        var failed = false
        try {
            tester.run { }
        } catch (_: IOException) {
            failed = true
        }
        assertTrue(failed)
        // 1 warm-up + 2 consecutive initial latency probe failures = 3 calls (aborts early, not 7).
        assertEquals(3, downCalls.get())
    }
}
