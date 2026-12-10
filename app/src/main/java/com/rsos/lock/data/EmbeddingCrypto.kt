package com.rsos.lock.data

import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

interface EmbeddingCipher {
    fun encrypt(embedding: FloatArray): ByteArray
    fun decrypt(payload: ByteArray): FloatArray
}

object EmbeddingSerialization {

    fun floatsToBytes(values: FloatArray): ByteArray {
        val buffer = ByteBuffer.allocate(values.size * Float.SIZE_BYTES)
            .order(ByteOrder.LITTLE_ENDIAN)
        for (value in values) {
            buffer.putFloat(value)
        }
        return buffer.array()
    }

    fun bytesToFloats(bytes: ByteArray): FloatArray {
        require(bytes.size % Float.SIZE_BYTES == 0) {
            "Corrupted embedding payload length: ${bytes.size}"
        }
        val buffer = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)
        val count = bytes.size / Float.SIZE_BYTES
        return FloatArray(count) { buffer.float }
    }
}

/**
 * Encrypts serialized face embeddings with an application-private Android Keystore
 * AES-256-GCM key before persisting them in Room.
 */
class AndroidKeystoreEmbeddingCipher : EmbeddingCipher {

    override fun encrypt(embedding: FloatArray): ByteArray {
        val plaintext = EmbeddingSerialization.floatsToBytes(embedding)
        val cipher = Cipher.getInstance(TRANSFORMATION)
        cipher.init(Cipher.ENCRYPT_MODE, getOrCreateKey())
        val iv = cipher.iv
        val ciphertext = cipher.doFinal(plaintext)

        return ByteBuffer.allocate(2 + iv.size + ciphertext.size)
            .put(FORMAT_VERSION)
            .put(iv.size.toByte())
            .put(iv)
            .put(ciphertext)
            .array()
    }

    override fun decrypt(payload: ByteArray): FloatArray {
        require(payload.size > 2) { "Encrypted embedding payload too short" }
        val buffer = ByteBuffer.wrap(payload)
        val version = buffer.get()
        require(version == FORMAT_VERSION) { "Unsupported embedding cipher version: $version" }
        val ivLength = buffer.get().toInt() and 0xFF
        require(ivLength in 12..16 && buffer.remaining() > ivLength) {
            "Invalid embedding IV length: $ivLength"
        }
        val iv = ByteArray(ivLength)
        buffer.get(iv)
        val ciphertext = ByteArray(buffer.remaining())
        buffer.get(ciphertext)

        val cipher = Cipher.getInstance(TRANSFORMATION)
        cipher.init(Cipher.DECRYPT_MODE, getOrCreateKey(), GCMParameterSpec(GCM_TAG_BITS, iv))
        val plaintext = cipher.doFinal(ciphertext)
        return EmbeddingSerialization.bytesToFloats(plaintext)
    }

    private fun getOrCreateKey(): SecretKey {
        val keyStore = KeyStore.getInstance(ANDROID_KEYSTORE).apply { load(null) }
        val existing = keyStore.getKey(KEY_ALIAS, null) as? SecretKey
        if (existing != null) return existing

        synchronized(KEY_LOCK) {
            val recheck = keyStore.getKey(KEY_ALIAS, null) as? SecretKey
            if (recheck != null) return recheck

            val generator = KeyGenerator.getInstance(
                KeyProperties.KEY_ALGORITHM_AES,
                ANDROID_KEYSTORE
            )
            val spec = KeyGenParameterSpec.Builder(
                KEY_ALIAS,
                KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT
            )
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                .setKeySize(256)
                .setRandomizedEncryptionRequired(true)
                .build()
            generator.init(spec)
            return generator.generateKey()
        }
    }

    companion object {
        private const val ANDROID_KEYSTORE = "AndroidKeyStore"
        private const val KEY_ALIAS = "rsos_face_embedding_aes_v1"
        private const val TRANSFORMATION = "AES/GCM/NoPadding"
        private const val FORMAT_VERSION: Byte = 1
        private const val GCM_TAG_BITS = 128
        private val KEY_LOCK = Any()
    }
}
