package com.adshield.pro.engine.dns

import android.util.LruCache
import com.adshield.pro.core.dns.DnsResponseValidator
import com.adshield.pro.core.intel.DomainUtils
import com.adshield.pro.domain.model.DnsProtocol
import com.adshield.pro.domain.model.DnsProviderPreset
import com.adshield.pro.domain.model.DnsResolverConfig
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.Dns
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import java.io.ByteArrayOutputStream
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.IOException
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.Socket
import java.net.URI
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
 * Multi-protocol upstream DNS client with strict response validation.
 *
 * Security invariants:
 * - DoH/DoT never downgrade to plaintext.
 * - Every upstream response must match the query transaction ID, question name, type, and class.
 * - UDP sockets are connected to the selected resolver and protected from the VPN tunnel.
 * - Failed socket protection fails closed instead of risking a routing loop.
 */
@Singleton
class UpstreamDnsResolver @Inject constructor() {

    data class UpstreamResult(
        val responseBytes: ByteArray,
        val protocolUsed: String,
        val fromCache: Boolean,
        val latencyMs: Int
    )

    private data class CachedDnsEntry(
        val wireResponse: ByteArray,
        val expiresAtEpochMs: Long,
        val protocolOrigin: String
    )

    private val dnsCache = object : LruCache<String, CachedDnsEntry>(1024) {}
    private val dohClients = object : LruCache<String, OkHttpClient>(8) {
        override fun entryRemoved(
            evicted: Boolean,
            key: String,
            oldValue: OkHttpClient,
            newValue: OkHttpClient?
        ) {
            if (evicted) {
                // Cached clients own executor/connection resources. Close idle connections and
                // stop accepting new work when a resolver configuration falls out of the LRU.
                oldValue.dispatcher.executorService.shutdown()
                oldValue.connectionPool.evictAll()
            }
        }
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

    fun clearCache() {
        synchronized(dnsCache) {
            dnsCache.evictAll()
        }
    }

    fun release() {
        clearCache()
        synchronized(dohClients) {
            dohClients.evictAll()
        }
        currentProtector = null
        currentDatagramProtector = null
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
            DnsProtocol.DOH -> validateDohUrl(config.activeDohUrl) &&
                (config.preset != DnsProviderPreset.CUSTOM || parseIpv4Literal(config.activePrimaryIpv4) != null)
            DnsProtocol.DOT -> DomainUtils.isValidHostname(config.activeDotHost) &&
                parseIpv4Literal(config.activePrimaryIpv4) != null &&
                config.preset.dotPort in 1..65535 &&
                (config.activeSecondaryIpv4.isBlank() || parseIpv4Literal(config.activeSecondaryIpv4) != null)
            DnsProtocol.UDP_TCP -> parseIpv4Literal(config.activePrimaryIpv4) != null &&
                (config.activeSecondaryIpv4.isBlank() || parseIpv4Literal(config.activeSecondaryIpv4) != null)
        }
        if (!hasValidEndpoint) throw IOException("Incomplete DNS resolver configuration")
    }

