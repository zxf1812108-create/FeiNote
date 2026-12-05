package com.feiji.bulletnotes.data

import android.content.Context
import android.net.wifi.WifiManager
import android.util.Base64
import android.util.Log
import com.google.gson.Gson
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
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.io.BufferedOutputStream
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.Inet4Address
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.NetworkInterface
import java.net.ServerSocket
import java.net.Socket
import java.net.SocketException
import java.net.SocketTimeoutException
import java.nio.ByteBuffer
import java.security.MessageDigest
import java.security.SecureRandom
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicBoolean
import javax.crypto.Cipher
import javax.crypto.Mac
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.SecretKeySpec

/**
 * 同 Wi-Fi 前台自动双向同步管理器（纯 Android / JDK 标准库实现，零第三方依赖）：
 * - 仅在前台激活且已开启「局域网自动同步」并设置备份加密密码时运行，退到后台立即释放所有端口与锁。
 * - 直接复用「备份加密密码」作为设备身份与端到端加密口令：
 *   1. UDP 广播仅携带密码派生的 groupHash 与数据状态摘要 stateHash，不暴露密码与任何明文内容；
 *   2. stateHash 一致时直接跳过连接，零流量打扰；
 *   3. stateHash 不一致时由 deviceId 较大的一端单向发起加密 TCP 连接（PBKDF2 + AES-256-GCM + 随机 Nonce 防重放）；
 *   4. 单次连接依次完成「笔记/回收站/墓碑/设置」双向合并、「缺失图片与视频封面」增量补发、以及「缺失视频」256KB 流式分块加密传输（全文件 SHA-256 校验与原子落盘）。
 */
object WifiAutoSyncManager {
    private const val TAG = "FeiJiWifiSync"

    private const val DISCOVERY_PORT = 45678
    private const val PROTOCOL_VERSION = 1
    private const val BEACON_INTERVAL_MS = 2_500L
    private const val PEER_SYNC_COOLDOWN_MS = 3_000L
    private const val PEER_VIDEO_RESUME_COOLDOWN_MS = 10_000L
    private const val PEER_VIDEO_FAILURE_COOLDOWN_MS = 60_000L
    private const val UNICAST_REPLY_COOLDOWN_MS = 2_000L
    private const val TCP_CONNECT_TIMEOUT_MS = 4_000
    private const val TCP_READ_TIMEOUT_MS = 15_000
    private const val TCP_IMAGE_TIMEOUT_MS = 25_000
    private const val TCP_VIDEO_CHUNK_TIMEOUT_MS = 60_000
    private const val MAX_FRAME_BYTES = 36 * 1024 * 1024
    private const val MAX_IMAGES_PER_SESSION = 40
    private const val MAX_VIDEOS_PER_SESSION = 5
    private const val VIDEO_CHUNK_BYTES = 256 * 1024
    private const val IMAGE_FRAME_TYPE_DATA: Byte = 1
    private const val IMAGE_FRAME_TYPE_DONE: Byte = 2
    private const val VIDEO_FRAME_START: Byte = 11
    private const val VIDEO_FRAME_CHUNK: Byte = 12
    private const val VIDEO_FRAME_END: Byte = 13
    private const val VIDEO_FRAME_BATCH_DONE: Byte = 14
    private const val VIDEO_FRAME_RESUME_ACK: Byte = 15
    private const val VIDEO_FRAME_RESUME_CONFIRM: Byte = 16
    private const val RESUME_ACK_STATUS_ACCEPT: Byte = 0
    private const val RESUME_ACK_STATUS_SKIP: Byte = 1
    private const val VIDEO_DIR_INITIATOR_TO_RESPONDER: Byte = 1
    private const val VIDEO_DIR_RESPONDER_TO_INITIATOR: Byte = 2
    private const val VIDEO_DIR_INITIATOR_TO_RESPONDER_ACK: Byte = 3
    private const val VIDEO_DIR_RESPONDER_TO_INITIATOR_ACK: Byte = 4
    private const val VIDEO_GCM_IV_BYTES = 12
    private const val VIDEO_GCM_TAG_BITS = 128
    private const val GROUP_HMAC_DOMAIN = "feiji-wifi-sync-group-v1"
    private const val VIDEO_KDF_DOMAIN = "feiji-wifi-video-session-v1|"

    data class VideoSyncProgress(
        val filename: String,
        val isUploading: Boolean,
        val progress: Int
    )

    private val _videoSyncProgress = MutableStateFlow<VideoSyncProgress?>(null)
    val videoSyncProgress: StateFlow<VideoSyncProgress?> = _videoSyncProgress.asStateFlow()

    private val gson = Gson()
    private val secureRandom = SecureRandom()
    private val lifecycleLock = Any()
    private val syncMutex = Mutex()

    private val running = AtomicBoolean(false)
    private val activeSyncInProgress = AtomicBoolean(false)
    @Volatile private var activeScope: CoroutineScope? = null
    @Volatile private var udpSocket: DatagramSocket? = null
    @Volatile private var tcpServerSocket: ServerSocket? = null
    @Volatile private var multicastLock: WifiManager.MulticastLock? = null

    @Volatile private var appContext: Context? = null
    @Volatile private var activeNoteDao: NoteDao? = null
    @Volatile private var activeWithDbLock: (suspend (suspend () -> Unit) -> Unit)? = null
    @Volatile private var activeIsEditingProvider: (() -> Boolean)? = null
    @Volatile private var activeOnSyncApplied: ((notesChanged: Boolean, settingsChanged: Boolean, imagesChanged: Boolean, videosChanged: Boolean) -> Unit)? = null

    @Volatile private var activeDeviceId: String = ""
    @Volatile private var activeEncryptionPassword: String = ""
    @Volatile private var activeGroupHash: String = ""
    @Volatile private var activeTcpPort: Int = 0
    @Volatile private var cachedStateHash: String = ""
    private val stateDirty = AtomicBoolean(true)

    private val peerCooldowns = ConcurrentHashMap<String, Pair<Long, String>>()
    private val peerFailureBackoffUntil = ConcurrentHashMap<String, Pair<Long, String>>()
    private val unicastReplyTimes = ConcurrentHashMap<String, Long>()

    private data class DiscoveryBeacon(
        val v: Int = PROTOCOL_VERSION,
        val dev: String = "",
        val grp: String = "",
        val port: Int = 0,
        val hash: String = ""
    )

    private data class WifiSyncPacket(
        val v: Int = PROTOCOL_VERSION,
        val deviceId: String = "",
        val nonce: String = "",
        val deferred: Boolean = false,
        val notes: List<NoteEntity>? = null,
        val tombstones: List<DeletedNoteTombstone>? = null,
        val settings: SyncMergeEngine.SyncableSettings? = null,
        val imageSyncCapable: Boolean = false,
        val availableImages: List<String>? = null,
        val videoSyncCapable: Boolean = false,
        val videoResumeCapable: Boolean = false,
        val availableVideos: List<String>? = null
    )

    fun start(
        context: Context,
        noteDao: NoteDao,
        withDbLock: suspend (suspend () -> Unit) -> Unit,
        isEditingProvider: () -> Boolean,
        onSyncApplied: (notesChanged: Boolean, settingsChanged: Boolean, imagesChanged: Boolean, videosChanged: Boolean) -> Unit
    ) {
        val app = context.applicationContext
        val config = WebDavBackupManager.getConfig(app)
        if (!config.wifiAutoSyncEnabled || config.encryptionPassword.isEmpty()) {
            stop()
            return
        }

        val deviceId = WebDavBackupManager.getSyncDeviceId(app)
        val groupHash = computeGroupHash(config.encryptionPassword)

        synchronized(lifecycleLock) {
            if (running.get() &&
                activeEncryptionPassword == config.encryptionPassword &&
                activeDeviceId == deviceId
            ) {
                activeNoteDao = noteDao
                activeWithDbLock = withDbLock
                activeIsEditingProvider = isEditingProvider
                activeOnSyncApplied = onSyncApplied
                notifyLocalDataChanged()
                return
            }

            stopLocked()

            appContext = app
            activeNoteDao = noteDao
            activeWithDbLock = withDbLock
            activeIsEditingProvider = isEditingProvider
            activeOnSyncApplied = onSyncApplied
            activeDeviceId = deviceId
            activeEncryptionPassword = config.encryptionPassword
            activeGroupHash = groupHash
            stateDirty.set(true)
            peerCooldowns.clear()
            unicastReplyTimes.clear()

            val tcpSock = runCatching {
                ServerSocket().apply {
                    reuseAddress = true
                    bind(InetSocketAddress(0))
                }
            }.getOrNull()

            val udpSock = runCatching {
                DatagramSocket(null).apply {
                    reuseAddress = true
                    broadcast = true
                    soTimeout = 2_000
                    bind(InetSocketAddress(DISCOVERY_PORT))
                }
            }.getOrNull()

            if (tcpSock == null || udpSock == null) {
                Log.w(TAG, "Failed to bind Wi-Fi auto-sync sockets (tcp=${tcpSock != null}, udp=${udpSock != null})")
                runCatching { tcpSock?.close() }
                runCatching { udpSock?.close() }
                return
            }

            tcpServerSocket = tcpSock
            udpSocket = udpSock
            activeTcpPort = tcpSock.localPort
            acquireMulticastLock(app)

            val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
            activeScope = scope
            running.set(true)

            scope.launch { runTcpAcceptLoop(tcpSock) }
            scope.launch { runUdpReceiveLoop(udpSock) }
            scope.launch { runBeaconBroadcastLoop(udpSock) }
        }
    }

