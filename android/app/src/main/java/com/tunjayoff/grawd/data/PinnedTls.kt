package com.tunjayoff.grawd.data

import android.annotation.SuppressLint
import okhttp3.OkHttpClient
import java.security.MessageDigest
import java.security.cert.CertificateException
import java.security.cert.X509Certificate
import java.util.Base64
import javax.net.ssl.HostnameVerifier
import javax.net.ssl.SSLContext
import javax.net.ssl.X509TrustManager

/** SHA-256 of the certificate's public key, in the format printed by the daemon. */
fun publicKeyPin(certificate: X509Certificate): String =
    Base64.getUrlEncoder().withoutPadding()
        .encodeToString(MessageDigest.getInstance("SHA-256").digest(certificate.publicKey.encoded))

/**
 * Trusts exactly one key: the one confirmed while pairing. The workstation has no public name and its
 * addresses change, so neither certificate authorities nor host names can identify it.
 */
@SuppressLint("CustomX509TrustManager") // Stricter than the platform check, not laxer
private class PinnedTrustManager(private val pin: String) : X509TrustManager {
    fun matches(certificate: X509Certificate): Boolean =
        isValidPin(pin) && MessageDigest.isEqual(publicKeyPin(certificate).toByteArray(), pin.toByteArray())

    override fun checkServerTrusted(chain: Array<out X509Certificate>?, authType: String?) {
        val leaf = chain?.firstOrNull() ?: throw CertificateException("Server sent no certificate")
        if (!matches(leaf)) throw UntrustedWorkstationException()
    }

    override fun checkClientTrusted(chain: Array<out X509Certificate>?, authType: String?) =
        throw CertificateException("Client certificates are not used")

    override fun getAcceptedIssuers(): Array<X509Certificate> = emptyArray()
}

/** Something answered, but it is not the workstation this phone was paired with. */
class UntrustedWorkstationException : CertificateException("Workstation fingerprint does not match")

fun Throwable.isUntrustedWorkstation(): Boolean =
    generateSequence(this) { it.cause }.take(8).any { it is UntrustedWorkstationException }

fun OkHttpClient.Builder.pinnedTo(pin: String): OkHttpClient.Builder {
    val trustManager = PinnedTrustManager(pin)
    val context = SSLContext.getInstance("TLS").apply { init(null, arrayOf(trustManager), null) }
    return sslSocketFactory(context.socketFactory, trustManager)
        .hostnameVerifier(HostnameVerifier { _, session ->
            (session.peerCertificates.firstOrNull() as? X509Certificate)?.let(trustManager::matches) == true
        })
}
