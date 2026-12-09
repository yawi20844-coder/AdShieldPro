package com.adshield.pro.engine.dns

import android.util.LruCache
import com.adshield.pro.core.dns.DnsResponseValidator
import com.adshield.pro.core.dns.DnsFailureDiagnostics
import com.adshield.pro.core.dns.ProviderHealth
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import com.adshield.pro.core.intel.DomainUtils
import com.adshield.pro.domain.model.DnsProtocol
import com.adshield.pro.domain.model.DnsProviderPreset
import com.adshield.pro.domain.model.DnsResolverConfig
import dagger.hilt.android.qualifiers.ApplicationContext
import android.content.Context
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import okhttp3.Dns
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import java.io.ByteArrayOutputStream
import java.io.DataInputStream
import java.io.IOException
import java.io.DataOutputStream
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.Socket
import java.net.SocketTimeoutException
import java.net.UnknownHostException
import java.util.concurrent.CancellationException
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import javax.inject.Inject
import javax.inject.Singleton
import javax.net.SocketFactory
import javax.net.ssl.HttpsURLConnection
import javax.net.ssl.SSLSocket
import javax.net.ssl.SSLSocketFactory

/**
 * Multi-protocol Upstream DNS Client supporting:
 * - DNS-over-HTTPS (RFC 8484 wireformat)
 * - DNS-over-TLS (RFC 7858 port 853 with TLS hostname verification)
 * - Protected UDP & TCP Port 53 with automatic TCP fallback on truncation (TC=1)
 * - Thread-safe TTL-aware LRU DNS cache
 */
