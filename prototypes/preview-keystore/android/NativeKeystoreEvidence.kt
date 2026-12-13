package com.alroy.pointify.community.firebase

import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyInfo
import android.security.keystore.KeyProperties
import java.security.KeyFactory
import java.security.KeyPairGenerator
import java.security.KeyStore
import java.security.Signature
import java.security.cert.X509Certificate
import java.security.spec.ECGenParameterSpec
import java.util.UUID
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext

/**
 * Unmounted prototype. Construct only for an explicit Preview privacy action.
 * Local availability is not authoritative hardware or app-identity evidence.
 */
internal class NativeKeystoreEvidence(
    private val keys: AttemptKeys = AndroidAttemptKeys,
    private val freshAlias: () -> String = { "pointify-preview-attest-${UUID.randomUUID()}" },
) : PreviewChallengeAttestor {
    override suspend fun attest(challenge: String): String? = withContext(Dispatchers.IO) {
        if (!CHALLENGE.matches(challenge)) return@withContext null
        val nonce = challenge.toByteArray(Charsets.US_ASCII)
        val alias = freshAlias()
        val context = currentCoroutineContext()
        var removed: Boolean
        val evidence = try {
            context.ensureActive()
            val certs = keys.createHardwareSigningKey(alias, nonce) ?: return@withContext null
            context.ensureActive()
            if (!KeystoreEnvelopeWriter.fitsBeforeSigning(certs)) return@withContext null
            val proof = keys.sign(alias, DOMAIN + nonce) ?: return@withContext null
            context.ensureActive()
            KeystoreEnvelopeWriter.encode(certs, proof)
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            null
        } finally {
            // Blocking cleanup on IO still runs on a cancelled coroutine. Never retain a handle.
            removed = try {
                keys.remove(alias)
            } catch (_: Exception) {
                false
            }
        }
        evidence.takeIf { removed }
    }

    private companion object {
        val CHALLENGE = Regex("[A-Za-z0-9_-]{43}")
        val DOMAIN = "pointify-preview-keystore-possession-v1\u0000".toByteArray(Charsets.US_ASCII)
    }
}

internal interface AttemptKeys {
    // Null means unsupported, software-backed or unavailable. No fallback.
    fun createHardwareSigningKey(alias: String, challenge: ByteArray): List<ByteArray>?
    fun sign(alias: String, bytes: ByteArray): ByteArray?
    fun remove(alias: String): Boolean
}

@Suppress("DEPRECATION") // KeyInfo.isInsideSecureHardware is available on all supported Android releases.
private object AndroidAttemptKeys : AttemptKeys {
    override fun createHardwareSigningKey(alias: String, challenge: ByteArray): List<ByteArray>? {
        val params = KeyGenParameterSpec.Builder(alias, KeyProperties.PURPOSE_SIGN)
            .setAlgorithmParameterSpec(ECGenParameterSpec("secp256r1"))
            .setDigests(KeyProperties.DIGEST_SHA256)
            .setAttestationChallenge(challenge)
            .build()
        val pair = KeyPairGenerator.getInstance(KeyProperties.KEY_ALGORITHM_EC, STORE).run {
            initialize(params)
            generateKeyPair()
        }
        val info = KeyFactory.getInstance(pair.private.algorithm, STORE)
            .getKeySpec(pair.private, KeyInfo::class.java)
        if (!info.isInsideSecureHardware || pair.private.encoded != null) return null
        val chain = store().getCertificateChain(alias) ?: return null
        if (chain.size !in 3..6 || chain.first().publicKey != pair.public) return null
        return chain.map { (it as? X509Certificate ?: return null).encoded }
    }

    override fun sign(alias: String, bytes: ByteArray): ByteArray? {
        val entry = store().getEntry(alias, null) as? KeyStore.PrivateKeyEntry ?: return null
        return Signature.getInstance("SHA256withECDSA").run {
            initSign(entry.privateKey)
            update(bytes)
            sign()
        }
    }

    override fun remove(alias: String): Boolean = store().run {
        deleteEntry(alias)
        !containsAlias(alias)
    }

    private fun store(): KeyStore = KeyStore.getInstance(STORE).apply { load(null) }

    private const val STORE = "AndroidKeyStore"
}
