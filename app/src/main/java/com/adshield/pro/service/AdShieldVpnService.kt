package com.adshield.pro.service

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.net.NetworkRequest
import android.net.VpnService
import android.os.Process
import android.os.Build
import android.os.ParcelFileDescriptor
import android.util.Log
import androidx.core.app.NotificationCompat
import com.adshield.pro.MainActivity
import com.adshield.pro.R
import com.adshield.pro.data.local.preferences.UserPreferencesRepository
import com.adshield.pro.data.repository.AdShieldRepository
import com.adshield.pro.domain.model.VpnStatus
import com.adshield.pro.engine.dns.DnsPacketCodec
import com.adshield.pro.engine.dns.IpPacketFraming
import com.adshield.pro.engine.dns.UpstreamDnsResolver
import com.adshield.pro.engine.filter.FilterRuleEngine
import dagger.hilt.android.AndroidEntryPoint
import kotlinx.coroutines.CoroutineScope
import com.adshield.pro.core.dns.TunnelLoopGuard
import com.adshield.pro.core.dns.UidAttributionCache
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.net.InetAddress
import java.net.InetSocketAddress
import java.util.concurrent.ConcurrentHashMap
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.InterruptedIOException
import javax.inject.Inject

/**
 * Layer 1 & Layer 2 — Production Local DNS-Filtering VPN Service.
 *
 * Key architectural guarantees:
 * - Routes ONLY virtual DNS server addresses (`10.215.173.2/32` and `fd00:ad5:1e1d::2/128`) into the TUN interface.
 * - All non-DNS TCP/UDP/QUIC application traffic flows directly over the physical network interface
 *   with zero throughput bottleneck and zero HTTPS payload interception.
 * - Protects all upstream DoH, DoT, and UDP/TCP sockets via [VpnService.protect] to prevent routing loops.
 * - Dynamically applies rule edits and protection mode changes in memory without restarting the tunnel.
 */
@AndroidEntryPoint
class AdShieldVpnService : VpnService() {

    @Inject lateinit var repository: AdShieldRepository
    @Inject lateinit var preferencesRepository: UserPreferencesRepository
    @Inject lateinit var filterRuleEngine: FilterRuleEngine
    @Inject lateinit var upstreamDnsResolver: UpstreamDnsResolver
    @Inject lateinit var adaptiveRulesCoordinator: com.adshield.pro.data.repository.AdaptiveRulesCoordinator

    /** Bounds how many DNS lookups this service runs at once. See QueryDispatcher. */
    private val queryDispatcher = com.adshield.pro.core.dns.QueryDispatcher()

    /** Collapses identical concurrent lookups into one upstream query. See InFlightCoalescer. */
    private val coalescer = com.adshield.pro.core.dns.InFlightCoalescer()

    private val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    @Volatile
    private var vpnInterface: ParcelFileDescriptor? = null
    private var tunnelJob: Job? = null
    private val tunWriteLock = Any()
    private data class AppAttribution(val packageName: String, val label: String)
    /**
     * Bounded LRU of uid -> app. Replaces an unbounded ConcurrentHashMap that also cached transient
     * lookup failures forever. See UidAttributionCache for the reasoning.
     */
    private val appAttributionByUid = UidAttributionCache(maxEntries = 512)

    // Next server sequence number per stateless TCP DNS connection (keyed by client address and port).
    private val tcpServerSeqBySession = ConcurrentHashMap<String, Long>()

    @Volatile
    private var isPaused: Boolean = false

    private var connectivityManager: ConnectivityManager? = null
    private var networkCallback: ConnectivityManager.NetworkCallback? = null

    override fun onCreate() {
        super.onCreate()
        createNotificationChannel()
        upstreamDnsResolver.bindVpnSocketProtectors(
            protectTcp = { socket -> protect(socket) },
            protectUdp = { datagramSocket -> protect(datagramSocket) }
        )
        registerNetworkCallback()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        // Services started with startForegroundService must call startForeground promptly, so do it for every
        // action except STOP (which tears the service down).
        if (intent?.action != ACTION_STOP_VPN) {
            startForegroundWithNotification()
        }
        when (intent?.action) {
            ACTION_STOP_VPN -> {
                serviceScope.launch {
                    preferencesRepository.setVpnShouldRemainActive(false)
                }
                stopVpnTunnel()
                stopSelf()
                return START_NOT_STICKY
            }
            ACTION_PAUSE_VPN -> {
                isPaused = true
                repository.updateVpnStatus(VpnStatus.PAUSED)
                updateForegroundNotification()
                return START_STICKY
            }
            ACTION_RESUME_VPN -> {
                isPaused = false
                if (vpnInterface != null && tunnelJob?.isActive == true) {
                    repository.updateVpnStatus(VpnStatus.CONNECTED)
                    updateForegroundNotification()
                } else {
                    startVpnTunnel()
                }
                return START_STICKY
            }
            ACTION_RELOAD_TUNNEL_CONFIG -> {
                // Used only when per-app VPN exclusions or IPv6 interface routing changes
                if (vpnInterface != null) {
                    startVpnTunnel()
                }
                return START_STICKY
            }
            else -> {
                startVpnTunnel()
                return START_STICKY
            }
        }
    }