    fun stop() {
        synchronized(lifecycleLock) {
            stopLocked()
        }
    }

    /** 本地笔记或设置发生变化、或刚退出编辑时调用，立即刷新摘要并发送广播加速同步。 */
    fun notifyLocalDataChanged() {
        stateDirty.set(true)
        peerCooldowns.clear()
        peerFailureBackoffUntil.clear()
        val scope = activeScope ?: return
        val sock = udpSocket ?: return
        if (!running.get() || sock.isClosed) return
        scope.launch {
            refreshStateHashIfNeeded()
            sendBroadcastBeacon(sock)
        }
    }

    private fun stopLocked() {
        running.set(false)
        activeSyncInProgress.set(false)
        _videoSyncProgress.value = null
        runCatching { activeScope?.cancel() }
        activeScope = null
        runCatching { udpSocket?.close() }
        udpSocket = null
        runCatching { tcpServerSocket?.close() }
        tcpServerSocket = null
        activeTcpPort = 0
        releaseMulticastLock()
        peerCooldowns.clear()
        peerFailureBackoffUntil.clear()
        unicastReplyTimes.clear()
    }

    private fun acquireMulticastLock(context: Context) {
        runCatching {
            val wifiManager = context.applicationContext.getSystemService(Context.WIFI_SERVICE) as? WifiManager
            val lock = wifiManager?.createMulticastLock("feiji_wifi_sync_lock")?.apply {
                setReferenceCounted(false)
                acquire()
            }
            multicastLock = lock
        }
    }

    private fun releaseMulticastLock() {
        runCatching {
            multicastLock?.let { lock ->
                if (lock.isHeld) lock.release()
            }
        }
        multicastLock = null
    }

    // ==================== UDP 发现循环 ====================

    private suspend fun runBeaconBroadcastLoop(sock: DatagramSocket) {
        // 启动后先快速广播两次，提高首秒发现率
        refreshStateHashIfNeeded()
        sendBroadcastBeacon(sock)
        delay(600L)
        while (running.get() && !sock.isClosed && activeScope?.isActive == true) {
            refreshStateHashIfNeeded()
            sendBroadcastBeacon(sock)
            delay(BEACON_INTERVAL_MS)
        }
    }

    private suspend fun runUdpReceiveLoop(sock: DatagramSocket) {
        val buf = ByteArray(1024)
        while (running.get() && !sock.isClosed && activeScope?.isActive == true) {
            try {
                val packet = DatagramPacket(buf, buf.size)
                sock.receive(packet)
                val senderAddr = packet.address ?: continue
                if (!isPrivateLanIpv4(senderAddr)) continue

                val rawText = String(packet.data, packet.offset, packet.length, Charsets.UTF_8)
                val beacon = runCatching { gson.fromJson(rawText, DiscoveryBeacon::class.java) }.getOrNull()
                    ?: continue
                handleIncomingBeacon(sock, senderAddr, beacon)
            } catch (_: SocketTimeoutException) {
                // 正常超时轮询，检查 running 标记
            } catch (_: SocketException) {
                break
            } catch (e: Exception) {
                if (running.get()) {
                    Log.d(TAG, "UDP receive error: ${e.message}")
                }
            }
        }
    }

    private suspend fun handleIncomingBeacon(
        sock: DatagramSocket,
        senderAddr: InetAddress,
        beacon: DiscoveryBeacon
    ) {
        if (beacon.v != PROTOCOL_VERSION) return
        if (beacon.dev.isBlank() || beacon.dev == activeDeviceId) return
        if (beacon.grp != activeGroupHash) return
        if (beacon.port !in 1..65535 || beacon.hash.isBlank()) return

        val localHash = refreshStateHashIfNeeded()
        if (localHash.isEmpty() || beacon.hash == localHash) {
            return
        }

        // 若本机正在编辑正文，或正有同步/视频传输在进行中，先不重复发起连接
        if (activeIsEditingProvider?.invoke() == true || activeSyncInProgress.get()) {
            return
        }

        val senderHost = senderAddr.hostAddress ?: return
        if (activeDeviceId > beacon.dev) {
            val now = System.currentTimeMillis()
            val backoff = peerFailureBackoffUntil[beacon.dev]
            if (backoff != null && backoff.second == beacon.hash && now < backoff.first) {
                return
            }
            val prev = peerCooldowns[beacon.dev]
            if (prev != null && prev.second == beacon.hash && now - prev.first < PEER_SYNC_COOLDOWN_MS) {
                return
            }
            peerCooldowns[beacon.dev] = now to beacon.hash
            activeScope?.launch {
                initiateTcpSync(senderHost, beacon.port, beacon.dev, beacon.hash)
            }
        } else {
            // 从属端收到主控端差异广播时，立即单播回发自身摘要，帮助主控端在 1 秒内发现并连接
            val now = System.currentTimeMillis()
            val lastReply = unicastReplyTimes[senderHost] ?: 0L
            if (now - lastReply >= UNICAST_REPLY_COOLDOWN_MS) {
                unicastReplyTimes[senderHost] = now
                sendBeaconToAddress(sock, senderAddr)
            }
        }
    }

    private fun sendBroadcastBeacon(sock: DatagramSocket) {
        if (!running.get() || sock.isClosed) return
        val targets = collectLanBroadcastAddresses()
        if (targets.isEmpty()) return
        val payload = buildBeaconBytes() ?: return
        for (target in targets) {
            runCatching {
                sock.send(DatagramPacket(payload, payload.size, target, DISCOVERY_PORT))
            }
        }
    }

    private fun sendBeaconToAddress(sock: DatagramSocket, target: InetAddress) {
        if (!running.get() || sock.isClosed) return
        val payload = buildBeaconBytes() ?: return
        runCatching {
            sock.send(DatagramPacket(payload, payload.size, target, DISCOVERY_PORT))
        }
    }

    private fun buildBeaconBytes(): ByteArray? {
        val port = activeTcpPort
        val hash = cachedStateHash
        if (port !in 1..65535 || hash.isEmpty() || activeGroupHash.isEmpty()) return null
        val beacon = DiscoveryBeacon(
            v = PROTOCOL_VERSION,
            dev = activeDeviceId,
            grp = activeGroupHash,
            port = port,
            hash = hash
        )
        return gson.toJson(beacon).toByteArray(Charsets.UTF_8)
    }

    private fun collectLanBroadcastAddresses(): List<InetAddress> {
        val result = linkedSetOf<InetAddress>()
        var hasLanInterface = false
        try {
            val interfaces = NetworkInterface.getNetworkInterfaces() ?: return emptyList()
            while (interfaces.hasMoreElements()) {
                val nif = interfaces.nextElement()
                if (!nif.isUp || nif.isLoopback || nif.isVirtual) continue
                val name = nif.name.lowercase()
                if (name.startsWith("rmnet") ||
                    name.startsWith("ccmni") ||
                    name.startsWith("pdp") ||
                    name.startsWith("tun") ||
                    name.startsWith("ppp")
                ) {
                    continue
                }
                for (ifaceAddr in nif.interfaceAddresses) {
                    val addr = ifaceAddr.address
                    if (addr is Inet4Address && isPrivateLanIpv4(addr)) {
                        hasLanInterface = true
                        ifaceAddr.broadcast?.let { bcast ->
                            if (bcast is Inet4Address && !bcast.isLoopbackAddress) {
                                result.add(bcast)
                            }
                        }
                    }
                }
            }
            if (hasLanInterface) {
                runCatching { result.add(InetAddress.getByName("255.255.255.255")) }
            }
        } catch (e: Exception) {
            Log.d(TAG, "Failed to enumerate LAN broadcast addresses: ${e.message}")
        }
        return result.toList()
    }

    // ==================== 加密 TCP 双向交换 ====================

