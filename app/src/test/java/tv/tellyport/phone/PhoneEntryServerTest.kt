package tv.tellyport.phone

import java.net.ConnectException
import java.net.HttpURLConnection
import java.net.InetAddress
import java.net.Socket
import java.net.SocketException
import java.net.URL
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.CopyOnWriteArrayList
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.cancel
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Before
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class PhoneEntryServerTest {

    private val received = CopyOnWriteArrayList<PhoneSubmission>()
    private val stops = CopyOnWriteArrayList<PhoneEntryStopReason>()
    // The timeout runs on this scope's virtual clock, which only moves when a test moves it.
    private val scope = TestScope(StandardTestDispatcher())
    private lateinit var server: PhoneEntryServer
    private val connectionOpened = CountDownLatch(1)

    private fun startServer(
        maxBodyBytes: Int = PhoneEntryServer.MAX_BODY_BYTES,
        report: (suspend () -> String)? = null,
        backup: (suspend () -> String)? = null,
        adbCommands: List<String> = emptyList(),
        pageFor: PhoneEntryFor = PhoneEntryFor.EVERYTHING
    ) {
        server = PhoneEntryServer(
            bindAddress = InetAddress.getLoopbackAddress(),
            report = report,
            backup = backup,
            adbCommands = { adbCommands },
            pageFor = pageFor,
            handler = { submission ->
                received += submission
                PhoneSubmissionReply("Got it.", setOf(PhoneField.MULLVAD, PhoneField.BACKUP))
            },
            onStopped = { stops += it },
            ioDispatcher = Dispatchers.IO,
            maxBodyBytes = maxBodyBytes,
            onConnectionOpened = { connectionOpened.countDown() }
        )
        runBlocking { server.start(scope) }
        scope.testScheduler.runCurrent()
    }

    @Before
    fun setUp() = startServer()

    @After
    fun tearDown() {
        server.stop()
        scope.cancel()
    }

    private fun url(path: String) = URL("http://127.0.0.1:${server.port}$path")

    private data class Reply(val status: Int, val body: String)

    private fun get(path: String): Reply {
        val connection = url(path).openConnection() as HttpURLConnection
        return connection.reply()
    }

    private fun post(path: String, body: String): Reply {
        val connection = url(path).openConnection() as HttpURLConnection
        connection.requestMethod = "POST"
        connection.doOutput = true
        connection.setRequestProperty("Content-Type", "application/json")
        connection.outputStream.use { it.write(body.toByteArray()) }
        return connection.reply()
    }

    private fun HttpURLConnection.reply(): Reply {
        connectTimeout = 5_000
        readTimeout = 5_000
        val status = responseCode
        val stream = if (status < 400) inputStream else errorStream
        val text = stream?.bufferedReader()?.use { it.readText() }.orEmpty()
        disconnect()
        return Reply(status, text)
    }

    @Test
    fun mullvadOnlyPage_asksOnlyForTheAccount() {
        assertTrue(get("/${server.token}").body.contains("Restore a backup"))
        server.stop()
        startServer(adbCommands = listOf("adb shell example"), pageFor = PhoneEntryFor.MULLVAD)
        val page = get("/${server.token}").body
        assertTrue(page.contains("Mullvad account number"))
        for (absent in listOf("WireGuard configs", "Restore a backup", "Download a bug report", "adb shell example")) {
            assertFalse(absent, page.contains(absent))
        }
    }

    @Test
    fun profileConfigsPage_asksOnlyForConfigs() {
        server.stop()
        startServer(adbCommands = listOf("adb shell example"), pageFor = PhoneEntryFor.PROFILE_CONFIGS)
        val page = get("/${server.token}").body
        assertTrue(page.contains("WireGuard configs"))
        assertTrue(page.contains("profile open on the TV"))
        assertTrue(page.contains("https://windscribe.com/getconfig/wireguard"))
        assertTrue(page.contains("https://account.protonvpn.com/downloads#wireguard-configuration"))
        assertTrue(page.contains("rel=\"noopener noreferrer\""))
        for (absent in listOf("Mullvad account number", "Restore a backup", "Download a bug report", "adb shell example")) {
            assertFalse(absent, page.contains(absent))
        }
    }

    @Test
    fun page_isServedOnlyUnderTheCode() {
        val page = get("/${server.token}")
        assertEquals(200, page.status)
        assertTrue(page.body.contains("Send to Tellyport"))
        assertTrue(page.body.contains("/${server.token}/submit"))

        assertEquals(404, get("/").status)
        assertEquals(404, get("/wrong-code").status)
        assertEquals(404, get("/${server.token}x").status)
        assertEquals(404, get("/${server.token}/other").status)
    }

    @Test
    fun submit_withTheCode_reachesTheHandler() {
        val reply = post(
            "/${server.token}/submit",
            """{"mullvad":" 1234 1234 1234 1234 ","backup":"{}","configs":[{"name":"../gb-lon-wg-001.conf","text":"[Interface]"}]}"""
        )
        assertEquals(200, reply.status)
        assertEquals("""{"message":"Got it.","accepted":["mullvad","backup"]}""", reply.body)
        val submission = received.single()
        assertEquals("1234 1234 1234 1234", submission.mullvadAccount)
        assertEquals("{}", submission.profileBackup)
        assertEquals(listOf(WireGuardConfigFile("gb-lon-wg-001.conf", "[Interface]")), submission.wireGuardConfigs)
    }

    @Test
    fun submit_withoutTheCode_isRejected() {
        assertEquals(404, post("/wrong-code/submit", """{"mullvad":"key"}""").status)
        assertEquals(404, post("/submit", """{"mullvad":"key"}""").status)
        assertTrue(received.isEmpty())
    }

    @Test
    fun report_isDownloadedAsAFileUnderTheCode() {
        server.stop()
        startServer(report = { "Tellyport bug report" })

        val connection = url("/${server.token}/report").openConnection() as HttpURLConnection
        val disposition = connection.getHeaderField("Content-Disposition")
        val reply = connection.reply()

        assertEquals(200, reply.status)
        assertEquals("Tellyport bug report", reply.body)
        assertEquals("attachment; filename=\"tellyport-bug-report.txt\"", disposition)
        assertEquals(404, get("/wrong-code/report").status)
    }

    @Test
    fun backup_isDownloadedAsAFileUnderTheCode() {
        server.stop()
        startServer(backup = { """{"profiles":[]}""" })

        val connection = url("/${server.token}/backup").openConnection() as HttpURLConnection
        val disposition = connection.getHeaderField("Content-Disposition")
        val reply = connection.reply()

        assertEquals(200, reply.status)
        assertEquals("""{"profiles":[]}""", reply.body)
        assertEquals("attachment; filename=\"tellyport-backup.json\"", disposition)
        assertEquals(404, get("/wrong-code/backup").status)
    }

    @Test
    fun page_showsTheAdbCommandsStillNeeded_escaped() {
        server.stop()
        startServer(adbCommands = listOf("adb shell appops set tv.tellyport android:mock_location allow", "a<b"))

        val page = get("/${server.token}").body
        assertTrue(page.contains("<pre>adb shell appops set tv.tellyport android:mock_location allow</pre>"))
        assertTrue(page.contains("<pre>a&lt;b</pre>"))
    }

    @Test
    fun page_withNothingLeftToRun_hasNoAdbSection() {
        assertTrue(!get("/${server.token}").body.contains("adb commands"))
    }

    @Test
    fun report_withoutAReportBuilder_isNotFound() {
        assertEquals(404, get("/${server.token}/report").status)
    }

    @Test
    fun report_thatFailsToBuild_saysSo() {
        server.stop()
        startServer(report = { throw IllegalStateException("broken") })

        val reply = get("/${server.token}/report")

        assertEquals(500, reply.status)
        assertEquals("The TV couldn't make a bug report.", reply.body)
    }

    @Test
    fun submit_tooBig_isRejected() {
        server.stop()
        startServer(maxBodyBytes = 1024)
        val reply = post("/${server.token}/submit", """{"mullvad":"${"k".repeat(2048)}"}""")
        assertEquals(413, reply.status)
        assertTrue(received.isEmpty())
    }

    @Test
    fun submit_emptyOrNotJson_isRejected() {
        assertEquals(400, post("/${server.token}/submit", """{"mullvad":"  "}""").status)
        assertEquals(400, post("/${server.token}/submit", "not json").status)
        assertTrue(received.isEmpty())
    }

    @Test
    fun stop_closesTheServer() {
        val port = server.port
        server.stop()
        assertFalse(server.isRunning)
        assertEquals(listOf(PhoneEntryStopReason.CLOSED), stops)
        assertRefused(port)
    }

    @Test
    fun stop_dropsARequestStillBeingSent() {
        val body = """{"mullvad":"key-123"}"""
        Socket(InetAddress.getLoopbackAddress(), server.port).use { socket ->
            socket.soTimeout = 5_000
            val out = socket.getOutputStream()
            out.write(
                ("POST /${server.token}/submit HTTP/1.1\r\nHost: tv\r\n" +
                    "Content-Length: ${body.length}\r\n\r\n" + body.take(5)).toByteArray()
            )
            out.flush()
            assertTrue(connectionOpened.await(5, TimeUnit.SECONDS))

            server.stop()

            try {
                out.write(body.drop(5).toByteArray())
                out.flush()
                // Read until the TV closes the connection.
                while (socket.getInputStream().read() != -1) Unit
            } catch (expected: SocketException) {
                // The TV closed the connection.
            }
        }
        assertTrue("A request cut off by stop() reached the handler", received.isEmpty())
    }

    @Test
    fun timeout_startsOverAfterEachForm() {
        scope.testScheduler.advanceTimeBy(PhoneEntryServer.DEFAULT_TIMEOUT_MILLIS - 1_000)
        scope.testScheduler.runCurrent()
        assertEquals(200, post("/${server.token}/submit", """{"mullvad":"key"}""").status)
        scope.testScheduler.runCurrent()

        // Well past the first ten minutes, but not ten after the form: still open for the next.
        scope.testScheduler.advanceTimeBy(PhoneEntryServer.DEFAULT_TIMEOUT_MILLIS - 1)
        scope.testScheduler.runCurrent()
        assertTrue(server.isRunning)
        assertEquals(200, get("/${server.token}").status)

        scope.testScheduler.advanceTimeBy(2)
        scope.testScheduler.runCurrent()
        assertFalse(server.isRunning)
        assertEquals(listOf(PhoneEntryStopReason.TIMED_OUT), stops)
    }

    @Test
    fun timeout_closesTheServer() {
        val port = server.port
        scope.testScheduler.advanceTimeBy(PhoneEntryServer.DEFAULT_TIMEOUT_MILLIS - 1)
        scope.testScheduler.runCurrent()
        assertTrue(server.isRunning)

        scope.testScheduler.advanceTimeBy(2)
        scope.testScheduler.runCurrent()
        assertFalse(server.isRunning)
        assertEquals(listOf(PhoneEntryStopReason.TIMED_OUT), stops)
        assertRefused(port)
    }

    @Test
    fun tokens_areLongAndDifferent() {
        val a = PhoneEntryServer.newToken()
        val b = PhoneEntryServer.newToken()
        assertEquals(22, a.length) // 128 bits, URL-safe base64 without padding
        assertTrue(a.matches(Regex("[A-Za-z0-9_-]+")))
        assertTrue(a != b)
    }

    @Test
    fun parseUploadedFiles_parsesConfWithBomAndZipArchives() {
        val confText = "\uFEFF[Interface]\nPrivateKey = AAAA\n[Peer]\nPublicKey = BBBB\n"
        val zipBytes = java.io.ByteArrayOutputStream().use { baos ->
            java.util.zip.ZipOutputStream(baos).use { zos ->
                zos.putNextEntry(java.util.zip.ZipEntry("__MACOSX/._gb-lon-wg-001.conf"))
                zos.write("ignored".toByteArray())
                zos.closeEntry()
                zos.putNextEntry(java.util.zip.ZipEntry("configs/gb-lon-wg-001.conf"))
                zos.write("[Interface]\nPrivateKey = LON1\n".toByteArray())
                zos.closeEntry()
                zos.putNextEntry(java.util.zip.ZipEntry("configs/us-nyc-wg-001.conf"))
                zos.write("[Interface]\nPrivateKey = NYC1\n".toByteArray())
                zos.closeEntry()
            }
            baos.toByteArray()
        }

        val parsed = PhoneSubmission.parseUploadedFiles(
            listOf(
                UploadedConfigFile("au-syd-wg-001.conf", confText.toByteArray()),
                UploadedConfigFile("mullvad.zip", zipBytes)
            )
        )
        assertEquals(0, parsed.skippedConfigs)
        assertEquals(
            listOf("au-syd-wg-001.conf", "gb-lon-wg-001.conf", "us-nyc-wg-001.conf"),
            parsed.configs.map { it.fileName }
        )
        assertTrue(parsed.configs.first().text.startsWith("[Interface]"))
    }

    @Test
    fun parseUploadedFiles_rejectsBinaryAndOversizedAndTooManyConfigs() {
        try {
            PhoneSubmission.parseUploadedFiles(listOf(UploadedConfigFile("bad.conf", byteArrayOf(1, 0, 2))))
            fail("Expected binary .conf to be rejected")
        } catch (expected: PhoneSubmissionException) {
            assertTrue(expected.message!!.contains("bad.conf"))
        }

        try {
            PhoneSubmission.parseUploadedFiles(
                listOf(UploadedConfigFile("huge.conf", ByteArray(PhoneSubmission.MAX_CONFIG_CHARS + 1) { 'a'.code.toByte() }))
            )
            fail("Expected oversized .conf to be rejected")
        } catch (expected: PhoneSubmissionException) {
            assertTrue(expected.message!!.contains("huge.conf"))
        }

        val tooMany = (1..PhoneSubmission.MAX_CONFIGS + 1).map {
            UploadedConfigFile("s-$it.conf", "[Interface]\n".toByteArray())
        }
        try {
            PhoneSubmission.parseUploadedFiles(tooMany)
            fail("Expected > MAX_CONFIGS loose files to be rejected")
        } catch (expected: PhoneSubmissionException) {
            assertTrue(expected.message!!.contains("${PhoneSubmission.MAX_CONFIGS}"))
        }
    }

    @Test
    fun readBoundedUploadStreams_enforcesFileCountAndAggregateByteLimit() {
        var opened = 0
        try {
            PhoneSubmission.readBoundedUploadStreams(
                fileCount = PhoneSubmission.MAX_UPLOAD_FILES + 1,
                openAt = {
                    opened++
                    "f-$it.conf" to java.io.ByteArrayInputStream(byteArrayOf())
                }
            )
            fail("Expected > MAX_UPLOAD_FILES selection to be rejected before opening streams")
        } catch (expected: PhoneSubmissionException) {
            assertEquals(0, opened)
            assertTrue(expected.message!!.contains("${PhoneSubmission.MAX_UPLOAD_FILES}"))
        }

        try {
            PhoneSubmission.readBoundedUploadStreams(
                fileCount = 3,
                maxFileBytes = 100,
                maxTotalBytes = 150,
                openAt = { index ->
                    "part-$index.zip" to java.io.ByteArrayInputStream(ByteArray(80) { 1 })
                }
            )
            fail("Expected aggregate byte cap to reject third file")
        } catch (expected: PhoneSubmissionException) {
            assertTrue(expected.message!!.contains("too big to read together"))
        }
    }

    private fun assertRefused(port: Int) {
        try {
            val connection = URL("http://127.0.0.1:$port/${server.token}").openConnection() as HttpURLConnection
            connection.connectTimeout = 2_000
            connection.responseCode
            fail("Expected the connection to be refused")
        } catch (expected: ConnectException) {
            // The socket is closed.
        }
    }
}
