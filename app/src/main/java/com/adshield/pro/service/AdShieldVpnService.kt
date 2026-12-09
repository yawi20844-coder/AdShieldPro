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
import android.os.Build
import android.os.ParcelFileDescriptor
import android.os.Process
import android.util.Log
import androidx.core.app.NotificationCompat
import com.adshield.pro.MainActivity
import com.adshield.pro.R
import com.adshield.pro.data.local.preferences.UserPreferencesRepository
import com.adshield.pro.data.repository.AdShieldRepository
import com.adshield.pro.core.dns.ProbeQuery
import com.adshield.pro.core.events.NotificationChannelPlan
import com.adshield.pro.core.dns.QueryBudgetGovernor
import com.adshield.pro.core.dns.QueryDispatcher
import com.adshield.pro.core.dns.InFlightCoalescer
import com.adshield.pro.core.dns.UidAttributionCache
import com.adshield.pro.domain.model.VpnStatus
import com.adshield.pro.engine.dns.DnsPacketCodec
import com.adshield.pro.engine.dns.IpPacketFraming
import com.adshield.pro.engine.dns.TcpDnsConnectionState
import com.adshield.pro.engine.dns.UpstreamDnsResolver
import com.adshield.pro.engine.filter.FilterRuleEngine
import dagger.hilt.android.AndroidEntryPoint
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.channels.ClosedReceiveChannelException
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.selects.onTimeout
import kotlinx.coroutines.selects.select
import kotlinx.coroutines.withContext
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.InterruptedIOException
import java.net.InetAddress
import java.net.InetSocketAddress
import java.security.SecureRandom
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicLong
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

    private val queryDispatcher = QueryDispatcher()
    private val coalescer = InFlightCoalescer()
    // R4-07: per-app DNS budget. Overflow is observed and reported, never silently dropped, so a
    // noisy app cannot look like a DNS outage; the counters feed the diagnostics surface.
    private val dnsBudgetGovernor = QueryBudgetGovernor()

    private val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    @Volatile
    private var vpnInterface: ParcelFileDescriptor? = null
    @Volatile
    private var tunnelJob: Job? = null
    private val tunnelGeneration = AtomicLong(0L)
    private val tunnelStateLock = Any()
    private val vpnStateMutex = Mutex()
    private val tunWriteLock = Any()
    private data class AppAttribution(val packageName: String, val label: String, val uid: Int = -1)
    private val appAttributionByUid = UidAttributionCache(maxEntries = 512)

    private data class TcpFlowKey(
        val sourceAddress: ByteArray,
        val sourcePort: Int,
        val destinationAddress: ByteArray,
        val destinationPort: Int
    ) {
        override fun equals(other: Any?): Boolean {
            if (this === other) return true
            if (other !is TcpFlowKey) return false
            return sourcePort == other.sourcePort && destinationPort == other.destinationPort &&
                sourceAddress.contentEquals(other.sourceAddress) &&
                destinationAddress.contentEquals(other.destinationAddress)
        }

        override fun hashCode(): Int {
            var result = sourcePort
            result = 31 * result + destinationPort
            result = 31 * result + sourceAddress.contentHashCode()
            result = 31 * result + destinationAddress.contentHashCode()
            return result
        }
    }

    private data class TcpFlowState(
        val connection: TcpDnsConnectionState,
        val request: IpPacketFraming.ParsedTransportPacket.TcpPacket,
        val outputStream: FileOutputStream
    )

    private data class UdpWorkItem(
        val packet: IpPacketFraming.ParsedTransportPacket.UdpPacket,
        val outputStream: FileOutputStream
    )

    private data class TcpWorkItem(
        val packet: IpPacketFraming.ParsedTransportPacket.TcpPacket,
        val outputStream: FileOutputStream
    )

    // Each tunnel generation owns its flows. A replaced tunnel can then finish draining without
    // deleting or writing packets into a newer tunnel that happens to reuse the same 4-tuple.
    private class PacketLoopState {
        val tcpFlows = ConcurrentHashMap<TcpFlowKey, TcpFlowState>()
    }
    private val tcpServerIsnRandom = SecureRandom()

    @Volatile
    private var isPaused: Boolean = false
    private var shouldRunVpn: Boolean = false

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
        if (intent?.action != ACTION_STOP_VPN) startForegroundWithNotification()
        when (intent?.action) {
            ACTION_STOP_VPN -> {
                val stoppedGeneration = stopVpnTunnel()
                serviceScope.launch {
                    vpnStateMutex.withLock {
                        val shouldClear = synchronized(tunnelStateLock) {
                            tunnelGeneration.get() == stoppedGeneration
                        }
                        if (shouldClear) preferencesRepository.setVpnShouldRemainActive(false)
                    }
                    // A rapid Stop -> Start sequence must not let the delayed preference
                    // write tear down the replacement tunnel.
                    synchronized(tunnelStateLock) {
                        if (tunnelGeneration.get() == stoppedGeneration) stopSelf()
                    }
                }
                return START_NOT_STICKY
            }
            ACTION_PAUSE_VPN -> {
                synchronized(tunnelStateLock) {
                    isPaused = true
                    if (vpnInterface != null && tunnelJob?.isActive == true) {
                        repository.updateVpnStatus(VpnStatus.PAUSED)
                    }
                }
                updateForegroundNotification()
                return START_STICKY
            }
            ACTION_RESUME_VPN -> {
                val shouldStart = synchronized(tunnelStateLock) {
                    isPaused = false
                    shouldRunVpn = true
                    if (vpnInterface != null && tunnelJob?.isActive == true) {
                        repository.updateVpnStatus(
                            VpnStatus.CONNECTED,
                            networkLabel = detectCurrentNetworkLabel()
                        )
                        false
                    } else {
                        true
                    }
                }
                if (shouldStart) startVpnTunnel()
                updateForegroundNotification()
                return START_STICKY
            }
            ACTION_RELOAD_TUNNEL_CONFIG -> {
                // Reload even while STARTING so a settings change cannot leave a newly
                // established tunnel using the previous snapshot. Ignore stale reloads after Stop.
                val shouldReload = synchronized(tunnelStateLock) { shouldRunVpn }
                if (shouldReload) startVpnTunnel()
                return START_STICKY
            }
            else -> {
                synchronized(tunnelStateLock) { isPaused = false }
                startVpnTunnel()
                return START_STICKY
            }
        }
    }

    private fun startVpnTunnel() {
        val generation: Long
        val previousInterface: ParcelFileDescriptor?
        synchronized(tunnelStateLock) {
            generation = tunnelGeneration.incrementAndGet()
            shouldRunVpn = true
            tunnelJob?.cancel()
            tunnelJob = null
            previousInterface = vpnInterface
            vpnInterface = null
            // Reloading DNS/exclusions must not briefly advertise protection as active while the
            // user deliberately paused filtering. The new tunnel retains the paused state below.
            repository.updateVpnStatus(if (isPaused) VpnStatus.PAUSED else VpnStatus.STARTING)
        }
        runCatching { previousInterface?.close() }

        val newJob = serviceScope.launch {
            try {
                val settings = preferencesRepository.getSettingsSnapshot()
                if (generation != tunnelGeneration.get()) return@launch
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

                // Always exclude AdShield Pro itself so upstream requests never loop. If this
                // fails, abort tunnel creation instead of risking a recursive DNS routing loop.
                builder.addDisallowedApplication(packageName)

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
                if (generation != tunnelGeneration.get()) {
                    runCatching { establishedPfd?.close() }
                    return@launch
                }
                if (establishedPfd == null) {
                    synchronized(tunnelStateLock) {
                        if (generation == tunnelGeneration.get()) {
                            shouldRunVpn = false
                            repository.updateVpnStatus(
                                status = VpnStatus.ERROR,
                                error = "VPN permission not granted or another Always-On VPN is blocking tunnel creation."
                            )
                            stopSelf()
                        }
                    }
                    return@launch
                }

                vpnStateMutex.withLock {
                    if (generation != tunnelGeneration.get()) {
                        runCatching { establishedPfd.close() }
                        return@launch
                    }
                    preferencesRepository.setVpnShouldRemainActive(true)
                }
                val published = synchronized(tunnelStateLock) {
                    if (generation != tunnelGeneration.get()) {
                        false
                    } else {
                        vpnInterface = establishedPfd
                        repository.updateVpnStatus(
                            status = if (isPaused) VpnStatus.PAUSED else VpnStatus.CONNECTED,
                            networkLabel = detectCurrentNetworkLabel()
                        )
                        true
                    }
                }
                if (!published) {
                    runCatching { establishedPfd.close() }
                    return@launch
                }
                updateForegroundNotification()

                // R5-02: do not claim protection until the configured resolver has answered one
                // real question. The probe asks for the resolver's own host, so it discloses
                // nothing about what the user browses.
                if (!isPaused) {
                    runColdStartProbe(settings.resolverConfig, generation)
                }

                runPacketLoop(establishedPfd, generation)
                synchronized(tunnelStateLock) {
                    if (generation == tunnelGeneration.get()) {
                        shouldRunVpn = false
                        if (vpnInterface === establishedPfd) vpnInterface = null
                        repository.updateVpnStatus(
                            status = VpnStatus.ERROR,
                            error = "VPN tunnel stopped unexpectedly."
                        )
                        stopSelf()
                    }
                }
            } catch (e: CancellationException) {
                // A reload/stop cancels the previous generation. It must not overwrite the
                // replacement tunnel's status or stop the service from its stale catch block.
                throw e
            } catch (t: Throwable) {
                synchronized(tunnelStateLock) {
                    if (generation == tunnelGeneration.get()) {
                        shouldRunVpn = false
                        repository.updateVpnStatus(
                            status = VpnStatus.ERROR,
                            error = "VPN Engine Error: ${t.message ?: t.javaClass.simpleName}"
                        )
                        stopSelf()
                    }
                }
            }
        }
        synchronized(tunnelStateLock) {
            if (generation == tunnelGeneration.get()) tunnelJob = newJob else newJob.cancel()
        }
    }

    private suspend fun runPacketLoop(pfd: ParcelFileDescriptor, generation: Long) {
        val loopState = PacketLoopState()
        val inputStream = FileInputStream(pfd.fileDescriptor)
        val outputStream = FileOutputStream(pfd.fileDescriptor)
        try {
            coroutineScope {
                val packetBuffer = ByteArray(MAX_PACKET_SIZE)
                val udpWorkChannel = Channel<UdpWorkItem>(UDP_QUEUE_CAPACITY)
                val tcpWorkChannel = Channel<TcpWorkItem>(TCP_QUEUE_CAPACITY)
                val workers = ArrayList<Job>(UDP_DNS_WORKERS + 1)

                repeat(UDP_DNS_WORKERS) {
                    workers += launch(Dispatchers.IO) {
                        for (item in udpWorkChannel) {
                            try {
                                handleUdpDnsPacket(item.packet, item.outputStream)
                            } catch (e: Exception) {
                                if (e is kotlinx.coroutines.CancellationException) throw e
                                // A single malformed query or database failure must not kill a worker.
                            }
                        }
                    }
                }
                workers += launch(Dispatchers.IO) {
                    runTcpDnsWorker(tcpWorkChannel, loopState)
                }

                try {
                    while (currentCoroutineContext().isActive &&
                        generation == tunnelGeneration.get() && vpnInterface === pfd
                    ) {
                        val length = try {
                            inputStream.read(packetBuffer)
                        } catch (_: InterruptedIOException) {
                            break
                        } catch (_: Exception) {
                            break
                        }
                        if (length < 0) break
                        if (length == 0) continue

                        val parsedPacket = IpPacketFraming.parseIpPacket(packetBuffer, length) ?: continue
                        when (parsedPacket) {
                            is IpPacketFraming.ParsedTransportPacket.UdpPacket -> {
                                if (parsedPacket.destinationPort == 53) {
                                    // Drop on saturation instead of growing an unbounded queue.
                                    udpWorkChannel.trySend(UdpWorkItem(parsedPacket, outputStream))
                                }
                            }
                            is IpPacketFraming.ParsedTransportPacket.TcpPacket -> {
                                if (parsedPacket.destinationPort == 53) {
                                    // One ordered worker preserves packet order. TCP retransmission
                                    // recovers a segment dropped because the bounded queue is full.
                                    tcpWorkChannel.trySend(TcpWorkItem(parsedPacket, outputStream))
                                }
                            }
                        }
                    }
                } finally {
                    udpWorkChannel.close()
                    tcpWorkChannel.close()
                    workers.forEach { it.cancel() }
                }
            }
        } finally {
            loopState.tcpFlows.clear()
            runCatching { inputStream.close() }
            runCatching { outputStream.close() }
            runCatching { pfd.close() }
        }
    }

    /**
     * Proves the resolver answers before the app says "protected" (R5-02).
     *
     * A failure does not tear the tunnel down - the DNS path stays up and may recover - but it does
     * stop the app from claiming protection it does not have, and the reason reaches the Home
     * banner through [VpnRuntimeState.lastError].
     */
    private suspend fun runColdStartProbe(
        config: com.adshield.pro.domain.model.DnsResolverConfig,
        generation: Long
    ) {
        val probeName = ProbeQuery.probeNameFor(config.activeDotHost, ProbeQuery.hostOf(config.activeDohUrl))
        val packet = ProbeQuery.build(probeName, SecureRandom().nextInt(65_536)) ?: return
        val query = DnsPacketCodec.parseQuery(packet) ?: return

        val started = System.currentTimeMillis()
        val result = runCatching { upstreamDnsResolver.resolve(query, config) }
        val latency = (System.currentTimeMillis() - started).toInt().coerceAtLeast(1)
        val answer = result.getOrNull()
        val answered = result.isSuccess && answer != null && !answer.protocolUsed.startsWith("SERVFAIL")

        val verdict = com.adshield.pro.core.dns.ResolverProbePolicy.evaluate(
            listOf(
                com.adshield.pro.core.dns.ResolverProbePolicy.Attempt(
                    protocol = config.protocol.name,
                    success = answered,
                    latencyMs = latency,
                    failureDetail = result.exceptionOrNull()?.javaClass?.simpleName ?: ""
                )
            )
        )
        if (verdict.claimedProtected) {
            Log.i("AdShieldVpn", "Cold-start probe: ${verdict.headline}")
            return
        }
        Log.w("AdShieldVpn", "Cold-start probe failed: ${verdict.detail}")
        synchronized(tunnelStateLock) {
            if (generation == tunnelGeneration.get() && !isPaused) {
                repository.updateVpnStatus(
                    status = VpnStatus.ERROR,
                    networkLabel = detectCurrentNetworkLabel(),
                    error = verdict.detail
                )
            }
        }
    }

    /** Bounded admission, duplicate coalescing and fail-closed error answering for both transports. */
    private suspend fun resolveDnsWithAdmission(
        query: DnsPacketCodec.ParsedDnsQuery,
        app: AppAttribution?
    ): ByteArray {
        val effectiveUid = app?.uid?.takeIf { it >= 0 } ?: QueryBudgetGovernor.UNATTRIBUTED_UID
        val budget = dnsBudgetGovernor.admit(effectiveUid, query.questionDomain, System.currentTimeMillis())
        if (budget.verdict != QueryBudgetGovernor.Verdict.ALLOW) {
            // Observation, not enforcement: a hard deny here would be indistinguishable from a
            // resolver outage. The dispatcher/coalescer already bounds concurrency; this records
            // which app is generating the pressure.
            upstreamDnsResolver.recordBudgetPressure()
        }
        val key = query.cacheKey
        val admission = queryDispatcher.admit(key, System.currentTimeMillis())
        if (admission.admission == QueryDispatcher.Admission.REJECTED) {
            return DnsPacketCodec.buildServFailResponse(query)
        }
        return try {
            when (val role = coalescer.begin(key, admission.token)) {
                is InFlightCoalescer.Role.Leader -> {
                    try {
                        val answer = processDnsQuery(query, app)
                        coalescer.finish(role.key, role.token, answer)
                        answer
                    } catch (t: Throwable) {
                        coalescer.finish(role.key, role.token, null)
                        throw t
                    }
                }
                is InFlightCoalescer.Role.Follower -> {
                    val shared = withContext(Dispatchers.IO) {
                        coalescer.await(role.key, role.token, InFlightCoalescer.DEFAULT_AWAIT_TIMEOUT_MS)
                    }
                    if (shared != null) {
                        val rewritten = DnsPacketCodec.rewriteTransactionId(shared, query.transactionId)
                        DnsPacketCodec.restoreQuestionCase(rewritten, query.rawPayload)
                    } else {
                        processDnsQuery(query, app)
                    }
                }
            }
        } catch (e: CancellationException) {
            throw e
        } catch (t: Throwable) {
            logDnsPathError(query, t)
            DnsPacketCodec.buildServFailResponse(query)
        } finally {
            // Only START owns a dispatcher slot. JOIN_EXISTING followers must never release the
            // leader's admission; token checking also protects a replacement for an aged-out key.
            if (admission.admission == QueryDispatcher.Admission.START) {
                queryDispatcher.release(key, admission.token)
            }
        }
    }

    private suspend fun logDnsPathError(query: DnsPacketCodec.ParsedDnsQuery, t: Throwable) {
        Log.w("AdShieldVpn", "DNS path error for ${query.questionDomain}; answering SERVFAIL: $t")
        runCatching {
            repository.recordDnsQueryEvent(
                domain = query.questionDomain,
                queryType = query.qTypeName,
                isBlocked = false,
                category = null,
                matchedRule = null,
                sourceList = "Resolver Error",
                latencyMs = 0,
                protocolUsed = "SERVFAIL (${t.javaClass.simpleName})",
                fromCache = false,
                appPackageName = null,
                appName = null
            )
        }
    }

    private suspend fun handleUdpDnsPacket(
        udpPacket: IpPacketFraming.ParsedTransportPacket.UdpPacket,
        outputStream: FileOutputStream
    ) {
        val dnsQuery = DnsPacketCodec.parseQuery(udpPacket.payload) ?: return
        val app = resolveDnsOwner(IpPacketFraming.PROTOCOL_UDP, udpPacket)
        val dnsResponseBytes = resolveDnsWithAdmission(dnsQuery, app)
        // The TUN MTU is 1500 bytes and this layer does not emit IP fragments. Large valid
        // answers (especially from DoH) must trigger the standard DNS TCP-retry path instead.
        val boundedResponse = if (dnsResponseBytes.size > MAX_UDP_DNS_PAYLOAD_BYTES) {
            DnsPacketCodec.buildTruncatedResponse(dnsQuery)
        } else {
            dnsResponseBytes
        }
        val responseIpPacket = IpPacketFraming.buildUdpResponsePacket(udpPacket, boundedResponse)
        writeToTunSafe(outputStream, responseIpPacket)
    }

    /**
     * A bounded, ordered TCP DNS flow worker. The virtual side only uses client-to-server
     * payload; upstream resolution uses separate protected sockets. TCP ACK/window progression,
     * retransmission, FIN/RST and expiry are owned by [TcpDnsConnectionState].
     */
    private suspend fun runTcpDnsWorker(channel: Channel<TcpWorkItem>, loopState: PacketLoopState) {
        var lastMaintenanceMs = 0L
        while (currentCoroutineContext().isActive) {
            val item = try {
                select<TcpWorkItem?> {
                    channel.onReceive { it }
                    onTimeout(1000L) { null }
                }
            } catch (_: ClosedReceiveChannelException) {
                null
            }

            if (item != null) {
                try {
                    handleTcpDnsPacket(item.packet, item.outputStream, loopState)
                } catch (e: Exception) {
                    if (e is kotlinx.coroutines.CancellationException) throw e
                    // Fail only this flow; the ordered worker must remain alive.
                    val key = tcpFlowKey(item.packet)
                    loopState.tcpFlows.remove(key)?.let { state ->
                        writeTcpSegments(item.outputStream, item.packet, listOf(state.connection.reset()))
                    }
                }
            } else if (channel.isClosedForReceive) {
                break
            }

            val now = System.currentTimeMillis()
            if (now - lastMaintenanceMs >= TCP_MAINTENANCE_INTERVAL_MS) {
                lastMaintenanceMs = now
                maintainTcpFlows(now, loopState)
            }
        }
    }

    private fun maintainTcpFlows(nowMs: Long, loopState: PacketLoopState) {
        for (entry in loopState.tcpFlows.entries) {
            val state = entry.value
            // Never silently drop an idle connection: send FIN and keep its FIN/ACK state until
            // the peer acknowledges it or retransmission exhausts and the state machine resets it.
            val expired = state.connection.expireIdle(nowMs, TCP_FLOW_IDLE_TIMEOUT_MS)
            writeTcpSegments(state.outputStream, state.request, expired.outbound)
            if (expired.reset || expired.closed) {
                loopState.tcpFlows.remove(entry.key, state)
                continue
            }
            val maintenance = state.connection.maintain(nowMs)
            writeTcpSegments(state.outputStream, state.request, maintenance.outbound)
            if (maintenance.reset || maintenance.closed) loopState.tcpFlows.remove(entry.key, state)
        }
    }

    private fun tcpFlowKey(packet: IpPacketFraming.ParsedTransportPacket.TcpPacket): TcpFlowKey =
        TcpFlowKey(
            sourceAddress = packet.sourceAddress,
            sourcePort = packet.sourcePort,
            destinationAddress = packet.destinationAddress,
            destinationPort = packet.destinationPort
        )

    private suspend fun handleTcpDnsPacket(
        tcpPacket: IpPacketFraming.ParsedTransportPacket.TcpPacket,
        outputStream: FileOutputStream,
        loopState: PacketLoopState
    ) {
        val flows = loopState.tcpFlows
        val flags = tcpPacket.flags
        val key = tcpFlowKey(tcpPacket)
        val now = System.currentTimeMillis()

        if (flags and IpPacketFraming.TCP_FLAG_RST != 0) {
            flows.remove(key)
            return
        }

        var state = flows[key]
        if (state == null) {
            if (flags and IpPacketFraming.TCP_FLAG_SYN == 0 ||
                flags and IpPacketFraming.TCP_FLAG_ACK != 0
            ) {
                sendTcpReset(outputStream, tcpPacket)
                return
            }
            if (flows.size >= MAX_TCP_FLOWS) {
                sendTcpReset(outputStream, tcpPacket)
                return
            }
            val connection = TcpDnsConnectionState(
                syn = tcpPacket,
                serverInitialSequence = tcpServerIsnRandom.nextLong() and 0xFFFFFFFFL,
                nowMs = now,
                maxSegmentPayload = TCP_MAX_SEGMENT_PAYLOAD
            )
            state = TcpFlowState(connection, tcpPacket, outputStream)
            flows[key] = state
        }

        val result = state.connection.onPacket(tcpPacket, now)
        writeTcpSegments(outputStream, tcpPacket, result.outbound)
        if (result.reset || result.closed) {
            flows.remove(key)
            return
        }

        val app = if (result.queries.isEmpty()) null else resolveDnsOwner(IpPacketFraming.PROTOCOL_TCP, tcpPacket)
        var queryCount = result.queries.size
        if (queryCount > MAX_TCP_QUERIES_PER_PACKET) {
            resetTcpFlow(key, state, flows, outputStream, tcpPacket)
            return
        }
        for (query in result.queries) {
            val response = resolveDnsWithAdmission(query, app)
            if (!state.connection.enqueueResponse(response)) {
                resetTcpFlow(key, state, flows, outputStream, tcpPacket)
                return
            }
        }

        var drained = state.connection.drainQueries()
        while (!drained.failed && drained.queries.isNotEmpty()) {
            if (queryCount + drained.queries.size > MAX_TCP_QUERIES_PER_PACKET) {
                resetTcpFlow(key, state, flows, outputStream, tcpPacket)
                return
            }
            for (query in drained.queries) {
                val response = resolveDnsWithAdmission(query, app)
                if (!state.connection.enqueueResponse(response)) {
                    resetTcpFlow(key, state, flows, outputStream, tcpPacket)
                    return
                }
                queryCount++
            }
            drained = state.connection.drainQueries()
        }
        if (drained.failed) {
            resetTcpFlow(key, state, flows, outputStream, tcpPacket)
            return
        }

        writeTcpSegments(outputStream, tcpPacket, state.connection.flush(now))
        if (state.connection.closed) flows.remove(key)
    }

    private fun resetTcpFlow(
        key: TcpFlowKey,
        state: TcpFlowState,
        flows: ConcurrentHashMap<TcpFlowKey, TcpFlowState>,
        outputStream: FileOutputStream,
        request: IpPacketFraming.ParsedTransportPacket.TcpPacket
    ) {
        writeTcpSegments(outputStream, request, listOf(state.connection.reset()))
        flows.remove(key)
    }

    private fun sendTcpReset(
        outputStream: FileOutputStream,
        request: IpPacketFraming.ParsedTransportPacket.TcpPacket
    ) {
        val ack = (request.sequenceNumber + request.payload.size +
            if (request.flags and IpPacketFraming.TCP_FLAG_FIN != 0) 1L else 0L) and 0xFFFFFFFFL
        writeToTunSafe(
            outputStream,
            IpPacketFraming.buildTcpResponsePacket(
                request = request,
                seqNum = 0L,
                ackNum = ack,
                flags = IpPacketFraming.TCP_FLAG_RST or IpPacketFraming.TCP_FLAG_ACK
            )
        )
    }

    private fun writeTcpSegments(
        outputStream: FileOutputStream,
        request: IpPacketFraming.ParsedTransportPacket.TcpPacket,
        segments: List<TcpDnsConnectionState.OutboundSegment>
    ) {
        for (segment in segments) {
            writeToTunSafe(
                outputStream,
                IpPacketFraming.buildTcpResponsePacket(
                    request = request,
                    seqNum = segment.sequence,
                    ackNum = segment.acknowledgment,
                    flags = segment.flags,
                    tcpPayload = segment.payload
                )
            )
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
        appAttributionByUid.get(uid, now)?.let { (pkg, label) -> return AppAttribution(pkg, label, uid) }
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

        // Learned rules run only after curated rules and never override an explicit allow.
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
            appName = app?.label,
            detailedLoggingEnabled = currentSettings.detailedDnsLoggingEnabled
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
                updateConnectedStatusIfActive()
            }

            override fun onCapabilitiesChanged(network: Network, networkCapabilities: NetworkCapabilities) {
                updateConnectedStatusIfActive()
            }

            override fun onLost(network: Network) {
                val replacement = cm.activeNetwork?.takeIf { it != network }
                runCatching { setUnderlyingNetworks(replacement?.let { arrayOf(it) }) }
                updateConnectedStatusIfActive()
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

    private fun updateConnectedStatusIfActive() {
        synchronized(tunnelStateLock) {
            if (vpnInterface != null && tunnelJob?.isActive == true) {
                repository.updateVpnStatus(
                    if (isPaused) VpnStatus.PAUSED else VpnStatus.CONNECTED,
                    networkLabel = detectCurrentNetworkLabel()
                )
            }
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
        // R9-08: the channel definition lives in one place, so importance cannot drift.
        val planned = NotificationChannelPlan.channel(NotificationChannelPlan.VPN_STATUS)
        val channel = NotificationChannel(
            NOTIFICATION_CHANNEL_ID,
            getString(R.string.vpn_notification_channel_name),
            planned?.importance ?: NotificationManager.IMPORTANCE_LOW
        ).apply {
            description = getString(R.string.vpn_notification_channel_desc)
            setShowBadge(planned?.showsBadge ?: false)
        }
        nm.createNotificationChannel(channel)
    }

    override fun onRevoke() {
        // Triggered when the user or another VPN application revokes our VPN permission
        val stoppedGeneration = stopVpnTunnel(
            reason = "VPN permission was revoked or superseded by another VPN app."
        )
        serviceScope.launch {
            vpnStateMutex.withLock {
                val shouldClear = synchronized(tunnelStateLock) {
                    tunnelGeneration.get() == stoppedGeneration
                }
                if (shouldClear) preferencesRepository.setVpnShouldRemainActive(false)
            }
            synchronized(tunnelStateLock) {
                if (tunnelGeneration.get() == stoppedGeneration) stopSelf()
            }
        }
        super.onRevoke()
    }

    private fun stopVpnTunnel(reason: String? = null): Long {
        val stoppedGeneration: Long
        val oldInterface: ParcelFileDescriptor?
        synchronized(tunnelStateLock) {
            stoppedGeneration = tunnelGeneration.incrementAndGet()
            shouldRunVpn = false
            tunnelJob?.cancel()
            tunnelJob = null
            oldInterface = vpnInterface
            vpnInterface = null
            repository.updateVpnStatus(VpnStatus.DISCONNECTED, error = reason)
        }
        runCatching { oldInterface?.close() }
        queryDispatcher.clear()
        coalescer.clear()
        return stoppedGeneration
    }

    override fun onDestroy() {
        networkCallback?.let { cb ->
            runCatching { connectivityManager?.unregisterNetworkCallback(cb) }
        }
        stopVpnTunnel()
        dnsBudgetGovernor.reset()
        upstreamDnsResolver.release()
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
        private const val UDP_QUEUE_CAPACITY = 64
        private const val TCP_QUEUE_CAPACITY = 64
        private const val UDP_DNS_WORKERS = 4
        private const val MAX_TCP_FLOWS = 128
        private const val MAX_TCP_QUERIES_PER_PACKET = 64
        private const val TCP_FLOW_IDLE_TIMEOUT_MS = 60_000L
        private const val TCP_MAINTENANCE_INTERVAL_MS = 1_000L
        private const val TCP_MAX_SEGMENT_PAYLOAD = 1200
        private const val MAX_UDP_DNS_PAYLOAD_BYTES = 1200

        const val VIRTUAL_IPV4_CLIENT = "10.215.173.1"
        const val VIRTUAL_IPV4_DNS = "10.215.173.2"
        const val VIRTUAL_IPV6_CLIENT = "fd00:ad5:1e1d::1"
        const val VIRTUAL_IPV6_DNS = "fd00:ad5:1e1d::2"
    }
}