    private fun startVpnTunnel() {
        // Cancel the old loop AND wait for it to release the descriptor before closing it.
        // Closing the fd out from under a blocked read made every further read fail instantly;
        // combined with the old `continue`, that was an unbounded busy loop.
        tunnelJob?.cancel()
        tunnelJob = null
        closeTunInterface()

        repository.updateVpnStatus(VpnStatus.STARTING)

        tunnelJob = serviceScope.launch {
            try {
                val settings = preferencesRepository.getSettingsSnapshot()
                preferencesRepository.setVpnShouldRemainActive(true)
                filterRuleEngine.updateProtectionMode(settings.protectionMode)
                repository.syncRuntimeModeAndResolver(settings.protectionMode, settings)

                val builder = Builder()
                    .setSession(getString(R.string.vpn_session_name))
                    .setMtu(VPN_MTU)
                    .setBlocking(true)
                    // IPv4 Virtual Tunnel & DNS Sinkhole Router
                    .addAddress(VIRTUAL_IPV4_CLIENT, 30)
                    .addRoute(VIRTUAL_IPV4_DNS, 32)
                    .addDnsServer(VIRTUAL_IPV4_DNS)

                if (settings.resolverConfig.enableIpv6) {
                    builder.addAddress(VIRTUAL_IPV6_CLIENT, 126)
                    builder.addRoute(VIRTUAL_IPV6_DNS, 128)
                    builder.addDnsServer(VIRTUAL_IPV6_DNS)
                }

                // Always exclude AdShield Pro itself so upstream requests never loop
                runCatching { builder.addDisallowedApplication(packageName) }

                // Apply per-app VPN exclusions configured by the user
                for (excludedPkg in settings.excludedAppPackages) {
                    if (excludedPkg.isNotBlank() && excludedPkg != packageName) {
                        runCatching { builder.addDisallowedApplication(excludedPkg) }
                    }
                }

                val configureIntent = PendingIntent.getActivity(
                    this@AdShieldVpnService,
                    0,
                    Intent(this@AdShieldVpnService, MainActivity::class.java),
                    PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
                )
                builder.setConfigureIntent(configureIntent)

                val establishedPfd = builder.establish()
                if (establishedPfd == null) {
                    repository.updateVpnStatus(
                        status = VpnStatus.ERROR,
                        error = "VPN permission not granted or another Always-On VPN is blocking tunnel creation."
                    )
                    stopSelf()
                    return@launch
                }

                vpnInterface = establishedPfd
                isPaused = false
                repository.updateVpnStatus(
                    status = VpnStatus.CONNECTED,
                    networkLabel = detectCurrentNetworkLabel()
                )
                updateForegroundNotification()

                runPacketLoop(establishedPfd)
            } catch (t: Throwable) {
                repository.updateVpnStatus(
                    status = VpnStatus.ERROR,
                    error = "VPN Engine Error: ${t.message ?: t.javaClass.simpleName}"
                )
                stopSelf()
            }
        }
    }

