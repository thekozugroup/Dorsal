package dev.dorsal.agent

import okhttp3.Dns
import okhttp3.HttpUrl
import okhttp3.OkHttpClient
import java.io.IOException
import java.io.InterruptedIOException
import java.net.ConnectException
import java.net.Inet4Address
import java.net.NoRouteToHostException
import java.net.Proxy
import java.net.UnknownHostException
import java.security.cert.CertificateException
import java.util.concurrent.TimeUnit
import javax.net.SocketFactory
import javax.net.ssl.SSLException
import javax.net.ssl.SSLHandshakeException
import javax.net.ssl.SSLPeerUnverifiedException

/** Android supplies a network-scoped resolver and socket factory together. The JVM
 * implementation uses the caller's resolver, including in the local model probe. */
internal fun interface PrivateNetwork {
    fun current(): VpnRoute?
}

internal class VpnRoute(val resolver: Dns, val sockets: SocketFactory, domains: String?) {
    // Only offer a unique MagicDNS search domain advertised by this VPN. An endpoint
    // change always needs a tap, so credentials never follow a name suggestion.
    val suffix = domains?.lowercase()?.split(Regex("[,\\s]+"))
        ?.map { it.trimEnd('.') }?.filter { tailnetSuffix.matches(it) }?.distinct()?.singleOrNull()
}

private val tailnetSuffix = Regex("[a-z0-9](?:[a-z0-9-]{0,61}[a-z0-9])?\\.ts\\.net")
private val shortName = Regex("[a-z0-9](?:[a-z0-9-]{0,61}[a-z0-9])?")
internal val String.machineName get() =
    shortName.matches(this) && any { it in 'a'..'z' } && this != "localhost"

internal fun String.tailnetAddress(): Boolean {
    if (startsWith("fd7a:115c:a1e0:")) return true // HttpUrl has already parsed the IPv6 address.
    val parts = split('.')
    return parts.size == 4 && parts[0] == "100" && parts[1].toIntOrNull() in 64..127 &&
        parts.all { it.toIntOrNull() in 0..255 && it.toInt().toString() == it }
}

internal val HttpUrl.isPrivateEndpoint: Boolean
    get() = host.machineName || host.endsWith(".ts.net") || host.tailnetAddress()

// Local HTTPS servers can also present a private certificate. Keep their
// connections on the phone, even when a VPN advertises a DNS search domain.
internal val HttpUrl.canVerifyLeaf: Boolean
    get() = isHttps && (isPrivateEndpoint || host == "127.0.0.1" || host == "localhost")

private class TailnetRequired : IOException()

internal class EndpointRoute(
    private val target: HttpUrl,
    private val vpn: VpnRoute?,
) {
    val suggestedHost = vpn?.suffix?.takeIf { target.host.machineName }?.let { target.host + "." + it }

    /** Keep the typed URL for Host, SNI, TLS and API requests. Never bind the rest of
     * the process (including the updater and other providers) to this network. */
    fun client(base: OkHttpClient, pin: ServerCertificate?, inference: Boolean = false): OkHttpClient {
        if (pin != null && !pin.matches(target)) throw SSLPeerUnverifiedException("Endpoint changed")
        if (target.isHttps && !target.canVerifyLeaf) return base
        // A phone or private GPU may need to load model weights on first use.
        // Allow more time for its response, but keep the short connect timeout
        // and a finite deadline.
        val seconds = if (inference) 60L else 25L
        val builder = base.newBuilder().proxy(Proxy.NO_PROXY)
            .readTimeout(seconds, TimeUnit.SECONDS)
            .callTimeout(seconds + 5, TimeUnit.SECONDS)
        if (!target.isHttps && target.host != "127.0.0.1" && vpn == null) throw TailnetRequired()
        if (vpn != null) {
            builder.socketFactory(vpn.sockets)
            builder.dns(object : Dns {
                private fun resolve(hostname: String) = try {
                    val addresses = vpn.resolver.lookup(hostname)
                    // VPN DNS can also return public or LAN addresses. Never send
                    // HTTP credentials there, even when a short name resolves.
                    (if (target.isHttps) addresses else addresses.filter { it.hostAddress?.tailnetAddress() == true })
                        .ifEmpty { throw UnknownHostException() }
                } catch (e: RuntimeException) {
                    // A withdrawn or restricted Android Network can fail inside
                    // OkHttp's worker. Dns must report failures as IOExceptions.
                    throw UnknownHostException("Private DNS unavailable").apply { initCause(e) }
                }

                override fun lookup(hostname: String) = try {
                    resolve(hostname)
                } catch (failure: UnknownHostException) {
                    if (hostname != target.host || suggestedHost == null || failure.cause is SecurityException)
                        throw failure
                    resolve(suggestedHost)
                }.sortedByDescending { it is Inet4Address }
            })
        }
        if (pin != null) builder.usePrivateCertificate(target, pin)
        return builder.build()
    }
}

internal fun HttpUrl.route(network: PrivateNetwork?): EndpointRoute {
    val vpn = try {
        if (isPrivateEndpoint) network?.current() else null
    } catch (e: RuntimeException) {
        if (e is java.util.concurrent.CancellationException) throw e
        // A VPN switch can invalidate the active network between the handle
        // lookup and reading DNS properties. Retry with a fresh handle later.
        throw IOException("Private network unavailable", e)
    }
    return EndpointRoute(this, vpn)
}

internal fun IOException.invalidCertificate(): Boolean =
    this is SSLPeerUnverifiedException || (this is SSLHandshakeException &&
        generateSequence<Throwable>(this) { it.cause }.take(8).any { it is CertificateException })

// Never put a raw provider reply, branch address, certificate subject or network
// exception in either chat history or an error label.
internal fun IOException.endpointHint(privateHost: Boolean, pinned: Boolean, lookup: Boolean = true): String {
    val vpn = if (privateHost) " Check Tailscale and the server port." else " Check the server and port."
    return when {
        this is TailnetRequired -> "Connect Tailscale and include Dorsal in the VPN to use HTTP."
        invalidCertificate() && pinned ->
            "The saved certificate changed or expired. Check with the server owner before forgetting it in Settings."
        invalidCertificate() && privateHost ->
            "Android couldn’t verify the certificate. Try the full .ts.net name or verify your server’s certificate."
        invalidCertificate() -> "Check the server’s HTTPS certificate and name."
        this is UnknownHostException -> if (privateHost)
            "Couldn’t find the server. Check Tailscale and MagicDNS, or use its full .ts.net name."
            else "Couldn’t find the server. Check the name and DNS settings."
        this is SSLException -> "The HTTPS connection failed. Check that this port serves HTTPS." +
            if (privateHost) " With Tailscale Serve, use its full .ts.net URL." else ""
        this is NoRouteToHostException || this is ConnectException -> "Couldn’t connect." + vpn
        this is InterruptedIOException -> (if (lookup) "Model search timed out." else "Custom timed out.") +
            if (privateHost) vpn else " Retry or enter an ID."
        privateHost -> "Couldn’t reach the server. Check Tailscale, the port and the full .ts.net name."
        else -> "Couldn’t reach the server." + vpn
    }
}