    private suspend fun runTcpAcceptLoop(serverSock: ServerSocket) {
        while (running.get() && !serverSock.isClosed && activeScope?.isActive == true) {
            try {
                val client = serverSock.accept()
                activeScope?.launch {
                    handleIncomingTcpClient(client)
                }
            } catch (_: SocketException) {
                break
            } catch (e: Exception) {
                if (running.get()) {
                    Log.d(TAG, "TCP accept error: ${e.message}")
                }
            }
        }
    }

    private suspend fun handleIncomingTcpClient(socket: Socket) {
        socket.use { sock ->
            try {
                val remoteAddr = sock.inetAddress
                if (remoteAddr == null || !isPrivateLanIpv4(remoteAddr)) return
                sock.soTimeout = TCP_READ_TIMEOUT_MS

                val password = activeEncryptionPassword
                if (password.isEmpty()) return

                val input = DataInputStream(sock.getInputStream())
                val output = DataOutputStream(sock.getOutputStream())

                val reqBytes = readFrame(input) ?: return
                val reqJson = BackupManager.decryptBackupBytesIfNeeded(reqBytes, password) ?: return
                val reqPacket = runCatching { gson.fromJson(reqJson, WifiSyncPacket::class.java) }.getOrNull()
                    ?: return
                if (reqPacket.v != PROTOCOL_VERSION || reqPacket.nonce.isBlank()) return
                if (reqPacket.deviceId == activeDeviceId) return

                // 若本机正在编辑中，告知对方稍后重试，绝不打断输入光标
                if (activeIsEditingProvider?.invoke() == true) {
                    val deferResp = WifiSyncPacket(
                        v = PROTOCOL_VERSION,
                        deviceId = activeDeviceId,
                        nonce = reqPacket.nonce,
                        deferred = true
                    )
                    val deferBytes = BackupManager.encryptBackupBytes(
                        gson.toJson(deferResp).toByteArray(Charsets.UTF_8),
                        password
                    )
                    writeFrame(output, deferBytes)
                    return
                }

                var outcome = SyncMergeEngine.MergeResult()
                var imagesReceived = 0
                var videosReceived = 0

                syncMutex.withLock {
                    if (!running.get()) return
                    activeSyncInProgress.set(true)
                    try {
                        if (activeIsEditingProvider?.invoke() == true) {
                            val deferResp = WifiSyncPacket(
                                v = PROTOCOL_VERSION,
                                deviceId = activeDeviceId,
                                nonce = reqPacket.nonce,
                                deferred = true
                            )
                            val deferBytes = BackupManager.encryptBackupBytes(
                                gson.toJson(deferResp).toByteArray(Charsets.UTF_8),
                                password
                            )
                            writeFrame(output, deferBytes)
                            return@withLock
                        }
                        outcome = mergeIncomingPacket(reqPacket)
                        val postMergePacket = buildLocalPacket(reqPacket.nonce)
                        val responseBytes = BackupManager.encryptBackupBytes(
                            gson.toJson(postMergePacket).toByteArray(Charsets.UTF_8),
                            password
                        )
                        writeFrame(output, responseBytes)

                        val ctx = appContext
                        if (ctx != null && reqPacket.imageSyncCapable) {
                            sock.soTimeout = TCP_IMAGE_TIMEOUT_MS
                            // 阶段 2A：接收发起端补发来的本机缺失图片与视频封面
                            imagesReceived = readEncryptedImageBatch(
                                input = input,
                                password = password,
                                expectedNonce = reqPacket.nonce,
                                context = ctx
                            )
                            // 阶段 2B：向发起端发送本机已有而对方缺失的被引用图片与封面
                            val peerAvailable = reqPacket.availableImages.orEmpty().toSet()
                            val localAvailable = postMergePacket.availableImages.orEmpty()
                            val toSend = localAvailable.filter { it !in peerAvailable }
                            sendEncryptedImageBatch(
                                output = output,
                                password = password,
                                nonce = reqPacket.nonce,
                                context = ctx,
                                filenamesToSend = toSend
                            )
                        }

                        stateDirty.set(true)
                        refreshStateHashLocked()

                        // 阶段 1+2 完成后立刻通知界面刷新正文与视频封面，不等待大视频流传输结束
                        if (outcome.notesChanged || outcome.settingsChanged || imagesReceived > 0) {
                            activeOnSyncApplied?.invoke(
                                outcome.notesChanged,
                                outcome.settingsChanged,
                                imagesReceived > 0,
                                false
                            )
                        }

                        // 阶段 3：两端均支持视频同步且可用视频集合存在差异时，执行端到端加密分块流式传输
                        val peerVideoSet = reqPacket.availableVideos.orEmpty().toSet()
                        val localVideoList = postMergePacket.availableVideos.orEmpty()
                        val needVideoPhase = ctx != null &&
                            reqPacket.videoSyncCapable &&
                            peerVideoSet != localVideoList.toSet()

                        if (needVideoPhase && ctx != null) {
                            sock.soTimeout = TCP_VIDEO_CHUNK_TIMEOUT_MS
                            val sessionKey = deriveVideoSessionKey(password, reqPacket.nonce)
                            val allowedVideoToCover = buildReferencedVideoCoverMapSnapshot()
                            val useVideoResume = reqPacket.videoResumeCapable
                            // 阶段 3A：接收发起端发送来的本机缺失视频（两端均支持时启用断点续传）
                            val receiveRes = readEncryptedVideoBatch(
                                input = input,
                                output = output,
                                sessionKey = sessionKey,
                                nonce = reqPacket.nonce,
                                direction = VIDEO_DIR_INITIATOR_TO_RESPONDER,
                                ackDirection = VIDEO_DIR_INITIATOR_TO_RESPONDER_ACK,
                                useResumeProtocol = useVideoResume,
                                context = ctx,
                                allowedVideoToCover = allowedVideoToCover
                            )
                            videosReceived = receiveRes.savedCount
                            if (receiveRes.completedCleanly && running.get()) {
                                // 阶段 3B：向发起端发送本机已有而对方缺失的视频
                                val videosToSend = localVideoList.filter { it !in peerVideoSet }
                                sendEncryptedVideoBatch(
                                    input = input,
                                    output = output,
                                    sessionKey = sessionKey,
                                    nonce = reqPacket.nonce,
                                    direction = VIDEO_DIR_RESPONDER_TO_INITIATOR,
                                    ackDirection = VIDEO_DIR_RESPONDER_TO_INITIATOR_ACK,
                                    useResumeProtocol = useVideoResume,
                                    context = ctx,
                                    filenamesToSend = videosToSend
                                )
                            }
                            if (videosReceived > 0) {
                                stateDirty.set(true)
                                refreshStateHashLocked()
                            }
                        }
                    } finally {
                        _videoSyncProgress.value = null
                        activeSyncInProgress.set(false)
                    }
                }

                if (videosReceived > 0) {
                    activeOnSyncApplied?.invoke(false, false, false, true)
                }
            } catch (e: Exception) {
                Log.d(TAG, "Handle incoming TCP sync ended: ${e.message}")
            }
        }
    }