    private suspend fun runPacketLoop(pfd: ParcelFileDescriptor) {
        val inputStream = FileInputStream(pfd.fileDescriptor)
        val outputStream = FileOutputStream(pfd.fileDescriptor)
        val packetBuffer = ByteArray(MAX_PACKET_SIZE)
        var consecutiveErrors = 0
        try {
            while (serviceScope.isActive) {
                // The loop is bound to THIS descriptor, not to the reassignable `vpnInterface`
                // field. Testing the field let a cancelled loop keep running against a closed
                // descriptor after a config reload installed a new one (100% CPU spin).
                if (pfd.fd == -1) break
                val length = try {
                    val read = inputStream.read(packetBuffer)
                    consecutiveErrors = 0
                    read
                } catch (_: InterruptedIOException) {
                    break
                } catch (e: Exception) {
                    consecutiveErrors++
                    if (vpnInterface !== pfd) break // descriptor replaced by a config reload
                    val action = TunnelLoopGuard.afterReadError(
                        descriptorStillValid = pfd.fd != -1,
                        consecutiveErrors = consecutiveErrors,
                        serviceActive = serviceScope.isActive
                    )
                    if (action == TunnelLoopGuard.Action.BREAK) {
                        if (serviceScope.isActive && pfd.fd != -1) {
                            failTunnelUnexpectedly("TUN read failed repeatedly: ${e.message ?: e.javaClass.simpleName}")
                        }
                        break
                    }
                    delay(READ_ERROR_BACKOFF_MS)
                    continue
                }

                // -1 means the TUN descriptor reached EOF (closed or revoked). Looping on it
                // would spin a CPU core, and the user needs to know the tunnel died.
                if (length < 0) {
                    failTunnelUnexpectedly("VPN tunnel interface closed unexpectedly")
                    break
                }
                if (length == 0) {
                    if (TunnelLoopGuard.afterEmptyRead(serviceScope.isActive) == TunnelLoopGuard.Action.BREAK) break
                    continue
                }

                val parsedPacket = IpPacketFraming.parseIpPacket(packetBuffer, length) ?: continue

                when (parsedPacket) {
                    is IpPacketFraming.ParsedTransportPacket.UdpPacket -> {
                        if (parsedPacket.destinationPort == 53) {
                            serviceScope.launch {
                                handleUdpDnsPacket(parsedPacket, outputStream)
                            }
                        }
                    }
                    is IpPacketFraming.ParsedTransportPacket.TcpPacket -> {
                        if (parsedPacket.destinationPort == 53) {
                            serviceScope.launch {
                                handleTcpDnsPacket(parsedPacket, outputStream)
                            }
                        }
                    }
                }
            }
        } finally {
            runCatching { inputStream.close() }
            runCatching { outputStream.close() }
        }
    }

    /**
     * Reports a tunnel failure that was not requested by the user. Ignored when the tunnel is already
     * being stopped or replaced, so deliberate shutdowns keep their DISCONNECTED status.
     */
    private fun failTunnelUnexpectedly(reason: String) {
        if (tunnelJob?.isActive != true) return
        repository.updateVpnStatus(status = VpnStatus.ERROR, error = reason)
    }

    /**
     * Surfaces a failure inside the DNS request path. Called from the catch blocks that turn
     * the failure into a SERVFAIL answer: serviceScope has no CoroutineExceptionHandler, so an
     * escaped exception would kill the whole process — and an unanswered query is reported by
     * every client as "Server IP address not found".
     */
    private suspend fun logDnsPathError(dnsQuery: DnsPacketCodec.ParsedDnsQuery, t: Throwable) {
        Log.w("AdShieldVpn", "DNS path error for ${dnsQuery.questionDomain}; answering SERVFAIL: $t")
        runCatching {
            repository.recordDnsQueryEvent(
                domain = dnsQuery.questionDomain,
                queryType = dnsQuery.qTypeName,
                isBlocked = false,
                category = null,
                matchedRule = null,
                sourceList = "Resolver Error",
                latencyMs = 0,
                protocolUsed = "SERVFAIL (${t.javaClass.simpleName})",
                fromCache = false
            )
        }
    }

