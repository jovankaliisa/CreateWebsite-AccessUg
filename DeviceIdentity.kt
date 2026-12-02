package com.proca.launcher.device

import android.content.Context
import androidx.security.crypto.EncryptedSharedPreferences
import androidx.security.crypto.MasterKey
import android.os.Build
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import com.proca.launcher.data.ProcaConfig
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONObject
import java.math.BigInteger
import java.net.URLEncoder
import java.security.KeyPair
import java.security.KeyPairGenerator
import java.security.KeyStore
import java.security.MessageDigest
import java.security.Signature
import java.security.interfaces.ECPublicKey
import java.security.spec.ECGenParameterSpec
import java.util.Base64
import java.util.concurrent.TimeUnit

class DeviceIdentity(private val context: Context) {
    private val alias = "proca-device-signing-key-v1"
    private val client = OkHttpClient.Builder().callTimeout(30, TimeUnit.SECONDS).build()
    private val media = "application/json; charset=utf-8".toMediaType()
    private val prefs = EncryptedSharedPreferences.create(
        context,
        "proca_device_secure",
        MasterKey.Builder(context).setKeyScheme(MasterKey.KeyScheme.AES256_GCM).build(),
        EncryptedSharedPreferences.PrefKeyEncryptionScheme.AES256_SIV,
        EncryptedSharedPreferences.PrefValueEncryptionScheme.AES256_GCM
    )

    private fun keyStore(): KeyStore = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
    private fun getOrCreateKey(): KeyPair {
        val ks = keyStore()
        val privateKey = ks.getKey(alias, null) as? java.security.PrivateKey
        val publicKey = ks.getCertificate(alias)?.publicKey
        if (privateKey != null && publicKey != null) return KeyPair(publicKey, privateKey)
        val generator = KeyPairGenerator.getInstance(KeyProperties.KEY_ALGORITHM_EC, "AndroidKeyStore")
        fun builder() = KeyGenParameterSpec.Builder(alias, KeyProperties.PURPOSE_SIGN or KeyProperties.PURPOSE_VERIFY)
            .setAlgorithmParameterSpec(ECGenParameterSpec("secp256r1"))
            .setDigests(KeyProperties.DIGEST_SHA256)
            .setUserAuthenticationRequired(false)
        if (Build.VERSION.SDK_INT >= 28) {
            try {
                generator.initialize(builder().setIsStrongBoxBacked(true).build())
                val pair = generator.generateKeyPair()
                prefs.edit().putBoolean("strongbox_backed", true).apply()
                return pair
            } catch (_: Exception) { /* StrongBox is optional; retry with the device Android Keystore. */ }
        }
        generator.initialize(builder().build())
        prefs.edit().putBoolean("strongbox_backed", false).apply()
        return generator.generateKeyPair()
    }

    private fun sign(message: ByteArray): ByteArray {
        val key = getOrCreateKey()
        return Signature.getInstance("SHA256withECDSA").run { initSign(key.private); update(message); sign() }
    }
    private fun b64(bytes: ByteArray) = Base64.getEncoder().encodeToString(bytes)
    private fun unsigned32(n: BigInteger): ByteArray {
        val raw = n.toByteArray().let { if (it.size == 33 && it[0] == 0.toByte()) it.copyOfRange(1, 33) else it }
        return ByteArray(32).also { out -> System.arraycopy(raw, maxOf(0, raw.size - 32), out, maxOf(0, 32 - raw.size), minOf(32, raw.size)) }
    }
    private fun publicJwk(): JSONObject {
        val pub = getOrCreateKey().public as ECPublicKey
        return JSONObject().put("kty", "EC").put("crv", "P-256")
            .put("x", Base64.getUrlEncoder().withoutPadding().encodeToString(unsigned32(pub.w.affineX)))
            .put("y", Base64.getUrlEncoder().withoutPadding().encodeToString(unsigned32(pub.w.affineY)))
    }
    private fun post(path: String, body: JSONObject, bearer: String? = null): JSONObject {
        val builder = Request.Builder().url(ProcaConfig.SUPABASE_URL + path)
            .header("apikey", ProcaConfig.SUPABASE_ANON_KEY).header("Content-Type", "application/json")
            .post(body.toString().toRequestBody(media))
        if (bearer != null) builder.header("Authorization", "Bearer $bearer")
        client.newCall(builder.build()).execute().use { response ->
            val raw = response.body?.string().orEmpty()
            val data = runCatching { JSONObject(raw) }.getOrElse { JSONObject() }
            if (!response.isSuccessful) {
                val err = data.optString("message").ifBlank { data.optString("error").ifBlank { data.optJSONObject("error")?.optString("message").orEmpty() } }
                throw IllegalStateException(err.ifBlank { "PROCA device request failed (${response.code})" })
            }
            return data
        }
    }

    suspend fun enroll(token: String, label: String): JSONObject = withContext(Dispatchers.IO) {
        require(token.trim().length >= 16) { "The school enrollment token must contain at least 16 characters." }
        val public = getOrCreateKey().public as ECPublicKey
        val jwk = publicJwk()
        val timestamp = System.currentTimeMillis()
        val tokenHash = MessageDigest.getInstance("SHA-256").digest(token.toByteArray()).joinToString("") { "%02x".format(it) }
        val proof = "proca-enroll:${tokenHash.take(16)}:$timestamp"
        val payload = JSONObject()
            .put("enroll_token", token)
            .put("public_key_jwk", jwk)
            .put("public_key_spki", b64(public.encoded))
            .put("strongbox_backed", prefs.getBoolean("strongbox_backed", false))
            .put("label", label)
            .put("model", Build.MODEL.take(120))
            .put("manufacturer", Build.MANUFACTURER)
            .put("os_version", "Android ${Build.VERSION.RELEASE} (API ${Build.VERSION.SDK_INT})")
            .put("app_version", ProcaConfig.APP_VERSION)
            .put("proof_timestamp", timestamp)
            .put("proof_signature", b64(sign(proof.toByteArray())))
        post("/functions/v1/enroll-device", payload)
    }

    suspend fun accessToken(deviceId: String, force: Boolean = false): String = withContext(Dispatchers.IO) {
        val cached = prefs.getString("device_access_token", "").orEmpty()
        val expiry = prefs.getLong("device_access_expiry", 0L)
        if (!force && cached.isNotBlank() && expiry > System.currentTimeMillis() + 30_000) return@withContext cached
        val challenge = post("/functions/v1/device-token", JSONObject().put("action", "challenge").put("device_id", deviceId))
        val nonce = challenge.optString("nonce")
        val challengeToken = challenge.optString("challenge_token")
        if (nonce.isBlank() || challengeToken.isBlank()) throw IllegalStateException("PROCA did not return a valid device challenge.")
        val exchange = post("/functions/v1/device-token", JSONObject()
            .put("action", "exchange").put("device_id", deviceId)
            .put("challenge_token", challengeToken).put("signature", b64(sign(nonce.toByteArray()))))
        val access = exchange.optString("access_token")
        if (access.isBlank()) throw IllegalStateException("PROCA did not issue a device access token.")
        val expires = System.currentTimeMillis() + exchange.optLong("expires_in", 600) * 1000
        prefs.edit().putString("device_access_token", access).putLong("device_access_expiry", expires).apply()
        access
    }

    fun clear() {
        prefs.edit().clear().apply()
        runCatching { keyStore().deleteEntry(alias) }
    }
}
