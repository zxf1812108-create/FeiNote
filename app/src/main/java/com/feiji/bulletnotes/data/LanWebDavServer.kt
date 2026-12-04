package com.feiji.bulletnotes.data

import android.content.Context
import android.net.Uri
import android.provider.DocumentsContract
import android.util.Base64
import android.util.Log
import android.webkit.MimeTypeMap
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import java.io.BufferedInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileInputStream
import java.io.InputStream
import java.net.Inet4Address
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.NetworkInterface
import java.net.ServerSocket
import java.net.Socket
import java.net.SocketException
import java.net.URLDecoder
import java.security.MessageDigest
import java.security.SecureRandom
import java.time.Instant
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap

/**
 * 局域网网络磁盘服务（标准 RFC 4918 WebDAV + HTTP Range 流式播放 + 浏览器目录画廊）：
 * - 优先映射用户已授权的本地飞记文件夹（含「图片/」「视频/」及备份文件）；若尚未选择文件夹则自动映射应用私有媒体目录（图片/、视频/）；
 * - 零 Windows 注册表配置即可直接挂载：通过 URL 嵌入式随机 6 位配对码（`/dav/<pin>/` 或 `\\<ip>@<port>\dav\<pin>\`），
 *   完美绕开 Windows WebClient 默认禁止 HTTP BasicAuth 的限制，Windows 映射网络驱动器、资源管理器直连、macOS 访达 ⌘K、Linux 均可开箱即用；
 * - 同时兼容标准 Basic 认证挂载（`/dav/`，密码为 6 位配对码）；
 * - 严格只读模式（防电脑端误删手机数据），严格路径穿越校验，仅允许局域网私有 IP + Host 白名单，输错 5 次锁定 5 分钟，闲置 30 分钟自动停服。
 */
object LanWebDavServer {
    private const val TAG = "FeiJiLanDisk"
    const val BASE_PORT = 8688
    private const val PORT_SEARCH_COUNT = 20
    private const val SOCKET_TIMEOUT_MS = 60_000
    private const val MAX_HEADER_BYTES = 16 * 1024
    private const val MAX_BODY_BYTES = 256 * 1024
    private const val IDLE_TIMEOUT_MS = 30 * 60_000L
    private const val MAX_AUTH_FAILURES = 5
    private const val LOCKOUT_DURATION_MS = 5 * 60_000L
    private const val TEMP_FILE_PREFIX = ".__feiji_tmp_"
    private const val STREAM_BUFFER_BYTES = 64 * 1024

    private val secureRandom = SecureRandom()
    private val rfc1123Formatter = DateTimeFormatter.RFC_1123_DATE_TIME.withZone(ZoneOffset.UTC)
    private val iso8601Formatter = DateTimeFormatter.ISO_INSTANT

    data class LanDiskState(
        val running: Boolean = false,
        val port: Int = BASE_PORT,
        val ips: List<String> = emptyList(),
        val pin: String = "",
        val mappedFolderLabel: String = "",
        val usingSafFolder: Boolean = false,
        val lastClientIp: String? = null,
        val errorMessage: String? = null
    ) {
        val primaryIp: String
            get() = ips.firstOrNull() ?: "127.0.0.1"

        fun davUrls(): List<String> {
            val hostList = if (ips.isNotEmpty()) ips else listOf("127.0.0.1")
            return if (running && pin.isNotEmpty()) {
                hostList.map { "http://$it:$port/dav/$pin/" }
            } else {
                hostList.map { "http://$it:$port/dav/<配对码>/" }
            }
        }

        fun windowsUncPaths(): List<String> {
            val hostList = if (ips.isNotEmpty()) ips else listOf("127.0.0.1")
            return if (running && pin.isNotEmpty()) {
                hostList.map { "\\\\$it@$port\\dav\\$pin\\" }
            } else {
                hostList.map { "\\\\$it@$port\\dav\\<配对码>\\" }
            }
        }

        val primaryDavUrl: String
            get() = davUrls().first()
    }

    private data class DavHttpRequest(
        val method: String,
        val rawPath: String,
        val headers: Map<String, String>
    )

    private data class FailureRecord(
        val count: Int,
        val lockedUntilMs: Long
    )

    private data class AuthResult(
        val authorized: Boolean,
        val lockedOut: Boolean = false,
        val baseHrefPrefix: String = "/dav",
        val relativeSegments: List<String> = emptyList(),
        val requireBasicChallenge: Boolean = false
    )

    private sealed class DiskNode {
        abstract val name: String
        abstract val isDirectory: Boolean
        abstract val size: Long
        abstract val lastModifiedMs: Long
        abstract val mimeType: String
        abstract val etag: String

        data class SafNode(
            val treeUri: Uri,
            val docId: String,
            val docUri: Uri,
            override val name: String,
            override val isDirectory: Boolean,
            override val size: Long,
            override val lastModifiedMs: Long,
            override val mimeType: String
        ) : DiskNode() {
            override val etag: String
                get() = "\"saf-${docId.hashCode()}-${size}-${lastModifiedMs}\""
        }

        data class VirtualRootNode(
            override val name: String = "飞记媒体",
            override val lastModifiedMs: Long = System.currentTimeMillis()
        ) : DiskNode() {
            override val isDirectory: Boolean = true
            override val size: Long = 0L
            override val mimeType: String = "httpd/unix-directory"
            override val etag: String = "\"vroot-$lastModifiedMs\""
        }

        data class LocalFileNode(
            val file: File,
            override val name: String,
            override val isDirectory: Boolean,
            override val size: Long,
            override val lastModifiedMs: Long,
            override val mimeType: String
        ) : DiskNode() {
            override val etag: String
                get() = "\"file-${file.name.hashCode()}-${size}-${lastModifiedMs}\""
        }
    }

    private val _state = MutableStateFlow(LanDiskState())
    val state: StateFlow<LanDiskState> = _state.asStateFlow()

    private val lifecycleLock = Any()
    private var serverSocket: ServerSocket? = null
    private var scope: CoroutineScope? = null
    private var onIdleTimeoutCallback: (() -> Unit)? = null

    @Volatile private var currentPin: String = ""
    @Volatile private var lastActivityMs: Long = 0L

    private val failureRecords = ConcurrentHashMap<String, FailureRecord>()

    fun previewLocalIps(): List<String> = detectLocalIpv4Addresses()

