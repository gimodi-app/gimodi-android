package app.gimodi.android.net

import java.security.KeyStore
import java.security.MessageDigest
import java.security.cert.CertificateException
import java.security.cert.X509Certificate
import javax.net.ssl.HostnameVerifier
import javax.net.ssl.SSLContext
import javax.net.ssl.SSLSocketFactory
import javax.net.ssl.TrustManagerFactory
import javax.net.ssl.X509TrustManager
import okhttp3.OkHttpClient
import okhttp3.internal.tls.OkHostnameVerifier

/** Thrown when the server presents a certificate that is neither CA-trusted nor pinned yet. */
class UnknownCertificateException(val sha256: String, val subject: String) :
    CertificateException("Unknown server certificate $sha256")

/** Thrown when the server presents a certificate that differs from the pinned one. */
class CertificateChangedException(val sha256: String, val pinned: String) :
    CertificateException("Server certificate changed: $sha256 (expected $pinned)")

fun X509Certificate.sha256Fingerprint(): String =
    MessageDigest.getInstance("SHA-256").digest(encoded).joinToString(":") { "%02X".format(it) }

/**
 * Trust-on-first-use certificate trust:
 * - with a pin, only the pinned leaf certificate is accepted (hostname is not checked, the pin is the identity);
 * - without a pin, CA-trusted certificates pass, anything else raises [UnknownCertificateException]
 *   so the UI can ask the user to trust the fingerprint.
 */
class PinningTrustManager(private val pinnedSha256: String?) : X509TrustManager {
    private val systemTrustManager: X509TrustManager = TrustManagerFactory
        .getInstance(TrustManagerFactory.getDefaultAlgorithm())
        .apply { init(null as KeyStore?) }
        .trustManagers.filterIsInstance<X509TrustManager>().first()

    override fun checkServerTrusted(chain: Array<out X509Certificate>, authType: String) {
        val leaf = chain.firstOrNull() ?: throw CertificateException("Empty certificate chain")
        val fingerprint = leaf.sha256Fingerprint()
        if (pinnedSha256 != null) {
            if (!fingerprint.equals(pinnedSha256, ignoreCase = true)) {
                throw CertificateChangedException(fingerprint, pinnedSha256)
            }
            return
        }
        try {
            systemTrustManager.checkServerTrusted(chain, authType)
        } catch (_: CertificateException) {
            throw UnknownCertificateException(fingerprint, leaf.subjectX500Principal.name)
        }
    }

    override fun checkClientTrusted(chain: Array<out X509Certificate>, authType: String) =
        throw CertificateException("Client certificates are not supported")

    override fun getAcceptedIssuers(): Array<X509Certificate> = systemTrustManager.acceptedIssuers

    fun hostnameVerifier(): HostnameVerifier = HostnameVerifier { hostname, session ->
        if (pinnedSha256 != null) {
            val leaf = session.peerCertificates.firstOrNull() as? X509Certificate
            leaf != null && leaf.sha256Fingerprint().equals(pinnedSha256, ignoreCase = true)
        } else {
            OkHostnameVerifier.verify(hostname, session)
        }
    }

    fun socketFactory(): SSLSocketFactory =
        SSLContext.getInstance("TLS").apply { init(null, arrayOf(this@PinningTrustManager), null) }.socketFactory
}

/** Builds an OkHttp client that trusts the server according to [pinnedSha256]. */
fun OkHttpClient.Builder.trustServer(pinnedSha256: String?): OkHttpClient.Builder {
    val trustManager = PinningTrustManager(pinnedSha256)
    return sslSocketFactory(trustManager.socketFactory(), trustManager)
        .hostnameVerifier(trustManager.hostnameVerifier())
}

/** Finds a certificate trust problem in an exception's cause chain. */
fun Throwable.findCertificateProblem(): CertificateException? {
    var current: Throwable? = this
    while (current != null) {
        if (current is UnknownCertificateException || current is CertificateChangedException) return current as CertificateException
        current = current.cause
    }
    return null
}
