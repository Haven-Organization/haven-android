/*
 * Copyright (c) 2026 Haven
 *
 * SPDX-License-Identifier: AGPL-3.0-only
 */

package io.element.android.libraries.matrix.impl.media

import android.util.Base64
import io.element.android.libraries.core.extensions.runCatchingExceptions
import io.element.android.libraries.matrix.api.media.MediaSource
import org.json.JSONObject
import timber.log.Timber
import java.io.File
import java.security.MessageDigest
import javax.crypto.Cipher
import javax.crypto.spec.IvParameterSpec
import javax.crypto.spec.SecretKeySpec

/**
 * Social used to load encrypted media as if it wasn't encrypted, which left undecrypted copies in the SDK's media store.
 * The store finds media by its URL alone, so those copies are what it still returns for the encrypted media, in Social and
 * in chat. They are recognized by the hash of the encrypted file, and decrypted here.
 */
internal object HavenUndecryptedMedia {
    /** The media store keeps no larger files (see the retention policy in RustMatrixClientFactory). */
    private const val MAX_STORED_SIZE = 20L * 1024 * 1024

    /** [content] of [source], decrypted if it wasn't. */
    fun fix(source: MediaSource, content: ByteArray): ByteArray {
        if (content.size > MAX_STORED_SIZE) return content
        val file = encryptedFile(source) ?: return content
        return decryptIfNeeded(file, content) ?: content
    }

    /** Decrypts [file], a temporary copy of [source]'s media, in place if it wasn't. */
    fun fix(source: MediaSource, file: File) {
        if (file.length() > MAX_STORED_SIZE) return
        val encryptedFile = encryptedFile(source) ?: return
        decryptIfNeeded(encryptedFile, file.readBytes())?.let(file::writeBytes)
    }

    /** The `file` of an encrypted [source]. */
    private fun encryptedFile(source: MediaSource): JSONObject? = source.json
        ?.takeIf { it.contains("\"file\"") }
        ?.let { json -> runCatchingExceptions { JSONObject(json).optJSONObject("file") }.getOrNull() }

    private fun decryptIfNeeded(file: JSONObject, content: ByteArray): ByteArray? = runCatchingExceptions {
        val encryptedHash = Base64.decode(file.getJSONObject("hashes").getString("sha256"), Base64.DEFAULT)
        if (!MessageDigest.getInstance("SHA-256").digest(content).contentEquals(encryptedHash)) return@runCatchingExceptions null
        val key = Base64.decode(file.getJSONObject("key").getString("k"), Base64.URL_SAFE)
        val iv = Base64.decode(file.getString("iv"), Base64.DEFAULT)
        val cipher = Cipher.getInstance("AES/CTR/NoPadding")
        cipher.init(Cipher.DECRYPT_MODE, SecretKeySpec(key, "AES"), IvParameterSpec(iv))
        cipher.doFinal(content).also { Timber.i("Decrypted media that was stored undecrypted") }
    }.onFailure { Timber.w("Couldn't check media for being undecrypted: ${it.javaClass.simpleName}") }.getOrNull()
}