    fun start(context: Context, onIdleTimeout: () -> Unit): Boolean = synchronized(lifecycleLock) {
        if (_state.value.running && serverSocket != null) {
            onIdleTimeoutCallback = onIdleTimeout
            return true
        }

        val appContext = context.applicationContext
        val socket = bindAvailableSocket()
        if (socket == null) {
            _state.value = LanDiskState(
                running = false,
                errorMessage = "无法绑定局域网磁盘端口，请稍后重试"
            )
            return false
        }

        val port = socket.localPort
        val pin = generatePin()
        currentPin = pin
        failureRecords.clear()
        lastActivityMs = System.currentTimeMillis()
        onIdleTimeoutCallback = onIdleTimeout
        serverSocket = socket

        val safFolderName = BackupManager.getBackupFolderDisplayName(appContext)
        val usingSaf = safFolderName != null && BackupManager.getAuthorizedBackupTreeUri(appContext) != null
        val mappedLabel = if (usingSaf) {
            safFolderName ?: "已授权本地文件夹"
        } else {
            "应用私有媒体目录（图片 / 视频）"
        }

        val localIps = detectLocalIpv4Addresses()
        _state.value = LanDiskState(
            running = true,
            port = port,
            ips = localIps,
            pin = pin,
            mappedFolderLabel = mappedLabel,
            usingSafFolder = usingSaf,
            lastClientIp = null,
            errorMessage = null
        )

        val serverScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        scope = serverScope

        serverScope.launch {
            while (isActive && !socket.isClosed) {
                val client = try {
                    socket.accept()
                } catch (_: SocketException) {
                    break
                } catch (e: Exception) {
                    Log.w(TAG, "Accept error", e)
                    continue
                }
                launch {
                    handleClient(appContext, client)
                }
            }
        }

        // 闲置 30 分钟自动停服，并周期性刷新局域网 IP 与映射目录标签
        serverScope.launch {
            while (isActive) {
                delay(60_000L)
                val now = System.currentTimeMillis()
                if (now - lastActivityMs >= IDLE_TIMEOUT_MS) {
                    Log.i(TAG, "LAN WebDAV disk idle timeout reached, stopping automatically")
                    onIdleTimeoutCallback?.invoke()
                    break
                }
                val refreshedIps = detectLocalIpv4Addresses()
                val cur = _state.value
                if (refreshedIps != cur.ips) {
                    _state.value = cur.copy(ips = refreshedIps)
                }
            }
        }

        true
    }

    fun stop() = synchronized(lifecycleLock) {
        onIdleTimeoutCallback = null
        runCatching { serverSocket?.close() }
        serverSocket = null
        scope?.cancel()
        scope = null
        failureRecords.clear()
        currentPin = ""
        _state.value = LanDiskState(running = false)
    }

    fun refreshPin() = synchronized(lifecycleLock) {
        if (!_state.value.running) return
        val nextPin = generatePin()
        currentPin = nextPin
        failureRecords.clear()
        lastActivityMs = System.currentTimeMillis()
        _state.value = _state.value.copy(
            pin = nextPin,
            lastClientIp = null
        )
    }

    private fun bindAvailableSocket(): ServerSocket? {
        for (offset in 0 until PORT_SEARCH_COUNT) {
            val port = BASE_PORT + offset
            try {
                return ServerSocket().apply {
                    reuseAddress = true
                    bind(InetSocketAddress(port))
                }
            } catch (_: Exception) {
                // 端口占用时顺延尝试下一个
            }
        }
        return null
    }

    private fun generatePin(): String {
        val number = secureRandom.nextInt(1_000_000)
        return String.format(Locale.US, "%06d", number)
    }

    private fun handleClient(appContext: Context, socket: Socket) {
        socket.use { sock ->
            try {
                sock.soTimeout = SOCKET_TIMEOUT_MS
                val clientIp = sock.inetAddress?.hostAddress ?: "unknown"
                if (!isAllowedClientAddress(sock.inetAddress)) {
                    writeSimpleResponse(sock, 403, "Forbidden", "text/plain; charset=utf-8", "仅允许局域网设备访问".toByteArray(Charsets.UTF_8))
                    return
                }

                val req = readHttpRequest(BufferedInputStream(sock.getInputStream())) ?: return
                if (!isAllowedHostHeader(req.headers["host"])) {
                    writeSimpleResponse(sock, 403, "Forbidden", "text/plain; charset=utf-8", "非法 Host 访问".toByteArray(Charsets.UTF_8))
                    return
                }

                routeWebDavRequest(appContext, sock, clientIp, req)
            } catch (_: Exception) {
                // 客户端断开或视频拖动中断连接属正常现象
            }
        }
    }

    private fun routeWebDavRequest(
        appContext: Context,
        sock: Socket,
        clientIp: String,
        req: DavHttpRequest
    ) {
        val method = req.method.uppercase(Locale.US)

        // 检查 IP 是否因多次错码处于锁定状态
        val now = System.currentTimeMillis()
        val failRec = failureRecords[clientIp]
        if (failRec != null && failRec.lockedUntilMs > now) {
            writeSimpleResponse(
                sock,
                429,
                "Too Many Requests",
                "text/plain; charset=utf-8",
                "配对码错误次数过多，请 5 分钟后再试".toByteArray(Charsets.UTF_8)
            )
            return
        }

        // 解析路径并做严格穿越校验
        val decodedSegments = parseSafePathSegments(req.rawPath)
        if (decodedSegments == null) {
            writeSimpleResponse(sock, 400, "Bad Request", "text/plain; charset=utf-8", "非法路径".toByteArray(Charsets.UTF_8))
            return
        }

        // 支持：
        // 1) /dav/<6位配对码>/... （Windows 资源管理器 / macOS 访达零配置免 BasicAuth 挂载）
        // 2) /dav/... （标准 WebDAV BasicAuth 挂载，密码为 6 位配对码）
        val auth = authenticateRequest(clientIp, decodedSegments, req.headers["authorization"])
        if (auth.lockedOut) {
            writeSimpleResponse(
                sock,
                429,
                "Too Many Requests",
                "text/plain; charset=utf-8",
                "配对码错误次数过多，请 5 分钟后再试".toByteArray(Charsets.UTF_8)
            )
            return
        }
        if (!auth.authorized) {
            if (auth.requireBasicChallenge) {
                writeSimpleResponse(
                    sock,
                    401,
                    "Unauthorized",
                    "text/plain; charset=utf-8",
                    "需要输入飞记 6 位配对码作为密码".toByteArray(Charsets.UTF_8),
                    extraHeaders = listOf(
                        "WWW-Authenticate: Basic realm=\"FeiNote Disk\", charset=\"UTF-8\"",
                        "DAV: 1",
                        "MS-Author-Via: DAV"
                    )
                )
            } else {
                writeSimpleResponse(
                    sock,
                    403,
                    "Forbidden",
                    "text/plain; charset=utf-8",
                    "配对码无效或已刷新，请在飞记手机端复制最新网络磁盘地址".toByteArray(Charsets.UTF_8)
                )
            }
            return
        }

        lastActivityMs = now
        if (_state.value.lastClientIp != clientIp) {
            _state.value = _state.value.copy(lastClientIp = clientIp)
        }

        when (method) {
            "OPTIONS" -> {
                writeSimpleResponse(
                    sock,
                    200,
                    "OK",
                    "text/plain; charset=utf-8",
                    ByteArray(0),
                    extraHeaders = listOf(
                        "DAV: 1",
                        "MS-Author-Via: DAV",
                        "Allow: OPTIONS, GET, HEAD, PROPFIND"
                    )
                )
            }

            "PROPFIND" -> handlePropfind(appContext, sock, req, auth.baseHrefPrefix, auth.relativeSegments)
            "GET" -> handleGetOrHead(appContext, sock, req, auth.baseHrefPrefix, auth.relativeSegments, headOnly = false)
            "HEAD" -> handleGetOrHead(appContext, sock, req, auth.baseHrefPrefix, auth.relativeSegments, headOnly = true)

            "PUT", "POST", "DELETE", "MKCOL", "MOVE", "COPY", "PROPPATCH", "LOCK", "UNLOCK" -> {
                writeSimpleResponse(
                    sock,
                    405,
                    "Method Not Allowed",
                    "text/plain; charset=utf-8",
                    "飞记局域网网络磁盘当前为只读模式，不支持修改或删除文件".toByteArray(Charsets.UTF_8),
                    extraHeaders = listOf("Allow: OPTIONS, GET, HEAD, PROPFIND")
                )
            }

            else -> {
                writeSimpleResponse(
                    sock,
                    405,
                    "Method Not Allowed",
                    "text/plain; charset=utf-8",
                    "不支持的请求方法".toByteArray(Charsets.UTF_8),
                    extraHeaders = listOf("Allow: OPTIONS, GET, HEAD, PROPFIND")
                )
            }
        }
    }

