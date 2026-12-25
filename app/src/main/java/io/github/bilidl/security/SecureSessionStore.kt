package io.github.bilidl.security

import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyInfo
import android.security.keystore.KeyProperties
import android.util.Base64
import org.json.JSONObject
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.SecretKeyFactory
import javax.crypto.spec.GCMParameterSpec

data class StoredAccountSession(
    val cookieHeader: String,
    val uid: String,
    val userName: String,
    val vipLabel: String,
    val savedAtMs: Long,
) {
    val hasSessdata: Boolean
        get() = cookieHeader.contains("SESSDATA=", ignoreCase = false)
}

object SecureSessionStore {
    private const val KEYSTORE_PROVIDER = "AndroidKeyStore"
    private const val KEY_ALIAS = "bilidl_session_aes256_gcm_v1"
    private const val PREFS_NAME = "bilidl_secure_vault"
    private const val KEY_PAYLOAD = "session_v1"
    private const val TRANSFORMATION = "AES/GCM/NoPadding"
    private const val GCM_TAG_BITS = 128
    private const val WIRE_PREFIX = "v1"
    private val AAD_BYTES = "io.github.bilidl:session:v1".toByteArray(Charsets.UTF_8)

    fun save(context: Context, session: StoredAccountSession) {
        val json = JSONObject().apply {
            put("cookie", session.cookieHeader)
            put("uid", session.uid)
            put("uname", session.userName)
            put("vip", session.vipLabel)
            put("savedAt", session.savedAtMs)
        }.toString()

        val key = getOrCreateSecretKey(context)
        val encrypted = encryptWithKey(json.toByteArray(Charsets.UTF_8), key)
        val wire = "$WIRE_PREFIX:" +
            Base64.encodeToString(encrypted.iv, Base64.NO_WRAP) + ":" +
            Base64.encodeToString(encrypted.ciphertext, Base64.NO_WRAP)

        context.applicationContext
            .getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .edit()
            .putString(KEY_PAYLOAD, wire)
            .commit()
    }

    fun load(context: Context): StoredAccountSession? {
        val wire = context.applicationContext
            .getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .getString(KEY_PAYLOAD, null)
            ?.takeIf { it.isNotBlank() }
            ?: return null

        return runCatching {
            val parts = wire.split(':')
            if (parts.size != 3 || parts[0] != WIRE_PREFIX) return null
            val iv = Base64.decode(parts[1], Base64.NO_WRAP)
            val ciphertext = Base64.decode(parts[2], Base64.NO_WRAP)
            val key = getExistingSecretKey() ?: return null
            val plainBytes = decryptWithKey(EncryptedPayload(iv, ciphertext), key)
            val obj = JSONObject(String(plainBytes, Charsets.UTF_8))
            val cookie = obj.optString("cookie").trim()
            if (cookie.isBlank()) return null
            StoredAccountSession(
                cookieHeader = cookie,
                uid = obj.optString("uid"),
                userName = obj.optString("uname"),
                vipLabel = obj.optString("vip"),
                savedAtMs = obj.optLong("savedAt", 0L),
            )
        }.getOrNull()
    }

    fun clear(context: Context) {
        context.applicationContext
            .getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .edit()
            .clear()
            .commit()
        runCatching {
            val ks = KeyStore.getInstance(KEYSTORE_PROVIDER).apply { load(null) }
            if (ks.containsAlias(KEY_ALIAS)) {
                ks.deleteEntry(KEY_ALIAS)
            }
        }
    }

    fun securityLevelLabel(context: Context): String {
        return runCatching {
            val key = getExistingSecretKey() ?: getOrCreateSecretKey(context)
            val factory = SecretKeyFactory.getInstance(key.algorithm, KEYSTORE_PROVIDER)
            val info = factory.getKeySpec(key, KeyInfo::class.java) as KeyInfo
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                when (info.securityLevel) {
                    KeyProperties.SECURITY_LEVEL_STRONGBOX -> "StrongBox 硬件安全芯片 · AES-256-GCM"
                    KeyProperties.SECURITY_LEVEL_TRUSTED_ENVIRONMENT -> "TEE 硬件安全环境 · AES-256-GCM"
                    else -> "Android Keystore · AES-256-GCM"
                }
            } else {
                @Suppress("DEPRECATION")
                if (info.isInsideSecureHardware) {
                    "硬件安全环境 · AES-256-GCM"
                } else {
                    "Android Keystore · AES-256-GCM"
                }
            }
        }.getOrDefault("Android Keystore · AES-256-GCM")
    }

    internal data class EncryptedPayload(
        val iv: ByteArray,
        val ciphertext: ByteArray,
    )

    internal fun encryptWithKey(plaintext: ByteArray, key: SecretKey): EncryptedPayload {
        val cipher = Cipher.getInstance(TRANSFORMATION)
        cipher.init(Cipher.ENCRYPT_MODE, key)
        cipher.updateAAD(AAD_BYTES)
        val ciphertext = cipher.doFinal(plaintext)
        return EncryptedPayload(iv = cipher.iv, ciphertext = ciphertext)
    }

    internal fun decryptWithKey(payload: EncryptedPayload, key: SecretKey): ByteArray {
        val cipher = Cipher.getInstance(TRANSFORMATION)
        cipher.init(Cipher.DECRYPT_MODE, key, GCMParameterSpec(GCM_TAG_BITS, payload.iv))
        cipher.updateAAD(AAD_BYTES)
        return cipher.doFinal(payload.ciphertext)
    }

    private fun getExistingSecretKey(): SecretKey? {
        val ks = KeyStore.getInstance(KEYSTORE_PROVIDER).apply { load(null) }
        return ks.getKey(KEY_ALIAS, null) as? SecretKey
    }

    private fun getOrCreateSecretKey(context: Context): SecretKey {
        getExistingSecretKey()?.let { return it }

        val hasStrongBox = Build.VERSION.SDK_INT >= Build.VERSION_CODES.P &&
            context.packageManager.hasSystemFeature(PackageManager.FEATURE_STRONGBOX_KEYSTORE)

        if (hasStrongBox) {
            val strongBoxKey = runCatching { generateKey(useStrongBox = true) }.getOrNull()
            if (strongBoxKey != null) return strongBoxKey
        }
        return generateKey(useStrongBox = false)
    }

    private fun generateKey(useStrongBox: Boolean): SecretKey {
        val keyGenerator = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, KEYSTORE_PROVIDER)
        val builder = KeyGenParameterSpec.Builder(
            KEY_ALIAS,
            KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT,
        )
            .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
            .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
            .setKeySize(256)
            .setRandomizedEncryptionRequired(true)

        if (useStrongBox && Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            builder.setIsStrongBoxBacked(true)
        }
        keyGenerator.init(builder.build())
        return keyGenerator.generateKey()
    }
}
