/*
 * Copyright (c) 2026 Haven
 *
 * SPDX-License-Identifier: AGPL-3.0-only
 */

package io.element.android.libraries.matrix.impl.media

import android.util.Base64
import com.google.common.truth.Truth.assertThat
import io.element.android.libraries.matrix.api.media.MediaSource
import org.json.JSONObject
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import java.security.MessageDigest
import javax.crypto.Cipher
import javax.crypto.spec.IvParameterSpec
import javax.crypto.spec.SecretKeySpec

/** Haven: encrypted media that Social once stored undecrypted is decrypted when it's loaded. */
@RunWith(RobolectricTestRunner::class)
class HavenUndecryptedMediaTest {
    @get:Rule
    val temporaryFolder = TemporaryFolder()

    private val plain = "a picture".repeat(100).toByteArray()
    private val aesKey = ByteArray(32) { it.toByte() }
    private val aesIv = ByteArray(16) { (it * 3).toByte() }
    private val encrypted = Cipher.getInstance("AES/CTR/NoPadding").run {
        init(Cipher.ENCRYPT_MODE, SecretKeySpec(aesKey, "AES"), IvParameterSpec(aesIv))
        doFinal(plain)
    }

    /** An encrypted attachment's source, as in an event's `file`. */
    private val encryptedSource = MediaSource(
        url = "mxc://server.org/media",
        json = JSONObject().put(
            "file",
            JSONObject()
                .put("url", "mxc://server.org/media")
                .put(
                    "key",
                    JSONObject().put("kty", "oct").put("alg", "A256CTR")
                        .put("k", Base64.encodeToString(aesKey, Base64.URL_SAFE or Base64.NO_PADDING or Base64.NO_WRAP)),
                )
                .put("iv", Base64.encodeToString(aesIv, Base64.NO_WRAP))
                .put("hashes", JSONObject().put("sha256", Base64.encodeToString(MessageDigest.getInstance("SHA-256").digest(encrypted), Base64.NO_WRAP)))
                .put("v", "v2"),
        ).toString(),
    )

    @Test
    fun `a stored copy that wasn't decrypted is decrypted`() {
        assertThat(HavenUndecryptedMedia.fix(encryptedSource, encrypted)).isEqualTo(plain)
    }

    @Test
    fun `media that was decrypted is left as it is`() {
        assertThat(HavenUndecryptedMedia.fix(encryptedSource, plain)).isEqualTo(plain)
    }

    @Test
    fun `media that isn't encrypted is left as it is`() {
        val source = MediaSource(url = "mxc://server.org/media", json = null)
        assertThat(HavenUndecryptedMedia.fix(source, encrypted)).isEqualTo(encrypted)
    }

    @Test
    fun `a file that wasn't decrypted is decrypted in place`() {
        val file = temporaryFolder.newFile().apply { writeBytes(encrypted) }
        HavenUndecryptedMedia.fix(encryptedSource, file)
        assertThat(file.readBytes()).isEqualTo(plain)

        // Done again, it's left as it is
        HavenUndecryptedMedia.fix(encryptedSource, file)
        assertThat(file.readBytes()).isEqualTo(plain)
    }
}
