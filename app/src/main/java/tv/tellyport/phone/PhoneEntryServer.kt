package tv.tellyport.phone

import java.io.BufferedInputStream
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.util.zip.ZipInputStream
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.net.SocketException
import java.nio.charset.StandardCharsets
import java.security.MessageDigest
import java.security.SecureRandom
import java.util.Base64
import kotlin.random.Random
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicBoolean
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.Json

/** Why the phone page stopped. */
enum class PhoneEntryStopReason { CLOSED, TIMED_OUT, FAILED }

/**
 * A tiny HTTP server that runs only while Settings' "Send from phone" page is open. It serves one
 * page and accepts one kind of POST, both under a random one-time code in the path; every other
 * request gets a 404. It binds to the TV's home-network address and stops when the panel closes
 * or [timeoutMillis] after it started or last accepted a form, whichever comes first, so a phone
 * can send one thing after another.
 */
class PhoneEntryServer(
    private val bindAddress: InetAddress,
    private val handler: suspend (PhoneSubmission) -> PhoneSubmissionReply,
    /** Builds a bug report for `GET /<code>/report`; null serves none. */
    private val report: (suspend () -> String)? = null,
    /** Builds a profile backup for `GET /<code>/backup`; null serves none. */
    private val backup: (suspend () -> String)? = null,
    /** The adb commands Setup still needs, shown on the page for copying on a computer. */
    private val adbCommands: () -> List<String> = { emptyList() },
    /** What the page asks for: everything, or only what the profile editor needs. */
    private val pageFor: PhoneEntryFor = PhoneEntryFor.EVERYTHING,
    private val onStopped: (PhoneEntryStopReason) -> Unit,
    private val ioDispatcher: CoroutineDispatcher,
    private val log: PhoneEntryLog = PhoneEntryLog.None,
    val token: String = newToken(),
    private val timeoutMillis: Long = DEFAULT_TIMEOUT_MILLIS,
    private val maxBodyBytes: Int = MAX_BODY_BYTES,
    private val readTimeoutMillis: Int = READ_TIMEOUT_MILLIS,
    /** Tests use this to know a connection is being served. */
    private val onConnectionOpened: () -> Unit = {}
) {
    private val stopped = AtomicBoolean(false)
    private val connections = Semaphore(MAX_CONNECTIONS)
    private val activeClients: MutableSet<Socket> = ConcurrentHashMap.newKeySet()
    @Volatile private var serverSocket: ServerSocket? = null
    private var acceptJob: Job? = null
    private var timerScope: CoroutineScope? = null
    private var timerJob: Job? = null
    private val timerLock = Any()

    /** The port the server listens on, once [start] has returned. */
    val port: Int get() = serverSocket?.localPort ?: -1

    val isRunning: Boolean get() = serverSocket != null && !stopped.get()

    /**
     * Binds the socket (on [ioDispatcher]) and starts serving in [scope]. The timeout runs in
     * [scope] too, so a test scope's virtual clock drives it.
     */
    suspend fun start(scope: CoroutineScope) {
        val socket = withContext(ioDispatcher) {
            ServerSocket(0, BACKLOG, bindAddress)
        }
        serverSocket = socket
        log.info("Phone page started on port ${socket.localPort}")
        acceptJob = scope.launch(ioDispatcher) { acceptLoop(socket, this) }
        timerScope = scope
        restartTimer()
    }

    /** Starts the timeout over: at start, and after each accepted form. */
    private fun restartTimer() {
        val scope = timerScope ?: return
        synchronized(timerLock) {
            if (stopped.get()) return
            timerJob?.cancel()
            timerJob = scope.launch {
                delay(timeoutMillis)
                stop(PhoneEntryStopReason.TIMED_OUT)
            }
        }
    }

    fun stop(reason: PhoneEntryStopReason = PhoneEntryStopReason.CLOSED) {
        if (!stopped.compareAndSet(false, true)) return
        try {
            serverSocket?.close()
        } catch (ex: IOException) {
            log.warn("Closing the phone page socket failed: ${ex.javaClass.simpleName}")
        }
        // Closing the listening socket only stops new connections: close the ones already open
        // too, so a request still being read can't reach the handler after the panel closes.
        for (client in activeClients) {
            try {
                client.close()
            } catch (ex: IOException) {
                log.warn("Closing a phone connection failed: ${ex.javaClass.simpleName}")
            }
        }
        activeClients.clear()
        synchronized(timerLock) { timerJob?.cancel() }
        acceptJob?.cancel()
        log.info("Phone page stopped: ${reason.name.lowercase()}")
        onStopped(reason)
    }

    private suspend fun acceptLoop(socket: ServerSocket, scope: CoroutineScope) {
        while (scope.isActive && !stopped.get()) {
            val client = try {
                socket.accept()
            } catch (ex: SocketException) {
                if (!stopped.get()) {
                    log.warn("Phone page stopped accepting: ${ex.javaClass.simpleName}")
                    stop(PhoneEntryStopReason.FAILED)
                }
                return
            } catch (ex: IOException) {
                log.warn("Phone page accept failed: ${ex.javaClass.simpleName}")
                stop(PhoneEntryStopReason.FAILED)
                return
            }
            if (!connections.tryAcquire()) {
                // Too many at once: refuse rather than queue, so a flood can't pile up threads.
                client.use { respond(it.getOutputStream(), 503, "text/plain", "Busy") }
                continue
            }
            activeClients += client
            if (stopped.get()) {
                // stop() ran between accept() and registering this client.
                activeClients -= client
                closeQuietly(client)
                connections.release()
                return
            }
            onConnectionOpened()
            scope.launch(ioDispatcher) {
                try {
                    client.use { serve(it) }
                } finally {
                    activeClients -= client
                    connections.release()
                }
            }
        }
    }

    private suspend fun serve(client: Socket) {
        try {
            client.soTimeout = readTimeoutMillis
            val input = BufferedInputStream(client.getInputStream())
            val output = client.getOutputStream()
            val request = readRequest(input) ?: run {
                respond(output, 400, "text/plain", "Bad request")
                return
            }
            route(request, input, output)
        } catch (ex: IOException) {
            log.warn("Phone page request failed: ${ex.javaClass.simpleName}")
        }
    }

    private suspend fun route(request: RequestHead, input: InputStream, output: OutputStream) {
        val segments = request.path.substringBefore('?').trim('/').split('/')
        if (segments.isEmpty() || !tokenMatches(segments[0])) {
            respond(output, 404, "text/plain", "Not found")
            return
        }
        when {
            request.method == "GET" && segments.size == 1 ->
                respond(output, 200, "text/html; charset=utf-8", PhoneEntryPage.html(token, adbCommands(), pageFor))
            request.method == "POST" && segments.size == 2 && segments[1] == "submit" ->
                handleSubmit(request, input, output)
            request.method == "GET" && segments.size == 2 && segments[1] == "report" && report != null ->
                serveDownload(report, output, "bug report", "text/plain", "tellyport-bug-report.txt")
            request.method == "GET" && segments.size == 2 && segments[1] == "backup" && backup != null ->
                serveDownload(backup, output, "backup", "application/json", "tellyport-backup.json")
            else -> respond(output, 404, "text/plain", "Not found")
        }
    }

    private suspend fun serveDownload(
        build: suspend () -> String,
        output: OutputStream,
        what: String,
        contentType: String,
        fileName: String
    ) {
        if (stopped.get()) {
            respond(output, 503, "text/plain", "The TV stopped accepting. Open Send from your phone again.")
            return
        }
        val text = try {
            build()
        } catch (ex: Exception) {
            log.warn("Building a $what for the phone failed: ${ex.javaClass.simpleName}")
            respond(output, 500, "text/plain", "The TV couldn't make a $what.")
            return
        }
        log.info("Sent a $what to the phone")
        respond(
            output, 200, "$contentType; charset=utf-8", text,
            extraHeaders = "Content-Disposition: attachment; filename=\"$fileName\"\r\n"
        )
    }

    private suspend fun handleSubmit(request: RequestHead, input: InputStream, output: OutputStream) {
        val length = request.contentLength
        if (length == null || length < 0) {
            respond(output, 411, "text/plain", "Length required")
            return
        }
        if (length > maxBodyBytes) {
            respond(output, 413, "text/plain", "That's too big to send.")
            return
        }
        val body = readExactly(input, length) ?: run {
            respond(output, 400, "text/plain", "Bad request")
            return
        }
        val submission = try {
            PhoneSubmission.parse(String(body, StandardCharsets.UTF_8), log)
        } catch (ex: PhoneSubmissionException) {
            respond(output, 400, "text/plain", ex.message ?: "Bad request")
            return
        }
        if (stopped.get()) {
            respond(output, 503, "text/plain", "The TV stopped accepting. Open Send from your phone again.")
            return
        }
        val reply = try {
            handler(submission)
        } catch (ex: Exception) {
            log.warn("Handling a phone submission failed: ${ex.javaClass.simpleName}")
            respond(output, 500, "text/plain", "The TV couldn't save that.")
            return
        }
        // Sending one thing is often followed by another (a second config, the key): give the
        // phone the full time again.
        restartTimer()
        respond(output, 200, "application/json; charset=utf-8", reply.toJson())
    }

    private fun closeQuietly(client: Socket) {
        try {
            client.close()
        } catch (ex: IOException) {
            log.warn("Closing a phone connection failed: ${ex.javaClass.simpleName}")
        }
    }

    private fun tokenMatches(candidate: String): Boolean = MessageDigest.isEqual(
        candidate.toByteArray(StandardCharsets.UTF_8),
        token.toByteArray(StandardCharsets.UTF_8)
    )

    private class RequestHead(val method: String, val path: String, val contentLength: Int?)

    private fun readRequest(input: InputStream): RequestHead? {
        val lines = mutableListOf<String>()
        val line = ByteArrayOutputStream()
        var total = 0
        while (true) {
            val b = input.read()
            if (b == -1) return null
            total++
            if (total > MAX_HEADER_BYTES) return null
            if (b == '\n'.code) {
                val text = line.toString(StandardCharsets.ISO_8859_1.name()).trimEnd('\r')
                line.reset()
                if (text.isEmpty()) break
                lines += text
            } else {
                line.write(b)
            }
        }
        val parts = lines.firstOrNull()?.split(' ') ?: return null
        if (parts.size < 2) return null
        val contentLength = lines.drop(1)
            .firstOrNull { it.substringBefore(':').trim().equals("Content-Length", ignoreCase = true) }
            ?.substringAfter(':')?.trim()?.toIntOrNull()
        return RequestHead(method = parts[0], path = parts[1], contentLength = contentLength)
    }

    private fun readExactly(input: InputStream, length: Int): ByteArray? {
        val buffer = ByteArray(length)
        var read = 0
        while (read < length) {
            val n = input.read(buffer, read, length - read)
            if (n == -1) return null
            read += n
        }
        return buffer
    }

    private fun respond(
        output: OutputStream,
        status: Int,
        contentType: String,
        body: String,
        extraHeaders: String = ""
    ) {
        val bytes = body.toByteArray(StandardCharsets.UTF_8)
        val head = buildString {
            append("HTTP/1.1 ").append(status).append(' ').append(reasonPhrase(status)).append("\r\n")
            append("Content-Type: ").append(contentType).append("\r\n")
            append(extraHeaders)
            append("Content-Length: ").append(bytes.size).append("\r\n")
            append("Cache-Control: no-store\r\n")
            append("Referrer-Policy: no-referrer\r\n")
            append("X-Content-Type-Options: nosniff\r\n")
            append("Connection: close\r\n\r\n")
        }
        try {
            output.write(head.toByteArray(StandardCharsets.ISO_8859_1))
            output.write(bytes)
            output.flush()
        } catch (ex: IOException) {
            log.warn("Phone page reply failed: ${ex.javaClass.simpleName}")
        }
    }

    private fun reasonPhrase(status: Int) = when (status) {
        200 -> "OK"
        400 -> "Bad Request"
        404 -> "Not Found"
        411 -> "Length Required"
        413 -> "Payload Too Large"
        500 -> "Internal Server Error"
        503 -> "Service Unavailable"
        else -> "Status"
    }

    companion object {
        const val DEFAULT_TIMEOUT_MILLIS = 10L * 60L * 1000L
        const val MAX_BODY_BYTES = 512 * 1024
        private const val READ_TIMEOUT_MILLIS = 10_000
        private const val MAX_HEADER_BYTES = 16 * 1024
        private const val MAX_CONNECTIONS = 4
        private const val BACKLOG = 8

        private val random = SecureRandom()

        /** A 128-bit random code, URL-safe. */
        fun newToken(): String {
            val bytes = ByteArray(16)
            random.nextBytes(bytes)
            return Base64.getUrlEncoder().withoutPadding().encodeToString(bytes)
        }
    }
}