    private fun authenticateRequest(
        clientIp: String,
        segments: List<String>,
        authorizationHeader: String?
    ): AuthResult {
        val activePin = currentPin
        if (activePin.isEmpty()) return AuthResult(authorized = false)

        // 路由 1：/dav/<pin>/...（首段是 dav，且第二段精确匹配 6 位数字配对码）
        if (segments.size >= 2 && segments[0].equals("dav", ignoreCase = true)) {
            val candidatePin = segments[1]
            if (isValidPinFormat(candidatePin)) {
                return if (constantTimeEquals(candidatePin, activePin)) {
                    failureRecords.remove(clientIp)
                    AuthResult(
                        authorized = true,
                        baseHrefPrefix = "/dav/$activePin",
                        relativeSegments = segments.drop(2)
                    )
                } else {
                    val locked = recordAuthFailure(clientIp)
                    AuthResult(authorized = false, lockedOut = locked)
                }
            }
        }

        // 路由 2：标准 WebDAV Basic Auth（/dav/... 或 /）
        val isDavRoot = segments.isEmpty() || segments[0].equals("dav", ignoreCase = true)
        if (!isDavRoot) {
            return AuthResult(authorized = false)
        }
        val relSegments = if (segments.isNotEmpty() && segments[0].equals("dav", ignoreCase = true)) {
            segments.drop(1)
        } else {
            segments
        }
        val basePrefix = if (segments.isNotEmpty() && segments[0].equals("dav", ignoreCase = true)) {
            "/dav"
        } else {
            ""
        }

        if (authorizationHeader.isNullOrBlank()) {
            return AuthResult(authorized = false, requireBasicChallenge = true)
        }
        if (!authorizationHeader.startsWith("Basic ", ignoreCase = true)) {
            return AuthResult(authorized = false, requireBasicChallenge = true)
        }

        val decoded = runCatching {
            val b64 = authorizationHeader.substring(6).trim()
            String(Base64.decode(b64, Base64.DEFAULT), Charsets.UTF_8)
        }.getOrNull() ?: return AuthResult(authorized = false, requireBasicChallenge = true)

        val colonIdx = decoded.indexOf(':')
        val password = if (colonIdx >= 0) decoded.substring(colonIdx + 1).trim() else decoded.trim()
        return if (constantTimeEquals(password, activePin)) {
            failureRecords.remove(clientIp)
            AuthResult(
                authorized = true,
                baseHrefPrefix = basePrefix,
                relativeSegments = relSegments
            )
        } else {
            val locked = recordAuthFailure(clientIp)
            AuthResult(authorized = false, lockedOut = locked, requireBasicChallenge = !locked)
        }
    }

    private fun recordAuthFailure(clientIp: String): Boolean {
        val now = System.currentTimeMillis()
        val prev = failureRecords[clientIp]
        val nextCount = if (prev == null || prev.lockedUntilMs in 1..now) 1 else prev.count + 1
        val lockedUntil = if (nextCount >= MAX_AUTH_FAILURES) now + LOCKOUT_DURATION_MS else 0L
        failureRecords[clientIp] = FailureRecord(nextCount, lockedUntil)
        return lockedUntil > now
    }

    private fun handlePropfind(
        appContext: Context,
        sock: Socket,
        req: DavHttpRequest,
        baseHrefPrefix: String,
        relativeSegments: List<String>
    ) {
        val targetNode = resolveNode(appContext, relativeSegments)
        if (targetNode == null) {
            writeSimpleResponse(sock, 404, "Not Found", "text/plain; charset=utf-8", "Not Found".toByteArray(Charsets.UTF_8))
            return
        }

        val depthHeader = req.headers["depth"]?.trim()?.lowercase(Locale.US) ?: "1"
        val includeChildren = targetNode.isDirectory && depthHeader != "0"

        val entries = mutableListOf<Pair<String, DiskNode>>()
        entries.add(buildHref(baseHrefPrefix, relativeSegments, targetNode.isDirectory) to targetNode)

        if (includeChildren) {
            val children = listChildren(appContext, targetNode)
            for (child in children) {
                val childSegments = relativeSegments + child.name
                entries.add(buildHref(baseHrefPrefix, childSegments, child.isDirectory) to child)
            }
        }

        val xml = buildString(entries.size * 380 + 160) {
            append("<?xml version=\"1.0\" encoding=\"utf-8\"?>\n")
            append("<d:multistatus xmlns:d=\"DAV:\">\n")
            for ((href, node) in entries) {
                append("  <d:response>\n")
                append("    <d:href>").append(xmlEscape(href)).append("</d:href>\n")
                append("    <d:propstat>\n")
                append("      <d:prop>\n")
                append("        <d:displayname>").append(xmlEscape(node.name)).append("</d:displayname>\n")
                if (node.isDirectory) {
                    append("        <d:resourcetype><d:collection/></d:resourcetype>\n")
                } else {
                    append("        <d:resourcetype/>\n")
                    append("        <d:getcontentlength>").append(node.size.coerceAtLeast(0L)).append("</d:getcontentlength>\n")
                    append("        <d:getcontenttype>").append(xmlEscape(node.mimeType)).append("</d:getcontenttype>\n")
                }
                val ts = if (node.lastModifiedMs > 0L) node.lastModifiedMs else System.currentTimeMillis()
                val instant = Instant.ofEpochMilli(ts)
                append("        <d:getlastmodified>").append(rfc1123Formatter.format(instant)).append("</d:getlastmodified>\n")
                append("        <d:creationdate>").append(iso8601Formatter.format(instant)).append("</d:creationdate>\n")
                append("        <d:getetag>").append(xmlEscape(node.etag)).append("</d:getetag>\n")
                append("      </d:prop>\n")
                append("      <d:status>HTTP/1.1 200 OK</d:status>\n")
                append("    </d:propstat>\n")
                append("  </d:response>\n")
            }
            append("</d:multistatus>\n")
        }

        writeSimpleResponse(
            sock,
            207,
            "Multi-Status",
            "application/xml; charset=utf-8",
            xml.toByteArray(Charsets.UTF_8),
            extraHeaders = listOf("DAV: 1", "MS-Author-Via: DAV")
        )
    }

