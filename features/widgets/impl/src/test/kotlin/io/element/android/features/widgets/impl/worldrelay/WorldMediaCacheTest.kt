/*
 * Copyright (c) 2026 Haven
 *
 * SPDX-License-Identifier: AGPL-3.0-only
 */

package io.element.android.features.widgets.impl.worldrelay

import com.google.common.truth.Truth.assertThat
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class WorldMediaCacheTest {
    @get:Rule
    val folder = TemporaryFolder()

    private var now = 1_000_000_000_000L
    private val directory by lazy { File(folder.root, "media") }

    private fun WorldMediaCache.put(key: String, bytes: ByteArray, type: String = "image/png", max: Long = 1000) = put(key, type, bytes.inputStream(), max)

    private fun bytesOf(media: Media?) = media?.let { ByteArray(it.size.toInt()).also { bytes -> media.readInto(bytes, 0) } }

    @Test
    fun `keeps files whole, with their type`() {
        val cache = WorldMediaCache(directory) { now }
        assertThat(cache.get("a")).isNull()
        assertThat(bytesOf(cache.put("a", byteArrayOf(1, 2, 3), "model/gltf-binary"))).isEqualTo(byteArrayOf(1, 2, 3))
        assertThat(bytesOf(cache.get("a"))).isEqualTo(byteArrayOf(1, 2, 3))
        assertThat(cache.get("a")!!.type).isEqualTo("model/gltf-binary")
        assertThat(cache.get("b")).isNull()
        directory.listFiles()!!.single().writeBytes(byteArrayOf(0))
        assertThat(cache.get("a")).isNull()
    }

    @Test
    fun `makes room by those least lately used, and keeps none that's too big`() {
        val cache = WorldMediaCache(directory, maxBytes = 420) { now }
        for (key in listOf("a", "b", "c")) {
            cache.put(key, ByteArray(90))
            now += 100_000
        }
        cache.get("a")
        now += 100_000
        for (key in listOf("d", "e")) {
            cache.put(key, ByteArray(90))
            now += 100_000
        }
        assertThat(cache.get("a")).isNotNull()
        assertThat(cache.get("b")).isNull()
        assertThat(cache.get("e")).isNotNull()
        assertThat(cache.put("big", ByteArray(200), max = 199)).isNull()
        assertThat(cache.get("big")).isNull()
        // Ones just had may be waiting to be handed over
        for (key in listOf("f", "g", "h", "i", "j")) cache.put(key, ByteArray(90))
        for (key in listOf("f", "g", "h", "i", "j")) assertThat(cache.get(key)).isNotNull()
    }
}
