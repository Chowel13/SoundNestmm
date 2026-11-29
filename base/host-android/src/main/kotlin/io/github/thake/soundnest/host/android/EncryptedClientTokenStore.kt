/* SPDX-License-Identifier: GPL-3.0-only */
package io.github.thake.soundnest.host.android

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import io.github.thake.soundnest.spotify.gql.ClientTokenStore
import java.io.File
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/**
 * File-backed [ClientTokenStore] persisting client tokens per device ID and encrypting
 * Spotify web OAuth tokens at rest using Android Keystore AES-256-GCM.
 *
 * Extracted from [SoundNestRuntime] for SRP.
 */
internal class EncryptedClientTokenStore(
    private val baseDir: File,
    private val keyProvider: () -> SecretKey? = ::defaultAndroidKeystoreKey,
    private val encodeBase64: (ByteArray) -> String = { Base64.encodeToString(it, Base64.NO_WRAP) },
    private val decodeBase64: (String) -> ByteArray = { Base64.decode(it, Base64.NO_WRAP) },
) : ClientTokenStore {

    constructor(context: Context) : this(File(context.filesDir, "spotify"))

    private fun file(id: String): File =
        File(baseDir, "client-token-" + id.filter { it.isLetterOrDigit() || it == '-' })

    internal fun encrypt(plain: String): String {
        if (plain.isEmpty()) return ""
        val key = keyProvider() ?: return plain
        return runCatching {
            val cipher = Cipher.getInstance("AES/GCM/NoPadding")
            cipher.init(Cipher.ENCRYPT_MODE, key)
            val iv = cipher.iv
            val ct = cipher.doFinal(plain.toByteArray(Charsets.UTF_8))
            val packed = ByteArray(1 + iv.size + ct.size)
            packed[0] = iv.size.toByte()
            System.arraycopy(iv, 0, packed, 1, iv.size)
            System.arraycopy(ct, 0, packed, 1 + iv.size, ct.size)
            ENC_PREFIX + encodeBase64(packed)
        }.getOrDefault(plain)
    }

    internal fun decrypt(stored: String): String? {
        if (!stored.startsWith(ENC_PREFIX)) return stored
        val key = keyProvider() ?: return null
        return runCatching {
            val packed = decodeBase64(stored.removePrefix(ENC_PREFIX))
            if (packed.size < 14) return null
            val ivLen = packed[0].toInt() and 0xFF
            if (ivLen < 12 || packed.size <= 1 + ivLen) return null
            val iv = packed.copyOfRange(1, 1 + ivLen)
            val ct = packed.copyOfRange(1 + ivLen, packed.size)
            val cipher = Cipher.getInstance("AES/GCM/NoPadding")
            cipher.init(Cipher.DECRYPT_MODE, key, GCMParameterSpec(128, iv))
            String(cipher.doFinal(ct), Charsets.UTF_8)
        }.getOrNull()
    }

    override fun load(deviceId: String): String? = runCatching {
        file(deviceId).readText()
    }.getOrNull()

    override fun save(deviceId: String, text: String) {
        writeAtomically(file(deviceId), text)
    }

    override fun loadWebToken(deviceId: String): String? = runCatching {
        decrypt(file("$deviceId-web").readText())
    }.getOrNull()

    override fun saveWebToken(deviceId: String, text: String) {
        writeAtomically(file("$deviceId-web"), encrypt(text))
    }

    private fun writeAtomically(target: File, text: String) {
        runCatching {
            target.parentFile?.mkdirs()
            val tmp = File(target.path + ".tmp")
            tmp.writeText(text)
            tmp.renameTo(target)
        }
    }

    companion object {
        private const val KEY_ALIAS = "soundnest_spotify_web_token"
        private const val ENC_PREFIX = "enc:v1:"

        private fun defaultAndroidKeystoreKey(): SecretKey? = runCatching {
            val ks = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
            (ks.getKey(KEY_ALIAS, null) as? SecretKey) ?: run {
                val kg = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore")
                kg.init(
                    KeyGenParameterSpec.Builder(
                        KEY_ALIAS,
                        KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT,
                    )
                        .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                        .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                        .setKeySize(256)
                        .build(),
                )
                kg.generateKey()
            }
        }.getOrNull()
    }
}
