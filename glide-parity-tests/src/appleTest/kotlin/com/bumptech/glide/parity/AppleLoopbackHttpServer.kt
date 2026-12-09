@file:OptIn(ExperimentalAtomicApi::class, ExperimentalForeignApi::class)

package com.bumptech.glide.parity

import kotlin.concurrent.atomics.AtomicBoolean
import kotlin.concurrent.atomics.AtomicReference
import kotlin.concurrent.atomics.ExperimentalAtomicApi
import kotlinx.cinterop.ByteVar
import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.cinterop.IntVar
import kotlinx.cinterop.addressOf
import kotlinx.cinterop.alloc
import kotlinx.cinterop.allocArray
import kotlinx.cinterop.convert
import kotlinx.cinterop.get
import kotlinx.cinterop.memScoped
import kotlinx.cinterop.ptr
import kotlinx.cinterop.reinterpret
import kotlinx.cinterop.set
import kotlinx.cinterop.sizeOf
import kotlinx.cinterop.usePinned
import kotlinx.cinterop.value
import okio.Buffer
import okio.ByteString.Companion.encodeUtf8
import platform.Foundation.NSCondition
import platform.Foundation.NSDate
import platform.Foundation.NSLock
import platform.Foundation.dateWithTimeIntervalSinceNow
import platform.darwin.DISPATCH_QUEUE_PRIORITY_DEFAULT
import platform.darwin.dispatch_async
import platform.darwin.dispatch_get_global_queue
import platform.posix.AF_INET
import platform.posix.EAGAIN
import platform.posix.EINTR
import platform.posix.EWOULDBLOCK
import platform.posix.F_GETFL
import platform.posix.F_SETFL
import platform.posix.O_NONBLOCK
import platform.posix.POLLIN
import platform.posix.SHUT_WR
import platform.posix.SOCK_STREAM
import platform.posix.SOL_SOCKET
import platform.posix.SO_NOSIGPIPE
import platform.posix.SO_RCVTIMEO
import platform.posix.SO_REUSEADDR
import platform.posix.SO_SNDTIMEO
import platform.posix.accept
import platform.posix.bind
import platform.posix.close
import platform.posix.errno
import platform.posix.fcntl
import platform.posix.getsockname
import platform.posix.listen
import platform.posix.memset
import platform.posix.pipe
import platform.posix.poll
import platform.posix.pollfd
import platform.posix.recv
import platform.posix.send
import platform.posix.setsockopt
import platform.posix.shutdown
import platform.posix.sockaddr_in
import platform.posix.socket
import platform.posix.socklen_tVar
import platform.posix.timeval
import platform.posix.write

internal class AppleLoopbackRequest(
    val method: String,
    val target: String,
    val headers: Map<String, String>,
) {
    fun header(name: String): String? =
        headers.entries.firstOrNull { (key, _) -> key.equals(name, ignoreCase = true) }?.value
}

internal class AppleLoopbackResponse(
    val statusCode: Int,
    val reasonPhrase: String = defaultReasonPhrase(statusCode),
    val headers: Map<String, String> = emptyMap(),
    val body: ByteArray = ByteArray(0),
    val beforeWrite: (() -> Unit)? = null,
)

/**
 * Minimal hermetic POSIX IPv4 loopback (`127.0.0.1:0`) HTTP/1.1 test server for `appleTest`
 * (`iosSimulatorArm64Test` and `macosArm64Test`).
 *
 * Uses a self-pipe wakeup alongside `poll()` for deterministic zero-delay shutdown and executes
 * accepted client connections on a global GCD queue with socket timeouts + `SO_NOSIGPIPE`.
 */