    private suspend fun handleUdpDnsPacket(
        udpPacket: IpPacketFraming.ParsedTransportPacket.UdpPacket,
        outputStream: FileOutputStream
    ) {
        val dnsQuery = DnsPacketCodec.parseQuery(udpPacket.payload) ?: return
        val app = resolveDnsOwner(IpPacketFraming.PROTOCOL_UDP, udpPacket)

        // Admission control. The packet loop launches one coroutine per packet, and a stalled
        // upstream makes a phone emit MORE queries, not fewer. Without a ceiling every one of
        // them blocked a thread for up to 2.5s and the whole app's DNS queue never drained.
        // Answering SERVFAIL here is a correct answer the client retries; dropping the packet
        // would leave it waiting out its own timeout.
        val key = dnsQuery.cacheKey
        val admission = queryDispatcher.admit(key, System.currentTimeMillis())
        if (admission.admission == com.adshield.pro.core.dns.QueryDispatcher.Admission.REJECTED) {
            val servFail = DnsPacketCodec.buildServFailResponse(dnsQuery)
            writeToTunSafe(outputStream, IpPacketFraming.buildUdpResponsePacket(udpPacket, servFail))
            return
        }

        // Coalescing. A JOIN_EXISTING answer means an identical lookup is already running under
        // this key, so this caller waits for that answer instead of repeating the round trip.
        // NOTE: the client's transaction id differs per query, so the shared bytes are re-stamped
        // below before they leave - otherwise the second app would receive an answer with the
        // first app's id and discard it.
        val dnsResponseBytes: ByteArray = try {
            when (val role = coalescer.begin(key)) {
                is com.adshield.pro.core.dns.InFlightCoalescer.Role.Leader ->
                    try {
                        val answer = processDnsQuery(dnsQuery, app)
                        coalescer.finish(key, answer)
                        answer
                    } catch (t: Throwable) {
                        coalescer.finish(key, null)   // followers retry for themselves
                        throw t
                    }
                is com.adshield.pro.core.dns.InFlightCoalescer.Role.Follower -> {
                    val shared = withContext(Dispatchers.IO) {
                        coalescer.await(key, com.adshield.pro.core.dns.InFlightCoalescer.DEFAULT_AWAIT_TIMEOUT_MS)
                    }
                    // A follower that timed out or saw a failed leader does the work itself:
                    // waiting forever would be worse than a duplicate lookup.
                    if (shared != null) {
                        DnsPacketCodec.rewriteTransactionId(shared, dnsQuery.transactionId)
                    } else {
                        processDnsQuery(dnsQuery, app)
                    }
                }
            }
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (t: Throwable) {
            // A failure in the request path must never escape: serviceScope has no exception
            // handler, so an escaped exception kills the whole process (VPN included), and
            // answering nothing is exactly what clients report as ERR_NAME_NOT_RESOLVED.
            logDnsPathError(dnsQuery, t)
            DnsPacketCodec.buildServFailResponse(dnsQuery)
        } finally {
            queryDispatcher.release(key)
        }
        val responseIpPacket = IpPacketFraming.buildUdpResponsePacket(udpPacket, dnsResponseBytes)
        writeToTunSafe(outputStream, responseIpPacket)
    }

    /**
     * Lightweight stateless TCP port 53 responder for the virtual DNS IP:
     * - SYN -> SYN+ACK
     * - PSH+ACK / payload with 2-byte length prefix -> DNS response with 2-byte length prefix + ACK
     * - FIN -> FIN+ACK
     */
    private suspend fun handleTcpDnsPacket(
        tcpPacket: IpPacketFraming.ParsedTransportPacket.TcpPacket,
        outputStream: FileOutputStream
    ) {
        val flags = tcpPacket.flags
        val sessionKey = tcpPacket.sourceAddress.joinToString(".") { (it.toInt() and 0xFF).toString() } +
            ":" + tcpPacket.sourcePort
        if ((flags and IpPacketFraming.TCP_FLAG_RST) != 0) {
            tcpServerSeqBySession.remove(sessionKey)
            return
        }

        if ((flags and IpPacketFraming.TCP_FLAG_SYN) != 0 && (flags and IpPacketFraming.TCP_FLAG_ACK) == 0) {
            if (tcpServerSeqBySession.size > MAX_TCP_SESSIONS) tcpServerSeqBySession.clear()
            // The SYN-ACK consumes one sequence number, so the first data segment starts at 1001.
            tcpServerSeqBySession[sessionKey] = 1001L
            val synAck = IpPacketFraming.buildTcpResponsePacket(
                request = tcpPacket,
                seqNum = TCP_SERVER_ISN,
                ackNum = (tcpPacket.sequenceNumber + 1L) and 0xFFFFFFFFL,
                flags = IpPacketFraming.TCP_FLAG_SYN or IpPacketFraming.TCP_FLAG_ACK
            )
            writeToTunSafe(outputStream, synAck)
            return
        }

        if (tcpPacket.payload.size >= 14) {
            val dnsLen = ((tcpPacket.payload[0].toInt() and 0xFF) shl 8) or
                (tcpPacket.payload[1].toInt() and 0xFF)
            if (dnsLen >= 12 && 2 + dnsLen <= tcpPacket.payload.size) {
                val dnsQuery = DnsPacketCodec.parseQuery(tcpPacket.payload, 2, dnsLen)
                if (dnsQuery != null) {
                    val app = resolveDnsOwner(IpPacketFraming.PROTOCOL_TCP, tcpPacket)
                    val key = dnsQuery.cacheKey
                    val admission = queryDispatcher.admit(key, System.currentTimeMillis())
                    val dnsResp = if (admission.admission == com.adshield.pro.core.dns.QueryDispatcher.Admission.REJECTED) {
                        DnsPacketCodec.buildServFailResponse(dnsQuery)
                    } else {
                        try {
                            when (coalescer.begin(key)) {
                                is com.adshield.pro.core.dns.InFlightCoalescer.Role.Leader ->
                                    try {
                                        val answer = processDnsQuery(dnsQuery, app)
                                        coalescer.finish(key, answer)
                                        answer
                                    } catch (t: Throwable) {
                                        coalescer.finish(key, null)
                                        throw t
                                    }
                                is com.adshield.pro.core.dns.InFlightCoalescer.Role.Follower -> {
                                    val shared = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
                                        coalescer.await(key, com.adshield.pro.core.dns.InFlightCoalescer.DEFAULT_AWAIT_TIMEOUT_MS)
                                    }
                                    if (shared != null) {
                                        DnsPacketCodec.rewriteTransactionId(shared, dnsQuery.transactionId)
                                    } else {
                                        processDnsQuery(dnsQuery, app)
                                    }
                                }
                            }
                        } catch (e: kotlinx.coroutines.CancellationException) {
                            throw e
                        } catch (t: Throwable) {
                            // Same contract as the UDP path: answer, never crash, never stay silent.
                            logDnsPathError(dnsQuery, t)
                            DnsPacketCodec.buildServFailResponse(dnsQuery)
                        } finally {
                            queryDispatcher.release(key)
                        }
                    }
                    val tcpDnsPayload = ByteArray(2 + dnsResp.size)
                    tcpDnsPayload[0] = ((dnsResp.size ushr 8) and 0xFF).toByte()
                    tcpDnsPayload[1] = (dnsResp.size and 0xFF).toByte()
                    System.arraycopy(dnsResp, 0, tcpDnsPayload, 2, dnsResp.size)

                    val serverSeq = tcpServerSeqBySession[sessionKey] ?: tcpPacket.acknowledgmentNumber
                    val respSegment = IpPacketFraming.buildTcpResponsePacket(
                        request = tcpPacket,
                        seqNum = serverSeq,
                        ackNum = (tcpPacket.sequenceNumber + tcpPacket.payload.size) and 0xFFFFFFFFL,
                        flags = IpPacketFraming.TCP_FLAG_PSH or IpPacketFraming.TCP_FLAG_ACK,
                        tcpPayload = tcpDnsPayload
                    )
                    tcpServerSeqBySession[sessionKey] = (serverSeq + tcpDnsPayload.size) and 0xFFFFFFFFL
                    writeToTunSafe(outputStream, respSegment)
                }
            }
        }

        if ((flags and IpPacketFraming.TCP_FLAG_FIN) != 0) {
            val finAck = IpPacketFraming.buildTcpResponsePacket(
                request = tcpPacket,
                seqNum = tcpServerSeqBySession.remove(sessionKey) ?: tcpPacket.acknowledgmentNumber,
                ackNum = (tcpPacket.sequenceNumber + tcpPacket.payload.size + 1L) and 0xFFFFFFFFL,
                flags = IpPacketFraming.TCP_FLAG_FIN or IpPacketFraming.TCP_FLAG_ACK
            )
            writeToTunSafe(outputStream, finAck)
        }
    }

