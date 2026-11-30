/*
 * Copyright (c) 2026 Haven
 *
 * SPDX-License-Identifier: AGPL-3.0-only
 */

package io.element.android.features.widgets.impl.webxdc

import io.element.android.features.widgets.api.parseManifestName
import java.io.ByteArrayInputStream
import java.io.File
import java.io.InputStream
import java.security.MessageDigest
import java.util.zip.ZipFile

/*
 * Haven: webxdc games (https://webxdc.org), like Haven Desktop's (its utils/webxdc.ts): a game is a zip (.xdc) with an
 * index.html, shared as a file in a room. The names, limits and keys here are Desktop's, so a game, its moves and its
 * saves are the same on both.
 */

/** Moves (the spec's "updates"): events of this type referencing the game's file event. */
const val WEBXDC_UPDATE_EVENT_TYPE = "software.haven.webxdc.update"

/** Largest update a game may send, leaving room in a 64 KiB event for the rest of it. */
const val WEBXDC_MAX_UPDATE_SIZE = 48_000

/** Largest game Haven will open. */
const val WEBXDC_MAX_ARCHIVE_SIZE = 100L * 1024 * 1024

class WebxdcArchiveException(message: String) : Exception(message)

/** An unpacked game: its files (path to bytes), name, icon, and the key its saves are kept under. */
class WebxdcArchive(
    /** A hash of the file itself, so the same game shares one save wherever it's posted or forwarded. */
    val saveKey: String,
    val name: String?,
    val icon: ByteArray?,
    val iconMimeType: String?,
    private val files: Map<String, ByteArray>,
    /** Files served from elsewhere, as they're asked for (a Flash game's player). */
    private val extraFile: ((String) -> InputStream?)? = null,
) {
    /** A file of the game's, whole: its own files only. */
    fun file(path: String): ByteArray? = files[path]

    /** A file of the game's, or one served with it. */
    fun open(path: String): InputStream? = files[path]?.let(::ByteArrayInputStream) ?: extraFile?.invoke(path)

    /**
     * Whether the game keeps moves (sends updates), as far as its files say: whether any of its code names the function.
     * Not the webxdc.js some come with, which Haven's own takes the place of. Desktop's usesWebxdcMoves.
     */
    val usesMoves: Boolean by lazy {
        files.any { (path, bytes) -> path != "webxdc.js" && CODE_FILES.containsMatchIn(path) && bytes.contains(SEND_UPDATE) }
    }

    companion object {
        /** Files a game's code can be in. */
        private val CODE_FILES = Regex("\\.(m?js|cjs|html?|xhtml|wasm|svg)$", RegexOption.IGNORE_CASE)
        private val SEND_UPDATE = "sendUpdate".toByteArray()

        private fun ByteArray.contains(wanted: ByteArray): Boolean {
            outer@ for (i in 0..size - wanted.size) {
                for (j in wanted.indices) if (this[i + j] != wanted[j]) continue@outer
                return true
            }
            return false
        }

        /** Unpacks a game file. Throws [WebxdcArchiveException] for one that isn't a game. */
        fun read(file: File): WebxdcArchive {
            if (file.length() > WEBXDC_MAX_ARCHIVE_SIZE) throw WebxdcArchiveException("too large")
            val saveKey = webxdcSaveKey(file)
            val zip = runCatching { ZipFile(file) }.getOrElse { throw WebxdcArchiveException("not a zip") }
            zip.use {
                val entries = zip.entries().toList().filter { !it.isDirectory }
                // Like Desktop: the game's files may be in a folder of their own.
                val prefix = if (entries.any { it.name == "index.html" }) {
                    ""
                } else {
                    val nested = entries.firstOrNull { NESTED_INDEX.matches(it.name) } ?: throw WebxdcArchiveException("no index.html")
                    nested.name.substringBefore('/') + "/"
                }
                var total = 0L
                val files = HashMap<String, ByteArray>()
                for (entry in entries) {
                    if (!entry.name.startsWith(prefix)) continue
                    val path = entry.name.removePrefix(prefix)
                    if (path.isEmpty() || path.split('/').any { it == ".." || it == "." }) continue
                    val bytes = zip.getInputStream(entry).use { it.readBytes() }
                    total += bytes.size
                    if (total > WEBXDC_MAX_ARCHIVE_SIZE * 4) throw WebxdcArchiveException("too large")
                    files[path] = bytes
                }
                val name = files["manifest.toml"]?.let { parseManifestName(it.decodeToString()) }
                val iconName = listOf("icon.png", "icon.jpg").firstOrNull { it in files }
                return WebxdcArchive(
                    saveKey = saveKey,
                    name = name,
                    icon = iconName?.let { files[it] },
                    iconMimeType = iconName?.let(::webxdcMimeType),
                    files = files,
                )
            }
        }

        private val NESTED_INDEX = Regex("^[^/]+/index\\.html$")
    }
}

/** The key a game's saves are kept under: a hash of its file (Desktop's webxdcSaveKey). */
internal fun webxdcSaveKey(file: File): String = file.inputStream().use { input ->
    val digest = MessageDigest.getInstance("SHA-256")
    val buffer = ByteArray(64 * 1024)
    while (true) {
        val read = input.read(buffer)
        if (read < 0) break
        digest.update(buffer, 0, read)
    }
    digest.digest().copyOf(16).joinToString("") { "%02x".format(it) }
}

/** A file's type, by its extension (Desktop's list). */
fun webxdcMimeType(path: String): String {
    val extension = path.substringAfterLast('.', "").lowercase()
    return MIME_TYPES[extension] ?: "application/octet-stream"
}

private val MIME_TYPES = mapOf(
    "html" to "text/html; charset=utf-8",
    "htm" to "text/html; charset=utf-8",
    "js" to "text/javascript; charset=utf-8",
    "mjs" to "text/javascript; charset=utf-8",
    "css" to "text/css; charset=utf-8",
    "json" to "application/json",
    "map" to "application/json",
    "txt" to "text/plain; charset=utf-8",
    "toml" to "text/plain; charset=utf-8",
    "xml" to "application/xml",
    "svg" to "image/svg+xml",
    "png" to "image/png",
    "apng" to "image/apng",
    "jpg" to "image/jpeg",
    "jpeg" to "image/jpeg",
    "gif" to "image/gif",
    "webp" to "image/webp",
    "avif" to "image/avif",
    "ico" to "image/x-icon",
    "bmp" to "image/bmp",
    "wasm" to "application/wasm",
    "mp3" to "audio/mpeg",
    "ogg" to "audio/ogg",
    "oga" to "audio/ogg",
    "opus" to "audio/ogg",
    "wav" to "audio/wav",
    "flac" to "audio/flac",
    "m4a" to "audio/mp4",
    "mp4" to "video/mp4",
    "webm" to "video/webm",
    "ogv" to "video/ogg",
    "woff" to "font/woff",
    "woff2" to "font/woff2",
    "ttf" to "font/ttf",
    "otf" to "font/otf",
    "swf" to "application/x-shockwave-flash",
)