    private fun handleGetOrHead(
        appContext: Context,
        sock: Socket,
        req: DavHttpRequest,
        baseHrefPrefix: String,
        relativeSegments: List<String>,
        headOnly: Boolean
    ) {
        val node = resolveNode(appContext, relativeSegments)
        if (node == null) {
            writeSimpleResponse(sock, 404, "Not Found", "text/plain; charset=utf-8", "Not Found".toByteArray(Charsets.UTF_8))
            return
        }

        if (node.isDirectory) {
            val htmlBytes = buildDirectoryHtml(appContext, node, baseHrefPrefix, relativeSegments)
                .toByteArray(Charsets.UTF_8)
            writeSimpleResponse(
                sock,
                200,
                "OK",
                "text/html; charset=utf-8",
                if (headOnly) ByteArray(0) else htmlBytes,
                contentLengthOverride = htmlBytes.size.toLong(),
                extraHeaders = listOf(
                    "DAV: 1",
                    "MS-Author-Via: DAV",
                    "Content-Security-Policy: default-src 'self'; style-src 'unsafe-inline'; img-src 'self'; media-src 'self'; base-uri 'none'; frame-ancestors 'none'"
                )
            )
            return
        }

        streamFileNode(appContext, sock, req, node, headOnly)
    }

    private fun streamFileNode(
        appContext: Context,
        sock: Socket,
        req: DavHttpRequest,
        node: DiskNode,
        headOnly: Boolean
    ) {
        val totalLength = node.size.coerceAtLeast(0L)
        val rangeHeader = req.headers["range"]
        var start = 0L
        var end = (totalLength - 1L).coerceAtLeast(0L)
        var isPartial = false

        if (!rangeHeader.isNullOrBlank() && rangeHeader.startsWith("bytes=", ignoreCase = true) && totalLength > 0L) {
            val spec = rangeHeader.substring(6).substringBefore(',').trim()
            val dashIdx = spec.indexOf('-')
            if (dashIdx >= 0) {
                val startPart = spec.substring(0, dashIdx).trim()
                val endPart = spec.substring(dashIdx + 1).trim()
                if (startPart.isEmpty() && endPart.isNotEmpty()) {
                    val suffix = endPart.toLongOrNull()
                    if (suffix != null && suffix > 0L) {
                        start = (totalLength - suffix).coerceAtLeast(0L)
                        end = totalLength - 1L
                        isPartial = true
                    }
                } else {
                    val parsedStart = startPart.toLongOrNull()
                    val parsedEnd = if (endPart.isEmpty()) totalLength - 1L else endPart.toLongOrNull()
                    if (parsedStart != null && parsedEnd != null && parsedStart in 0 until totalLength) {
                        start = parsedStart
                        end = parsedEnd.coerceIn(start, totalLength - 1L)
                        isPartial = true
                    }
                }
            }
            if (!isPartial) {
                writeSimpleResponse(
                    sock,
                    416,
                    "Range Not Satisfiable",
                    "text/plain; charset=utf-8",
                    ByteArray(0),
                    extraHeaders = listOf("Content-Range: bytes */$totalLength")
                )
                return
            }
        }

        val contentLength = if (totalLength == 0L) 0L else (end - start + 1L).coerceAtLeast(0L)
        val statusLine = if (isPartial) "HTTP/1.1 206 Partial Content" else "HTTP/1.1 200 OK"
        val lastModified = rfc1123Formatter.format(
            Instant.ofEpochMilli(if (node.lastModifiedMs > 0L) node.lastModifiedMs else System.currentTimeMillis())
        )
        val header = buildString {
            append(statusLine).append("\r\n")
            append("Content-Type: ").append(node.mimeType).append("\r\n")
            append("Accept-Ranges: bytes\r\n")
            if (isPartial) {
                append("Content-Range: bytes ").append(start).append('-').append(end)
                    .append('/').append(totalLength).append("\r\n")
            }
            append("Content-Length: ").append(contentLength).append("\r\n")
            append("Last-Modified: ").append(lastModified).append("\r\n")
            append("ETag: ").append(node.etag).append("\r\n")
            append("DAV: 1\r\n")
            append("MS-Author-Via: DAV\r\n")
            append("X-Content-Type-Options: nosniff\r\n")
            append("Connection: close\r\n\r\n")
        }

        val out = sock.getOutputStream()
        out.write(header.toByteArray(Charsets.ISO_8859_1))
        if (!headOnly && contentLength > 0L) {
            when (node) {
                is DiskNode.LocalFileNode -> {
                    java.io.RandomAccessFile(node.file, "r").use { raf ->
                        raf.seek(start)
                        copyBounded(
                            readFn = { buf, len -> raf.read(buf, 0, len) },
                            out = out,
                            bytesToCopy = contentLength
                        )
                    }
                }

                is DiskNode.SafNode -> {
                    val pfd = runCatching {
                        appContext.contentResolver.openFileDescriptor(node.docUri, "r")
                    }.getOrNull()
                    if (pfd != null) {
                        pfd.use { descriptor ->
                            FileInputStream(descriptor.fileDescriptor).use { fis ->
                                if (start > 0L) {
                                    val seeked = runCatching {
                                        fis.channel.position(start)
                                        true
                                    }.getOrDefault(false)
                                    if (!seeked) {
                                        skipFully(fis, start)
                                    }
                                }
                                copyBounded(
                                    readFn = { buf, len -> fis.read(buf, 0, len) },
                                    out = out,
                                    bytesToCopy = contentLength
                                )
                            }
                        }
                    } else {
                        appContext.contentResolver.openInputStream(node.docUri)?.use { input ->
                            if (start > 0L) skipFully(input, start)
                            copyBounded(
                                readFn = { buf, len -> input.read(buf, 0, len) },
                                out = out,
                                bytesToCopy = contentLength
                            )
                        }
                    }
                }

                is DiskNode.VirtualRootNode -> Unit
            }
        }
        out.flush()
    }

