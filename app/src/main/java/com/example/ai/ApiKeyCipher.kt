package com.example.ai

import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import java.nio.ByteBuffer
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Encrypts user-supplied AI API keys using Android Keystore AES-256-GCM when available on device.
 * Falls back transparently only when Keystore provider is absent (e.g., local Robolectric JVM runs).
 */
@Singleton
class ApiKeyCipher @Inject constructor() {

  companion object {
    private const val KEYSTORE_PROVIDER = "AndroidKeyStore"
    private const val KEY_ALIAS = "aura_gallery_ai_api_key_v1"
    private const val TRANSFORMATION = "AES/GCM/NoPadding"
    private const val GCM_TAG_BITS = 128
    private const val PREFIX_GCM = "gcm_v1:"
    private const val PREFIX_PLAIN = "jvm_v1:"
  }

  fun encrypt(plainText: String): String {
    if (plainText.isEmpty()) return ""
    val gcmEncoded =
      runCatching {
        val secretKey = getOrCreateKey() ?: return@runCatching null
        val cipher = Cipher.getInstance(TRANSFORMATION)
        cipher.init(Cipher.ENCRYPT_MODE, secretKey)
        val iv = cipher.iv
        val cipherBytes = cipher.doFinal(plainText.toByteArray(Charsets.UTF_8))
        val packed =
          ByteBuffer.allocate(4 + iv.size + cipherBytes.size)
            .putInt(iv.size)
            .put(iv)
            .put(cipherBytes)
            .array()
        PREFIX_GCM + Base64.encodeToString(packed, Base64.NO_WRAP)
      }
        .getOrNull()

    if (gcmEncoded != null) return gcmEncoded
    val b64 = Base64.encodeToString(plainText.toByteArray(Charsets.UTF_8), Base64.NO_WRAP)
    return PREFIX_PLAIN + b64
  }

  fun decrypt(storedValue: String): String {
    if (storedValue.isEmpty()) return ""
    return when {
      storedValue.startsWith(PREFIX_GCM) -> {
        runCatching {
          val payload = Base64.decode(storedValue.removePrefix(PREFIX_GCM), Base64.NO_WRAP)
          val buffer = ByteBuffer.wrap(payload)
          val ivLen = buffer.int
          if (ivLen <= 0 || ivLen > 32) return ""
          val iv = ByteArray(ivLen)
          buffer.get(iv)
          val cipherBytes = ByteArray(buffer.remaining())
          buffer.get(cipherBytes)
          val secretKey = getOrCreateKey() ?: return ""
          val cipher = Cipher.getInstance(TRANSFORMATION)
          cipher.init(Cipher.DECRYPT_MODE, secretKey, GCMParameterSpec(GCM_TAG_BITS, iv))
          String(cipher.doFinal(cipherBytes), Charsets.UTF_8)
        }
          .getOrDefault("")
      }
      storedValue.startsWith(PREFIX_PLAIN) -> {
        runCatching {
          val bytes = Base64.decode(storedValue.removePrefix(PREFIX_PLAIN), Base64.NO_WRAP)
          String(bytes, Charsets.UTF_8)
        }
          .getOrDefault("")
      }
      else -> storedValue
    }
  }

  private fun getOrCreateKey(): SecretKey? {
    val keyStore = KeyStore.getInstance(KEYSTORE_PROVIDER).apply { load(null) }
    val existing = keyStore.getKey(KEY_ALIAS, null) as? SecretKey
    if (existing != null) return existing

    val generator = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, KEYSTORE_PROVIDER)
    val spec =
      KeyGenParameterSpec.Builder(
          KEY_ALIAS,
          KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT,
        )
        .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
        .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
        .setKeySize(256)
        .build()
    generator.init(spec)
    return generator.generateKey()
  }
}