    private suspend fun initiateTcpSync(
        host: String,
        port: Int,
        peerDeviceId: String,
        peerBeaconHash: String
    ) {
        val password = activeEncryptionPassword
        if (!running.get() || password.isEmpty()) return

        var outcome = SyncMergeEngine.MergeResult()
        var imagesReceived = 0
        var videosReceived = 0
        var videoPhaseFailed = false
        var videoMadePartialProgress = false

        syncMutex.withLock {
            if (!running.get() || activeIsEditingProvider?.invoke() == true) return
            activeSyncInProgress.set(true)
            val socket = Socket()
            try {
                socket.connect(InetSocketAddress(host, port), TCP_CONNECT_TIMEOUT_MS)
                socket.soTimeout = TCP_READ_TIMEOUT_MS
                socket.use { sock ->
                    val output = DataOutputStream(sock.getOutputStream())
                    val input = DataInputStream(sock.getInputStream())

                    val nonce = generateNonce()
                    val localPacket = buildLocalPacket(nonce)
                    val encryptedReq = BackupManager.encryptBackupBytes(
                        gson.toJson(localPacket).toByteArray(Charsets.UTF_8),
                        password
                    )
                    writeFrame(output, encryptedReq)

                    val respBytes = readFrame(input) ?: return@use
                    val respJson = BackupManager.decryptBackupBytesIfNeeded(respBytes, password) ?: return@use
                    val respPacket = runCatching { gson.fromJson(respJson, WifiSyncPacket::class.java) }.getOrNull()
                        ?: return@use
                    if (respPacket.v != PROTOCOL_VERSION || respPacket.nonce != nonce) return@use
                    if (respPacket.deferred) return@use

                    if (activeIsEditingProvider?.invoke() == true) return@use
                    outcome = mergeIncomingPacket(respPacket)

                    val ctx = appContext
                    if (ctx != null && respPacket.imageSyncCapable) {
                        sock.soTimeout = TCP_IMAGE_TIMEOUT_MS
                        // 阶段 2A：向响应端发送本机已有而对方缺失的被引用图片与视频封面
                        val peerAvailable = respPacket.availableImages.orEmpty().toSet()
                        val localAvailableAfterMerge = listLocalAvailableImagesSnapshot(ctx)
                        val toSend = localAvailableAfterMerge.filter { it !in peerAvailable }
                        sendEncryptedImageBatch(
                            output = output,
                            password = password,
                            nonce = nonce,
                            context = ctx,
                            filenamesToSend = toSend
                        )
                        // 阶段 2B：接收响应端补发来的本机缺失图片与封面
                        imagesReceived = readEncryptedImageBatch(
                            input = input,
                            password = password,
                            expectedNonce = nonce,
                            context = ctx
                        )
                    }

                    stateDirty.set(true)
                    refreshStateHashLocked()

                    // 阶段 1+2 完成后立刻通知界面刷新，不阻塞正文与封面展示
                    if (outcome.notesChanged || outcome.settingsChanged || imagesReceived > 0) {
                        activeOnSyncApplied?.invoke(
                            outcome.notesChanged,
                            outcome.settingsChanged,
                            imagesReceived > 0,
                            false
                        )
                    }

                    // 阶段 3：对称判断是否需要视频分块流式同步
                    val initialLocalVideoSet = localPacket.availableVideos.orEmpty().toSet()
                    val peerVideoSet = respPacket.availableVideos.orEmpty().toSet()
                    val needVideoPhase = ctx != null &&
                        respPacket.videoSyncCapable &&
                        initialLocalVideoSet != peerVideoSet

                    if (needVideoPhase && ctx != null) {
                        sock.soTimeout = TCP_VIDEO_CHUNK_TIMEOUT_MS
                        val sessionKey = deriveVideoSessionKey(password, nonce)
                        val localVideosAfterMerge = listLocalAvailableVideosSnapshot(ctx)
                        val videosToSend = localVideosAfterMerge.filter { it !in peerVideoSet }
                        val useVideoResume = respPacket.videoResumeCapable
                        // 阶段 3A：向响应端流式发送本机已有而对方缺失的视频（支持断点续传）
                        val sendRes = sendEncryptedVideoBatch(
                            input = input,
                            output = output,
                            sessionKey = sessionKey,
                            nonce = nonce,
                            direction = VIDEO_DIR_INITIATOR_TO_RESPONDER,
                            ackDirection = VIDEO_DIR_INITIATOR_TO_RESPONDER_ACK,
                            useResumeProtocol = useVideoResume,
                            context = ctx,
                            filenamesToSend = videosToSend
                        )
                        if (sendRes.madePartialProgress) {
                            videoMadePartialProgress = true
                        }
                        if (sendRes.completedCleanly && running.get()) {
                            // 阶段 3B：流式接收响应端补发来的本机缺失视频
                            val allowedVideoToCover = buildReferencedVideoCoverMapSnapshot()
                            val receiveRes = readEncryptedVideoBatch(
                                input = input,
                                output = output,
                                sessionKey = sessionKey,
                                nonce = nonce,
                                direction = VIDEO_DIR_RESPONDER_TO_INITIATOR,
                                ackDirection = VIDEO_DIR_RESPONDER_TO_INITIATOR_ACK,
                                useResumeProtocol = useVideoResume,
                                context = ctx,
                                allowedVideoToCover = allowedVideoToCover
                            )
                            videosReceived = receiveRes.savedCount
                            if (receiveRes.madePartialProgress) {
                                videoMadePartialProgress = true
                            }
                            if (!receiveRes.completedCleanly) {
                                videoPhaseFailed = true
                            }
                        } else {
                            videoPhaseFailed = true
                        }
                        if (videosReceived > 0) {
                            stateDirty.set(true)
                            refreshStateHashLocked()
                        }
                    }
                }
            } catch (e: Exception) {
                videoPhaseFailed = true
                Log.d(TAG, "TCP sync to $peerDeviceId ($host:$port) failed: ${e.message}")
            } finally {
                _videoSyncProgress.value = null
                activeSyncInProgress.set(false)
            }
        }

        if (videoPhaseFailed && videosReceived == 0) {
            val backoffMs = if (videoMadePartialProgress) {
                PEER_VIDEO_RESUME_COOLDOWN_MS
            } else {
                PEER_VIDEO_FAILURE_COOLDOWN_MS
            }
            peerFailureBackoffUntil[peerDeviceId] =
                (System.currentTimeMillis() + backoffMs) to peerBeaconHash
        } else if (videosReceived > 0) {
            peerFailureBackoffUntil.remove(peerDeviceId)
            activeOnSyncApplied?.invoke(false, false, false, true)
        }
    }

    private fun readFrame(input: DataInputStream): ByteArray? {
        val length = input.readInt()
        if (length <= 0 || length > MAX_FRAME_BYTES) return null
        val bytes = ByteArray(length)
        input.readFully(bytes)
        return bytes
    }

    private fun writeFrame(output: DataOutputStream, bytes: ByteArray) {
        output.writeInt(bytes.size)
        output.write(bytes)
        output.flush()
    }

    private fun sendEncryptedImageBatch(
        output: DataOutputStream,
        password: String,
        nonce: String,
        context: Context,
        filenamesToSend: List<String>
    ) {
        var sentCount = 0
        for (filename in filenamesToSend) {
            if (sentCount >= MAX_IMAGES_PER_SESSION) break
            val rawBytes = NoteImageStore.readImageBytesForSync(context, filename) ?: continue
            val plainFrame = encodeImageDataFrame(nonce, filename, rawBytes)
            val encrypted = BackupManager.encryptBackupBytes(plainFrame, password)
            if (encrypted.size > MAX_FRAME_BYTES) continue
            writeFrame(output, encrypted)
            sentCount++
        }
        val donePlain = encodeImageDoneFrame(nonce)
        val encryptedDone = BackupManager.encryptBackupBytes(donePlain, password)
        writeFrame(output, encryptedDone)
    }

    private fun readEncryptedImageBatch(
        input: DataInputStream,
        password: String,
        expectedNonce: String,
        context: Context
    ): Int {
        var savedCount = 0
        repeat(MAX_IMAGES_PER_SESSION + 2) {
            val encFrame = runCatching { readFrame(input) }.getOrNull() ?: return savedCount
            val plainFrame = BackupManager.decryptRawBytes(encFrame, password) ?: return savedCount
            val dis = DataInputStream(ByteArrayInputStream(plainFrame))
            val frameType = runCatching { dis.readByte() }.getOrNull() ?: return savedCount
            val frameNonce = runCatching { dis.readUTF() }.getOrNull() ?: return savedCount
            if (frameNonce != expectedNonce) return savedCount

            when (frameType) {
                IMAGE_FRAME_TYPE_DONE -> return savedCount
                IMAGE_FRAME_TYPE_DATA -> {
                    val filename = runCatching { dis.readUTF() }.getOrNull() ?: return savedCount
                    val byteLen = runCatching { dis.readInt() }.getOrNull() ?: return savedCount
                    if (byteLen !in 1..NoteImageStore.MAX_SYNC_IMAGE_BYTES) return savedCount
                    val imageBytes = ByteArray(byteLen)
                    if (runCatching { dis.readFully(imageBytes) }.isFailure) return savedCount
                    if (NoteImageStore.saveSyncedImageBytes(context, filename, imageBytes)) {
                        savedCount++
                    }
                }
                else -> return savedCount
            }
        }
        return savedCount
    }

    private fun encodeImageDataFrame(nonce: String, filename: String, imageBytes: ByteArray): ByteArray {
        val baos = ByteArrayOutputStream(64 + filename.length + imageBytes.size)
        DataOutputStream(baos).use { dos ->
            dos.writeByte(IMAGE_FRAME_TYPE_DATA.toInt())
            dos.writeUTF(nonce)
            dos.writeUTF(filename)
            dos.writeInt(imageBytes.size)
            dos.write(imageBytes)
        }
        return baos.toByteArray()
    }

    private fun encodeImageDoneFrame(nonce: String): ByteArray {
        val baos = ByteArrayOutputStream(32 + nonce.length)
        DataOutputStream(baos).use { dos ->
            dos.writeByte(IMAGE_FRAME_TYPE_DONE.toInt())
            dos.writeUTF(nonce)
        }
        return baos.toByteArray()
    }