    private fun copyBounded(
        readFn: (ByteArray, Int) -> Int,
        out: java.io.OutputStream,
        bytesToCopy: Long
    ) {
        val buf = ByteArray(STREAM_BUFFER_BYTES)
        var remaining = bytesToCopy
        while (remaining > 0L) {
            val toRead = minOf(buf.size.toLong(), remaining).toInt()
            val n = readFn(buf, toRead)
            if (n <= 0) break
            out.write(buf, 0, n)
            remaining -= n
        }
    }

    private fun skipFully(input: InputStream, bytesToSkip: Long) {
        var remaining = bytesToSkip
        val discard = ByteArray(16 * 1024)
        while (remaining > 0L) {
            val skipped = input.skip(remaining)
            if (skipped > 0L) {
                remaining -= skipped
            } else {
                val n = input.read(discard, 0, minOf(discard.size.toLong(), remaining).toInt())
                if (n <= 0) break
                remaining -= n
            }
        }
    }

    /** 浏览器直接打开网络磁盘链接时的轻量目录与媒体预览页（所有文件名严格 HTML 转义）。 */
    private fun buildDirectoryHtml(
        appContext: Context,
        dirNode: DiskNode,
        baseHrefPrefix: String,
        relativeSegments: List<String>
    ): String {
        val children = listChildren(appContext, dirNode)
        val breadcrumb = if (relativeSegments.isEmpty()) "/" else "/" + relativeSegments.joinToString("/")
        val parentHref = if (relativeSegments.isEmpty()) null else buildHref(baseHrefPrefix, relativeSegments.dropLast(1), true)

        return buildString {
            append("<!DOCTYPE html><html lang=\"zh-CN\"><head><meta charset=\"utf-8\">")
            append("<meta name=\"viewport\" content=\"width=device-width,initial-scale=1\">")
            append("<title>飞记网络磁盘 - ").append(htmlEscape(breadcrumb)).append("</title>")
            append("<style>")
            append("body{font-family:-apple-system,BlinkMacSystemFont,'Segoe UI',sans-serif;background:#f7f6f2;color:#222;margin:0;padding:24px;max-width:980px;margin-inline:auto;}")
            append("h1{font-size:18px;margin:0 0 6px;} .sub{font-size:13px;color:#666;margin-bottom:16px;}")
            append(".grid{display:grid;grid-template-columns:repeat(auto-fill,minmax(170px,1fr));gap:12px;margin-top:14px;}")
            append(".card{background:#fff;border:1px solid #dddcd5;border-radius:10px;padding:10px;text-decoration:none;color:#222;display:flex;flex-direction:column;gap:6px;}")
            append(".card:hover{border-color:#999;} .thumb{width:100%;height:126px;object-fit:cover;border-radius:6px;background:#efeee9;}")
            append(".name{font-size:13px;word-break:break-all;line-height:1.35;} .meta{font-size:11px;color:#777;}")
            append(".list{display:flex;flex-direction:column;gap:6px;margin-top:8px;}")
            append(".row{background:#fff;border:1px solid #dddcd5;border-radius:8px;padding:10px 12px;text-decoration:none;color:#222;display:flex;justify-content:space-between;align-items:center;gap:12px;}")
            append(".row:hover{border-color:#999;}")
            append("</style></head><body>")
            append("<h1>飞记局域网网络磁盘（只读）</h1>")
            append("<div class=\"sub\">当前路径：").append(htmlEscape(breadcrumb)).append(" · 共 ").append(children.size).append(" 项</div>")
            if (parentHref != null) {
                append("<div class=\"list\"><a class=\"row\" href=\"").append(htmlEscape(parentHref)).append("\"><span>← 返回上一级</span><span class=\"meta\">目录</span></a></div>")
            }

            val dirsAndDocs = children.filter { it.isDirectory || (!it.mimeType.startsWith("image/") && !it.mimeType.startsWith("video/")) }
            val mediaItems = children.filter { !it.isDirectory && (it.mimeType.startsWith("image/") || it.mimeType.startsWith("video/")) }

            if (dirsAndDocs.isNotEmpty()) {
                append("<div class=\"list\">")
                for (child in dirsAndDocs) {
                    val href = buildHref(baseHrefPrefix, relativeSegments + child.name, child.isDirectory)
                    val label = if (child.isDirectory) "📁 ${child.name}/" else "📄 ${child.name}"
                    val meta = if (child.isDirectory) "文件夹" else formatByteSize(child.size)
                    append("<a class=\"row\" href=\"").append(htmlEscape(href)).append("\">")
                    append("<span class=\"name\">").append(htmlEscape(label)).append("</span>")
                    append("<span class=\"meta\">").append(htmlEscape(meta)).append("</span></a>")
                }
                append("</div>")
            }

            if (mediaItems.isNotEmpty()) {
                append("<div class=\"grid\">")
                for (item in mediaItems) {
                    val href = buildHref(baseHrefPrefix, relativeSegments + item.name, false)
                    val safeHref = htmlEscape(href)
                    if (item.mimeType.startsWith("image/")) {
                        append("<a class=\"card\" href=\"").append(safeHref).append("\" target=\"_blank\" rel=\"noopener\">")
                        append("<img class=\"thumb\" loading=\"lazy\" src=\"").append(safeHref).append("\" alt=\"").append(htmlEscape(item.name)).append("\">")
                        append("<div class=\"name\">").append(htmlEscape(item.name)).append("</div>")
                        append("<div class=\"meta\">").append(formatByteSize(item.size)).append("</div></a>")
                    } else {
                        append("<div class=\"card\">")
                        append("<video class=\"thumb\" controls preload=\"metadata\" src=\"").append(safeHref).append("\"></video>")
                        append("<a class=\"name\" style=\"color:#222;text-decoration:none;\" href=\"").append(safeHref).append("\" target=\"_blank\" rel=\"noopener\">").append(htmlEscape(item.name)).append("</a>")
                        append("<div class=\"meta\">视频 · ").append(formatByteSize(item.size)).append("</div></div>")
                    }
                }
                append("</div>")
            }

            if (children.isEmpty()) {
                append("<div class=\"sub\" style=\"margin-top:20px;\">当前目录为空</div>")
            }
            append("</body></html>")
        }
    }

