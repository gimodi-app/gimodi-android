package app.gimodi.android.identity

import java.io.ByteArrayOutputStream
import java.util.Date
import org.bouncycastle.bcpg.ArmoredOutputStream
import org.bouncycastle.bcpg.HashAlgorithmTags
import org.bouncycastle.openpgp.PGPPublicKeyRing
import org.bouncycastle.openpgp.PGPSecretKey
import org.bouncycastle.openpgp.PGPSecretKeyRing
import org.bouncycastle.openpgp.PGPSignature
import org.bouncycastle.openpgp.PGPSignatureGenerator
import org.bouncycastle.openpgp.PGPSignatureSubpacketGenerator
import org.bouncycastle.openpgp.operator.bc.BcPGPContentSignerBuilder
import org.pgpainless.PGPainless

/**
 * OpenPGP operations needed by the client. Keys are compatible with the desktop client
 * (openpgp.js `ecc` / `curve25519Legacy`: EdDSA primary key + cv25519 ECDH subkey, v4).
 */
object PgpKeys {
    const val AUTH_CONTEXT = "gimodi-auth-v1"

    fun generate(name: String): PGPSecretKeyRing = PGPainless.generateKeyRing().simpleEcKeyRing(name)

    fun readSecretKeys(armored: String): PGPSecretKeyRing =
        PGPainless.readKeyRing().secretKeyRing(armored) ?: throw IllegalArgumentException("Kein privater Schlüssel gefunden")

    fun armorSecret(keys: PGPSecretKeyRing): String = PGPainless.asciiArmor(keys)

    fun armorPublic(keys: PGPSecretKeyRing): String = PGPainless.asciiArmor(PGPainless.extractCertificate(keys))

    fun publicKeyRing(keys: PGPSecretKeyRing): PGPPublicKeyRing = PGPainless.extractCertificate(keys)

    /** Lowercase hex fingerprint of the primary key, as used by the server and desktop client. */
    fun fingerprint(keys: PGPSecretKeyRing): String =
        keys.publicKey.fingerprint.joinToString("") { "%02x".format(it) }

    /** Payload a client signs to prove key ownership (must match gimodi-server src/auth/identity-proof.js). */
    fun proofPayload(nonce: String, host: String): ByteArray {
        var normalized = host.trim().lowercase()
        if (normalized.endsWith(":443")) normalized = normalized.removeSuffix(":443")
        return "$AUTH_CONTEXT\n$nonce\n$normalized".toByteArray(Charsets.UTF_8)
    }

    /** Creates an armored, detached binary-document signature over [payload]. */
    fun signDetached(keys: PGPSecretKeyRing, payload: ByteArray, now: Date = Date()): String {
        val signingKey = signingKey(keys)
        val privateKey = signingKey.extractPrivateKey(null)
            ?: throw IllegalStateException("Der private Schlüssel ist passwortgeschützt")
        val generator = PGPSignatureGenerator(
            BcPGPContentSignerBuilder(signingKey.publicKey.algorithm, HashAlgorithmTags.SHA512),
            signingKey.publicKey,
        )
        generator.init(PGPSignature.BINARY_DOCUMENT, privateKey)
        val subpackets = PGPSignatureSubpacketGenerator().apply {
            setSignatureCreationTime(false, now)
            setIssuerFingerprint(false, signingKey)
            setIssuerKeyID(false, signingKey.keyID)
        }
        generator.setHashedSubpackets(subpackets.generate())
        generator.update(payload)
        val signature = generator.generate()
        val out = ByteArrayOutputStream()
        ArmoredOutputStream(out).use { signature.encode(it) }
        return out.toString(Charsets.UTF_8.name())
    }

    private fun signingKey(keys: PGPSecretKeyRing): PGPSecretKey {
        val primary = keys.secretKey
        if (primary.isSigningKey) return primary
        return keys.secretKeys.asSequence().firstOrNull { it.isSigningKey }
            ?: throw IllegalStateException("Kein Signaturschlüssel vorhanden")
    }
}