    // ==================== 阶段 3：端到端加密分块流式视频传输 ====================

    private data class VideoBatchSendResult(
        val completedCleanly: Boolean,
        val madePartialProgress: Boolean = false
    )

    private data class VideoBatchReceiveResult(
        val savedCount: Int,
        val completedCleanly: Boolean,
        val madePartialProgress: Boolean = false
    )

    private fun deriveVideoSessionKey(password: String, nonce: String): SecretKeySpec {
        val salt = MessageDigest.getInstance("SHA-256")
            .digest("$VIDEO_KDF_DOMAIN$nonce".toByteArray(Charsets.UTF_8))
            .copyOf(16)
        val keyBytes = BackupManager.deriveWifiSessionKey(password, salt)
        return SecretKeySpec(keyBytes, "AES")
    }

    private fun buildVideoFrameIv(direction: Byte, seq: Long): ByteArray {
        val buf = ByteBuffer.allocate(VIDEO_GCM_IV_BYTES)
        buf.put(direction)
        buf.put(0x56.toByte()) // 'V'
        buf.put(0x49.toByte()) // 'I'
        buf.put(0x44.toByte()) // 'D'
        buf.putLong(seq)
        return buf.array()
    }

    private fun buildVideoFrameAad(nonce: String, direction: Byte, seq: Long): ByteArray {
        return "$nonce|$direction|$seq".toByteArray(Charsets.UTF_8)
    }

    private fun writeEncryptedVideoFrame(
        output: DataOutputStream,
        sessionKey: SecretKeySpec,
        nonce: String,
        direction: Byte,
        seq: Long,
        plainFrame: ByteArray
    ) {
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(
            Cipher.ENCRYPT_MODE,
            sessionKey,
            GCMParameterSpec(VIDEO_GCM_TAG_BITS, buildVideoFrameIv(direction, seq))
        )
        cipher.updateAAD(buildVideoFrameAad(nonce, direction, seq))
        val encrypted = cipher.doFinal(plainFrame)
        writeFrame(output, encrypted)
    }

    private fun readEncryptedVideoFrame(
        input: DataInputStream,
        sessionKey: SecretKeySpec,
        nonce: String,
        direction: Byte,
        expectedSeq: Long
    ): ByteArray? {
        val encrypted = runCatching { readFrame(input) }.getOrNull() ?: return null
        return try {
            val cipher = Cipher.getInstance("AES/GCM/NoPadding")
            cipher.init(
                Cipher.DECRYPT_MODE,
                sessionKey,
                GCMParameterSpec(VIDEO_GCM_TAG_BITS, buildVideoFrameIv(direction, expectedSeq))
            )
            cipher.updateAAD(buildVideoFrameAad(nonce, direction, expectedSeq))
            cipher.doFinal(encrypted)
        } catch (_: Exception) {
            null
        }
    }

    private fun sendEncryptedVideoBatch(
        input: DataInputStream,
        output: DataOutputStream,
        sessionKey: SecretKeySpec,
        nonce: String,
        direction: Byte,
        ackDirection: Byte,
        useResumeProtocol: Boolean,
        context: Context,
        filenamesToSend: List<String>
    ): VideoBatchSendResult {
        var seq = 0L
        var ackSeq = 0L
        var sentCount = 0
        var madePartialProgress = false
        try {
            val chunkBuf = ByteArray(VIDEO_CHUNK_BYTES)
            for (filename in filenamesToSend) {
                if (!running.get()) {
                    return VideoBatchSendResult(completedCleanly = false, madePartialProgress = madePartialProgress)
                }
                if (sentCount >= MAX_VIDEOS_PER_SESSION) break
                if (!NoteImageStore.isValidVideoFilename(filename)) continue
                val file = NoteVideoStore.resolveSafeVideoFile(context, filename) ?: continue
                if (!file.isFile) continue
                val totalBytes = file.length()
                if (totalBytes <= 0L) continue
                val sha256 = NoteVideoStore.computeFileSha256(file) ?: continue
                if (file.length() != totalBytes) continue

                // 发送 VIDEO_FRAME_START
                val startFrame = ByteArrayOutputStream(64 + filename.length).use { baos ->
                    DataOutputStream(baos).use { dos ->
                        dos.writeByte(VIDEO_FRAME_START.toInt())
                        dos.writeUTF(filename)
                        dos.writeLong(totalBytes)
                        dos.write(sha256)
                    }
                    baos.toByteArray()
                }
                writeEncryptedVideoFrame(output, sessionKey, nonce, direction, seq++, startFrame)

                var startOffset = 0L
                if (useResumeProtocol) {
                    // 等待接收端返回 VIDEO_FRAME_RESUME_ACK（携带本地已有半截文件字节数与前缀 SHA-256）
                    val ackPlain = readEncryptedVideoFrame(
                        input = input,
                        sessionKey = sessionKey,
                        nonce = nonce,
                        direction = ackDirection,
                        expectedSeq = ackSeq++
                    ) ?: return VideoBatchSendResult(completedCleanly = false, madePartialProgress = madePartialProgress)

                    val ackDis = DataInputStream(ByteArrayInputStream(ackPlain))
                    val ackType = runCatching { ackDis.readByte() }.getOrNull()
                        ?: return VideoBatchSendResult(completedCleanly = false, madePartialProgress = madePartialProgress)
                    if (ackType != VIDEO_FRAME_RESUME_ACK) {
                        return VideoBatchSendResult(completedCleanly = false, madePartialProgress = madePartialProgress)
                    }
                    val status = runCatching { ackDis.readByte() }.getOrNull()
                        ?: return VideoBatchSendResult(completedCleanly = false, madePartialProgress = madePartialProgress)
                    val peerOffset = runCatching { ackDis.readLong() }.getOrNull()
                        ?: return VideoBatchSendResult(completedCleanly = false, madePartialProgress = madePartialProgress)

                    if (status != RESUME_ACK_STATUS_ACCEPT) {
                        // 接收端明确跳过此文件（例如空间不足或已不再引用），继续下一条视频
                        continue
                    }

                    if (peerOffset in 1 until totalBytes) {
                        val peerPrefixSha = ByteArray(32)
                        if (runCatching { ackDis.readFully(peerPrefixSha) }.isFailure) {
                            return VideoBatchSendResult(completedCleanly = false, madePartialProgress = madePartialProgress)
                        }
                        val localPrefixSha = NoteVideoStore.computeFilePrefixSha256(file, peerOffset)?.first
                        if (localPrefixSha != null && MessageDigest.isEqual(localPrefixSha, peerPrefixSha)) {
                            startOffset = peerOffset
                        }
                    }

                    // 回发 VIDEO_FRAME_RESUME_CONFIRM 锁定双方一致的续传偏移量
                    val confirmFrame = ByteArrayOutputStream(16).use { baos ->
                        DataOutputStream(baos).use { dos ->
                            dos.writeByte(VIDEO_FRAME_RESUME_CONFIRM.toInt())
                            dos.writeLong(startOffset)
                        }
                        baos.toByteArray()
                    }
                    writeEncryptedVideoFrame(output, sessionKey, nonce, direction, seq++, confirmFrame)
                }

                val initialPct = ((startOffset * 100L) / totalBytes).toInt().coerceIn(0, 99)
                _videoSyncProgress.value = VideoSyncProgress(
                    filename = filename,
                    isUploading = true,
                    progress = initialPct
                )

                // 流式分块发送 VIDEO_FRAME_CHUNK（每块 256 KB，零整包内存占用）
                var sentBytes = startOffset
                var lastReportedPct = initialPct
                FileInputStream(file).use { fis ->
                    if (startOffset > 0L) {
                        fis.channel.position(startOffset)
                    }
                    while (sentBytes < totalBytes) {
                        if (!running.get()) {
                            return VideoBatchSendResult(completedCleanly = false, madePartialProgress = madePartialProgress)
                        }
                        val maxRead = minOf(chunkBuf.size.toLong(), totalBytes - sentBytes).toInt()
                        val read = fis.read(chunkBuf, 0, maxRead)
                        if (read <= 0) break
                        val chunkFrame = ByteArrayOutputStream(8 + read).use { baos ->
                            DataOutputStream(baos).use { dos ->
                                dos.writeByte(VIDEO_FRAME_CHUNK.toInt())
                                dos.writeInt(read)
                                dos.write(chunkBuf, 0, read)
                            }
                            baos.toByteArray()
                        }
                        writeEncryptedVideoFrame(output, sessionKey, nonce, direction, seq++, chunkFrame)
                        sentBytes += read
                        madePartialProgress = true
                        val pct = ((sentBytes * 100L) / totalBytes).toInt().coerceIn(0, 99)
                        if (pct != lastReportedPct) {
                            lastReportedPct = pct
                            _videoSyncProgress.value = VideoSyncProgress(
                                filename = filename,
                                isUploading = true,
                                progress = pct
                            )
                        }
                    }
                }
                if (sentBytes != totalBytes) {
                    return VideoBatchSendResult(completedCleanly = false, madePartialProgress = madePartialProgress)
                }

                // 发送 VIDEO_FRAME_END
                val endFrame = byteArrayOf(VIDEO_FRAME_END)
                writeEncryptedVideoFrame(output, sessionKey, nonce, direction, seq++, endFrame)
                _videoSyncProgress.value = VideoSyncProgress(
                    filename = filename,
                    isUploading = true,
                    progress = 100
                )
                sentCount++
            }

            // 发送 VIDEO_FRAME_BATCH_DONE
            val doneFrame = byteArrayOf(VIDEO_FRAME_BATCH_DONE)
            writeEncryptedVideoFrame(output, sessionKey, nonce, direction, seq, doneFrame)
            return VideoBatchSendResult(completedCleanly = true, madePartialProgress = madePartialProgress)
        } catch (e: Exception) {
            Log.d(TAG, "Send encrypted video batch ended: ${e.message}")
            return VideoBatchSendResult(completedCleanly = false, madePartialProgress = madePartialProgress)
        } finally {
            _videoSyncProgress.value = null
        }
    }