    /** 将相对路径段解析为受限的本地 SAF 文档或私有媒体节点（杜绝任何路径穿越）。 */
    private fun resolveNode(appContext: Context, relativeSegments: List<String>): DiskNode? {
        val safTreeUri = BackupManager.getAuthorizedBackupTreeUri(appContext)
        if (safTreeUri != null) {
            return resolveSafNode(appContext, safTreeUri, relativeSegments)
        }
        return resolveInternalMediaNode(appContext, relativeSegments)
    }

    private fun resolveSafNode(appContext: Context, treeUri: Uri, relativeSegments: List<String>): DiskNode? {
        val rootDocId = runCatching { DocumentsContract.getTreeDocumentId(treeUri) }.getOrNull() ?: return null
        val rootDocUri = DocumentsContract.buildDocumentUriUsingTree(treeUri, rootDocId)
        var current: DiskNode.SafNode = querySingleSafNode(appContext, treeUri, rootDocId, rootDocUri)
            ?: DiskNode.SafNode(
                treeUri = treeUri,
                docId = rootDocId,
                docUri = rootDocUri,
                name = "飞记",
                isDirectory = true,
                size = 0L,
                lastModifiedMs = System.currentTimeMillis(),
                mimeType = "httpd/unix-directory"
            )

        for (segment in relativeSegments) {
            if (!current.isDirectory) return null
            if (isHiddenInternalName(segment)) return null
            val children = listSafChildren(appContext, current)
            current = children.firstOrNull { it.name == segment } ?: return null
        }
        return current
    }

    private fun querySingleSafNode(
        appContext: Context,
        treeUri: Uri,
        docId: String,
        docUri: Uri
    ): DiskNode.SafNode? {
        return runCatching {
            appContext.contentResolver.query(
                docUri,
                arrayOf(
                    DocumentsContract.Document.COLUMN_DISPLAY_NAME,
                    DocumentsContract.Document.COLUMN_MIME_TYPE,
                    DocumentsContract.Document.COLUMN_SIZE,
                    DocumentsContract.Document.COLUMN_LAST_MODIFIED
                ),
                null,
                null,
                null
            )?.use { cursor ->
                if (!cursor.moveToFirst()) return@use null
                val name = cursor.getString(0)?.takeIf { it.isNotBlank() } ?: "飞记"
                val mime = cursor.getString(1) ?: DocumentsContract.Document.MIME_TYPE_DIR
                val isDir = mime == DocumentsContract.Document.MIME_TYPE_DIR
                val size = if (!isDir && !cursor.isNull(2)) cursor.getLong(2).coerceAtLeast(0L) else 0L
                val lastMod = if (!cursor.isNull(3)) cursor.getLong(3) else System.currentTimeMillis()
                DiskNode.SafNode(
                    treeUri = treeUri,
                    docId = docId,
                    docUri = docUri,
                    name = name,
                    isDirectory = isDir,
                    size = size,
                    lastModifiedMs = lastMod,
                    mimeType = if (isDir) "httpd/unix-directory" else resolveMimeType(name, mime)
                )
            }
        }.getOrNull()
    }

    private fun listSafChildren(appContext: Context, parent: DiskNode.SafNode): List<DiskNode.SafNode> {
        if (!parent.isDirectory) return emptyList()
        val childrenUri = DocumentsContract.buildChildDocumentsUriUsingTree(parent.treeUri, parent.docId)
        val result = mutableListOf<DiskNode.SafNode>()
        runCatching {
            appContext.contentResolver.query(
                childrenUri,
                arrayOf(
                    DocumentsContract.Document.COLUMN_DOCUMENT_ID,
                    DocumentsContract.Document.COLUMN_DISPLAY_NAME,
                    DocumentsContract.Document.COLUMN_MIME_TYPE,
                    DocumentsContract.Document.COLUMN_SIZE,
                    DocumentsContract.Document.COLUMN_LAST_MODIFIED
                ),
                null,
                null,
                null
            )?.use { cursor ->
                val idCol = cursor.getColumnIndex(DocumentsContract.Document.COLUMN_DOCUMENT_ID)
                val nameCol = cursor.getColumnIndex(DocumentsContract.Document.COLUMN_DISPLAY_NAME)
                val mimeCol = cursor.getColumnIndex(DocumentsContract.Document.COLUMN_MIME_TYPE)
                val sizeCol = cursor.getColumnIndex(DocumentsContract.Document.COLUMN_SIZE)
                val modCol = cursor.getColumnIndex(DocumentsContract.Document.COLUMN_LAST_MODIFIED)
                while (cursor.moveToNext()) {
                    val docId = if (idCol >= 0) cursor.getString(idCol) else null
                    val name = if (nameCol >= 0) cursor.getString(nameCol) else null
                    if (docId.isNullOrBlank() || name.isNullOrBlank()) continue
                    if (isHiddenInternalName(name)) continue
                    val rawMime = if (mimeCol >= 0) cursor.getString(mimeCol) else null
                    val isDir = rawMime == DocumentsContract.Document.MIME_TYPE_DIR
                    val size = if (!isDir && sizeCol >= 0 && !cursor.isNull(sizeCol)) {
                        cursor.getLong(sizeCol).coerceAtLeast(0L)
                    } else {
                        0L
                    }
                    val lastMod = if (modCol >= 0 && !cursor.isNull(modCol)) {
                        cursor.getLong(modCol)
                    } else {
                        System.currentTimeMillis()
                    }
                    val docUri = DocumentsContract.buildDocumentUriUsingTree(parent.treeUri, docId)
                    result.add(
                        DiskNode.SafNode(
                            treeUri = parent.treeUri,
                            docId = docId,
                            docUri = docUri,
                            name = name,
                            isDirectory = isDir,
                            size = size,
                            lastModifiedMs = lastMod,
                            mimeType = if (isDir) "httpd/unix-directory" else resolveMimeType(name, rawMime)
                        )
                    )
                }
            }
        }
        return result.sortedWith(
            compareByDescending<DiskNode.SafNode> { it.isDirectory }
                .thenByDescending { it.lastModifiedMs }
                .thenBy { it.name.lowercase(Locale.ROOT) }
        )
    }

