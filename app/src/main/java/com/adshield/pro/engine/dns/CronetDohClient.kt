package com.adshield.pro.engine.dns

import android.content.Context
import org.chromium.net.CronetEngine
import org.chromium.net.CronetException
import org.chromium.net.UploadDataProviders
import org.chromium.net.UrlRequest
import org.chromium.net.UrlResponseInfo
import java.io.ByteArrayOutputStream
import java.nio.ByteBuffer
import java.util.concurrent.CompletableFuture
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

/**
 * RFC 8484 DNS-over-HTTPS client built on Cronet, which speaks HTTP/3 (QUIC) when the server supports it.
 *
 * Cronet opens its own sockets in this app's UID. The VPN already excludes this package from the tunnel,
 * so these queries never loop back through the DNS filter.
 */
class CronetDohClient(context: Context) {

    private val executor: ExecutorService = Executors.newCachedThreadPool { runnable ->
        Thread(runnable, "adshield-doh3").apply { isDaemon = true }
    }

    private val engine: CronetEngine by lazy {
        CronetEngine.Builder(context.applicationContext)
            .enableHttp2(true)
            .enableQuic(true)
            .apply {
                // Known providers speak HTTP/3 on UDP 443, so skip the TCP round trip that would otherwise
                // be needed to learn the Alt-Svc advertisement.
                KNOWN_DOH_HOSTS.forEach { host -> addQuicHint(host, 443, 443) }
            }
            .build()
    }

    /** Sends one DNS query over DoH and returns the wire-format response. Throws on any failure. */
    fun query(rawDnsQuery: ByteArray, dohUrl: String, timeoutMs: Long = 4000L): ByteArray {
        require(dohUrl.startsWith("https://", ignoreCase = true)) { "DoH endpoint must use https://" }

        val result = CompletableFuture<ByteArray>()
        val body = ByteArrayOutputStream()

        val callback = object : UrlRequest.Callback() {
            override fun onRedirectReceived(request: UrlRequest, info: UrlResponseInfo, newLocationUrl: String) {
                // Redirects could move the query to an unvetted host, so refuse them.
                request.cancel()
                result.completeExceptionally(IllegalStateException("DoH redirect rejected"))
            }

            override fun onResponseStarted(request: UrlRequest, info: UrlResponseInfo) {
                if (info.httpStatusCode !in 200..299) {
                    request.cancel()
                    result.completeExceptionally(IllegalStateException("DoH HTTP ${info.httpStatusCode}"))
                    return
                }
                request.read(ByteBuffer.allocateDirect(READ_BUFFER_BYTES))
            }

            override fun onReadCompleted(request: UrlRequest, info: UrlResponseInfo, buffer: ByteBuffer) {
                buffer.flip()
                val chunk = ByteArray(buffer.remaining())
                buffer.get(chunk)
                body.write(chunk)
                if (body.size() > MAX_RESPONSE_BYTES) {
                    request.cancel()
                    result.completeExceptionally(IllegalStateException("DoH response too large"))
                    return
                }
                buffer.clear()
                request.read(buffer)
            }

            override fun onSucceeded(request: UrlRequest, info: UrlResponseInfo) {
                val bytes = body.toByteArray()
                if (bytes.size < 12) {
                    result.completeExceptionally(IllegalStateException("Truncated DoH DNS message (${bytes.size} bytes)"))
                } else {
                    result.complete(bytes)
                }
            }

            override fun onFailed(request: UrlRequest, info: UrlResponseInfo?, error: CronetException) {
                result.completeExceptionally(error)
            }

            override fun onCanceled(request: UrlRequest, info: UrlResponseInfo?) {
                result.completeExceptionally(IllegalStateException("DoH request canceled"))
            }
        }

        val request = engine.newUrlRequestBuilder(dohUrl, callback, executor)
            .setHttpMethod("POST")
            .addHeader("Content-Type", "application/dns-message")
            .addHeader("Accept", "application/dns-message")
            .setUploadDataProvider(UploadDataProviders.create(rawDnsQuery), executor)
            .build()
        request.start()

        try {
            return result.get(timeoutMs, TimeUnit.MILLISECONDS)
        } catch (t: Throwable) {
            request.cancel()
            throw t
        }
    }

    companion object {
        private const val READ_BUFFER_BYTES = 16 * 1024
        private const val MAX_RESPONSE_BYTES = 65_535

        private val KNOWN_DOH_HOSTS = listOf(
            "cloudflare-dns.com",
            "dns.quad9.net",
            "unfiltered.adguard-dns.com",
            "dns.google",
            "freedns.controld.com"
        )
    }
}