    private fun writeResumeAckFrame(
        output: DataOutputStream,
        sessionKey: SecretKeySpec,
        nonce: String,
        ackDirection: Byte,
        ackSeq: Long,
        status: Byte,
        resumeOffset: Long,
        prefixSha: ByteArray?
    ) {
        val ackFrame = ByteArrayOutputStream(48).use { baos ->
            DataOutputStream(baos).use { dos ->
                dos.writeByte(VIDEO_FRAME_RESUME_ACK.toInt())
                dos.writeByte(status.toInt())
                dos.writeLong(resumeOffset)
                if (status == RESUME_ACK_STATUS_ACCEPT && resumeOffset > 0L && prefixSha != null && prefixSha.size == 32) {
                    dos.write(prefixSha)
                }
            }
            baos.toByteArray()
        }
        writeEncryptedVideoFrame(output, sessionKey, nonce, ackDirection, ackSeq, ackFrame)
    }

    private fun readEncryptedVideoBatch(
        input: DataInputStream,
        output: DataOutputStream,
        sessionKey: SecretKeySpec,
        nonce: String,
        direction: Byte,
        ackDirection: Byte,
        useResumeProtocol: Boolean,
        context: Context,
        allowedVideoToCover: Map<String, String?>
    ): VideoBatchReceiveResult {
        var seq = 0L
        var ackSeq = 0L
        var savedCount = 0
        var madePartialProgress = false

        var activeFilename: String? = null
        var activeExpectedBytes = 0L
        var activeExpectedSha256: ByteArray? = null
        var activeTempFile: File? = null
        var activeFos: FileOutputStream? = null
        var activeBos: BufferedOutputStream? = null
        var activeDigest: MessageDigest? = null
        var activeInitialOffset = 0L
        var activeReceivedBytes = 0L
        var activeLastPct = -1

        fun closeActiveFile(deleteFile: Boolean) {
            val hadFile = activeTempFile != null
            val receivedNow = activeReceivedBytes
            val expectedNow = activeExpectedBytes
            val initialNow = activeInitialOffset
            val tempToHandle = activeTempFile

            if (hadFile && !deleteFile) {
                runCatching {
                    activeBos?.flush()
                    activeFos?.fd?.sync()
                }
            }
            runCatching { activeBos?.close() }
            runCatching { activeFos?.close() }
            activeBos = null
            activeFos = null
            activeTempFile = null
            activeFilename = null
            activeExpectedBytes = 0L
            activeExpectedSha256 = null
            activeDigest = null
            activeInitialOffset = 0L
            activeReceivedBytes = 0L
            activeLastPct = -1

            if (tempToHandle != null) {
                if (deleteFile) {
                    runCatching { tempToHandle.delete() }
                } else if (receivedNow in 1 until expectedNow) {
                    runCatching { tempToHandle.setLastModified(System.currentTimeMillis()) }
                    if (receivedNow > initialNow) {
                        madePartialProgress = true
                    }
                } else {
                    runCatching { tempToHandle.delete() }
                }
            }
        }

        fun preserveOrAbortActiveFile() {
            val shouldKeep = useResumeProtocol &&
                activeTempFile != null &&
                activeReceivedBytes in 1 until activeExpectedBytes
            closeActiveFile(deleteFile = !shouldKeep)
        }

        try {
            while (running.get()) {
                val plainFrame = readEncryptedVideoFrame(
                    input = input,
                    sessionKey = sessionKey,
                    nonce = nonce,
                    direction = direction,
                    expectedSeq = seq++
                )
                if (plainFrame == null) {
                    preserveOrAbortActiveFile()
                    return VideoBatchReceiveResult(
                        savedCount = savedCount,
                        completedCleanly = false,
                        madePartialProgress = madePartialProgress
                    )
                }

                val dis = DataInputStream(ByteArrayInputStream(plainFrame))
                val frameType = runCatching { dis.readByte() }.getOrNull()
                if (frameType == null) {
                    closeActiveFile(deleteFile = true)
                    return VideoBatchReceiveResult(
                        savedCount = savedCount,
                        completedCleanly = false,
                        madePartialProgress = madePartialProgress
                    )
                }

                when (frameType) {
                    VIDEO_FRAME_BATCH_DONE -> {
                        if (activeFilename != null) {
                            closeActiveFile(deleteFile = true)
                            return VideoBatchReceiveResult(
                                savedCount = savedCount,
                                completedCleanly = false,
                                madePartialProgress = madePartialProgress
                            )
                        }
                        return VideoBatchReceiveResult(
                            savedCount = savedCount,
                            completedCleanly = true,
                            madePartialProgress = madePartialProgress
                        )
                    }

                    VIDEO_FRAME_START -> {
                        if (activeFilename != null || savedCount >= MAX_VIDEOS_PER_SESSION) {
                            closeActiveFile(deleteFile = true)
                            return VideoBatchReceiveResult(
                                savedCount = savedCount,
                                completedCleanly = false,
                                madePartialProgress = madePartialProgress
                            )
                        }
                        val filename = runCatching { dis.readUTF() }.getOrNull()
                            ?: return VideoBatchReceiveResult(savedCount, completedCleanly = false, madePartialProgress = madePartialProgress)
                        val totalBytes = runCatching { dis.readLong() }.getOrNull()
                            ?: return VideoBatchReceiveResult(savedCount, completedCleanly = false, madePartialProgress = madePartialProgress)
                        val expectedSha = ByteArray(32)
                        if (runCatching { dis.readFully(expectedSha) }.isFailure) {
                            return VideoBatchReceiveResult(savedCount, completedCleanly = false, madePartialProgress = madePartialProgress)
                        }

                        if (!useResumeProtocol) {
                            // 旧版非续传兼容分支：直接校验并创建一次性临时文件
                            if (!NoteImageStore.isValidVideoFilename(filename) ||
                                !allowedVideoToCover.containsKey(filename) ||
                                totalBytes <= 0L ||
                                !NoteVideoStore.hasEnoughSpaceForSyncVideo(context, totalBytes)
                            ) {
                                return VideoBatchReceiveResult(savedCount, completedCleanly = false, madePartialProgress = madePartialProgress)
                            }
                            val tempFile = NoteVideoStore.createSyncTempFile(context, filename)
                                ?: return VideoBatchReceiveResult(savedCount, completedCleanly = false, madePartialProgress = madePartialProgress)
                            val fos = FileOutputStream(tempFile)
                            activeFilename = filename
                            activeExpectedBytes = totalBytes
                            activeExpectedSha256 = expectedSha
                            activeTempFile = tempFile
                            activeFos = fos
                            activeBos = BufferedOutputStream(fos, 64 * 1024)
                            activeDigest = MessageDigest.getInstance("SHA-256")
                            activeInitialOffset = 0L
                            activeReceivedBytes = 0L
                            activeLastPct = 0
                            _videoSyncProgress.value = VideoSyncProgress(
                                filename = filename,
                                isUploading = false,
                                progress = 0
                            )
                        } else {
                            // 新版断点续传握手：安全校验 -> 探测本地半截文件 -> 回复 RESUME_ACK -> 等待 RESUME_CONFIRM
                            if (!NoteImageStore.isValidVideoFilename(filename) ||
                                !allowedVideoToCover.containsKey(filename) ||
                                totalBytes <= 0L
                            ) {
                                writeResumeAckFrame(
                                    output = output,
                                    sessionKey = sessionKey,
                                    nonce = nonce,
                                    ackDirection = ackDirection,
                                    ackSeq = ackSeq++,
                                    status = RESUME_ACK_STATUS_SKIP,
                                    resumeOffset = 0L,
                                    prefixSha = null
                                )
                                continue
                            }

                            val partialFile = NoteVideoStore.getResumableSyncTempFile(context, filename, expectedSha)
                            if (partialFile == null) {
                                writeResumeAckFrame(
                                    output = output,
                                    sessionKey = sessionKey,
                                    nonce = nonce,
                                    ackDirection = ackDirection,
                                    ackSeq = ackSeq++,
                                    status = RESUME_ACK_STATUS_SKIP,
                                    resumeOffset = 0L,
                                    prefixSha = null
                                )
                                continue
                            }
                            NoteVideoStore.cleanupResumablePartsForFilename(context, filename, keepFile = partialFile)

                            var candidateOffset = 0L
                            var candidatePrefixSha: ByteArray? = null
                            var candidateDigest: MessageDigest? = null
                            var enoughSpace = false

                            if (partialFile.isFile) {
                                val existingLen = partialFile.length()
                                if (existingLen in 1 until totalBytes) {
                                    if (!NoteVideoStore.hasEnoughSpaceForSyncVideo(context, totalBytes - existingLen)) {
                                        // 剩余空间不足时跳过当前文件，保留已收半截数据待用户清理空间后继续
                                        writeResumeAckFrame(
                                            output = output,
                                            sessionKey = sessionKey,
                                            nonce = nonce,
                                            ackDirection = ackDirection,
                                            ackSeq = ackSeq++,
                                            status = RESUME_ACK_STATUS_SKIP,
                                            resumeOffset = 0L,
                                            prefixSha = null
                                        )
                                        continue
                                    }
                                    val prefixResult = NoteVideoStore.computeFilePrefixSha256(partialFile, existingLen)
                                    if (prefixResult != null) {
                                        candidateOffset = existingLen
                                        candidatePrefixSha = prefixResult.first
                                        candidateDigest = prefixResult.second
                                        enoughSpace = true
                                    } else {
                                        runCatching { partialFile.delete() }
                                    }
                                } else {
                                    runCatching { partialFile.delete() }
                                }
                            }

                            if (!enoughSpace) {
                                enoughSpace = NoteVideoStore.hasEnoughSpaceForSyncVideo(context, totalBytes)
                            }
                            if (!enoughSpace) {
                                writeResumeAckFrame(
                                    output = output,
                                    sessionKey = sessionKey,
                                    nonce = nonce,
                                    ackDirection = ackDirection,
                                    ackSeq = ackSeq++,
                                    status = RESUME_ACK_STATUS_SKIP,
                                    resumeOffset = 0L,
                                    prefixSha = null
                                )
                                continue
                            }

                            writeResumeAckFrame(
                                output = output,
                                sessionKey = sessionKey,
                                nonce = nonce,
                                ackDirection = ackDirection,
                                ackSeq = ackSeq++,
                                status = RESUME_ACK_STATUS_ACCEPT,
                                resumeOffset = candidateOffset,
                                prefixSha = candidatePrefixSha
                            )

                            val confirmPlain = readEncryptedVideoFrame(
                                input = input,
                                sessionKey = sessionKey,
                                nonce = nonce,
                                direction = direction,
                                expectedSeq = seq++
                            ) ?: return VideoBatchReceiveResult(savedCount, completedCleanly = false, madePartialProgress = madePartialProgress)

                            val confirmDis = DataInputStream(ByteArrayInputStream(confirmPlain))
                            val confirmType = runCatching { confirmDis.readByte() }.getOrNull()
                            val confirmedOffset = runCatching { confirmDis.readLong() }.getOrNull()
                            if (confirmType != VIDEO_FRAME_RESUME_CONFIRM || confirmedOffset == null) {
                                return VideoBatchReceiveResult(savedCount, completedCleanly = false, madePartialProgress = madePartialProgress)
                            }

                            val resumeFromCandidate = confirmedOffset > 0L &&
                                confirmedOffset == candidateOffset &&
                                candidateDigest != null
                            if (confirmedOffset != 0L && !resumeFromCandidate) {
                                return VideoBatchReceiveResult(savedCount, completedCleanly = false, madePartialProgress = madePartialProgress)
                            }

                            val fos = FileOutputStream(partialFile, resumeFromCandidate)
                            val initialOffset = if (resumeFromCandidate) confirmedOffset else 0L
                            val initialPct = ((initialOffset * 100L) / totalBytes).toInt().coerceIn(0, 99)

                            activeFilename = filename
                            activeExpectedBytes = totalBytes
                            activeExpectedSha256 = expectedSha
                            activeTempFile = partialFile
                            activeFos = fos
                            activeBos = BufferedOutputStream(fos, 64 * 1024)
                            activeDigest = if (resumeFromCandidate) candidateDigest else MessageDigest.getInstance("SHA-256")
                            activeInitialOffset = initialOffset
                            activeReceivedBytes = initialOffset
                            activeLastPct = initialPct
                            _videoSyncProgress.value = VideoSyncProgress(
                                filename = filename,
                                isUploading = false,
                                progress = initialPct
                            )
                        }
                    }

                    VIDEO_FRAME_CHUNK -> {
                        val bos = activeBos ?: return VideoBatchReceiveResult(savedCount, completedCleanly = false, madePartialProgress = madePartialProgress)
                        val digest = activeDigest ?: return VideoBatchReceiveResult(savedCount, completedCleanly = false, madePartialProgress = madePartialProgress)
                        val fname = activeFilename ?: return VideoBatchReceiveResult(savedCount, completedCleanly = false, madePartialProgress = madePartialProgress)
                        val chunkLen = runCatching { dis.readInt() }.getOrNull()
                            ?: run {
                                closeActiveFile(deleteFile = true)
                                return VideoBatchReceiveResult(savedCount, completedCleanly = false, madePartialProgress = madePartialProgress)
                            }
                        if (chunkLen !in 1..VIDEO_CHUNK_BYTES) {
                            closeActiveFile(deleteFile = true)
                            return VideoBatchReceiveResult(savedCount, completedCleanly = false, madePartialProgress = madePartialProgress)
                        }
                        if (activeReceivedBytes + chunkLen > activeExpectedBytes) {
                            closeActiveFile(deleteFile = true)
                            return VideoBatchReceiveResult(savedCount, completedCleanly = false, madePartialProgress = madePartialProgress)
                        }
                        val chunkBytes = ByteArray(chunkLen)
                        if (runCatching { dis.readFully(chunkBytes) }.isFailure) {
                            closeActiveFile(deleteFile = true)
                            return VideoBatchReceiveResult(savedCount, completedCleanly = false, madePartialProgress = madePartialProgress)
                        }
                        bos.write(chunkBytes)
                        digest.update(chunkBytes)
                        activeReceivedBytes += chunkLen
                        val pct = ((activeReceivedBytes * 100L) / activeExpectedBytes)
                            .toInt()
                            .coerceIn(0, 99)
                        if (pct != activeLastPct) {
                            activeLastPct = pct
                            _videoSyncProgress.value = VideoSyncProgress(
                                filename = fname,
                                isUploading = false,
                                progress = pct
                            )
                        }
                    }

                    VIDEO_FRAME_END -> {
                        val fname = activeFilename
                        val tempFile = activeTempFile
                        val expectedSha = activeExpectedSha256
                        val digest = activeDigest
                        if (fname == null || tempFile == null || expectedSha == null || digest == null) {
                            closeActiveFile(deleteFile = true)
                            return VideoBatchReceiveResult(savedCount, completedCleanly = false, madePartialProgress = madePartialProgress)
                        }
                        runCatching {
                            activeBos?.flush()
                            activeFos?.fd?.sync()
                        }
                        runCatching { activeBos?.close() }
                        runCatching { activeFos?.close() }
                        activeBos = null
                        activeFos = null

                        val receivedBytes = activeReceivedBytes
                        val expectedBytes = activeExpectedBytes
                        val actualSha = digest.digest()
                        activeFilename = null
                        activeTempFile = null
                        activeExpectedSha256 = null
                        activeDigest = null
                        activeInitialOffset = 0L
                        activeExpectedBytes = 0L
                        activeReceivedBytes = 0L
                        activeLastPct = -1

                        if (receivedBytes != expectedBytes || !MessageDigest.isEqual(actualSha, expectedSha)) {
                            runCatching { tempFile.delete() }
                            return VideoBatchReceiveResult(savedCount, completedCleanly = false, madePartialProgress = madePartialProgress)
                        }

                        val expectedCover = allowedVideoToCover[fname]
                        if (NoteVideoStore.finalizeSyncedVideoFile(context, tempFile, fname, expectedCover)) {
                            _videoSyncProgress.value = VideoSyncProgress(
                                filename = fname,
                                isUploading = false,
                                progress = 100
                            )
                            savedCount++
                        } else {
                            return VideoBatchReceiveResult(savedCount, completedCleanly = false, madePartialProgress = madePartialProgress)
                        }
                    }

                    else -> {
                        closeActiveFile(deleteFile = true)
                        return VideoBatchReceiveResult(savedCount, completedCleanly = false, madePartialProgress = madePartialProgress)
                    }
                }
            }
            preserveOrAbortActiveFile()
            return VideoBatchReceiveResult(
                savedCount = savedCount,
                completedCleanly = false,
                madePartialProgress = madePartialProgress
            )
        } catch (e: Exception) {
            Log.d(TAG, "Receive encrypted video batch ended: ${e.message}")
            preserveOrAbortActiveFile()
            return VideoBatchReceiveResult(
                savedCount = savedCount,
                completedCleanly = false,
                madePartialProgress = madePartialProgress
            )
        } finally {
            preserveOrAbortActiveFile()
            _videoSyncProgress.value = null
        }
    }

