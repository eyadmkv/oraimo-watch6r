package com.eyadmkv.watch6r

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/**
 * Keeps the website secret encrypted with an Android Keystore AES-GCM key. The key never leaves the
 * secure hardware/TEE; the file only holds IV + ciphertext. Old plain-text values are migrated once.
 */
object SecretStore {
    private const val ALIAS = "watch6r_secret_key"
    private const val PREFS = "watch6r_secure"
    private const val KEY_BLOB = "secret_blob"

    private fun key(): SecretKey {
        val ks = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        (ks.getKey(ALIAS, null) as? SecretKey)?.let { return it }
        val gen = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore")
        gen.init(
            KeyGenParameterSpec.Builder(ALIAS, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                .setKeySize(256)
                .build(),
        )
        return gen.generateKey()
    }

    fun encrypt(plain: String): String {
        val c = Cipher.getInstance("AES/GCM/NoPadding").apply { init(Cipher.ENCRYPT_MODE, key()) }
        val ct = c.doFinal(plain.toByteArray(Charsets.UTF_8))
        return Base64.encodeToString(c.iv + ct, Base64.NO_WRAP)
    }

    fun decrypt(blob: String): String {
        val raw = Base64.decode(blob, Base64.NO_WRAP)
        val c = Cipher.getInstance("AES/GCM/NoPadding")
            .apply { init(Cipher.DECRYPT_MODE, key(), GCMParameterSpec(128, raw, 0, 12)) }
        return String(c.doFinal(raw, 12, raw.size - 12), Charsets.UTF_8)
    }

    fun get(ctx: Context): String {
        val p = ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        val blob = p.getString(KEY_BLOB, null)
        if (blob != null) return runCatching { decrypt(blob) }.getOrDefault("")
        // One-time migration of the old plain-text secret.
        val old = ctx.getSharedPreferences("watch6r", Context.MODE_PRIVATE)
        val legacy = old.getString("secret", "").orEmpty()
        if (legacy.isNotBlank()) {
            set(ctx, legacy)
            old.edit().remove("secret").apply()
        }
        return legacy
    }

    fun set(ctx: Context, secret: String) {
        val p = ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        if (secret.isBlank()) p.edit().remove(KEY_BLOB).apply()
        else p.edit().putString(KEY_BLOB, encrypt(secret.trim())).apply()
    }
}