/** Logging hook, so the server stays plain JVM and tests can run without Android. */
interface PhoneEntryLog {
    fun info(message: String)
    fun warn(message: String)

    object None : PhoneEntryLog {
        override fun info(message: String) = Unit
        override fun warn(message: String) = Unit
    }
}

class PhoneSubmissionException(message: String) : Exception(message)

/** A part of the phone page's form. [wireName] is the field's name on the page. */
enum class PhoneField(val wireName: String) {
    MULLVAD("mullvad"),
    NORDVPN("nordvpn"),
    CONFIGS("configs"),
    BACKUP("backup")
}

/**
 * The TV's answer to a form: what to tell the person, and which parts the TV kept. The page
 * clears only those, so a part the TV turned down stays filled in to fix and send again.
 */
data class PhoneSubmissionReply(val message: String, val accepted: Set<PhoneField>) {
    fun toJson(): String = Json.encodeToString(
        PhoneSubmissionReplyWire.serializer(),
        PhoneSubmissionReplyWire(message, PhoneField.entries.filter { it in accepted }.map { it.wireName })
    )
}

@kotlinx.serialization.Serializable
private data class PhoneSubmissionReplyWire(val message: String, val accepted: List<String>)

/** A WireGuard config sent from the phone, with a name safe to save as a file. */
data class WireGuardConfigFile(val fileName: String, val text: String) {
    /** The file name without the `.conf` extension. */
    val fileStem: String get() = fileName.removeSuffix(".conf")

