/*
 * Copyright (c) 2026 Haven
 *
 * SPDX-License-Identifier: AGPL-3.0-only
 */

package io.element.android.features.widgets.impl.worldrelay

import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.security.MessageDigest
import java.util.UUID

private const val KEPT_FOR_MS = 60_000L
private const val TYPE_MAX = 255

/**
 * Worlds' files, kept so that going back to one doesn't download it all again, and so that they're never in memory but one at
 * a time. Media never changes under its address. Those least lately used make way once there's more than [maxBytes], but not
 * ones just had, which may be waiting to be handed over. In [directory], which is the session's and goes with it.
 */
internal class WorldMediaCache(
    private val directory: File,
    private val maxBytes: Long = 256L * 1024 * 1024,
    private val now: () -> Long = System::currentTimeMillis,
) {
    @Synchronized
    fun get(key: String): Media? {
        val file = fileOf(key)
        if (!file.isFile) return null
        return try {
            file.setLastModified(now())
            read(file)
        } catch (_: IOException) {
            file.delete()
            null
        }
    }

    /** Keeps what [source] has, if that's no more than [max]: null when it's more. */
    fun put(key: String, type: String, source: InputStream, max: Long): Media? {
        directory.mkdirs()
        val part = File(directory, "${UUID.randomUUID()}.part")
        try {
            var size = 0L
            DataOutputStream(part.outputStream().buffered()).use { output ->
                output.writeUTF(type.filter { it in ' '..'~' }.take(TYPE_MAX))
                val buffer = ByteArray(64 * 1024)
                while (true) {
                    val n = source.read(buffer)
                    if (n < 0) break
                    size += n
                    if (size > max) return null
                    output.write(buffer, 0, n)
                }
            }
            return synchronized(this) {
                val file = fileOf(key)
                if (!part.renameTo(file)) throw IOException("Couldn't keep a file")
                file.setLastModified(now())
                makeRoom()
                read(file)
            }
        } finally {
            part.delete()
        }
    }

    private fun read(file: File): Media = file.inputStream().use { input ->
        val type = DataInputStream(input).readUTF()
        val start = 2L + type.toByteArray().size
        Media(file, type, file.length() - start, start)
    }

    private fun makeRoom() {
        val files = directory.listFiles().orEmpty().sortedBy { it.lastModified() }
        var left = files.sumOf { it.length() }
        for (file in files) {
            if (left <= maxBytes || now() - file.lastModified() < KEPT_FOR_MS) return
            left -= file.length()
            file.delete()
        }
    }

    private fun fileOf(key: String): File =
        File(directory, MessageDigest.getInstance("SHA-256").digest(key.toByteArray()).joinToString("") { "%02x".format(it) })
}