@Suppress("TooManyFunctions")
internal class AppleLoopbackHttpServer
private constructor(
    private val listenFd: Int,
    private val wakeReadFd: Int,
    private val wakeWriteFd: Int,
    val port: Int,
    private val handler: (AppleLoopbackRequest) -> AppleLoopbackResponse,
) {
    val baseUrl: String = "http://127.0.0.1:$port"

    private val closed = AtomicBoolean(false)
    private val closeHooksLock = NSLock()
    private val closeHooks = mutableListOf<() -> Unit>()
    private val requestsLock = NSLock()
    private val recordedRequests = mutableListOf<AppleLoopbackRequest>()
    private val stateCondition = NSCondition()
    private var loopFinished = false
    private var activeClients = 0
    private val unexpectedError = AtomicReference<Throwable?>(null)

    private fun start() {
        val queue = dispatch_get_global_queue(DISPATCH_QUEUE_PRIORITY_DEFAULT.toLong(), 0uL)
        dispatch_async(queue) { runAcceptLoop(queue) }
    }

    fun registerCloseHook(hook: () -> Unit) {
        if (closed.load()) {
            hook()
            return
        }
        closeHooksLock.lock()
        val runImmediately =
            if (closed.load()) {
                true
            } else {
                closeHooks.add(hook)
                false
            }
        closeHooksLock.unlock()
        if (runImmediately) {
            hook()
        }
    }

    fun requests(): List<AppleLoopbackRequest> {
        requestsLock.lock()
        return try {
            recordedRequests.toList()
        } finally {
            requestsLock.unlock()
        }
    }

    fun requestsForTarget(target: String): List<AppleLoopbackRequest> =
        requests().filter { it.target == target }

    fun assertNoUnexpectedErrors() {
        unexpectedError.load()?.let { error ->
            throw AssertionError("Loopback server error", error)
        }
    }

    fun close() {
        if (!closed.compareAndSet(expectedValue = false, newValue = true)) {
            return
        }
        runCloseHooks()
        signalWakePipe()
        awaitServerIdle()
        close(listenFd)
        close(wakeReadFd)
        close(wakeWriteFd)
    }

    private fun runCloseHooks() {
        closeHooksLock.lock()
        val hooks =
            try {
                closeHooks.toList().also { closeHooks.clear() }
            } finally {
                closeHooksLock.unlock()
            }
        for (hook in hooks) {
            hook()
        }
    }

    private fun signalWakePipe() {
        val signalByte = byteArrayOf(1)
        signalByte.usePinned { pinned -> write(wakeWriteFd, pinned.addressOf(0), 1uL) }
    }

    private fun awaitServerIdle() {
        stateCondition.lock()
        try {
            val deadline = NSDate.dateWithTimeIntervalSinceNow(SHUTDOWN_WAIT_SECONDS)
            while (!loopFinished || activeClients > 0) {
                if (!stateCondition.waitUntilDate(deadline)) {
                    break
                }
            }
        } finally {
            stateCondition.unlock()
        }
    }

    private fun runAcceptLoop(queue: platform.darwin.dispatch_queue_t) {
        try {
            memScoped {
                val fds = allocArray<pollfd>(POLL_FD_COUNT)
                while (!closed.load() && pollOnceAndAccept(fds, queue)) {
                    // Loop continues until closed or poll fatal error.
                }
            }
        } finally {
            stateCondition.lock()
            loopFinished = true
            stateCondition.broadcast()
            stateCondition.unlock()
        }
    }

    @Suppress("ReturnCount")
    private fun pollOnceAndAccept(
        fds: kotlinx.cinterop.CPointer<pollfd>,
        queue: platform.darwin.dispatch_queue_t,
    ): Boolean {
        fds[0].fd = listenFd
        fds[0].events = POLLIN.toShort()
        fds[0].revents = 0
        fds[1].fd = wakeReadFd
        fds[1].events = POLLIN.toShort()
        fds[1].revents = 0

        val ready = poll(fds, POLL_FD_COUNT.convert(), POLL_TIMEOUT_MS)
        if (ready < 0) {
            return errno == EINTR
        }
        if (closed.load() || (fds[1].revents.toInt() and POLLIN) != 0) {
            return false
        }
        if (ready > 0 && (fds[0].revents.toInt() and POLLIN) != 0) {
            drainAcceptedConnections(queue)
        }
        return true
    }

    private fun drainAcceptedConnections(queue: platform.darwin.dispatch_queue_t) {
        while (!closed.load()) {
            val clientFd = accept(listenFd, null, null)
            if (clientFd < 0) {
                val err = errno
                if (err == EINTR) {
                    continue
                }
                if (err != EAGAIN && err != EWOULDBLOCK) {
                    // Stop draining on unexpected accept failure.
                    return
                }
                return
            }
            configureClientSocket(clientFd)
            trackClientStart()
            dispatch_async(queue) { handleClient(clientFd) }
        }
    }

    private fun trackClientStart() {
        stateCondition.lock()
        activeClients++
        stateCondition.unlock()
    }

    private fun trackClientFinish() {
        stateCondition.lock()
        activeClients--
        stateCondition.broadcast()
        stateCondition.unlock()
    }

    @Suppress("TooGenericExceptionCaught")
    private fun handleClient(clientFd: Int) {
        try {
            val request = readHttpRequest(clientFd) ?: return
            requestsLock.lock()
            try {
                recordedRequests.add(request)
            } finally {
                requestsLock.unlock()
            }
            val response = handler(request)
            response.beforeWrite?.invoke()
            if (!closed.load()) {
                writeHttpResponse(clientFd, response)
            }
            shutdown(clientFd, SHUT_WR)
        } catch (e: Throwable) {
            unexpectedError.compareAndSet(null, e)
        } finally {
            close(clientFd)
            trackClientFinish()
        }
    }

    private fun readHttpRequest(clientFd: Int): AppleLoopbackRequest? {
        val headerBlock = readRawHeaderBlock(clientFd) ?: return null
        return parseHeaderBlock(headerBlock)
    }

    private fun readRawHeaderBlock(clientFd: Int): String? {
        val buffer = Buffer()
        val chunk = ByteArray(READ_CHUNK_BYTES)
        var headerEnd = -1L
        var reading = true
        chunk.usePinned { pinned ->
            while (reading && headerEnd < 0L && buffer.size < MAX_REQUEST_HEADER_BYTES) {
                val readBytes = recv(clientFd, pinned.addressOf(0), chunk.size.convert(), 0)
                when {
                    readBytes > 0 -> {
                        buffer.write(chunk, 0, readBytes.toInt())
                        headerEnd = buffer.indexOf(HEADER_TERMINATOR)
                    }
                    readBytes < 0 && errno == EINTR -> Unit
                    else -> reading = false
                }
            }
        }
        return if (headerEnd >= 0L) buffer.readUtf8(headerEnd) else null
    }

    @Suppress("ReturnCount")
    private fun parseHeaderBlock(headerBlock: String): AppleLoopbackRequest? {
        val lines = headerBlock.split("\r\n")
        val requestLine = lines.firstOrNull() ?: return null
        val firstSpace = requestLine.indexOf(' ')
        val secondSpace = if (firstSpace >= 0) requestLine.indexOf(' ', firstSpace + 1) else -1
        if (firstSpace <= 0 || secondSpace <= firstSpace) {
            return null
        }
        val method = requestLine.substring(0, firstSpace)
        val rawTarget = requestLine.substring(firstSpace + 1, secondSpace)
        val headers = LinkedHashMap<String, String>()
        for (idx in 1 until lines.size) {
            val line = lines[idx]
            val colon = line.indexOf(':')
            if (colon > 0) {
                headers[line.substring(0, colon).trim()] = line.substring(colon + 1).trim()
            }
        }
        return AppleLoopbackRequest(
            method = method,
            target = normalizeTarget(rawTarget),
            headers = headers,
        )
    }

    private fun writeHttpResponse(clientFd: Int, response: AppleLoopbackResponse) {
        val headerBytes = buildResponseHeaderBytes(response)
        if (sendAll(clientFd, headerBytes) && response.body.isNotEmpty()) {
            sendAll(clientFd, response.body)
        }
    }

    private fun buildResponseHeaderBytes(response: AppleLoopbackResponse): ByteArray {
        val sb = StringBuilder()
        sb.append("HTTP/1.1 ")
            .append(response.statusCode)
            .append(' ')
            .append(response.reasonPhrase)
            .append("\r\n")
        sb.append("Content-Length: ").append(response.body.size).append("\r\n")
        sb.append("Connection: close\r\n")
        for ((key, value) in response.headers) {
            if (
                !key.equals("Content-Length", ignoreCase = true) &&
                    !key.equals("Connection", ignoreCase = true)
            ) {
                sb.append(key).append(": ").append(value).append("\r\n")
            }
        }
        sb.append("\r\n")
        return sb.toString().encodeToByteArray()
    }

    @Suppress("ReturnCount")
    private fun sendAll(fd: Int, bytes: ByteArray): Boolean {
        if (bytes.isEmpty()) {
            return true
        }
        var offset = 0
        bytes.usePinned { pinned ->
            while (offset < bytes.size) {
                val remaining = bytes.size - offset
                val sent = send(fd, pinned.addressOf(offset), remaining.convert(), 0)
                if (sent > 0) {
                    offset += sent.toInt()
                } else if (sent < 0 && errno == EINTR) {
                    continue
                } else {
                    return false
                }
            }
        }
        return true
    }

    companion object {
        private const val LISTEN_BACKLOG = 32
        private const val POLL_FD_COUNT = 2
        private const val POLL_TIMEOUT_MS = 200
        private const val SHUTDOWN_WAIT_SECONDS = 3.0
        private const val SOCKET_TIMEOUT_SECONDS = 5L
        private const val READ_CHUNK_BYTES = 4096
        private const val MAX_REQUEST_HEADER_BYTES = 64L * 1024L
        private const val PORT_HIGH_OFFSET = 2
        private const val PORT_LOW_OFFSET = 3
        private const val BYTE_BITS = 8
        private const val BYTE_MASK = 0xFF
        private const val LOOPBACK_OCTET_1 = 127
        private const val LOOPBACK_OCTET_4 = 1
        private const val IP_OCTET_3_INDEX = 3
        private const val SCHEME_SEPARATOR_LENGTH = 3
        private val HEADER_TERMINATOR = "\r\n\r\n".encodeUtf8()

        fun start(
            handler: (AppleLoopbackRequest) -> AppleLoopbackResponse
        ): AppleLoopbackHttpServer {
            val listenFd = socket(AF_INET, SOCK_STREAM, 0)
            check(listenFd >= 0) { "socket() failed with errno=$errno" }
            var wakeReadFd = -1
            var wakeWriteFd = -1
            var initialized = false
            try {
                setIntSockOpt(listenFd, SOL_SOCKET, SO_REUSEADDR, 1)
                setIntSockOpt(listenFd, SOL_SOCKET, SO_NOSIGPIPE, 1)
                setNonBlocking(listenFd, enabled = true)

                val port = bindAndListenLoopback(listenFd)
                val pipePair = createWakePipe()
                wakeReadFd = pipePair.first
                wakeWriteFd = pipePair.second

                return AppleLoopbackHttpServer(
                        listenFd = listenFd,
                        wakeReadFd = wakeReadFd,
                        wakeWriteFd = wakeWriteFd,
                        port = port,
                        handler = handler,
                    )
                    .apply {
                        start()
                        initialized = true
                    }
            } finally {
                if (!initialized) {
                    close(listenFd)
                    if (wakeReadFd >= 0) close(wakeReadFd)
                    if (wakeWriteFd >= 0) close(wakeWriteFd)
                }
            }
        }

        private fun bindAndListenLoopback(listenFd: Int): Int = memScoped {
            val addr = alloc<sockaddr_in>()
            memset(addr.ptr, 0, sizeOf<sockaddr_in>().convert())
            addr.sin_len = sizeOf<sockaddr_in>().convert()
            addr.sin_family = AF_INET.convert()
            addr.sin_port = 0u
            val ipBytes = addr.sin_addr.ptr.reinterpret<ByteVar>()
            ipBytes[0] = LOOPBACK_OCTET_1.toByte()
            ipBytes[1] = 0
            ipBytes[2] = 0
            ipBytes[IP_OCTET_3_INDEX] = LOOPBACK_OCTET_4.toByte()

            check(bind(listenFd, addr.ptr.reinterpret(), sizeOf<sockaddr_in>().convert()) == 0) {
                "bind(127.0.0.1:0) failed with errno=$errno"
            }
            check(listen(listenFd, LISTEN_BACKLOG) == 0) { "listen() failed with errno=$errno" }

            val bound = alloc<sockaddr_in>()
            val addrLen = alloc<socklen_tVar>()
            addrLen.value = sizeOf<sockaddr_in>().convert()
            check(getsockname(listenFd, bound.ptr.reinterpret(), addrLen.ptr) == 0) {
                "getsockname() failed with errno=$errno"
            }
            val boundBytes = bound.ptr.reinterpret<ByteVar>()
            val port =
                ((boundBytes[PORT_HIGH_OFFSET].toInt() and BYTE_MASK) shl BYTE_BITS) or
                    (boundBytes[PORT_LOW_OFFSET].toInt() and BYTE_MASK)
            check(port > 0) { "Expected ephemeral port > 0, got $port" }
            port
        }

        private fun createWakePipe(): Pair<Int, Int> = memScoped {
            val pipeFds = allocArray<IntVar>(2)
            check(pipe(pipeFds) == 0) { "pipe() failed with errno=$errno" }
            val readFd = pipeFds[0]
            val writeFd = pipeFds[1]
            setNonBlocking(readFd, enabled = true)
            setNonBlocking(writeFd, enabled = true)
            readFd to writeFd
        }

        private fun configureClientSocket(clientFd: Int) {
            setNonBlocking(clientFd, enabled = false)
            setIntSockOpt(clientFd, SOL_SOCKET, SO_NOSIGPIPE, 1)
            setSocketTimeout(clientFd, SO_RCVTIMEO, SOCKET_TIMEOUT_SECONDS)
            setSocketTimeout(clientFd, SO_SNDTIMEO, SOCKET_TIMEOUT_SECONDS)
        }

        private fun setIntSockOpt(fd: Int, level: Int, option: Int, value: Int) {
            memScoped {
                val optVal = alloc<IntVar>()
                optVal.value = value
                setsockopt(fd, level, option, optVal.ptr, sizeOf<IntVar>().convert())
            }
        }

        private fun setSocketTimeout(fd: Int, option: Int, seconds: Long) {
            memScoped {
                val tv = alloc<timeval>()
                tv.tv_sec = seconds
                tv.tv_usec = 0
                setsockopt(fd, SOL_SOCKET, option, tv.ptr, sizeOf<timeval>().convert())
            }
        }

        private fun setNonBlocking(fd: Int, enabled: Boolean) {
            val current = fcntl(fd, F_GETFL, 0)
            if (current >= 0) {
                val next = if (enabled) current or O_NONBLOCK else current and O_NONBLOCK.inv()
                fcntl(fd, F_SETFL, next)
            }
        }

        private fun normalizeTarget(rawTarget: String): String {
            val schemeIdx = rawTarget.indexOf("://")
            if (schemeIdx < 0) {
                return rawTarget
            }
            val slashIdx = rawTarget.indexOf('/', schemeIdx + SCHEME_SEPARATOR_LENGTH)
            return if (slashIdx >= 0) rawTarget.substring(slashIdx) else "/"
        }
    }
}

private const val HTTP_OK = 200
private const val HTTP_MOVED_PERMANENTLY = 301
private const val HTTP_FOUND = 302
private const val HTTP_TEMPORARY_REDIRECT = 307
private const val HTTP_FORBIDDEN = 403
private const val HTTP_NOT_FOUND = 404

private fun defaultReasonPhrase(statusCode: Int): String =
    when (statusCode) {
        HTTP_OK -> "OK"
        HTTP_MOVED_PERMANENTLY -> "Moved Permanently"
        HTTP_FOUND -> "Found"
        HTTP_TEMPORARY_REDIRECT -> "Temporary Redirect"
        HTTP_FORBIDDEN -> "Forbidden"
        HTTP_NOT_FOUND -> "Not Found"
        else -> "Response"
    }