    private fun resolveInternalMediaNode(appContext: Context, relativeSegments: List<String>): DiskNode? {
        if (relativeSegments.isEmpty()) {
            return DiskNode.VirtualRootNode()
        }
        val topDir = when (relativeSegments[0]) {
            "图片" -> File(appContext.filesDir, "note_images")
            "视频" -> File(appContext.filesDir, "note_videos")
            else -> return null
        }
        if (relativeSegments.size == 1) {
            return DiskNode.LocalFileNode(
                file = topDir,
                name = relativeSegments[0],
                isDirectory = true,
                size = 0L,
                lastModifiedMs = if (topDir.exists()) topDir.lastModified() else System.currentTimeMillis(),
                mimeType = "httpd/unix-directory"
            )
        }
        if (relativeSegments.size > 2) return null
        val fileName = relativeSegments[1]
        if (isHiddenInternalName(fileName)) return null
        val candidate = File(topDir, fileName)
        val baseCanonical = runCatching { topDir.canonicalPath }.getOrNull() ?: return null
        val targetCanonical = runCatching { candidate.canonicalPath }.getOrNull() ?: return null
        if (!targetCanonical.startsWith(baseCanonical + File.separator)) return null
        if (!candidate.isFile) return null
        return DiskNode.LocalFileNode(
            file = candidate,
            name = candidate.name,
            isDirectory = false,
            size = candidate.length().coerceAtLeast(0L),
            lastModifiedMs = candidate.lastModified(),
            mimeType = resolveMimeType(candidate.name, null)
        )
    }

    private fun listChildren(appContext: Context, parent: DiskNode): List<DiskNode> {
        return when (parent) {
            is DiskNode.SafNode -> listSafChildren(appContext, parent)
            is DiskNode.VirtualRootNode -> {
                val imagesDir = File(appContext.filesDir, "note_images")
                val videosDir = File(appContext.filesDir, "note_videos")
                listOf(
                    DiskNode.LocalFileNode(
                        file = imagesDir,
                        name = "图片",
                        isDirectory = true,
                        size = 0L,
                        lastModifiedMs = if (imagesDir.exists()) imagesDir.lastModified() else System.currentTimeMillis(),
                        mimeType = "httpd/unix-directory"
                    ),
                    DiskNode.LocalFileNode(
                        file = videosDir,
                        name = "视频",
                        isDirectory = true,
                        size = 0L,
                        lastModifiedMs = if (videosDir.exists()) videosDir.lastModified() else System.currentTimeMillis(),
                        mimeType = "httpd/unix-directory"
                    )
                )
            }

            is DiskNode.LocalFileNode -> {
                if (!parent.isDirectory || !parent.file.isDirectory) return emptyList()
                val baseCanonical = runCatching { parent.file.canonicalPath }.getOrNull() ?: return emptyList()
                parent.file.listFiles().orEmpty()
                    .filter { child ->
                        child.isFile &&
                            !isHiddenInternalName(child.name) &&
                            runCatching { child.canonicalPath.startsWith(baseCanonical + File.separator) }.getOrDefault(false)
                    }
                    .sortedByDescending { it.lastModified() }
                    .map { child ->
                        DiskNode.LocalFileNode(
                            file = child,
                            name = child.name,
                            isDirectory = false,
                            size = child.length().coerceAtLeast(0L),
                            lastModifiedMs = child.lastModified(),
                            mimeType = resolveMimeType(child.name, null)
                        )
                    }
            }
        }
    }

    private fun isHiddenInternalName(name: String): Boolean {
        return name.startsWith(TEMP_FILE_PREFIX) ||
            name == ".nomedia" ||
            name == ".DS_Store" ||
            name.equals("desktop.ini", ignoreCase = true) ||
            name.equals("thumbs.db", ignoreCase = true) ||
            name.startsWith("._")
    }

    private fun resolveMimeType(fileName: String, providerMime: String?): String {
        if (!providerMime.isNullOrBlank() && providerMime != "application/octet-stream") {
            return providerMime
        }
        val ext = fileName.substringAfterLast('.', "").lowercase(Locale.ROOT)
        return when (ext) {
            "jpg", "jpeg" -> "image/jpeg"
            "png" -> "image/png"
            "webp" -> "image/webp"
            "gif" -> "image/gif"
            "heic" -> "image/heic"
            "mp4", "m4v" -> "video/mp4"
            "mov" -> "video/quicktime"
            "webm" -> "video/webm"
            "mkv" -> "video/x-matroska"
            "json" -> "application/json; charset=utf-8"
            "txt", "md" -> "text/plain; charset=utf-8"
            else -> MimeTypeMap.getSingleton().getMimeTypeFromExtension(ext) ?: "application/octet-stream"
        }
    }

    private fun parseSafePathSegments(rawPath: String): List<String>? {
        val pathOnly = rawPath.substringBefore('?').substringBefore('#')
        if (pathOnly.contains('\\') || pathOnly.contains('\u0000')) return null
        val rawSegments = pathOnly.split('/').filter { it.isNotEmpty() }
        val decoded = ArrayList<String>(rawSegments.size)
        for (seg in rawSegments) {
            // 按 RFC 3986 保留 '+' 字面含义（不将其解码为空格）
            val safeEncoded = seg.replace("+", "%2B")
            val item = runCatching { URLDecoder.decode(safeEncoded, "UTF-8") }.getOrNull() ?: return null
            if (item.isEmpty() || item == "." || item == ".." || item.contains('/') || item.contains('\\') || item.contains('\u0000')) {
                return null
            }
            if (item.any { it.code < 0x20 || it.code == 0x7F }) return null
            decoded.add(item)
        }
        return decoded
    }

    private fun buildHref(baseHrefPrefix: String, relativeSegments: List<String>, isDirectory: Boolean): String {
        val sb = StringBuilder()
        if (baseHrefPrefix.isNotEmpty()) {
            sb.append(baseHrefPrefix.trimEnd('/'))
        }
        for (seg in relativeSegments) {
            sb.append('/').append(percentEncodeSegment(seg))
        }
        if (sb.isEmpty()) {
            sb.append('/')
        } else if (isDirectory && !sb.endsWith("/")) {
            sb.append('/')
        }
        return sb.toString()
    }

    private fun percentEncodeSegment(segment: String): String {
        val bytes = segment.toByteArray(Charsets.UTF_8)
        val hex = "0123456789ABCDEF"
        val sb = StringBuilder(bytes.size * 2)
        for (b in bytes) {
            val c = b.toInt() and 0xFF
            val isUnreserved = (c in 'A'.code..'Z'.code) ||
                (c in 'a'.code..'z'.code) ||
                (c in '0'.code..'9'.code) ||
                c == '-'.code || c == '.'.code || c == '_'.code || c == '~'.code
            if (isUnreserved) {
                sb.append(c.toChar())
            } else {
                sb.append('%')
                sb.append(hex[c ushr 4])
                sb.append(hex[c and 0x0F])
            }
        }
        return sb.toString()
    }

