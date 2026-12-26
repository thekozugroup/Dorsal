package dev.dorsal.agent

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import okhttp3.Call
import okhttp3.Callback
import okhttp3.HttpUrl
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import okio.ByteString.Companion.toByteString
import java.io.IOException
import java.security.GeneralSecurityException
import java.security.cert.CertificateException
import java.security.cert.X509Certificate
import java.util.concurrent.TimeUnit
import javax.net.ssl.SSLContext
import javax.net.ssl.X509TrustManager
import kotlin.coroutines.resume

/** An explicitly verified leaf, scoped to one normalized private endpoint. There
 * is no global CA change, and an approved server cannot authorize other servers. */
@ConsistentCopyVisibility
data class ServerCertificate internal constructor(internal val url: String, internal val sha256: String) {
    internal fun matches(target: HttpUrl): Boolean = target.canVerifyLeaf &&
        target.toString() == url && sha256.length == 64 && sha256.all { it in "0123456789abcdef" }

    internal val display get() = sha256.uppercase().chunked(2).chunked(8)
        .joinToString("\n") { it.joinToString(":") }

    override fun toString() = "ServerCertificate(private)"
}

private fun X509Certificate.fingerprint() = encoded.toByteString().sha256().hex()

/** In review mode every handshake is rejected. In approved mode the sole trust
 * anchor is the previously verified leaf itself, including its validity period. */
private class LeafTrust(private val approved: ServerCertificate? = null) : X509TrustManager {
    @Volatile var observed: X509Certificate? = null
        private set

    override fun getAcceptedIssuers(): Array<X509Certificate> = emptyArray()
    override fun checkClientTrusted(chain: Array<out X509Certificate>?, authType: String?) {
        throw CertificateException("Unexpected client certificate")
    }

    override fun checkServerTrusted(chain: Array<out X509Certificate>?, authType: String?) {
        val leaf = chain?.firstOrNull() ?: throw CertificateException("Missing server certificate")
        leaf.checkValidity()
        val purposes = leaf.extendedKeyUsage
        if (purposes != null && "1.3.6.1.5.5.7.3.1" !in purposes && "2.5.29.37.0" !in purposes)
            throw CertificateException("Certificate does not permit server authentication")
        if (approved == null) {
            observed = leaf
            throw CertificateException("Server identity requires review")
        }
        if (leaf.fingerprint() != approved.sha256) throw CertificateException("Server identity changed")
    }

    fun sockets() = try {
        SSLContext.getInstance("TLS").apply { init(null, arrayOf(this@LeafTrust), null) }.socketFactory
    } catch (e: GeneralSecurityException) {
        throw IOException("Could not initialize TLS", e)
    }
}

internal fun OkHttpClient.Builder.usePrivateCertificate(target: HttpUrl, pin: ServerCertificate) {
    require(pin.matches(target))
    val trust = LeafTrust(pin)
    sslSocketFactory(trust.sockets(), trust)
    // A private server may lack a public DNS certificate for its MagicDNS name.
    // Bind the exact reviewed certificate to the exact user-approved hostname.
    hostnameVerifier { host, session ->
        host == target.host && runCatching {
            val leaf = session.peerCertificates.first() as X509Certificate
            leaf.checkValidity()
            leaf.fingerprint() == pin.sha256
        }.getOrDefault(false)
    }
}

/** Read only a failed TLS handshake. No HTTP request, cookie or provider key can
 * reach the peer. Normal discovery and inference use the platform trust store
 * unless the user explicitly confirms this fingerprint in Settings. */
internal suspend fun reviewCertificate(client: OkHttpClient, target: HttpUrl): ServerCertificate? =
    withContext(Dispatchers.IO) {
        if (!target.canVerifyLeaf) return@withContext null
        val inspect = LeafTrust()
        val probe = client.newBuilder().apply {
            interceptors().clear()
            networkInterceptors().clear()
        }.sslSocketFactory(inspect.sockets(), inspect)
            .retryOnConnectionFailure(false)
            .callTimeout(5, TimeUnit.SECONDS)
            .addNetworkInterceptor { throw IOException("Certificate review only") }
            .build()
        val call = probe.newCall(Request.Builder().url(target).head().build())
        val leaf = suspendCancellableCoroutine<X509Certificate?> { pending ->
            pending.invokeOnCancellation { call.cancel() }
            call.enqueue(object : Callback {
                override fun onFailure(call: Call, e: IOException) = pending.resume(inspect.observed)
                override fun onResponse(call: Call, response: Response) {
                    response.close()
                    pending.resume(null)
                }
            })
        }
        leaf?.let { ServerCertificate(target.toString(), it.fingerprint()) }
    }