    private fun validateDohUrl(rawUrl: String): Boolean = runCatching {
        val uri = URI(rawUrl)
        val host = uri.host
        uri.scheme.equals("https", ignoreCase = true) &&
            host != null && host.isNotBlank() &&
            (DomainUtils.isValidHostname(host) || DomainUtils.isIpv4Literal(host)) &&
            uri.rawUserInfo == null &&
            uri.rawFragment == null &&
            uri.port in -1..65535
    }.getOrDefault(false)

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
     * Bootstrap resolver for DoH hosts. Well-known providers use pinned addresses; custom
     * hostnames are resolved only through the user's configured protected UDP/TCP DNS server.
     * [Dns.SYSTEM] is deliberately never used, so a custom route cannot recurse through the VPN.
     */
    private fun bootstrapDns(config: DnsResolverConfig): Dns = object : Dns {
        override fun lookup(hostname: String): List<InetAddress> {
            val lower = hostname.trim().trimEnd('.').lowercase()
            val presetIps = when (lower) {
                "cloudflare-dns.com", "one.one.one.one" -> listOf("1.1.1.1", "1.0.0.1")
                "dns.quad9.net" -> listOf("9.9.9.9", "149.112.112.112")
                "unfiltered.adguard-dns.com", "dns.adguard-dns.com" -> listOf("94.140.14.140", "94.140.14.141")
                "dns.google" -> listOf("8.8.8.8", "8.8.4.4")
                else -> emptyList()
            }
            if (presetIps.isNotEmpty()) {
                return presetIps.mapNotNull { ip -> runCatching { InetAddress.getByName(ip) }.getOrNull() }
            }
            if (DomainUtils.isIpv4Literal(lower) || lower.contains(':')) {
                return runCatching { InetAddress.getByName(lower) }.getOrNull()
                    ?.let { listOf(it) }
                    ?: throw UnknownHostException("Invalid IP-literal DoH host: $lower")
            }
            return resolveHostnameViaProtectedDns(lower, config)
        }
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

    private inline fun <T> networkRunCatching(block: () -> T): T? = try {
        block()
    } catch (e: CancellationException) {
        throw e
    } catch (_: Exception) {
        null
    }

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
     * Resolves a parsed DNS query against the configured upstream resolver or TTL cache.
     */
    suspend fun resolve(
        query: DnsPacketCodec.ParsedDnsQuery,
        config: DnsResolverConfig
    ): UpstreamResult = withContext(Dispatchers.IO) {
        val endpointError = runCatching { requireEndpointConfig(config) }.exceptionOrNull()
        if (endpointError != null) {
            return@withContext UpstreamResult(
                responseBytes = DnsPacketCodec.buildServFailResponse(query),
                protocolUsed = "SERVFAIL (invalid resolver configuration)",
                fromCache = false,
                latencyMs = 1
            )
        }
        val now = System.currentTimeMillis()
        val cacheKey = "${resolverCacheKey(config)}:${query.cacheKey}"

        val cached = synchronized(dnsCache) { dnsCache.get(cacheKey) }
        if (cached != null) {
            if (cached.expiresAtEpochMs > now) {
                val rewritten = DnsPacketCodec.rewriteTransactionId(cached.wireResponse, query.transactionId)
                return@withContext UpstreamResult(
                    responseBytes = rewritten,
                    protocolUsed = "${cached.protocolOrigin} (Cached)",
                    fromCache = true,
                    latencyMs = 0
                )
            }
            synchronized(dnsCache) { dnsCache.remove(cacheKey) }
        }

        val startMs = System.currentTimeMillis()

        // Encrypted DNS must never silently downgrade to plaintext UDP/TCP.
        var protocolUsed: String
        var responseBytes: ByteArray
        val resolved = when (config.protocol) {
            DnsProtocol.DOH -> {
                val result = networkRunCatching { queryDoh(query.rawPayload, config) }
                protocolUsed = "DoH (${config.preset.displayName})"
                responseBytes = result ?: DnsPacketCodec.buildServFailResponse(query)
                if (result == null) protocolUsed = "SERVFAIL (DoH unavailable)"
                result != null
            }
            DnsProtocol.DOT -> {
                val result = networkRunCatching { queryDot(query.rawPayload, config) }
                protocolUsed = "DoT (${config.activeDotHost})"
                responseBytes = result ?: DnsPacketCodec.buildServFailResponse(query)
                if (result == null) protocolUsed = "SERVFAIL (DoT unavailable)"
                result != null
            }
            DnsProtocol.UDP_TCP -> {
                val result = networkRunCatching { queryUdpOrTcp(query, config) }
                protocolUsed = "UDP/53 (${config.activePrimaryIpv4})"
                responseBytes = result ?: DnsPacketCodec.buildServFailResponse(query)
                if (result == null) protocolUsed = "SERVFAIL"
                result != null
            }
        }

        val latency = (System.currentTimeMillis() - startMs).toInt().coerceAtLeast(1)

        if (resolved && !protocolUsed.startsWith("SERVFAIL") && responseBytes.size >= 12) {
            val ttlSeconds = cacheTtlSeconds(query, responseBytes)
            if (ttlSeconds > 0) {
                synchronized(dnsCache) {
                    dnsCache.put(
                        cacheKey,
                        CachedDnsEntry(
                            wireResponse = responseBytes,
                            expiresAtEpochMs = System.currentTimeMillis() + (ttlSeconds * 1000L),
                            protocolOrigin = config.protocol.name
                        )
                    )
                }
            }
        }

        UpstreamResult(
            responseBytes = responseBytes,
            protocolUsed = protocolUsed,
            fromCache = false,
            latencyMs = latency
        )
    }

    private fun cacheTtlSeconds(
        query: DnsPacketCodec.ParsedDnsQuery,
        response: ByteArray
    ): Int {
        val validation = DnsResponseValidator.validate(
            response = response,
            expectedTxId = query.transactionId,
            questionName = query.questionDomain,
            questionType = query.qType,
            questionClass = query.qClass
        )
        // TTL=0 is an explicit instruction not to cache. Never extend a short TTL merely to
        // reduce cache churn, and honor the shortest record in a CNAME/answer chain.
        return DnsResponseValidator.cacheTtlSeconds(validation)
    }

    /** Executes an RFC 8484 DNS-over-HTTPS wireformat POST query. */
    fun queryDoh(rawDnsQuery: ByteArray, config: DnsResolverConfig): ByteArray {
        if (!validateDohUrl(config.activeDohUrl)) throw IOException("Invalid HTTPS DoH endpoint")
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

    /** Executes RFC 7858 DNS-over-TLS with SNI and hostname verification. */
    fun queryDot(rawDnsQuery: ByteArray, config: DnsResolverConfig): ByteArray {
        val servers = listOf(config.activePrimaryIpv4, config.activeSecondaryIpv4)
            .filter { parseIpv4Literal(it) != null }
            .distinct()
        var lastError: Exception? = null
        for (serverIp in servers) {
            try {
                return queryDotServer(rawDnsQuery, serverIp, config.activeDotHost, config.preset.dotPort)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                lastError = e
            }
        }
        throw lastError ?: IOException("All DoT servers failed")
    }

    private fun queryDotServer(
        rawDnsQuery: ByteArray,
        serverIp: String,
        dotHost: String,
        dotPort: Int
    ): ByteArray {
        val targetIp = parseIpv4Literal(serverIp) ?: throw IOException("DoT server must be an IPv4 literal")
        val rawSocket = Socket()
        try {
            protectTcpSocket(rawSocket)
            rawSocket.connect(InetSocketAddress(targetIp, dotPort), 3500)
            rawSocket.soTimeout = 3500

            val sslFactory = SSLSocketFactory.getDefault() as SSLSocketFactory
            val sslSocket = sslFactory.createSocket(rawSocket, dotHost, dotPort, true) as SSLSocket
            sslSocket.use { tls ->
                tls.startHandshake()
                if (!HttpsURLConnection.getDefaultHostnameVerifier().verify(dotHost, tls.session)) {
                    throw SecurityException("DoT TLS certificate hostname verification failed for $dotHost")
                }

                val out = DataOutputStream(tls.outputStream)
                val input = DataInputStream(tls.inputStream)
                out.writeShort(rawDnsQuery.size)
                out.write(rawDnsQuery)
                out.flush()

                val responseLen = input.readUnsignedShort()
                if (responseLen < 12) throw IOException("Invalid DoT response length: $responseLen")
                val responseBuf = ByteArray(responseLen)
                input.readFully(responseBuf)
                return validateUpstreamResponse(rawDnsQuery, responseBuf, allowTruncated = false)
            }
        } finally {
            runCatching { rawSocket.close() }
        }
    }

    /**
     * Protected UDP port 53 query with automatic TCP upgrade when TC=1 is returned.
     */
    fun queryUdpOrTcp(
        query: DnsPacketCodec.ParsedDnsQuery,
        config: DnsResolverConfig
    ): ByteArray {
        val servers = listOf(config.activePrimaryIpv4, config.activeSecondaryIpv4)
            .filter { parseIpv4Literal(it) != null }
            .distinct()
        var lastError: Exception? = null

        for (serverIp in servers) {
            try {
                val udpResponse = querySingleUdpServer(query.rawPayload, serverIp)
                val flags = ((udpResponse[2].toInt() and 0xFF) shl 8) or (udpResponse[3].toInt() and 0xFF)
                if ((flags and 0x0200) != 0) {
                    return querySingleTcpServer(query.rawPayload, serverIp)
                }
                return udpResponse
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                lastError = e
            }
        }
        throw lastError ?: IOException("All upstream UDP/TCP DNS servers failed")
    }

    private fun querySingleUdpServer(rawDnsQuery: ByteArray, serverIp: String): ByteArray {
        val address = parseIpv4Literal(serverIp) ?: throw IOException("DNS server must be an IPv4 literal")
        DatagramSocket().use { socket ->
            protectDatagramSocket(socket)
            socket.soTimeout = 2500
            socket.connect(InetSocketAddress(address, 53))
            if (rawDnsQuery.size > 1232) throw IOException("UDP DNS query exceeds safe EDNS0 size")
            val requestPacket = DatagramPacket(rawDnsQuery, rawDnsQuery.size, address, 53)
            socket.send(requestPacket)

            val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(3)
            while (true) {
                val remainingMs = TimeUnit.NANOSECONDS.toMillis(deadline - System.nanoTime())
                if (remainingMs <= 0L) throw IOException("Timed out waiting for upstream UDP DNS response")
                socket.soTimeout = remainingMs.coerceAtLeast(1).toInt().coerceAtMost(2500)
                val receiveBuf = ByteArray(65535)
                val responsePacket = DatagramPacket(receiveBuf, receiveBuf.size)
                socket.receive(responsePacket)
                if (responsePacket.address != address || responsePacket.port != 53) {
                    throw IOException("UDP DNS response came from an unexpected endpoint")
                }
                if (responsePacket.length < 12) continue
                val response = receiveBuf.copyOfRange(0, responsePacket.length)
                val matchesTxId = (response[0].toInt() and 0xFF) == (rawDnsQuery[0].toInt() and 0xFF) &&
                    (response[1].toInt() and 0xFF) == (rawDnsQuery[1].toInt() and 0xFF)
                if (!matchesTxId) continue
                return validateUpstreamResponse(
                    rawDnsQuery,
                    response,
                    allowTruncated = true,
                    maxResponseBytes = MAX_UNFRAGMENTED_UDP_RESPONSE_BYTES
                )
            }
        }
    }

    fun querySingleTcpServer(rawDnsQuery: ByteArray, serverIp: String): ByteArray {
        val address = parseIpv4Literal(serverIp) ?: throw IOException("DNS server must be an IPv4 literal")
        Socket().use { socket ->
            protectTcpSocket(socket)
            socket.connect(InetSocketAddress(address, 53), 3000)
            socket.soTimeout = 3000
            val out = DataOutputStream(socket.getOutputStream())
            val input = DataInputStream(socket.getInputStream())
            out.writeShort(rawDnsQuery.size)
            out.write(rawDnsQuery)
            out.flush()
            val len = input.readUnsignedShort()
            if (len < 12) throw IOException("Short TCP DNS response: $len")
            val buf = ByteArray(len)
            input.readFully(buf)
            return validateUpstreamResponse(rawDnsQuery, buf, allowTruncated = false)
        }
    }

    private fun resolveHostnameViaProtectedDns(hostname: String, config: DnsResolverConfig): List<InetAddress> {
        if (!DomainUtils.isValidHostname(hostname)) throw UnknownHostException("Invalid DoH hostname: $hostname")
        val servers = listOf(config.activePrimaryIpv4, config.activeSecondaryIpv4)
            .filter { parseIpv4Literal(it) != null }
            .distinct()
        if (servers.isEmpty()) throw UnknownHostException("No bootstrap DNS server configured for $hostname")

        val rawQuery = buildBootstrapQuery(hostname)
        var lastError: Exception? = null
        for (server in servers) {
            var response: ByteArray? = null
            try {
                val udpResponse = querySingleUdpServer(rawQuery, server)
                val flags = ((udpResponse[2].toInt() and 0xFF) shl 8) or (udpResponse[3].toInt() and 0xFF)
                response = if ((flags and 0x0200) != 0) {
                    querySingleTcpServer(rawQuery, server)
                } else {
                    udpResponse
                }
                val addresses = extractIpv4Addresses(rawQuery, response)
                if (addresses.isNotEmpty()) return addresses
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                lastError = e
            }
            if (response == null) {
                try {
                    return extractIpv4Addresses(rawQuery, querySingleTcpServer(rawQuery, server))
                } catch (e: CancellationException) {
                    throw e
                } catch (_: Exception) {
                    // Try the next configured bootstrap server.
                }
            }
        }
        throw UnknownHostException("Could not bootstrap $hostname: ${lastError?.message ?: "no A records"}")
    }

    private fun buildBootstrapQuery(hostname: String): ByteArray {
        val out = ByteArrayOutputStream(64 + hostname.length)
        val txId = BOOTSTRAP_TRANSACTION_ID.getAndIncrement() and 0xFFFF
        writeU16(out, txId)
        writeU16(out, 0x0100) // RD=1
        writeU16(out, 1) // QDCOUNT
        writeU16(out, 0)
        writeU16(out, 0)
        writeU16(out, 0)
        for (label in hostname.split('.')) {
            val bytes = label.toByteArray(Charsets.US_ASCII)
            if (bytes.isEmpty() || bytes.size > 63 || bytes.any { (it.toInt() and 0xFF) !in 0x21..0x7E }) {
                throw UnknownHostException("Invalid label in DoH hostname: $hostname")
            }
            out.write(bytes.size)
            out.write(bytes)
        }
        out.write(0)
        writeU16(out, DnsPacketCodec.TYPE_A)
        writeU16(out, DnsPacketCodec.CLASS_IN)
        return out.toByteArray()
    }

    private fun extractIpv4Addresses(rawQuery: ByteArray, response: ByteArray): List<InetAddress> {
        val query = DnsPacketCodec.parseQuery(rawQuery)
            ?: throw IOException("Malformed bootstrap DNS query")
        val result = DnsResponseValidator.validate(
            response = response,
            expectedTxId = query.transactionId,
            questionName = query.questionDomain,
            questionType = query.qType,
            questionClass = query.qClass
        )
        if (!result.accepted) throw IOException("Bootstrap DNS response rejected: ${result.details}")
        return result.answers.filter { it.type == DnsPacketCodec.TYPE_A }
            .mapNotNull { answer -> runCatching { InetAddress.getByName(answer.data) }.getOrNull() }
    }

    private fun parseIpv4Literal(rawIp: String): InetAddress? {
        if (!DomainUtils.isIpv4Literal(rawIp.trim())) return null
        return runCatching { InetAddress.getByName(rawIp.trim()) }.getOrNull()
    }

    private fun writeU16(out: ByteArrayOutputStream, value: Int) {
        out.write((value ushr 8) and 0xFF)
        out.write(value and 0xFF)
    }

    companion object {
        private val DNS_MESSAGE_MEDIA_TYPE = "application/dns-message".toMediaType()
        private val BOOTSTRAP_TRANSACTION_ID = AtomicInteger(0x4A00)
        private const val MAX_UNFRAGMENTED_UDP_RESPONSE_BYTES = 4096
    }
}