    // ==================== 数据快照、摘要与统一双向合并 ====================

    private suspend fun listLocalAvailableImagesSnapshot(ctx: Context): List<String> {
        val dao = activeNoteDao ?: return emptyList()
        val withDbLock = activeWithDbLock ?: return emptyList()
        var notes: List<NoteEntity> = emptyList()
        withDbLock {
            notes = dao.getAllNotesForBackup()
        }
        return NoteImageStore.listExistingReferencedImagesFromNotes(ctx, notes)
    }

    private suspend fun listLocalAvailableVideosSnapshot(ctx: Context): List<String> {
        val dao = activeNoteDao ?: return emptyList()
        val withDbLock = activeWithDbLock ?: return emptyList()
        var notes: List<NoteEntity> = emptyList()
        withDbLock {
            notes = dao.getAllNotesForBackup()
        }
        return NoteVideoStore.listExistingReferencedVideosFromNotes(ctx, notes)
    }

    private suspend fun buildReferencedVideoCoverMapSnapshot(): Map<String, String?> {
        val dao = activeNoteDao ?: return emptyMap()
        val withDbLock = activeWithDbLock ?: return emptyMap()
        var notes: List<NoteEntity> = emptyList()
        withDbLock {
            notes = dao.getAllNotesForBackup()
        }
        val map = linkedMapOf<String, String?>()
        for (note in notes) {
            val attachments = NoteImageStore.parseAttachments(note.attachmentsJson)
            for (att in attachments) {
                if (att.isVideo && NoteImageStore.isValidVideoFilename(att.file)) {
                    if (!map.containsKey(att.file) || map[att.file].isNullOrBlank()) {
                        map[att.file] = att.cover
                    }
                }
            }
        }
        return map
    }