    /** The `# Name =` the config starts with, if any, as some apps name a tunnel. */
    private val headerName: String?
        get() {
            val firstLine = text.trimStart().lineSequence().firstOrNull().orEmpty().trim()
            if (!firstLine.startsWith(NAME_HEADER, ignoreCase = true)) return null
            return firstLine.substring(NAME_HEADER.length).trim().ifEmpty { null }
        }

    /** The server's name: the config's own `# Name =`, or else the file name. */
    val tunnelName: String get() = headerName ?: fileStem

    private companion object {
        const val NAME_HEADER = "# Name ="
    }
}

/** A local `.conf` or `.zip` file chosen through Android's document picker. */
class UploadedConfigFile(
    val name: String,
    val bytes: ByteArray
)

/** Result of parsing one or more uploaded `.conf` or `.zip` files. */
data class ParsedConfigFiles(
    val configs: List<WireGuardConfigFile>,
    val skippedConfigs: Int = 0
)

/** What the phone page sent. Every part is optional, but at least one must be present. */
data class PhoneSubmission(
    /** A Mullvad account number, as typed: not yet checked to be one. */
    val mullvadAccount: String? = null,
    val profileBackup: String? = null,
    val wireGuardConfigs: List<WireGuardConfigFile> = emptyList(),
    /** Configs in a zip that were left out to stay under [MAX_CONFIGS]. */
    val skippedConfigs: Int = 0,
    /** A NordVPN access token, as typed: not yet checked to be one. */
    val nordVpnToken: String? = null
) {
    companion object {
        const val MAX_CONFIGS = 20
        const val MAX_CONFIG_CHARS = 64 * 1024
        const val MAX_UPLOAD_FILES = MAX_CONFIGS
        const val MAX_UPLOAD_FILE_BYTES = 4 * 1024 * 1024
        const val MAX_UPLOAD_TOTAL_BYTES = 8 * 1024 * 1024
        private val json = Json { ignoreUnknownKeys = true }
        private val unsafeChars = Regex("[^A-Za-z0-9._-]")

        /**
         * Reads up to [MAX_UPLOAD_FILES] streams while enforcing both [MAX_UPLOAD_FILE_BYTES] per
         * file and [MAX_UPLOAD_TOTAL_BYTES] across the entire selection so multi-file uploads can
         * never exhaust the heap before parsing.
         */
        fun readBoundedUploadStreams(
            fileCount: Int,
            maxFiles: Int = MAX_UPLOAD_FILES,
            maxFileBytes: Int = MAX_UPLOAD_FILE_BYTES,
            maxTotalBytes: Int = MAX_UPLOAD_TOTAL_BYTES,
            log: PhoneEntryLog = PhoneEntryLog.None,
            openAt: (Int) -> Pair<String, InputStream?>
        ): List<UploadedConfigFile> {
            if (fileCount > maxFiles) {
                log.warn("Uploaded file selection exceeded count limit")
                throw PhoneSubmissionException("Select at most $maxFiles files at a time.")
            }
            val result = ArrayList<UploadedConfigFile>(fileCount)
            var remainingTotal = maxTotalBytes
            for (index in 0 until fileCount) {
                val (rawName, stream) = openAt(index)
                val displayName = rawName.ifBlank { "config.conf" }
                if (stream == null) {
                    throw PhoneSubmissionException("Couldn't read $displayName.")
                }
                val perFileCap = minOf(maxFileBytes, remainingTotal)
                val bytes = stream.use { readBoundedBytes(it, perFileCap) }
                if (bytes == null) {
                    if (perFileCap < maxFileBytes) {
                        log.warn("Uploaded file selection exceeded total byte limit")
                        throw PhoneSubmissionException("Those files are too big to read together.")
                    }
                    log.warn("Uploaded file exceeded per-file size limit")
                    throw PhoneSubmissionException("$displayName is too big to read.")
                }
                remainingTotal -= bytes.size
                result += UploadedConfigFile(displayName, bytes)
            }
            return result
        }

        fun parse(
            raw: String,
            log: PhoneEntryLog = PhoneEntryLog.None,
            random: Random = Random.Default
        ): PhoneSubmission {
            val wire = try {
                json.decodeFromString(PhoneSubmissionWire.serializer(), raw)
            } catch (ex: SerializationException) {
                log.warn("Phone form JSON decode failed: ${ex.javaClass.simpleName}")
                throw PhoneSubmissionException("That didn't look like a form from this page.")
            } catch (ex: IllegalArgumentException) {
                log.warn("Phone form JSON invalid: ${ex.javaClass.simpleName}")
                throw PhoneSubmissionException("That didn't look like a form from this page.")
            }
            val key = wire.mullvad?.trim()?.takeIf { it.isNotEmpty() }
            val nordVpn = wire.nordvpn?.trim()?.takeIf { it.isNotEmpty() }
            val backup = wire.backup?.trim()?.takeIf { it.isNotEmpty() }
            val configs = mutableListOf<WireGuardConfigFile>()
            val zipped = mutableListOf<WireGuardConfigFile>()
            for (config in wire.configs) {
                if (!config.zipBase64.isNullOrBlank()) {
                    extractZipConfigs(config.name, config.zipBase64, zipped, log)
                } else {
                    if (configs.size >= MAX_CONFIGS) {
                        throw PhoneSubmissionException("Send at most $MAX_CONFIGS configs at a time.")
                    }
                    if (config.text.contains('\u0000')) {
                        throw PhoneSubmissionException("${config.name} doesn't look like a text .conf file.")
                    }
                    if (config.text.length > MAX_CONFIG_CHARS) {
                        throw PhoneSubmissionException("${config.name} is too big for a WireGuard config.")
                    }
                    configs += WireGuardConfigFile(
                        fileName = safeFileName(config.name, configs.size),
                        text = config.text
                    )
                }
            }
            // A zip of all of a provider's servers holds far more than anyone needs: keep a few,
            // spread across its cities, in the room the loose files leave.
            val kept = spreadAcrossLocations(zipped, MAX_CONFIGS - configs.size, random)
            kept.forEach { configs += it.copy(fileName = safeFileName(it.fileName, configs.size)) }
            val skipped = zipped.size - kept.size
            if (skipped > 0) log.info("Phone zip: kept ${kept.size} of ${zipped.size} configs")
            if (key == null && nordVpn == null && backup == null && configs.isEmpty()) {
                throw PhoneSubmissionException("Nothing to send.")
            }
            return PhoneSubmission(key, backup, configs, skipped, nordVpn)
        }

        /**
         * Parses locally selected `.conf` and `.zip` files with the same bounds and city-spread
         * sampling as [parse].
         */
        fun parseUploadedFiles(
            files: List<UploadedConfigFile>,
            log: PhoneEntryLog = PhoneEntryLog.None,
            random: Random = Random.Default
        ): ParsedConfigFiles {
            if (files.isEmpty()) {
                throw PhoneSubmissionException("No config files selected.")
            }
            val configs = mutableListOf<WireGuardConfigFile>()
            val zipped = mutableListOf<WireGuardConfigFile>()
            for (file in files) {
                val displayName = file.name.ifBlank { "config.conf" }
                if (looksLikeZip(displayName, file.bytes)) {
                    extractZipConfigsFromBytes(displayName, file.bytes, zipped, log)
                } else {
                    if (configs.size >= MAX_CONFIGS) {
                        throw PhoneSubmissionException("Select at most $MAX_CONFIGS configs at a time.")
                    }
                    if (file.bytes.size > MAX_CONFIG_CHARS) {
                        throw PhoneSubmissionException("$displayName is too big for a WireGuard config.")
                    }
                    if (file.bytes.any { it == 0.toByte() }) {
                        throw PhoneSubmissionException("$displayName doesn't look like a text .conf file.")
                    }
                    val text = String(file.bytes, StandardCharsets.UTF_8).removePrefix("\uFEFF")
                    if (text.length > MAX_CONFIG_CHARS) {
                        throw PhoneSubmissionException("$displayName is too big for a WireGuard config.")
                    }
                    configs += WireGuardConfigFile(
                        fileName = safeFileName(displayName, configs.size),
                        text = text
                    )
                }
            }
            val kept = spreadAcrossLocations(zipped, MAX_CONFIGS - configs.size, random)
            kept.forEach { configs += it.copy(fileName = safeFileName(it.fileName, configs.size)) }
            val skipped = zipped.size - kept.size
            if (skipped > 0) log.info("Uploaded zip: kept ${kept.size} of ${zipped.size} configs")
            return ParsedConfigFiles(configs, skipped)
        }

        private fun looksLikeZip(name: String, bytes: ByteArray): Boolean =
            name.endsWith(".zip", ignoreCase = true) ||
                (bytes.size >= 4 &&
                    bytes[0] == 0x50.toByte() &&
                    bytes[1] == 0x4B.toByte() &&
                    bytes[2] == 0x03.toByte() &&
                    bytes[3] == 0x04.toByte())

        private const val MAX_ZIP_TOTAL_BYTES = 2 * 1024 * 1024

        /** Enough for every server a provider offers; only [MAX_CONFIGS] of them are kept. */
        private const val MAX_ZIP_CONFIGS = 2000

        /**
         * Up to [limit] of [configs], chosen at random but taking one from each location before
         * a second from any: `gb-lon-wg-001.conf` and `gb-lon-wg-002.conf` are both London.
         * Returned in file-name order.
         */
        internal fun spreadAcrossLocations(
            configs: List<WireGuardConfigFile>,
            limit: Int,
            random: Random
        ): List<WireGuardConfigFile> {
            if (configs.size <= limit) return configs
            if (limit <= 0) return emptyList()
            val byLocation = configs.groupBy { locationOf(it.fileName) }
                .values
                .map { it.shuffled(random).toMutableList() }
                .shuffled(random)
            val kept = mutableListOf<WireGuardConfigFile>()
            while (kept.size < limit) {
                for (servers in byLocation) {
                    if (kept.size == limit) break
                    servers.removeFirstOrNull()?.let { kept += it }
                }
            }
            return kept.sortedBy { it.fileName }
        }

        /** A file name without its server number: `gb-lon-wg-001.conf` is `gb-lon`. */
        private fun locationOf(fileName: String): String = fileName
            .substringAfterLast('/')
            .removeSuffix(".conf")
            .replace(serverNumber, "")

        private val serverNumber = Regex("(-wg)?-?\\d+$")

        private fun extractZipConfigs(
            archiveName: String,
            zipBase64: String,
            out: MutableList<WireGuardConfigFile>,
            log: PhoneEntryLog
        ) {
            val zipBytes = try {
                Base64.getDecoder().decode(zipBase64)
            } catch (ex: IllegalArgumentException) {
                log.warn("Phone zip base64 decode failed: ${ex.javaClass.simpleName}")
                throw PhoneSubmissionException("Couldn't read ${archiveName.ifBlank { "that zip file" }}.")
            }
            extractZipConfigsFromBytes(archiveName, zipBytes, out, log)
        }

        private fun extractZipConfigsFromBytes(
            archiveName: String,
            zipBytes: ByteArray,
            out: MutableList<WireGuardConfigFile>,
            log: PhoneEntryLog
        ) {
            var foundAny = false
            var totalDecompressed = 0
            try {
                ZipInputStream(ByteArrayInputStream(zipBytes)).use { zis ->
                    while (true) {
                        val entry = zis.nextEntry ?: break
                        val entryName = entry.name
                        val isConfig = !entry.isDirectory &&
                            !entryName.startsWith("__MACOSX/") &&
                            !entryName.substringAfterLast('/').startsWith(".") &&
                            entryName.endsWith(".conf", ignoreCase = true)
                        if (!isConfig) {
                            val remaining = MAX_ZIP_TOTAL_BYTES - totalDecompressed
                            val skipped = drainBounded(zis, remaining)
                            if (skipped < 0) {
                                log.warn("Phone zip exceeded total decompressed limit")
                                throw PhoneSubmissionException(
                                    "${archiveName.ifBlank { "That zip file" }} is too big to unpack."
                                )
                            }
                            totalDecompressed += skipped
                            continue
                        }
                        if (out.size >= MAX_ZIP_CONFIGS) {
                            throw PhoneSubmissionException(
                                "${archiveName.ifBlank { "That zip file" }} has too many configs to unpack."
                            )
                        }
                        val maxEntryBytes = minOf(MAX_CONFIG_CHARS, MAX_ZIP_TOTAL_BYTES - totalDecompressed)
                        val bytes = readBoundedBytes(zis, maxEntryBytes)
                        if (bytes == null) {
                            log.warn("Phone zip config entry exceeded size limit")
                            throw PhoneSubmissionException("$entryName is too big for a WireGuard config.")
                        }
                        totalDecompressed += bytes.size
                        out += WireGuardConfigFile(
                            // Made safe once the configs to keep are chosen.
                            fileName = entryName.substringAfterLast('/'),
                            text = String(bytes, StandardCharsets.UTF_8).removePrefix("\uFEFF")
                        )
                        foundAny = true
                    }
                }
            } catch (ex: PhoneSubmissionException) {
                throw ex
            } catch (ex: IOException) {
                log.warn("Phone zip extraction failed: ${ex.javaClass.simpleName}")
                throw PhoneSubmissionException("Couldn't open ${archiveName.ifBlank { "that zip file" }}.")
            }
            if (!foundAny) {
                throw PhoneSubmissionException("No .conf files found in ${archiveName.ifBlank { "that zip file" }}.")
            }
        }

        internal fun readBoundedBytes(input: InputStream, maxBytes: Int): ByteArray? {
            if (maxBytes < 0) return null
            val out = ByteArrayOutputStream()
            val buf = ByteArray(4096)
            var total = 0
            while (true) {
                val n = input.read(buf)
                if (n == -1) break
                total += n
                if (total > maxBytes) return null
                out.write(buf, 0, n)
            }
            return out.toByteArray()
        }

        private fun drainBounded(input: InputStream, maxBytes: Int): Int {
            if (maxBytes < 0) return -1
            val buf = ByteArray(4096)
            var total = 0
            while (true) {
                val n = input.read(buf)
                if (n == -1) break
                total += n
                if (total > maxBytes) return -1
            }
            return total
        }

        /** Keeps only the base name's safe characters and makes sure it ends in `.conf`. */
        fun safeFileName(name: String, index: Int): String {
            val base = name.substringAfterLast('/').substringAfterLast('\\')
                .removeSuffix(".conf")
                .replace(unsafeChars, "_")
                .trim('.', '_')
                .take(60)
            return (base.ifEmpty { "tunnel-${index + 1}" }) + ".conf"
        }
    }
}

@kotlinx.serialization.Serializable
private data class PhoneSubmissionWire(
    val mullvad: String? = null,
    val nordvpn: String? = null,
    val backup: String? = null,
    val configs: List<PhoneConfigWire> = emptyList()
)

@kotlinx.serialization.Serializable
private data class PhoneConfigWire(
    val name: String = "",
    val text: String = "",
    val zipBase64: String? = null
)
