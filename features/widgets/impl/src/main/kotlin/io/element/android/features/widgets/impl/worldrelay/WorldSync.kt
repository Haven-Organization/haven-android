/*
 * Copyright (c) 2026 Haven
 *
 * SPDX-License-Identifier: AGPL-3.0-only
 */

package io.element.android.features.widgets.impl.worldrelay

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.selects.select
import kotlinx.serialization.json.JsonObject
import timber.log.Timber
import kotlin.coroutines.cancellation.CancellationException

private const val POLL_MS = 30_000
private const val CALL_TIMEOUT_MS = 90_000L
private const val FIRST_RANGE = 199
private const val RANGE_MORE = 50
private const val RETRY_MIN_MS = 2_000L
private const val RETRY_MAX_MS = 30_000L

/**
 * Keeps [rooms] up to date for as long as the relay runs, with a sliding sync connection of its own. Haven's doesn't follow
 * every world, and an ordinary /sync on the same device would take the messages to it (with keys) from the SDK: this one
 * never asks for those, so they stay where they are.
 */
internal class WorldSync(
    private val server: WorldServer,
    private val place: Place,
    private val onChanges: (List<WorldChange>) -> Unit,
) {
    /** What's known and where in the stream, kept while the app's page is open: connecting again goes on from there. */
    class Place(val rooms: WorldRooms) {
        var pos: String? = null
        var range = FIRST_RANGE
    }

    private val rooms get() = place.rooms
    private val started = CompletableDeferred<Unit>().also { if (place.pos != null) it.complete(Unit) }

    /** What's followed, and how often that was set. */
    private val wanted = MutableStateFlow(0)
    /** Waits for the first answer. */
    suspend fun awaitStarted() = started.await()

    /** What to follow has changed: asks for that without waiting for the answer under way. */
    fun poke() {
        wanted.value++
    }

    fun start(scope: CoroutineScope): Job = scope.launch {
        var retryMs = RETRY_MIN_MS
        while (isActive) {
            try {
                val answer = next(place.pos) ?: continue
                val fresh = place.pos == null
                val spaceBefore = rooms.spaceId
                val changes = rooms.apply(answer, fresh)
                place.pos = answer["pos"].textOrNull()
                retryMs = RETRY_MIN_MS
                grow(answer)
                started.complete(Unit)
                onChanges(changes)
                if (rooms.spaceId != spaceBefore) poke()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                if (e is ServerException && e.errcode == "M_UNKNOWN_POS") {
                    // The server forgot the connection: everything is read again
                    place.pos = null
                } else {
                    Timber.w("World relay: sync failed (${(e as? ServerException)?.status ?: e.javaClass.simpleName})")
                }
                delay(retryMs)
                retryMs = (retryMs * 2).coerceAtMost(RETRY_MAX_MS)
            }
        }
    }

    /** The next answer, or null when something else is wanted meanwhile. */
    private suspend fun next(pos: String?): JsonObject? = coroutineScope {
        val version = wanted.value
        val call = async {
            server.call(
                method = "POST",
                path = listOf("_matrix", "client", "unstable", "org.matrix.simplified_msc3575", "sync"),
                query = listOfNotNull(pos?.let { "pos" to it }, "timeout" to (if (pos == null) 0 else POLL_MS).toString()),
                body = WorldRooms.request(rooms.followed, rooms.spaceId, place.range),
                timeoutMs = CALL_TIMEOUT_MS,
            )
        }
        val other = launch { wanted.first { it != version } }
        val answer = select<JsonObject?> {
            call.onAwait { it }
            other.onJoin { null }
        }
        other.cancel()
        // Asked again from the same place: the server says again what it said meanwhile
        if (answer == null) call.cancelAndJoin()
        answer
    }

    private fun grow(answer: JsonObject) {
        val count = ((answer["lists"] as? JsonObject)?.get("worlds") as? JsonObject)?.get("count").numberOrNull()?.toInt() ?: return
        if (count > place.range + 1) {
            place.range = count + RANGE_MORE
            poke()
        }
    }
}