    private fun resolveDnsOwner(
        protocol: Int,
        packet: IpPacketFraming.ParsedTransportPacket
    ): AppAttribution? = runCatching {
        val manager = connectivityManager ?: return null
        val uid = manager.getConnectionOwnerUid(
            protocol,
            InetSocketAddress(InetAddress.getByAddress(packet.sourceAddress), packet.sourcePort),
            InetSocketAddress(InetAddress.getByAddress(packet.destinationAddress), packet.destinationPort)
        )
        if (uid == Process.INVALID_UID) return null
        val now = System.currentTimeMillis()
        appAttributionByUid.get(uid, now)?.let { (pkg, label) -> return AppAttribution(pkg, label) }
        // A previous lookup for this uid failed very recently: skip PackageManager for a moment so a
        // DNS burst cannot hammer it, but do NOT treat the failure as this app's identity.
        if (appAttributionByUid.isKnownUnresolved(uid, now)) return null
        val packageName = packageManager.getPackagesForUid(uid)
            ?.firstOrNull { it != this.packageName }
            ?: packageManager.getPackagesForUid(uid)?.firstOrNull()
        if (packageName == null) {
            appAttributionByUid.putUnresolved(uid, now)
            return null
        }
        val appInfo = runCatching { packageManager.getApplicationInfo(packageName, 0) }.getOrNull()
        if (appInfo == null) {
            appAttributionByUid.putUnresolved(uid, now)
            return null
        }
        val label = runCatching { packageManager.getApplicationLabel(appInfo).toString() }.getOrNull()
            ?: packageName
        appAttributionByUid.putResolved(uid, packageName, label, now)
        AppAttribution(packageName, label)
    }.getOrNull()