    private fun readHttpRequest(input: BufferedInputStream): DavHttpRequest? {
        val headerBytes = ByteArrayOutputStream()
        var state = 0
        while (headerBytes.size() < MAX_HEADER_BYTES) {
            val b = input.read()
            if (b == -1) return null
            headerBytes.write(b)
            state = when {
                state == 0 && b == '\r'.code -> 1
                state == 1 && b == '\n'.code -> 2
                state == 2 && b == '\r'.code -> 3
                state == 3 && b == '\n'.code -> 4
                b == '\r'.code -> 1
                else -> 0
            }
            if (state == 4) break
        }
        if (state != 4) return null

        val headerText = headerBytes.toString("ISO-8859-1")
        val lines = headerText.split("\r\n")
        if (lines.isEmpty()) return null
        val requestLineParts = lines[0].trim().split(' ')
        if (requestLineParts.size < 2) return null

        val method = requestLineParts[0].trim()
        var target = requestLineParts[1].trim()
        // 部分 WebDAV 客户端可能发送绝对 URI（如 http://192.168.1.5:8688/dav/...）
        if (target.startsWith("http://", ignoreCase = true) || target.startsWith("https://", ignoreCase = true)) {
            val afterScheme = target.substringAfter("://")
            val slashIdx = afterScheme.indexOf('/')
            target = if (slashIdx >= 0) afterScheme.substring(slashIdx) else "/"
        }

        val headers = LinkedHashMap<String, String>()
        for (i in 1 until lines.size) {
            val line = lines[i]
            if (line.isEmpty()) break
            val colon = line.indexOf(':')
            if (colon > 0) {
                val key = line.substring(0, colon).trim().lowercase(Locale.US)
                val value = line.substring(colon + 1).trim()
                headers[key] = value
            }
        }

        // 若 PROPFIND 等请求带有 XML 请求体，礼貌读完避免 TCP RST
        val contentLength = headers["content-length"]?.toIntOrNull() ?: 0
        if (contentLength in 1..MAX_BODY_BYTES) {
            val discard = ByteArray(minOf(contentLength, 8192))
            var remaining = contentLength
            while (remaining > 0) {
                val n = input.read(discard, 0, minOf(discard.size, remaining))
                if (n <= 0) break
                remaining -= n
            }
        }

        return DavHttpRequest(method = method, rawPath = target, headers = headers)
    }

    private fun writeSimpleResponse(
        sock: Socket,
        statusCode: Int,
        reason: String,
        contentType: String,
        body: ByteArray,
        contentLengthOverride: Long? = null,
        extraHeaders: List<String> = emptyList()
    ) {
        val header = buildString {
            append("HTTP/1.1 ").append(statusCode).append(' ').append(reason).append("\r\n")
            append("Content-Type: ").append(contentType).append("\r\n")
            append("Content-Length: ").append(contentLengthOverride ?: body.size.toLong()).append("\r\n")
            append("X-Content-Type-Options: nosniff\r\n")
            append("Connection: close\r\n")
            for (h in extraHeaders) {
                append(h).append("\r\n")
            }
            append("\r\n")
        }
        val out = sock.getOutputStream()
        out.write(header.toByteArray(Charsets.ISO_8859_1))
        if (body.isNotEmpty()) {
            out.write(body)
        }
        out.flush()
    }

    private fun isValidPinFormat(candidate: String): Boolean {
        return candidate.length == 6 && candidate.all { it in '0'..'9' }
    }

    private fun constantTimeEquals(a: String, b: String): Boolean {
        return MessageDigest.isEqual(a.toByteArray(Charsets.UTF_8), b.toByteArray(Charsets.UTF_8))
    }

    private fun isAllowedClientAddress(addr: InetAddress?): Boolean {
        if (addr == null) return false
        if (addr.isLoopbackAddress || addr.isSiteLocalAddress || addr.isLinkLocalAddress) return true
        val raw = addr.address
        if (raw.size == 4) {
            val b0 = raw[0].toInt() and 0xFF
            val b1 = raw[1].toInt() and 0xFF
            if (b0 == 100 && b1 in 64..127) return true
        }
        if (raw.size == 16 && (raw[0].toInt() and 0xFE) == 0xFC) return true
        return false
    }

    private fun isAllowedHostHeader(hostHeader: String?): Boolean {
        if (hostHeader.isNullOrBlank()) return false
        val trimmed = hostHeader.trim().lowercase(Locale.US)
        val hostOnly = if (trimmed.startsWith("[")) {
            trimmed.substringBefore(']') + "]"
        } else {
            trimmed.substringBefore(':').substringBefore('@')
        }
        if (hostOnly == "localhost" || hostOnly == "127.0.0.1" || hostOnly == "[::1]") return true
        return detectLocalIpv4Addresses().any { it.equals(hostOnly, ignoreCase = true) }
    }

    private fun detectLocalIpv4Addresses(): List<String> {
        val result = linkedSetOf<String>()
        try {
            val interfaces = NetworkInterface.getNetworkInterfaces() ?: return emptyList()
            while (interfaces.hasMoreElements()) {
                val nif = interfaces.nextElement()
                if (!nif.isUp || nif.isLoopback || nif.isVirtual) continue
                val addrs = nif.inetAddresses
                while (addrs.hasMoreElements()) {
                    val addr = addrs.nextElement()
                    if (addr is Inet4Address && !addr.isLoopbackAddress) {
                        val ip = addr.hostAddress ?: continue
                        if (addr.isSiteLocalAddress || ip.startsWith("192.168.") || ip.startsWith("10.") || ip.startsWith("172.")) {
                            result.add(ip)
                        }
                    }
                }
            }
        } catch (e: Exception) {
            Log.w(TAG, "Failed to enumerate local IPs", e)
        }
        return result.sortedByDescending { it.startsWith("192.168.") }
    }

    private fun xmlEscape(text: String): String {
        val sb = StringBuilder(text.length + 16)
        for (ch in text) {
            when (ch) {
                '&' -> sb.append("&amp;")
                '<' -> sb.append("&lt;")
                '>' -> sb.append("&gt;")
                '"' -> sb.append("&quot;")
                '\'' -> sb.append("&apos;")
                else -> sb.append(ch)
            }
        }
        return sb.toString()
    }

    private fun htmlEscape(text: String): String = xmlEscape(text)

    private fun formatByteSize(bytes: Long): String {
        val safe = bytes.coerceAtLeast(0L)
        return when {
            safe < 1024L -> "$safe B"
            safe < 1024L * 1024L -> String.format(Locale.US, "%.1f KB", safe / 1024.0)
            safe < 1024L * 1024L * 1024L -> String.format(Locale.US, "%.1f MB", safe / (1024.0 * 1024.0))
            else -> String.format(Locale.US, "%.2f GB", safe / (1024.0 * 1024.0 * 1024.0))
        }
    }
}