    private suspend fun buildLocalPacket(nonce: String): WifiSyncPacket {
        val ctx = appContext ?: error("Context unavailable")
        val dao = activeNoteDao ?: error("NoteDao unavailable")
        val withDbLock = activeWithDbLock ?: error("DbLock unavailable")

        var notes: List<NoteEntity> = emptyList()
        var tombstones: List<DeletedNoteTombstone> = emptyList()
        var settings = SyncMergeEngine.SyncableSettings()

        withDbLock {
            val cutoff = System.currentTimeMillis() - SyncMergeEngine.TOMBSTONE_RETENTION_MS
            notes = dao.getAllNotesForBackup()
            tombstones = dao.getAllTombstones().filter { it.syncId.isNotBlank() && it.deletedAt >= cutoff }
            settings = SyncMergeEngine.readLocalSyncableSettings(ctx)
        }

        val availableImages = NoteImageStore.listExistingReferencedImagesFromNotes(ctx, notes)
        val availableVideos = NoteVideoStore.listExistingReferencedVideosFromNotes(ctx, notes)

        return WifiSyncPacket(
            v = PROTOCOL_VERSION,
            deviceId = activeDeviceId,
            nonce = nonce,
            deferred = false,
            notes = notes,
            tombstones = tombstones,
            settings = settings,
            imageSyncCapable = true,
            availableImages = availableImages,
            videoSyncCapable = true,
            videoResumeCapable = true,
            availableVideos = availableVideos
        )
    }

    private suspend fun mergeIncomingPacket(packet: WifiSyncPacket): SyncMergeEngine.MergeResult {
        val ctx = appContext ?: return SyncMergeEngine.MergeResult()
        val dao = activeNoteDao ?: return SyncMergeEngine.MergeResult()
        val withDbLock = activeWithDbLock ?: return SyncMergeEngine.MergeResult()

        val remoteNotes = SyncMergeEngine.sanitizeRemoteNotes(packet.notes.orEmpty())
        val remoteTombstones = SyncMergeEngine.sanitizeRemoteTombstones(packet.tombstones.orEmpty())
        val remoteSettings = listOfNotNull(SyncMergeEngine.sanitizeRemoteSettings(packet.settings))

        var result = SyncMergeEngine.MergeResult()
        withDbLock {
            if (activeIsEditingProvider?.invoke() == true) return@withDbLock
            result = SyncMergeEngine.mergeIntoLocalDb(
                context = ctx,
                noteDao = dao,
                remoteNoteLists = listOf(remoteNotes),
                remoteTombstoneLists = listOf(remoteTombstones),
                remoteSettingsList = remoteSettings
            )
        }
        return result
    }

    private suspend fun refreshStateHashIfNeeded(): String {
        if (!stateDirty.get() && cachedStateHash.isNotEmpty()) {
            return cachedStateHash
        }
        return refreshStateHashLocked()
    }

    private suspend fun refreshStateHashLocked(): String {
        val ctx = appContext ?: return ""
        val dao = activeNoteDao ?: return ""
        val withDbLock = activeWithDbLock ?: return ""
        var hash = ""
        var allNotes: List<NoteEntity> = emptyList()
        withDbLock {
            val cutoff = System.currentTimeMillis() - SyncMergeEngine.TOMBSTONE_RETENTION_MS
            val notes = dao.getAllNotesForBackup()
            val tombstones = dao.getAllTombstones().filter { it.syncId.isNotBlank() && it.deletedAt >= cutoff }
            val settings = SyncMergeEngine.readLocalSyncableSettings(ctx)
            hash = SyncMergeEngine.computeFullStateHash(notes, tombstones, settings)
            allNotes = notes
        }
        val availableImages = NoteImageStore.listExistingReferencedImagesFromNotes(ctx, allNotes)
        if (availableImages.isNotEmpty()) {
            hash = sha256Hex("$hash|imgs:${availableImages.joinToString(",")}")
        }
        val availableVideos = NoteVideoStore.listExistingReferencedVideosFromNotes(ctx, allNotes)
        if (availableVideos.isNotEmpty()) {
            hash = sha256Hex("$hash|vids:${availableVideos.joinToString(",")}")
        }
        cachedStateHash = hash
        stateDirty.set(false)
        return hash
    }

    private fun sha256Hex(input: String): String {
        val digest = MessageDigest.getInstance("SHA-256").digest(input.toByteArray(Charsets.UTF_8))
        val sb = StringBuilder(digest.size * 2)
        for (b in digest) {
            val v = b.toInt() and 0xFF
            sb.append("0123456789abcdef"[v ushr 4])
            sb.append("0123456789abcdef"[v and 0x0F])
        }
        return sb.toString()
    }

    private fun computeGroupHash(password: String): String {
        val mac = Mac.getInstance("HmacSHA256")
        mac.init(SecretKeySpec(password.toByteArray(Charsets.UTF_8), "HmacSHA256"))
        val digest = mac.doFinal(GROUP_HMAC_DOMAIN.toByteArray(Charsets.UTF_8))
        return digest.take(8).joinToString("") { "%02x".format(it) }
    }

    private fun generateNonce(): String {
        val bytes = ByteArray(16)
        secureRandom.nextBytes(bytes)
        return Base64.encodeToString(bytes, Base64.NO_WRAP)
    }

    private fun isPrivateLanIpv4(address: InetAddress): Boolean {
        if (address !is Inet4Address || address.isLoopbackAddress) return false
        val bytes = address.address
        val b0 = bytes[0].toInt() and 0xFF
        val b1 = bytes[1].toInt() and 0xFF
        return b0 == 10 ||
            (b0 == 172 && b1 in 16..31) ||
            (b0 == 192 && b1 == 168) ||
            (b0 == 169 && b1 == 254)
    }
}