    private suspend fun processDnsQuery(
        query: DnsPacketCodec.ParsedDnsQuery,
        app: AppAttribution?
    ): ByteArray {
        val currentSettings = preferencesRepository.getHotSettings()

        // If protection is temporarily paused by user, forward directly to encrypted upstream DNS
        if (isPaused) {
            val upstream = upstreamDnsResolver.resolve(query, currentSettings.resolverConfig)
            repository.recordDnsQueryEvent(
                domain = query.questionDomain,
                queryType = query.qTypeName,
                isBlocked = false,
                category = null,
                matchedRule = null,
                sourceList = "Paused (Passthrough)",
                latencyMs = upstream.latencyMs,
                protocolUsed = upstream.protocolUsed,
                fromCache = upstream.fromCache,
                appPackageName = app?.packageName,
                appName = app?.label,
                detailedLoggingEnabled = currentSettings.detailedDnsLoggingEnabled
            )
            return upstream.responseBytes
        }

        // Layer 1 & Layer 4: Evaluate queried domain against FilterRuleEngine
        val evaluation = filterRuleEngine.evaluate(query.questionDomain)

        if (evaluation.isBlocked) {
            val mode = filterRuleEngine.getCurrentSnapshot().protectionMode
            val blockedBytes = DnsPacketCodec.buildBlockedResponse(
                query = query,
                sinkholeZeroIp = mode.blockSinkholeZeroIp
            )
            repository.recordDnsQueryEvent(
                domain = query.questionDomain,
                queryType = query.qTypeName,
                isBlocked = true,
                category = evaluation.matchedCategory,
                matchedRule = evaluation.matchedRule,
                sourceList = evaluation.sourceName,
                latencyMs = 0,
                protocolUsed = if (mode.blockSinkholeZeroIp) "Sinkhole 0.0.0.0" else "Local NXDOMAIN",
                fromCache = false,
                appPackageName = app?.packageName,
                appName = app?.label,
                detailedLoggingEnabled = currentSettings.detailedDnsLoggingEnabled
            )
            maybeRefreshNotificationCounter()
            return blockedBytes
        }

        // EV-006: learned adaptive rules run AFTER the curated engine so a user allowlist
        // or curated allow entry still wins earlier in the chain, and only rules the user
        // consented to (probation/promoted) can block. When the master switch is off this
        // is an immediate rollback: nothing learned ever blocks.
        // A non-null matchedRule here means an explicit ALLOW matched (user allowlist,
        // system safety allowlist or an allow wildcard): the user's allowlist always
        // wins, so adaptive rules must not even look at the name.
        val adaptive = if (evaluation.matchedRule == null) {
            adaptiveRulesCoordinator.decide(
                domain = query.questionDomain,
                nowMs = System.currentTimeMillis(),
                enabled = currentSettings.adaptiveRulesEnabled
            )
        } else {
            com.adshield.pro.core.rules.AdaptiveDecision.Allowed("explicit allow rule wins")
        }
        if (adaptive is com.adshield.pro.core.rules.AdaptiveDecision.Blocked) {
            val mode = filterRuleEngine.getCurrentSnapshot().protectionMode
            val blockedBytes = DnsPacketCodec.buildBlockedResponse(
                query = query,
                sinkholeZeroIp = mode.blockSinkholeZeroIp
            )
            repository.recordDnsQueryEvent(
                domain = query.questionDomain,
                queryType = query.qTypeName,
                isBlocked = true,
                category = null,
                matchedRule = "${adaptive.ruleId} (${adaptive.vendor})",
                sourceList = "Adaptive rules (learned)",
                latencyMs = 0,
                protocolUsed = if (mode.blockSinkholeZeroIp) "Sinkhole 0.0.0.0" else "Local NXDOMAIN",
                fromCache = false,
                appPackageName = app?.packageName,
                appName = app?.label,
                detailedLoggingEnabled = currentSettings.detailedDnsLoggingEnabled
            )
            maybeRefreshNotificationCounter()
            return blockedBytes
        }

        // Allowed domain: resolve via configured DoH / DoT / Protected UDP-TCP resolver
        val upstreamResult = upstreamDnsResolver.resolve(query, currentSettings.resolverConfig)
        repository.recordDnsQueryEvent(
            domain = query.questionDomain,
            queryType = query.qTypeName,
            isBlocked = false,
            category = null,
            matchedRule = evaluation.matchedRule,
            sourceList = evaluation.sourceName,
            latencyMs = upstreamResult.latencyMs,
            protocolUsed = upstreamResult.protocolUsed,
            fromCache = upstreamResult.fromCache,
            appPackageName = app?.packageName,
            appName = app?.label
        )
        maybeRefreshNotificationCounter()
        return upstreamResult.responseBytes
    }

