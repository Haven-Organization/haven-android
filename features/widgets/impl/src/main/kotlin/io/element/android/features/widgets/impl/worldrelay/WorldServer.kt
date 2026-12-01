/*
 * Copyright (c) 2026 Haven
 *
 * SPDX-License-Identifier: AGPL-3.0-only
 */

package io.element.android.features.widgets.impl.worldrelay

import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import java.io.File
import java.io.RandomAccessFile

/** An error from the server, or from a proxy in front of it. */
class ServerException(val status: Int, val errcode: String?, message: String?) : Exception("HTTP $status ${errcode.orEmpty()} ${message.orEmpty()}") {
    val serverMessage = message
}

/** A file of a world, kept on the device until it's handed over. */
class Media(val file: File, val type: String, val size: Long, private val dataAt: Long) {
    /** Puts its bytes in [target], from [offset]. */
    fun readInto(target: ByteArray, offset: Int) {
        RandomAccessFile(file, "r").use { input ->
            input.seek(dataAt)
            input.readFully(target, offset, size.toInt())
        }
    }
}

/** What the app uploads: part of a message from it. */
class RelayData(val bytes: ByteArray, val offset: Int) {
    val size get() = bytes.size - offset
}

/** What the world relay needs of the user's account and server: its one way to either. */
interface WorldServer {
    val userId: String
    val deviceId: String

    /** The user's server name. */
    val domain: String
    val displayName: String?
    val avatarUrl: String?

    /** Calls the homeserver as the user. Each of [path] is one part of the path. Throws [ServerException], or IOException. */
    suspend fun call(
        method: String,
        path: List<String>,
        query: List<Pair<String, String>> = emptyList(),
        body: JsonElement? = null,
        timeoutMs: Long? = null,
    ): JsonObject

    /** A file of at most [maxBytes]: null when it's bigger. */
    suspend fun download(path: List<String>, query: List<Pair<String, String>>, maxBytes: Long): Media?

    suspend fun upload(data: RelayData, name: String?, type: String): String

    /** The server's own .well-known, or null when it has none. */
    suspend fun wellKnown(): JsonObject?

    /**
     * Asks a LiveKit service for a pass: no redirects, nothing of the user's but [body]. Null when it couldn't be reached.
     * Unless it's [trusted], not if its name leads to the user's own network.
     */
    suspend fun liveKitPass(address: String, body: JsonObject, trusted: Boolean): LiveKitReply?

    suspend fun setBlocked(userId: String, blocked: Boolean)
}

class LiveKitReply(val status: Int, val text: String)

private const val HEX = "0123456789ABCDEF"

/** One part of a path, or a value in a query, percent-encoded but for what never means anything. */
internal fun percentEncoded(value: String): String = buildString {
    for (byte in value.toByteArray()) {
        val c = byte.toInt() and 0xff
        if (c.toChar() in 'a'..'z' || c.toChar() in 'A'..'Z' || c.toChar() in '0'..'9' || c.toChar() in "-_.~") {
            append(c.toChar())
        } else {
            append('%').append(HEX[c shr 4]).append(HEX[c and 0xf])
        }
    }
}

/** A path of these parts, none of which can be a way to another. */
internal fun pathOf(parts: List<String>): String = parts.joinToString("") { part ->
    require(part != "." && part != "..") { "Bad path" }
    "/" + percentEncoded(part)
}
