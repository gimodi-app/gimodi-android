package app.gimodi.android.identity

import android.content.Context
import app.gimodi.android.core.GimodiJson
import app.gimodi.android.data.SecretCipher
import java.io.File
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import org.bouncycastle.openpgp.PGPSecretKeyRing

/** Public part of the device identity. */
data class Identity(val name: String, val fingerprint: String, val publicKeyArmored: String, val createdAt: Long)

/** Identity file format shared with the desktop client (`*.gimodi-identity`). */
@Serializable
data class IdentityExport(
    val name: String,
    val fingerprint: String,
    val publicKeyArmored: String,
    val privateKeyArmored: String,
    val createdAt: Long? = null,
)

@Serializable
private data class StoredIdentity(
    val name: String,
    val fingerprint: String,
    val publicKeyArmored: String,
    val encryptedPrivateKey: String,
    val createdAt: Long,
)

/** Holds the single OpenPGP identity of this device; the private key is encrypted with the Android Keystore. */
class IdentityStore(context: Context) {
    private val file = File(context.filesDir, "identity.json")
    private val _identity = MutableStateFlow<Identity?>(null)
    val identity: StateFlow<Identity?> = _identity.asStateFlow()

    @Volatile private var secretKeys: PGPSecretKeyRing? = null

    init {
        load()?.let { _identity.value = it.toIdentity() }
    }

    suspend fun create(name: String): Identity = withContext(Dispatchers.Default) {
        val keys = PgpKeys.generate(name.trim())
        save(name.trim(), keys, System.currentTimeMillis())
    }

    /** Imports a desktop `.gimodi-identity` file. */
    suspend fun import(json: String): Identity = withContext(Dispatchers.Default) {
        val data = try {
            GimodiJson.decodeFromString(IdentityExport.serializer(), json)
        } catch (e: Exception) {
            throw IllegalArgumentException("Ungültige Identitätsdatei")
        }
        val keys = PgpKeys.readSecretKeys(data.privateKeyArmored)
        val fingerprint = PgpKeys.fingerprint(keys)
        require(fingerprint.equals(data.fingerprint, ignoreCase = true)) { "Fingerprint stimmt nicht überein – Datei beschädigt?" }
        save(data.name, keys, data.createdAt ?: System.currentTimeMillis())
    }

    /** Exports the identity in the desktop file format (contains the unencrypted private key). */
    suspend fun export(): String = withContext(Dispatchers.Default) {
        val stored = load() ?: throw IllegalStateException("Keine Identität vorhanden")
        val export = IdentityExport(
            name = stored.name,
            fingerprint = stored.fingerprint,
            publicKeyArmored = stored.publicKeyArmored,
            privateKeyArmored = SecretCipher.decrypt(stored.encryptedPrivateKey),
            createdAt = stored.createdAt,
        )
        GimodiJson.encodeToString(IdentityExport.serializer(), export)
    }

    fun delete() {
        file.delete()
        secretKeys = null
        _identity.value = null
    }

    /** Signs an authentication challenge for [host]. */
    suspend fun signProof(nonce: String, host: String): String = withContext(Dispatchers.Default) {
        PgpKeys.signDetached(loadSecretKeys(), PgpKeys.proofPayload(nonce, host))
    }

    private fun loadSecretKeys(): PGPSecretKeyRing {
        secretKeys?.let { return it }
        val stored = load() ?: throw IllegalStateException("Keine Identität vorhanden")
        return PgpKeys.readSecretKeys(SecretCipher.decrypt(stored.encryptedPrivateKey)).also { secretKeys = it }
    }

    private fun save(name: String, keys: PGPSecretKeyRing, createdAt: Long): Identity {
        val stored = StoredIdentity(
            name = name,
            fingerprint = PgpKeys.fingerprint(keys),
            publicKeyArmored = PgpKeys.armorPublic(keys),
            encryptedPrivateKey = SecretCipher.encrypt(PgpKeys.armorSecret(keys)),
            createdAt = createdAt,
        )
        val tmp = File(file.parentFile, "${file.name}.tmp")
        tmp.writeText(GimodiJson.encodeToString(StoredIdentity.serializer(), stored))
        tmp.renameTo(file)
        secretKeys = keys
        return stored.toIdentity().also { _identity.value = it }
    }

    private fun load(): StoredIdentity? = try {
        if (file.exists()) GimodiJson.decodeFromString(StoredIdentity.serializer(), file.readText()) else null
    } catch (_: Exception) {
        null
    }

    private fun StoredIdentity.toIdentity() = Identity(name, fingerprint, publicKeyArmored, createdAt)
}