    private fun writeToTunSafe(outputStream: FileOutputStream, packetBytes: ByteArray) {
        synchronized(tunWriteLock) {
            runCatching {
                outputStream.write(packetBytes)
                outputStream.flush()
            }
        }
    }

    private fun registerNetworkCallback() {
        val cm = getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager ?: return
        connectivityManager = cm

        val callback = object : ConnectivityManager.NetworkCallback() {
            override fun onAvailable(network: Network) {
                runCatching { setUnderlyingNetworks(arrayOf(network)) }
                val label = detectCurrentNetworkLabel()
                if (vpnInterface != null && !isPaused) {
                    repository.updateVpnStatus(VpnStatus.CONNECTED, networkLabel = label)
                }
            }

            override fun onCapabilitiesChanged(network: Network, networkCapabilities: NetworkCapabilities) {
                val label = detectCurrentNetworkLabel()
                if (vpnInterface != null && !isPaused) {
                    repository.updateVpnStatus(VpnStatus.CONNECTED, networkLabel = label)
                }
            }

            override fun onLost(network: Network) {
                // Stop routing tunnel traffic through a network that is gone; null follows the system default.
                val replacement = cm.activeNetwork?.takeIf { it != network }
                runCatching { setUnderlyingNetworks(replacement?.let { arrayOf(it) }) }
                val label = detectCurrentNetworkLabel()
                if (vpnInterface != null && !isPaused) {
                    repository.updateVpnStatus(VpnStatus.CONNECTED, networkLabel = label)
                }
            }
        }

        networkCallback = callback
        runCatching {
            val req = NetworkRequest.Builder()
                .addCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
                .addCapability(NetworkCapabilities.NET_CAPABILITY_NOT_VPN)
                .build()
            cm.registerNetworkCallback(req, callback)
        }
    }