@Singleton
class UpstreamDnsResolver @Inject constructor(
    @ApplicationContext private val appContext: Context
) {

    private val cronetDoh: CronetDohClient by lazy { CronetDohClient(appContext) }

    private val _lastDnsDiagnostic = MutableStateFlow<String?>(null)
    /** Most recent query outcome, safe to display in DNS settings; contains no raw error messages. */
    val lastDnsDiagnostic: StateFlow<String?> = _lastDnsDiagnostic.asStateFlow()

    /**
     * EV-002 provider health observer.
     *
     * Purely informational: it is written next to the diagnostic update and never read by the
     * resolution path. It cannot reorder, disable, or switch a provider — the user's configured
     * protocol and failover chain are exactly what they were before this feature existed.
     */
    val providerHealth = ProviderHealth.Tracker()

    data class UpstreamResult(
        val responseBytes: ByteArray,
        val protocolUsed: String,
        val fromCache: Boolean,
        val latencyMs: Int,
        /**
         * Outcome of answer validation. [ANSWER_VALIDATION_UNAVAILABLE] is what every caller sees
         * when validation is disabled, so a disabled feature is never reported as "validated".
         */
        val validation: AnswerValidation = AnswerValidation.ANSWER_VALIDATION_UNAVAILABLE,
        val validationDetail: String = ""
    )

    /**
     * Upstream answer validation state. These are deliberately distinct: "we did not check" must
     * never be presented as "we checked and it was fine".
     */
    enum class AnswerValidation(val label: String) {
        ACCEPTED("Answer accepted after validation"),
        ACCEPTED_TRUNCATED("Truncated answer accepted for TCP retry"),
        REJECTED("Answer rejected - SERVFAIL returned"),
        ANSWER_VALIDATION_UNAVAILABLE("Validation disabled or not applicable")
    }

    /**
     * Whether hostile-answer validation is armed. Defaults to true: rejecting a forged answer is
     * strictly safer than accepting it, and every rejection is still answered with SERVFAIL rather
     * than a silent timeout.
     */
    @Volatile
    var validateUpstreamAnswers: Boolean = true

    /**
     * Whether upstream queries get a case-randomised QNAME (RFC draft "0x20"). On by default:
     * it is the only spoofing resistance that does not depend on encryption being intact.
     */
    @Volatile
    var useQnameCaseRandomisation: Boolean = true

    /** Seeded per process; java.util.Random is thread-safe and cheap enough for per-query use. */
    private val rng = java.util.Random()

    /**
     * Whether queries advertise EDNS0 (a 1232-byte payload and the DNSSEC OK bit).
     *
     * On by default. A resolver that answers NOTIMP is detected and the query is retried plain, so
     * enabling this can never make a domain un-resolvable - only faster and more informative.
     */
    @Volatile
    var useEdns0: Boolean = true

    /** True once an upstream has answered NOTIMP to an OPT-bearing query. Diagnostics only. */
    @Volatile
    var lastUpstreamRejectedEdns: Boolean = false
        private set

    /** Answers that actually carried DNSSEC records (observation, NOT validation). */
    private val dnssecBearingAnswers = java.util.concurrent.atomic.AtomicLong(0)
    fun dnssecBearingAnswerCount(): Long = dnssecBearingAnswers.get()

    /** Most recent cloaking observation, or null. Read by the intelligence layer; never blocks DNS. */
    @Volatile
    var lastCloakingObservation: com.adshield.pro.core.intel.CnameAnalyzer.ChainObservation? = null
        private set

    /** How many answers carried a CNAME that left the queried name's own site. */
    private val cloakingObservations = java.util.concurrent.atomic.AtomicLong(0)
    fun cloakingObservationCount(): Long = cloakingObservations.get()

    /** Counters exposed for diagnostics/UI. Not persisted here; the caller owns history. */
    private val rejectedAnswers = java.util.concurrent.atomic.AtomicLong(0)
    private val acceptedAnswers = java.util.concurrent.atomic.AtomicLong(0)
    fun rejectedAnswerCount(): Long = rejectedAnswers.get()
    fun acceptedAnswerCount(): Long = acceptedAnswers.get()

    private data class CachedDnsEntry(
        val wireResponse: ByteArray,
        val expiresAtEpochMs: Long,
        val protocolOrigin: String
    )

    private val dnsCache = object : LruCache<String, CachedDnsEntry>(1024) {}

    // Keep one hardened DoH client per endpoint identity, but bound the number retained so a
    // rotating custom endpoint list cannot grow memory without limit.
    private val dohClients = object : LinkedHashMap<String, OkHttpClient>(16, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, OkHttpClient>?): Boolean =
            size > 8
    }

    @Volatile
    private var currentProtector: ((Socket) -> Boolean)? = null

    @Volatile
    private var currentDatagramProtector: ((DatagramSocket) -> Boolean)? = null

    fun bindVpnSocketProtectors(
        protectTcp: ((Socket) -> Boolean)?,
        protectUdp: ((DatagramSocket) -> Boolean)?
    ) {
        currentProtector = protectTcp
        currentDatagramProtector = protectUdp
    }

    /** Releases network resources owned by this singleton when the VPN service is destroyed. */
    fun release() {
        synchronized(dohClients) {
            for (client in dohClients.values) {
                client.dispatcher.executorService.shutdown()
                client.connectionPool.evictAll()
            }
            dohClients.clear()
        }
        synchronized(dnsCache) { dnsCache.evictAll() }
    }

    fun clearCache() {
        synchronized(dnsCache) {
            dnsCache.evictAll()
        }
        _lastDnsDiagnostic.value = null
    }

    fun getCacheSize(): Int {
        synchronized(dnsCache) {
            return dnsCache.size()
        }
    }

    fun trimExpiredAndExcessCache(targetSize: Int = 128): Int {
        synchronized(dnsCache) {
            val before = dnsCache.size()
            val now = System.currentTimeMillis()
            val snapshot = dnsCache.snapshot()
            for ((key, entry) in snapshot) {
                if (now >= entry.expiresAtEpochMs) {
                    dnsCache.remove(key)
                }
            }
            dnsCache.trimToSize(targetSize.coerceAtLeast(0))
            return (before - dnsCache.size()).coerceAtLeast(0)
        }
    }

    private fun protectTcpSocket(socket: Socket) {
        val protector = currentProtector
            ?: throw IOException("VPN TCP socket protector is not bound")
        if (!protector(socket)) throw IOException("VPN socket protection failed")
    }

    private fun protectDatagramSocket(socket: DatagramSocket) {
        val protector = currentDatagramProtector
            ?: throw IOException("VPN datagram socket protector is not bound")
        if (!protector(socket)) throw IOException("VPN datagram socket protection failed")
    }

    private fun requireEndpointConfig(config: DnsResolverConfig) {
        val hasValidEndpoint = when (config.protocol) {
            DnsProtocol.DOH, DnsProtocol.DOH3 -> com.adshield.pro.core.dns.DohEndpoint.isValidUrl(config.activeDohUrl) &&
                (config.preset != DnsProviderPreset.CUSTOM ||
                    com.adshield.pro.core.dns.DohEndpoint.hostIsIpLiteral(config.activeDohUrl) ||
                    parseIpv4Literal(config.activePrimaryIpv4) != null)
            DnsProtocol.DOT -> DomainUtils.isValidHostname(config.activeDotHost) &&
                parseIpv4Literal(config.activePrimaryIpv4) != null &&
                config.preset.dotPort in 1..65535 &&
                (config.activeSecondaryIpv4.isBlank() || parseIpv4Literal(config.activeSecondaryIpv4) != null)
            DnsProtocol.UDP_TCP -> parseIpv4Literal(config.activePrimaryIpv4) != null &&
                (config.activeSecondaryIpv4.isBlank() || parseIpv4Literal(config.activeSecondaryIpv4) != null)
        }
        if (!hasValidEndpoint) throw IOException("Incomplete DNS resolver configuration")
    }

    private val protectedSocketFactory = object : SocketFactory() {
        private val delegate = getDefault()

        override fun createSocket(): Socket = protect(delegate.createSocket())
        override fun createSocket(host: String?, port: Int): Socket =
            protect(delegate.createSocket()).also { it.connect(InetSocketAddress(host, port)) }
        override fun createSocket(host: String?, port: Int, localHost: InetAddress?, localPort: Int): Socket =
            protect(delegate.createSocket()).also {
                it.bind(InetSocketAddress(localHost, localPort))
                it.connect(InetSocketAddress(host, port))
            }
        override fun createSocket(host: InetAddress?, port: Int): Socket =
            protect(delegate.createSocket()).also { it.connect(InetSocketAddress(host, port)) }
        override fun createSocket(address: InetAddress?, port: Int, localAddress: InetAddress?, localPort: Int): Socket =
            protect(delegate.createSocket()).also {
                it.bind(InetSocketAddress(localAddress, localPort))
                it.connect(InetSocketAddress(address, port))
            }

        private fun protect(socket: Socket): Socket {
            protectTcpSocket(socket)
            return socket
        }
    }

    /**
     * Bootstrap DNS resolver for DoH endpoints so OkHttp never triggers a recursive DNS lookup
     * through the VPN tunnel when resolving well-known DoH hostnames.
     */
    private fun bootstrapDns(config: DnsResolverConfig): Dns = object : Dns {
        override fun lookup(hostname: String): List<InetAddress> {
            val lower = hostname.trim().trimEnd('.').lowercase()
            val presetIps = when (lower) {
                "cloudflare-dns.com", "one.one.one.one" -> listOf("1.1.1.1", "1.0.0.1")
                "dns.quad9.net" -> listOf("9.9.9.9", "149.112.112.112")
                "unfiltered.adguard-dns.com", "dns.adguard-dns.com" -> listOf("94.140.14.140", "94.140.14.141")
                "dns.google" -> listOf("8.8.8.8", "8.8.4.4")
                "freedns.controld.com" -> listOf("76.76.2.11", "76.76.10.11")
                else -> emptyList()
            }
            if (presetIps.isNotEmpty()) {
                return presetIps.mapNotNull { ip -> runCatching { InetAddress.getByName(ip) }.getOrNull() }
            }
            if (DomainUtils.isIpLiteral(lower)) {
                return runCatching { InetAddress.getByName(lower) }.getOrNull()
                    ?.let { listOf(it) }
                    ?: throw UnknownHostException("Invalid IP-literal DoH host: $lower")
            }
            return resolveHostnameViaProtectedDns(lower, config)
        }
    }

    private fun resolveHostnameViaProtectedDns(hostname: String, config: DnsResolverConfig): List<InetAddress> {
        if (!DomainUtils.isValidHostname(hostname)) throw UnknownHostException("Invalid DoH hostname: $hostname")
        val servers = listOf(config.activePrimaryIpv4, config.activeSecondaryIpv4)
            .filter { parseIpv4Literal(it) != null }
            .map { it.trim() }
            .distinct()
        if (servers.isEmpty()) throw UnknownHostException("No bootstrap DNS server configured for $hostname")

        var lastError: Exception? = null
        // A first, then AAAA. Keep whichever answers succeeded so a v4-only or v6-only network
        // can still connect; an AAAA failure must never discard valid A addresses (and vice versa).
        for (qType in listOf(DnsPacketCodec.TYPE_A, DnsPacketCodec.TYPE_AAAA)) {
            val rawQuery = com.adshield.pro.core.dns.DohBootstrap.buildQuery(
                hostname, BOOTSTRAP_TRANSACTION_ID.getAndIncrement(), qType
            )
            val addresses = mutableListOf<InetAddress>()
            for (server in servers) {
                try {
                    val udpResponse = querySingleUdpServer(rawQuery, server)
                    val flags = ((udpResponse[2].toInt() and 0xFF) shl 8) or (udpResponse[3].toInt() and 0xFF)
                    val response = if ((flags and 0x0200) != 0) {
                        querySingleTcpServer(rawQuery, server)
                    } else {
                        udpResponse
                    }
                    val literals = com.adshield.pro.core.dns.DohBootstrap.extractAddresses(rawQuery, response, qType)
                    if (literals.isNotEmpty()) {
                        addresses.addAll(literals.mapNotNull { runCatching { InetAddress.getByName(it) }.getOrNull() })
                        break
                    }
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    lastError = e
                    // Retry this same qType over TCP: UDP may be filtered even when DNS TCP works.
                    try {
                        val response = querySingleTcpServer(rawQuery, server)
                        val literals = com.adshield.pro.core.dns.DohBootstrap.extractAddresses(rawQuery, response, qType)
                        if (literals.isNotEmpty()) {
                            addresses.addAll(literals.mapNotNull { runCatching { InetAddress.getByName(it) }.getOrNull() })
                            break
                        }
                    } catch (e: CancellationException) {
                        throw e
                    } catch (tcpError: Exception) {
                        lastError = tcpError
                    }
                }
            }
            if (addresses.isNotEmpty()) return addresses
        }
        throw UnknownHostException("Could not bootstrap $hostname: ${lastError?.message ?: "no A or AAAA records"}")
    }

    private fun parseIpv4Literal(rawIp: String): InetAddress? {
        if (!DomainUtils.isIpv4Literal(rawIp.trim())) return null
        return runCatching { InetAddress.getByName(rawIp.trim()) }.getOrNull()
    }

    private fun dohClient(config: DnsResolverConfig): OkHttpClient {
        val key = resolverCacheKey(config)
        synchronized(dohClients) {
            return dohClients.get(key) ?: OkHttpClient.Builder()
                .socketFactory(protectedSocketFactory)
                .dns(bootstrapDns(config))
                .proxy(java.net.Proxy.NO_PROXY)
                .connectTimeout(4, TimeUnit.SECONDS)
                .readTimeout(4, TimeUnit.SECONDS)
                .writeTimeout(4, TimeUnit.SECONDS)
                .retryOnConnectionFailure(false)
                .followRedirects(false)
                .followSslRedirects(false)
                .build()
                .also { dohClients.put(key, it) }
        }
    }

    private fun resolverCacheKey(config: DnsResolverConfig): String = listOf(
        config.protocol.name,
        config.preset.name,
        config.activeDohUrl,
        config.activeDotHost,
        config.activePrimaryIpv4,
        config.activeSecondaryIpv4
    ).joinToString("|")

    private fun validateUpstreamResponse(
        rawQuery: ByteArray,
        response: ByteArray,
        allowTruncated: Boolean,
        maxResponseBytes: Int = 65535
    ): ByteArray {
        if (rawQuery.size !in 12..65535) {
            throw IOException("Invalid upstream DNS query size: ${rawQuery.size}")
        }
        if (response.size !in 12..65535) {
            throw IOException("Invalid upstream DNS response size: ${response.size}")
        }
        val query = DnsPacketCodec.parseQuery(rawQuery)
            ?: throw IOException("Cannot validate response for a malformed query")
        val result = DnsResponseValidator.validate(
            response = response,
            expectedTxId = query.transactionId,
            questionName = query.questionDomain,
            questionType = query.qType,
            questionClass = query.qClass,
            maxResponseBytes = maxResponseBytes
        )
        if (!result.accepted) {
            throw IOException("Upstream DNS response rejected: ${result.details}")
        }
        if (result.truncated && !allowTruncated) {
            throw IOException("Truncated upstream DNS response")
        }
        return response
    }

    /**
     * Resolves a parsed DNS query against the configured upstream resolver (or serves from TTL cache).
     */
    suspend fun resolve(
        query: DnsPacketCodec.ParsedDnsQuery,
        config: DnsResolverConfig
    ): UpstreamResult = withContext(Dispatchers.IO) {
        val endpointError = runCatching { requireEndpointConfig(config) }.exceptionOrNull()
        if (endpointError != null) {
            _lastDnsDiagnostic.value = DnsFailureDiagnostics.failure(
                shortProtocolName(config.protocol),
                listOf(DnsFailureDiagnostics.Attempt("resolver configuration", endpointError))
            )
            return@withContext UpstreamResult(
                responseBytes = DnsPacketCodec.buildServFailResponse(query),
                protocolUsed = "SERVFAIL (invalid resolver configuration)",
                fromCache = false,
                latencyMs = 1
            )
        }
        val now = System.currentTimeMillis()
        val cacheKey = "${resolverCacheKey(config)}:fallback=${config.allowCrossProviderFallback}:${query.cacheKey}"

        // 1. Check LRU TTL Cache
        val cached = synchronized(dnsCache) { dnsCache.get(cacheKey) }
        if (cached != null) {
            if (cached.expiresAtEpochMs > now) {
                val rewritten = DnsPacketCodec.rewriteTransactionId(cached.wireResponse, query.transactionId)
                // The cached bytes carry whatever QNAME case was in play when they were stored -
                // our own 0x20 randomisation, most likely. This client asked in its own case, so
                // restore it here too; the fresh-answer path does the same. Without this, a cache
                // HIT would return a question the client never asked while a cache MISS would not,
                // which is the kind of difference that only shows up under load.
                val restored = DnsPacketCodec.restoreQuestionCase(rewritten, query.rawPayload)
                _lastDnsDiagnostic.value = DnsFailureDiagnostics.success("${cached.protocolOrigin} (cache)", 0)
                return@withContext UpstreamResult(
                    responseBytes = restored,
                    protocolUsed = "${cached.protocolOrigin} (Cached)",
                    fromCache = true,
                    latencyMs = 0
                )
            } else {
                synchronized(dnsCache) { dnsCache.remove(cacheKey) }
            }
        }

        val startMs = System.currentTimeMillis()
        val attempts = java.util.Collections.synchronizedList(mutableListOf<DnsFailureDiagnostics.Attempt>())

        // 1b. Anti-spoofing: send a query whose QNAME case is randomised, and require the upstream
        //     to echo it. Off-path spoofing must guess both the 16-bit transaction ID and the case
        //     of every letter, which is far out of reach. Encrypted transports (DoH/DoT) get this
        //     too: it is the only defence if a hostile network terminates TLS elsewhere.
        //     If the query cannot be walked the original bytes are sent unchanged - refusing to
        //     resolve would be a worse failure than losing the extra entropy.
        val queryCase = if (useQnameCaseRandomisation) {
            runCatching {
                DnsPacketCodec.randomiseQnameCase(query.rawPayload) { rng.nextBoolean() }
            }.getOrNull()
        } else null
        val plainWireQuery = queryCase?.randomisedQuery ?: query.rawPayload
        // 1c. EDNS0: advertise a real payload size and ask for DNSSEC records. Without this an
        //     upstream must assume the 512-byte floor, truncating legitimate large answers and
        //     hiding every RRSIG from us. Falls back to the plain packet if it cannot be extended.
        val wireQuery = if (useEdns0) {
            Edns0.addOptToQuery(plainWireQuery) ?: plainWireQuery
        } else plainWireQuery
        var caseMismatch = false

        // 2. Encrypted protocols may fail over to the next encrypted protocol on the same provider.
        // Every step stays encrypted, so failover never downgrades to plaintext. UDP/TCP is only used
        // when the user selects it explicitly. The case-randomised, EDNS0-extended wire query is sent
        // on every attempt, so anti-spoofing and large-answer support apply to failover attempts too.
        val (responseBytes, protocolUsed) = when (config.protocol) {
            DnsProtocol.DOH, DnsProtocol.DOH3, DnsProtocol.DOT -> {
                raceUpstreamCandidates(buildList<() -> Pair<ByteArray, String>?> {
                    // 1) The configured provider, in its normal DoH -> DoT failover order.
                    encryptedFailoverChain(config.protocol).forEachIndexed { index, protocol ->
                        add {
                            val attempt = tryEncryptedProtocol(protocol, config, wireQuery, attempts)
                                ?: return@add null
                            if (index == 0) attempt
                            else attempt.first to "${attempt.second} (failover)"
                        }
                    }
                    // 2) Other major encrypted providers. When the configured provider is
                    //    unreachable from the network (blocked Cloudflare, captive portal,
                    //    ISP filtering), the single-provider chain used to SERVFAIL every
                    //    name on the device: "Server IP address not found" for ALL sites.
                    if (config.allowCrossProviderFallback && config.preset != DnsProviderPreset.CUSTOM) {
                        CROSS_PROVIDER_DOH.forEach { (label, dohUrl) ->
                            add {
                                val bytes = try {
                                    queryDoh(wireQuery, dohUrl)
                                } catch (error: Exception) {
                                    if (error is CancellationException) throw error
                                    attempts += DnsFailureDiagnostics.Attempt("DoH ($label)", error)
                                    return@add null
                                }
                                bytes to "DoH ($label) (fallback)"
                            }
                        }
                    }
                }) ?: (DnsPacketCodec.buildServFailResponse(query) to
                    "SERVFAIL (${shortProtocolName(config.protocol)} unavailable)")
            }
            DnsProtocol.UDP_TCP -> {
                val udpRes = try {
                    queryUdpOrTcp(query, config, wireQuery)
                } catch (error: Exception) {
                    if (error is CancellationException) throw error
                    attempts += DnsFailureDiagnostics.Attempt("UDP/TCP", error)
                    null
                }
                if (udpRes != null) {
                    udpRes to "UDP/53 (${config.activePrimaryIpv4})"
                } else {
                    // Plain UDP failed: try encrypted providers before giving up on the query.
                    val rescued = raceUpstreamCandidates(buildList<() -> Pair<ByteArray, String>?> {
                        if (config.allowCrossProviderFallback && config.preset != DnsProviderPreset.CUSTOM) {
                            CROSS_PROVIDER_DOH.forEach { (label, dohUrl) ->
                                add {
                                    val bytes = try {
                                        queryDoh(wireQuery, dohUrl)
                                    } catch (error: Exception) {
                                        if (error is CancellationException) throw error
                                        attempts += DnsFailureDiagnostics.Attempt("DoH ($label)", error)
                                        return@add null
                                    }
                                    bytes to "DoH ($label) (fallback)"
                                }
                            }
                        }
                    })
                    rescued ?: DnsPacketCodec.buildServFailResponse(query) to "SERVFAIL"
                }
            }
        }

        // 2c. EDNS fallback, done as a SINGLE retry with the SAME protocol.
        //     A resolver that does not implement EDNS answers NOTIMP (4). Retrying plain is correct;
        //     switching protocol would be a silent downgrade, so the protocol is never changed here.
        //     The retry is deliberately placed BEFORE validation so its bytes are validated exactly
        //     like the first answer - the earlier version swapped bytes afterwards and would have
        //     accepted an unvalidated response.
        var effectiveResponse = responseBytes
        var usedEdnsPlainRetry = false
        if (useEdns0 && wireQuery !== plainWireQuery && !protocolUsed.startsWith("SERVFAIL")) {
            val notImp = runCatching { Edns0.upstreamRejectedEdns(effectiveResponse) }.getOrDefault(false)
            if (notImp) {
                lastUpstreamRejectedEdns = true
                // Retry on the transport that actually answered, not merely the originally
                // configured one. A DoT failover answer must not trigger a DoH-only retry.
                val successfulProtocol = when {
                    protocolUsed.startsWith("DoT") -> DnsProtocol.DOT
                    protocolUsed.startsWith("DoH3") -> DnsProtocol.DOH3
                    protocolUsed.startsWith("DoH") -> DnsProtocol.DOH
                    else -> config.protocol
                }
                val retry = runCatching { queryWithProtocol(successfulProtocol, query, config, plainWireQuery) }.getOrNull()
                if (retry != null) {
                    effectiveResponse = retry
                    usedEdnsPlainRetry = true
                }
            }
        }

        // Observation only: count answers that actually carry signatures. Done after any EDNS retry
        // so the counted bytes are the ones that will be served.
        if (!protocolUsed.startsWith("SERVFAIL")) {
            runCatching {
                if (DnsPacketCodec.answerCarriesDnssecRecords(effectiveResponse)) {
                    dnssecBearingAnswers.incrementAndGet()
                }
            }
        }

        val latency = (System.currentTimeMillis() - startMs).toInt().coerceAtLeast(1)

        // 3. Validate the upstream answer before it is trusted, cached or forwarded.
        //    Encrypted transports authenticate the *channel*; they say nothing about whether the
        //    answer inside is internally consistent or belongs to the question we asked. A
        //    misbehaving resolver, a hostile network position that terminates TLS elsewhere, or
        //    simple corruption all produce structurally invalid answers that must not be cached.
        var body = effectiveResponse
        var usedProtocol = if (usedEdnsPlainRetry) "$protocolUsed (plain retry, EDNS refused)" else protocolUsed
        var validation = AnswerValidation.ANSWER_VALIDATION_UNAVAILABLE
        var validationDetail = ""
        val servFail = protocolUsed.startsWith("SERVFAIL")

        // 2b. QNAME 0x20 echo check: an answer that does not echo the exact letter case we sent
        //     was not produced from our packet. Replace it with SERVFAIL rather than trusting it.
        if (!servFail && queryCase != null) {
            caseMismatch = runCatching {
                !DnsPacketCodec.answerEchoesQnameCase(body, queryCase.expectedCasePattern)
            }.getOrDefault(false)
        }
        if (caseMismatch) {
            rejectedAnswers.incrementAndGet()
            _lastDnsDiagnostic.value = "DNS answer rejected: QNAME case mismatch (possible spoofing). " +
                "If this persists, disable case randomisation in Intelligence or change resolver."
            return@withContext UpstreamResult(
                responseBytes = DnsPacketCodec.buildServFailResponse(query),
                protocolUsed = "SERVFAIL (QNAME case mismatch - possible spoof)",
                fromCache = false,
                latencyMs = latency,
                validation = AnswerValidation.REJECTED,
                validationDetail = "0x20 case mismatch"
            )
        }

        if (!servFail && validateUpstreamAnswers) {
            val outcome = com.adshield.pro.core.dns.StrictAnswerValidation.apply(
                answer = body,
                expectedTxId = query.transactionId,
                questionName = query.questionDomain.trimEnd('.').lowercase(java.util.Locale.ROOT),
                questionType = query.qType,
                servFailBytes = DnsPacketCodec.buildServFailResponse(query),
                // The CLIENT's own QNAME bytes, not the 0x20-randomised copy we sent upstream.
                // Forwarding the randomised echo gives the client a question it never asked,
                // which strict stub resolvers reject outright.
                clientQuestionNameBytes = DnsPacketCodec.questionNameBytes(query.rawPayload)
            )
            if (outcome.validated) acceptedAnswers.incrementAndGet() else rejectedAnswers.incrementAndGet()
            body = outcome.forwardBytes
            if (outcome.protocolTag.isNotEmpty()) {
                usedProtocol = if (outcome.protocolTag.startsWith("SERVFAIL")) outcome.protocolTag
                else protocolUsed + outcome.protocolTag
            }
            validation = when {
                !outcome.validated -> AnswerValidation.REJECTED
                outcome.bypassCache -> AnswerValidation.ACCEPTED_TRUNCATED
                else -> AnswerValidation.ACCEPTED
            }
            validationDetail = outcome.protocolTag
        }

        // 3b. A DNS-only blocker cannot see HTTP hosts: the CNAME target in this answer is the only
        //     place a first-party-cloaked tracker reveals itself. Record the chain when one exists so
        //     the intelligence layer can analyse real traffic instead of synthetic observations.
        //     Wrapped in runCatching and done last, so a parser edge case can never fail a resolve.
        if (!usedProtocol.startsWith("SERVFAIL") && body.size >= 12) {
            runCatching {
                val extracted = com.adshield.pro.engine.dns.CnameChainExtractor
                    .extract(body, query.questionDomain)
                if (extracted != null) {
                    val analysis = com.adshield.pro.core.intel.CnameAnalyzer.analyze(
                        com.adshield.pro.core.intel.CnameAnalyzer.ChainObservation(
                            queriedHost = query.questionDomain,
                            observedAtMs = System.currentTimeMillis(),
                            chain = extracted.chain
                        )
                    )
                    if (analysis != null && analysis.leavesSite) {
                        cloakingObservations.incrementAndGet()
                        lastCloakingObservation = com.adshield.pro.core.intel.CnameAnalyzer.ChainObservation(
                            queriedHost = query.questionDomain,
                            observedAtMs = System.currentTimeMillis(),
                            chain = extracted.chain
                        )
                    }
                }
            }
        }

        // 4. Store in cache only the bytes we will actually serve. The verdict comes from
        //    DnsCachePolicy so the rules (never cache SERVFAIL/truncated, never shorten a better
        //    cached answer, full-answer-set TTL) are executed in tests rather than trusted here.
        val truncatedForTcpRetry = validation == AnswerValidation.ACCEPTED_TRUNCATED
        if (!usedProtocol.startsWith("SERVFAIL") && !truncatedForTcpRetry && body.size >= 12) {
            // Full RCODE, not the header nibble: a BADVERS/BADCOOKIE rejection reads as 0 in the
            // low nibble and would otherwise be cached and replayed as a successful answer.
            val rcode = Edns0.fullRcode(body)
            val existingRemaining = synchronized(dnsCache) {
                dnsCache.get(cacheKey)?.let { entry ->
                    val remainingMs = entry.expiresAtEpochMs - System.currentTimeMillis()
                    if (remainingMs > 0) (remainingMs / 1000L).toInt() else null
                }
            }
            val decision = com.adshield.pro.core.dns.DnsCachePolicy.decide(
                responseSize = body.size,
                rcode = rcode,
                isTruncated = truncatedForTcpRetry,
                minAnswerTtlSeconds = DnsPacketCodec.extractMinAnswerTtlSeconds(body),
                existingRemainingTtlSeconds = existingRemaining
            )
            if (decision.cache) {
                synchronized(dnsCache) {
                    dnsCache.put(
                        cacheKey,
                        CachedDnsEntry(
                            wireResponse = body,
                            expiresAtEpochMs = System.currentTimeMillis() + (decision.ttlSeconds * 1000L),
                            // Report the transport that actually answered, not just the user's
                            // initial preference (a cached DoT failover must not claim DoH).
                            protocolOrigin = usedProtocol
                        )
                    )
                }
            }
        }

        recordProviderOutcome(config, usedProtocol, latency, attempts)
        _lastDnsDiagnostic.value = when {
            usedProtocol.startsWith("SERVFAIL") -> DnsFailureDiagnostics.failure(shortProtocolName(config.protocol), attempts)
            Edns0.fullRcode(body) == 2 -> "DNS upstream $usedProtocol returned SERVFAIL. The name could not be resolved; try another resolver."
            validation == AnswerValidation.REJECTED -> "DNS answer rejected: $validationDetail. Check resolver/network integrity or disable validation in Intelligence."
            else -> DnsFailureDiagnostics.success(usedProtocol, latency)
        }
        return@withContext UpstreamResult(
            responseBytes = body,
            protocolUsed = usedProtocol,
            fromCache = false,
            latencyMs = latency,
            validation = validation,
            validationDetail = validationDetail
        )
    }

    /**
     * Feeds one completed query into the provider-health observer.
     *
     * The endpoint identity is the public resolver the user configured (DoH URL or DoT hostname),
     * never the queried name, client IP, or any per-user value. Failure text is reduced to the same
     * fixed categories [DnsFailureDiagnostics] already produces so a raw exception message can
     * never reach the stored record.
     */
    private fun recordProviderOutcome(
        config: DnsResolverConfig,
        usedProtocol: String,
        latencyMs: Int,
        attempts: List<DnsFailureDiagnostics.Attempt>
    ) {
        runCatching {
            val now = System.currentTimeMillis()
            // "DoH (Cloudflare)" -> "DoH"; "(cache)" and suffixes are irrelevant to health.
            val protocolTag = usedProtocol.substringBefore(' ').trim()
            val endpoint = when {
                protocolTag.startsWith("DoT") || protocolTag.startsWith("DOT") -> config.activeDotHost
                protocolTag.startsWith("UDP") -> config.activePrimaryIpv4
                else -> config.activeDohUrl
            }
            if (endpoint.isBlank()) return@runCatching
            if (usedProtocol.startsWith("SERVFAIL")) {
                val category = attempts.lastOrNull()?.let {
                    DnsFailureDiagnostics.categorize(it.error).name
                } ?: "UNKNOWN"
                providerHealth.recordFailure(endpoint, protocolTag, category, now)
            } else {
                // A provider-returned SERVFAIL RCODE is a successful round-trip, so latency is real.
                providerHealth.recordSuccess(endpoint, protocolTag, latencyMs.coerceAtLeast(0), now)
            }
        }
    }

    private fun encryptedFailoverChain(protocol: DnsProtocol): List<DnsProtocol> = when (protocol) {
        DnsProtocol.DOH3 -> listOf(DnsProtocol.DOH3, DnsProtocol.DOH, DnsProtocol.DOT)
        DnsProtocol.DOH -> listOf(DnsProtocol.DOH, DnsProtocol.DOT)
        DnsProtocol.DOT -> listOf(DnsProtocol.DOT, DnsProtocol.DOH)
        DnsProtocol.UDP_TCP -> emptyList()
    }

    private fun shortProtocolName(protocol: DnsProtocol): String = when (protocol) {
        DnsProtocol.DOH -> "DoH"
        DnsProtocol.DOH3 -> "DoH3"
        DnsProtocol.DOT -> "DoT"
        DnsProtocol.UDP_TCP -> "UDP/TCP"
    }

    /**
     * Runs every candidate upstream concurrently and returns the first usable answer.
     * Returns null only when ALL candidates failed. A candidate that throws is treated as
     * failed — never allowed to escape, because an exception out of [resolve] used to reach
     * `serviceScope.launch` (SupervisorJob, no handler) and crash the whole VPN process.
     */
    private suspend fun raceUpstreamCandidates(
        candidates: List<() -> Pair<ByteArray, String>?>
    ): Pair<ByteArray, String>? {
        if (candidates.isEmpty()) return null
        return coroutineScope {
            // Buffered so a finished candidate can never block on a cancelled receiver.
            val results = Channel<Pair<ByteArray, String>?>(candidates.size)
            val jobs = candidates.map { candidate ->
                launch(Dispatchers.IO) {
                    results.send(try {
                        candidate()
                    } catch (e: CancellationException) {
                        throw e
                    } catch (_: Exception) {
                        null
                    })
                }
            }
            var outcome: Pair<ByteArray, String>? = null
            var remaining = candidates.size
            while (outcome == null && remaining > 0) {
                val result = results.receive()
                remaining--
                if (result != null) outcome = result
            }
            jobs.forEach { it.cancel() }
            outcome
        }
    }

    /**
     * Runs one encrypted attempt on [wireQuery]; returns null on failure so the caller can fail over.
     * The caller passes the case-randomised, EDNS0-extended bytes, so a failover attempt is defended
     * exactly like the first attempt rather than silently reverting to the raw client payload.
     */
    private fun tryEncryptedProtocol(
        protocol: DnsProtocol,
        config: DnsResolverConfig,
        wireQuery: ByteArray,
        attempts: MutableList<DnsFailureDiagnostics.Attempt>
    ): Pair<ByteArray, String>? {
        val stage = when (protocol) {
            DnsProtocol.DOH -> "DoH (${config.preset.displayName})"
            DnsProtocol.DOH3 -> "DoH3 (${config.preset.displayName})"
            DnsProtocol.DOT -> "DoT (${config.activeDotHost})"
            DnsProtocol.UDP_TCP -> "UDP/TCP"
        }
        val bytes = try {
            when (protocol) {
                DnsProtocol.DOH -> queryDoh(wireQuery, config)
                DnsProtocol.DOH3 -> cronetDoh.query(wireQuery, config.activeDohUrl)
                DnsProtocol.DOT -> queryDot(wireQuery, config)
                DnsProtocol.UDP_TCP -> return null
            }
        } catch (error: Exception) {
            if (error is CancellationException) throw error
            attempts += DnsFailureDiagnostics.Attempt(stage, error)
            return null
        }
        return bytes to stage
    }

    /** Sends a retry over an explicit transport; plaintext is reachable only via UDP_TCP. */
    private fun queryWithProtocol(
        protocol: DnsProtocol,
        query: DnsPacketCodec.ParsedDnsQuery,
        config: DnsResolverConfig,
        wireQuery: ByteArray
    ): ByteArray = when (protocol) {
        DnsProtocol.DOH -> queryDoh(wireQuery, config)
        DnsProtocol.DOH3 -> cronetDoh.query(wireQuery, config.activeDohUrl)
        DnsProtocol.DOT -> queryDot(wireQuery, config)
        DnsProtocol.UDP_TCP -> queryUdpOrTcp(query, config, wireQuery)
    }

    /** Executes an RFC 8484 DNS-over-HTTPS wireformat POST query. */
    fun queryDoh(rawDnsQuery: ByteArray, config: DnsResolverConfig): ByteArray {
        if (!com.adshield.pro.core.dns.DohEndpoint.isValidUrl(config.activeDohUrl)) throw IOException("Invalid HTTPS DoH endpoint")
        val requestBody = rawDnsQuery.toRequestBody(DNS_MESSAGE_MEDIA_TYPE)
        val request = Request.Builder()
            .url(config.activeDohUrl)
            .header("Accept", "application/dns-message")
            .post(requestBody)
            .build()

        dohClient(config).newCall(request).execute().use { response ->
            if (!response.isSuccessful) throw IOException("DoH HTTP ${response.code}")
            val body = response.body ?: throw IOException("Empty DoH response body")
            val contentType = body.contentType()
            if (contentType == null ||
                !contentType.type.equals("application", ignoreCase = true) ||
                !contentType.subtype.equals("dns-message", ignoreCase = true)
            ) {
                throw IOException("Unexpected DoH response content type: $contentType")
            }
            if (body.contentLength() > 65535L) throw IOException("DoH response exceeds DNS message limit")
            val bytes = body.byteStream().use { input ->
                val output = ByteArrayOutputStream()
                val buffer = ByteArray(4096)
                var total = 0
                while (true) {
                    val count = input.read(buffer)
                    if (count < 0) break
                    total += count
                    if (total > 65535) throw IOException("DoH response exceeds DNS message limit")
                    output.write(buffer, 0, count)
                }
                output.toByteArray()
            }
            return validateUpstreamResponse(rawDnsQuery, bytes, allowTruncated = false)
        }
    }


    /** Cross-provider DoH fallback for well-known encrypted endpoints. */
    fun queryDoh(rawDnsQuery: ByteArray, dohUrl: String): ByteArray {
        if (!com.adshield.pro.core.dns.DohEndpoint.isValidUrl(dohUrl)) throw IOException("Invalid HTTPS DoH endpoint")
        val request = Request.Builder()
            .url(dohUrl)
            .header("Accept", "application/dns-message")
            .post(rawDnsQuery.toRequestBody(DNS_MESSAGE_MEDIA_TYPE))
            .build()
        val client = okhttp3.OkHttpClient.Builder()
            .socketFactory(protectedSocketFactory)
            .dns(bootstrapDns(DnsResolverConfig()))
            .proxy(java.net.Proxy.NO_PROXY)
            .connectTimeout(4, TimeUnit.SECONDS)
            .readTimeout(4, TimeUnit.SECONDS)
            .writeTimeout(4, TimeUnit.SECONDS)
            .retryOnConnectionFailure(false)
            .followRedirects(false)
            .followSslRedirects(false)
            .build()
        return client.newCall(request).execute().use { response ->
            if (!response.isSuccessful) throw IOException("DoH HTTP ${response.code}")
            val body = response.body ?: throw IOException("Empty DoH response body")
            val contentType = body.contentType()
            if (contentType == null ||
                !contentType.type.equals("application", ignoreCase = true) ||
                !contentType.subtype.equals("dns-message", ignoreCase = true)
            ) {
                throw IOException("Unexpected DoH response content type: $contentType")
            }
            if (body.contentLength() > 65535L) throw IOException("DoH response exceeds DNS message limit")
            val bytes = body.byteStream().use { input ->
                val output = ByteArrayOutputStream()
                val buffer = ByteArray(4096)
                var total = 0
                while (true) {
                    val count = input.read(buffer)
                    if (count < 0) break
                    total += count
                    if (total > 65535) throw IOException("DoH response exceeds DNS message limit")
                    output.write(buffer, 0, count)
                }
                output.toByteArray()
            }
            if (bytes.size < 12) throw IOException("Truncated DoH DNS message (${bytes.size} bytes)")
            bytes
        }
    }

    /**
     * Executes an RFC 7858 DNS-over-TLS query over port 853 with SNI and certificate verification.
     */
    fun queryDot(rawDnsQuery: ByteArray, config: DnsResolverConfig): ByteArray {
        val rawSocket = Socket()
        val dotHost = config.activeDotHost
        val sslSocket: SSLSocket = try {
            protectTcpSocket(rawSocket)
            val targetIp = resolveLiteralOrThrow(config.activePrimaryIpv4)
            rawSocket.connect(InetSocketAddress(targetIp, config.preset.dotPort), 3500)
            rawSocket.soTimeout = 3500

            val sslFactory = SSLSocketFactory.getDefault() as SSLSocketFactory
            sslFactory.createSocket(rawSocket, dotHost, config.preset.dotPort, true) as SSLSocket
        } catch (t: Throwable) {
            // Do not leak the plain socket if setup fails before TLS takes ownership of it.
            runCatching { rawSocket.close() }
            throw t
        }
        sslSocket.use { tls ->
            // Verify the hostname DURING the handshake, not after it.
            //
            // Without endpointIdentificationAlgorithm the TLS handshake validates only the
            // certificate CHAIN: any certificate from a trusted CA for *any* host completes the
            // handshake, and the hostname is checked afterwards by hand. Two problems with that:
            // the connection has already been established to a possibly wrong endpoint, and the
            // manual check used HttpsURLConnection.getDefaultHostnameVerifier() - the deprecated
            // permissive verifier, not the strict SAN/wildcard/IDN one the platform uses for
            // HTTPS. Setting "HTTPS" here makes the platform enforce RFC 2818 / RFC 6125 rules
            // itself and abort the handshake on a mismatch, so an attacker cannot even complete
            // TLS with a valid certificate issued for a different name.
            val params = tls.sslParameters
            params.endpointIdentificationAlgorithm = "HTTPS"
            tls.sslParameters = params
            tls.startHandshake()
            // Belt and braces: the handshake now fails on mismatch on every modern JDK/Conscrypt,
            // but an implementation that ignored the parameter must not silently pass.
            val session = tls.session
            if (session.peerCertificates.isEmpty()) {
                throw SecurityException("DoT TLS session to $dotHost presented no peer certificate")
            }
            if (!HttpsURLConnection.getDefaultHostnameVerifier().verify(dotHost, session)) {
                throw SecurityException("DoT TLS certificate hostname verification failed for $dotHost")
            }

            val out = DataOutputStream(tls.outputStream)
            val input = DataInputStream(tls.inputStream)

            // RFC 7858 / RFC 1035 Section 4.2.2: 2-byte unsigned length prefix
            out.writeShort(rawDnsQuery.size)
            out.write(rawDnsQuery)
            out.flush()

            val responseLen = input.readUnsignedShort()
            if (responseLen < 12 || responseLen > 65535) {
                throw IllegalStateException("Invalid DoT response length: $responseLen")
            }
            val responseBuf = ByteArray(responseLen)
            input.readFully(responseBuf)
            return responseBuf
        }
    }

    /**
     * Executes a protected UDP port 53 DNS query, automatically upgrading to protected TCP port 53
     * if the response has the TC (Truncated) bit set.
     */
    fun queryUdpOrTcp(
        query: DnsPacketCodec.ParsedDnsQuery,
        config: DnsResolverConfig,
        wireQuery: ByteArray = query.rawPayload
    ): ByteArray {
        val servers = listOf(config.activePrimaryIpv4, config.activeSecondaryIpv4).filter { it.isNotBlank() }
        var lastError: Throwable? = null

        for (serverIp in servers) {
            try {
                val udpResponse = querySingleUdpServer(wireQuery, serverIp)
                // Check TC (Truncation) bit (0x0200 in flags)
                val flags = ((udpResponse[2].toInt() and 0xFF) shl 8) or (udpResponse[3].toInt() and 0xFF)
                if ((flags and 0x0200) != 0) {
                    return querySingleTcpServer(wireQuery, serverIp)
                }
                return udpResponse
            } catch (e: CancellationException) {
                throw e
            } catch (t: Throwable) {
                lastError = t
            }
        }
        throw lastError ?: IllegalStateException("All upstream UDP/TCP DNS servers failed")
    }

    private fun querySingleUdpServer(rawDnsQuery: ByteArray, serverIp: String): ByteArray {
        DatagramSocket().use { socket ->
            protectDatagramSocket(socket)
            socket.soTimeout = 2500
            val address = resolveLiteralOrThrow(serverIp)
            val requestPacket = DatagramPacket(rawDnsQuery, rawDnsQuery.size, address, 53)
            socket.send(requestPacket)

            val expectedId = readTransactionId(rawDnsQuery)
            // 64 KiB, not 4096: an IoT-friendly TXT answer (SPF/DKIM, ~4.2 KB) is larger than 4096
            // and was silently TRUNCATED here. The datagram arrived complete and the tail was cut
            // off by our own buffer, so no TC bit was raised and the TCP retry never happened. The
            // client received a syntactically broken packet and the domain simply failed to resolve
            // - intermittently, only for large records, which is the worst kind of bug to diagnose.
            val receiveBuf = ByteArray(DATAGRAM_BUFFER_BYTES)
            // Ignore stray or spoofed datagrams: only accept a reply from the queried server
            // whose transaction ID matches the query. Keep listening until the timeout expires.
            val deadline = System.currentTimeMillis() + 2500L
            while (true) {
                val remaining = deadline - System.currentTimeMillis()
                if (remaining <= 0L) throw SocketTimeoutException("No matching UDP DNS reply from $serverIp")
                socket.soTimeout = remaining.toInt().coerceAtLeast(1)
                val responsePacket = DatagramPacket(receiveBuf, receiveBuf.size)
                socket.receive(responsePacket)
                if (responsePacket.address != address || responsePacket.port != 53) continue
                if (responsePacket.length < 12) continue
                if (readTransactionId(receiveBuf) != expectedId) continue
                if (responsePacket.length >= receiveBuf.size) {
                    // The datagram exactly filled the buffer, so we cannot know whether it was cut.
                    // Retry over TCP rather than return bytes we are not sure are complete.
                    throw IllegalStateException("UDP DNS response may be truncated at ${receiveBuf.size} bytes; retrying over TCP")
                }
                return receiveBuf.copyOfRange(0, responsePacket.length)
            }
        }
    }

    fun querySingleTcpServer(rawDnsQuery: ByteArray, serverIp: String): ByteArray {
        Socket().use { socket ->
            protectTcpSocket(socket)
            socket.connect(InetSocketAddress(resolveLiteralOrThrow(serverIp), 53), 3000)
            socket.soTimeout = 3000
            val out = DataOutputStream(socket.getOutputStream())
            val input = DataInputStream(socket.getInputStream())
            out.writeShort(rawDnsQuery.size)
            out.write(rawDnsQuery)
            out.flush()
            val len = input.readUnsignedShort()
            if (len < 12) throw IllegalStateException("Short TCP DNS response: $len")
            val buf = ByteArray(len)
            input.readFully(buf)
            if (readTransactionId(buf) != readTransactionId(rawDnsQuery)) {
                throw IllegalStateException("TCP DNS response transaction ID mismatch")
            }
            return buf
        }
    }

    /**
     * Resolves an upstream IP WITHOUT performing a DNS lookup.
     *
     * `InetAddress.getByName("1.1.1.1")` is free, but when a user types a hostname into the custom
     * provider field it silently performs a lookup - and with the VPN up, that lookup is routed into
     * our own tunnel, which is waiting on this very call (deadlock until the socket timeout).
     * Converting literals ourselves keeps the hot path lookup-free; hostnames are rejected with an
     * explicit error instead of a hang.
     */
    private fun resolveLiteralOrThrow(hostOrIp: String): InetAddress {
        val literal = hostOrIp.trim()
        if (literal.isEmpty()) throw IllegalArgumentException("Empty upstream address")
        return if (isIpLiteral(literal)) InetAddress.getByName(literal)
        else throw IllegalArgumentException("Upstream address must be an IP literal, got '$literal'")
    }

    private fun isIpLiteral(value: String): Boolean =
        DomainUtils.isIpLiteral(value) && runCatching {
            InetAddress.getByName(value).hostAddress?.contains(':') == value.contains(':')
        }.getOrDefault(false)

    private fun readTransactionId(message: ByteArray): Int =
        ((message[0].toInt() and 0xFF) shl 8) or (message[1].toInt() and 0xFF)

    companion object {
        private val DNS_MESSAGE_MEDIA_TYPE = "application/dns-message".toMediaType()
        private val BOOTSTRAP_TRANSACTION_ID = AtomicInteger(0x4A00)
        /** Maximum size of a UDP datagram payload, so no legitimate answer can be cut by us. */
        private const val DATAGRAM_BUFFER_BYTES = 65535

        /**
         * Well-known encrypted providers tried IN ADDITION to the configured one when every
         * attempt at the configured provider fails. Privacy-preserving by construction (still
         * DoH), so a network that blocks one provider can no longer brick name resolution
         * for the entire device — the v2.3.0 field failure where every site reported
         * "Server IP address not found".
         */
        private val CROSS_PROVIDER_DOH = listOf(
            "Google" to "https://dns.google/dns-query",
            "Quad9" to "https://dns.quad9.net/dns-query",
            "AdGuard" to "https://dns.adguard-dns.com/dns-query"
        )
    }
}