    private fun detectCurrentNetworkLabel(): String {
        val cm = connectivityManager ?: (getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager)
            ?: return "Active Network"
        val activeNetwork = cm.activeNetwork ?: return "Offline / Switching"
        val caps = cm.getNetworkCapabilities(activeNetwork) ?: return "Active Network"
        return when {
            caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) -> "Wi-Fi"
            caps.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR) -> "Mobile Data"
            caps.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET) -> "Ethernet"
            else -> "Connected"
        }
    }

    private var lastNotificationUpdateMs = 0L

    private fun maybeRefreshNotificationCounter() {
        val now = System.currentTimeMillis()
        if (now - lastNotificationUpdateMs >= 4000L) {
            lastNotificationUpdateMs = now
            updateForegroundNotification()
        }
    }

    private fun startForegroundWithNotification() {
        val notification = buildStatusNotification()
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            startForeground(
                NOTIFICATION_ID,
                notification,
                ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE
            )
        } else {
            startForeground(NOTIFICATION_ID, notification)
        }
    }

    private fun updateForegroundNotification() {
        val nm = getSystemService(Context.NOTIFICATION_SERVICE) as? NotificationManager ?: return
        nm.notify(NOTIFICATION_ID, buildStatusNotification())
    }

    private fun buildStatusNotification(): Notification {
        val state = repository.vpnRuntimeState.value
        val openAppIntent = PendingIntent.getActivity(
            this,
            1,
            Intent(this, MainActivity::class.java),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        val stopIntent = PendingIntent.getService(
            this,
            2,
            Intent(this, AdShieldVpnService::class.java).apply { action = ACTION_STOP_VPN },
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        val togglePauseAction = if (isPaused) {
            val resumePending = PendingIntent.getService(
                this,
                3,
                Intent(this, AdShieldVpnService::class.java).apply { action = ACTION_RESUME_VPN },
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
            )
            NotificationCompat.Action.Builder(0, "Resume", resumePending).build()
        } else {
            val pausePending = PendingIntent.getService(
                this,
                3,
                Intent(this, AdShieldVpnService::class.java).apply { action = ACTION_PAUSE_VPN },
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
            )
            NotificationCompat.Action.Builder(0, "Pause", pausePending).build()
        }

        val title = if (isPaused) {
            "AdShield Pro — Protection Paused"
        } else {
            "AdShield Pro Active (${state.activeMode.title})"
        }

        val content = "Blocked ${state.sessionBlockedQueries} of ${state.sessionTotalQueries} DNS queries • ${state.resolverConfig.protocol.name}"

        return NotificationCompat.Builder(this, NOTIFICATION_CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_shield_logo)
            .setContentTitle(title)
            .setContentText(content)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setPriority(NotificationCompat.PRIORITY_LOW)
            .setCategory(NotificationCompat.CATEGORY_SERVICE)
            .setContentIntent(openAppIntent)
            .addAction(togglePauseAction)
            .addAction(NotificationCompat.Action.Builder(0, "Stop", stopIntent).build())
            .build()
    }

    private fun createNotificationChannel() {
        val nm = getSystemService(Context.NOTIFICATION_SERVICE) as? NotificationManager ?: return
        val channel = NotificationChannel(
            NOTIFICATION_CHANNEL_ID,
            getString(R.string.vpn_notification_channel_name),
            NotificationManager.IMPORTANCE_LOW
        ).apply {
            description = getString(R.string.vpn_notification_channel_desc)
            setShowBadge(false)
        }
        nm.createNotificationChannel(channel)
    }

    override fun onRevoke() {
        // Triggered when the user or another VPN application revokes our VPN permission
        serviceScope.launch {
            preferencesRepository.setVpnShouldRemainActive(false)
        }
        stopVpnTunnel(reason = "VPN permission was revoked or superseded by another VPN app.")
        stopSelf()
        super.onRevoke()
    }

    private fun stopVpnTunnel(reason: String? = null) {
        tunnelJob?.cancel()
        tunnelJob = null
        closeTunInterface()
        repository.updateVpnStatus(VpnStatus.DISCONNECTED, error = reason)
    }

    private fun closeTunInterface() {
        runCatching { vpnInterface?.close() }
        vpnInterface = null
    }

    override fun onDestroy() {
        networkCallback?.let { cb ->
            runCatching { connectivityManager?.unregisterNetworkCallback(cb) }
        }
        upstreamDnsResolver.bindVpnSocketProtectors(null, null)
        stopVpnTunnel()
        serviceScope.cancel()
        super.onDestroy()
    }

    companion object {
        const val ACTION_START_VPN = "com.adshield.pro.action.START_VPN"
        const val ACTION_STOP_VPN = "com.adshield.pro.action.STOP_VPN"
        const val ACTION_PAUSE_VPN = "com.adshield.pro.action.PAUSE_VPN"
        const val ACTION_RESUME_VPN = "com.adshield.pro.action.RESUME_VPN"
        const val ACTION_RELOAD_TUNNEL_CONFIG = "com.adshield.pro.action.RELOAD_TUNNEL_CONFIG"

        private const val NOTIFICATION_CHANNEL_ID = "adshield_vpn_channel"
        private const val NOTIFICATION_ID = 2001

        private const val VPN_MTU = 1500
        private const val MAX_PACKET_SIZE = 32767
        private const val READ_ERROR_BACKOFF_MS = 10L
        private const val MAX_TCP_SESSIONS = 1024

        /**
         * The sequence number our stateless TCP responder uses for SYN-ACK.
         *
         * Every DATA and FIN segment we send must be at ISN+1, because the SYN consumed one
         * sequence number. A single constant here (rather than a literal in three places) is what
         * keeps the handshake and the data segment from drifting apart again.
         */
        private const val TCP_SERVER_ISN = 1000L

        const val VIRTUAL_IPV4_CLIENT = "10.215.173.1"
        const val VIRTUAL_IPV4_DNS = "10.215.173.2"
        const val VIRTUAL_IPV6_CLIENT = "fd00:ad5:1e1d::1"
        const val VIRTUAL_IPV6_DNS = "fd00:ad5:1e1d::2"
    }
}
