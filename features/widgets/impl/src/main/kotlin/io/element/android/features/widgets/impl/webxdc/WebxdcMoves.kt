/*
 * Copyright (c) 2026 Haven
 *
 * SPDX-License-Identifier: AGPL-3.0-only
 */

package io.element.android.features.widgets.impl.webxdc

import io.element.android.libraries.matrix.api.MatrixClient
import io.element.android.libraries.matrix.api.core.EventId
import io.element.android.libraries.matrix.api.core.RoomId
import io.element.android.libraries.matrix.api.room.CreateTimelineParams
import io.element.android.libraries.matrix.api.room.JoinedRoom
import io.element.android.libraries.matrix.api.timeline.MatrixTimelineItem
import io.element.android.libraries.matrix.api.timeline.Timeline
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import timber.log.Timber
import java.io.IOException

/*
 * Haven: a webxdc game's moves ("updates"), like Haven Desktop's WebxdcUpdates.ts. Where they're kept is up to whoever
 * starts the game: RoomMoves keeps them in a room, as events that reference the game's message; AccountMoves in the
 * player's account data; LocalMoves nowhere, for this run only.
 */

/** The text fields of an update kept besides its payload, as Haven Desktop keeps them. */
private val TEXT_FIELDS = listOf("info", "summary", "document", "href")

class WebxdcMoveTooLargeException : Exception("The move is too large")

/** The server has no room left in the player's account data for the game's moves. */
class WebxdcMovesFullException : Exception("There's no room left for the game's moves")

/** A move as it's kept, from what a game sent: its payload as JSON text. Null for what isn't a move at all. */
fun keepMove(update: JSONObject?): JSONObject? {
    if (update == null || !update.has("payload")) return null
    val kept = JSONObject().put("payload_json", jsonValueString(update.opt("payload")))
    for (field in TEXT_FIELDS) (update.opt(field) as? String)?.let { kept.put(field, it) }
    return kept
}

fun keptMoveSize(kept: JSONObject): Int = kept.toString().toByteArray().size

/** A game's moves, wherever they're kept. */
abstract class WebxdcMoves {
    private val lock = Any()
    private val updates = ArrayList<JSONObject>()
    private var listener: ((JSONArray) -> Unit)? = null

    /** Reads the moves so far, and follows new ones until [stop]. Throws when they can't be read. */
    abstract suspend fun start()

    /** Keeps a move the game made, in the order they're given. Completes once it's kept. */
    abstract fun send(kept: JSONObject, description: String): Deferred<Unit>

    open fun stop() {
        synchronized(lock) { listener = null }
    }

    /** Gives [onUpdates] the updates after [serial], as a game receives them, and then new ones as they come. */
    fun listen(serial: Int, onUpdates: (JSONArray) -> Unit) = synchronized(lock) {
        listener = onUpdates
        onUpdates(withMaxSerial(updates.drop(serial.coerceAtLeast(0))))
    }

    private fun withMaxSerial(list: List<JSONObject>) = JSONArray().apply {
        list.forEach { put(JSONObject(it.toString()).put("max_serial", updates.size)) }
    }

    /** Adds kept moves to the log, and gives them to the game. */
    protected fun append(kept: List<JSONObject>) = synchronized(lock) {
        val added = ArrayList<JSONObject>()
        for (fields in kept) {
            val payload: Any? = when {
                fields.opt("payload_json") is String -> runCatching { parseJsonValue(fields.getString("payload_json")) }.getOrElse { continue }
                fields.has("payload") -> fields.opt("payload")
                else -> continue
            }
            val stored = JSONObject().put("payload", payload ?: JSONObject.NULL).put("serial", updates.size + 1)
            for (field in TEXT_FIELDS) (fields.opt(field) as? String)?.let { stored.put(field, it) }
            updates += stored
            added += stored
        }
        if (added.isNotEmpty()) listener?.invoke(withMaxSerial(added))
    }
}

/** Moves kept nowhere: the game has them until it's closed. */
class LocalMoves : WebxdcMoves() {
    private val made = ArrayList<JSONObject>()

    /** The moves so far, should the player decide to keep them after all. */
    val kept: List<JSONObject> get() = synchronized(made) { made.toList() }

    override suspend fun start() = Unit

    override fun send(kept: JSONObject, description: String): Deferred<Unit> {
        if (keptMoveSize(kept) > WEBXDC_MAX_UPDATE_SIZE) return failed(WebxdcMoveTooLargeException())
        synchronized(made) { made += kept }
        append(listOf(kept))
        return CompletableDeferred(Unit)
    }
}

internal fun failed(error: Exception): Deferred<Unit> = CompletableDeferred<Unit>().apply { completeExceptionally(error) }

/** Moves kept in a room, with the game's message there. */
class RoomMoves(
    /** Outlives the game: moves on their way still go out once it's closed. */
    private val scope: CoroutineScope,
    private val matrixClient: MatrixClient,
    private val roomId: String,
    private val gameEventId: String,
) : WebxdcMoves() {
    private class Outgoing(val kept: JSONObject, val description: String, val sent: CompletableDeferred<Unit>)

    private val seen = HashSet<String>()
    private val buffered = ArrayList<Pair<String, JSONObject>>()
    private var loaded = false
    private val outgoing = Channel<Outgoing>(Channel.UNLIMITED)
    private var receiver: Job? = null

    /** Set once started. */
    var room: JoinedRoom? = null
        private set

    override suspend fun start() {
        val room = open()
        receiver = scope.launch {
            room.havenMessageLikeEvents(WEBXDC_UPDATE_EVENT_TYPE).collect { event ->
                val content = runCatching { JSONObject(event.contentJson) }.getOrNull() ?: return@collect
                if (refersToGame(content, gameEventId)) take(event.eventId.value, content)
            }
        }
        val history = try {
            readHistory(room, gameEventId)
        } catch (e: Exception) {
            if (e is kotlinx.coroutines.CancellationException) throw e
            Timber.w(e, "webxdc: couldn't read the game's moves")
            emptyList()
        }
        synchronized(seen) {
            history.forEach { (id, content) -> add(id, content) }
            buffered.forEach { (id, content) -> add(id, content) }
            buffered.clear()
            loaded = true
        }
    }

    /** Opens the room to send to. For copying moves there, without following the game. */
    suspend fun open(): JoinedRoom {
        room?.let { return it }
        val opened = matrixClient.getJoinedRoom(RoomId(roomId)) ?: throw GameUnavailableException(GameProblem.Left)
        room = opened
        scope.launch {
            try {
                sendOutgoing(opened)
            } finally {
                opened.destroy()
            }
        }
        return opened
    }

    private fun take(eventId: String, content: JSONObject) = synchronized(seen) {
        if (loaded) add(eventId, content) else buffered += eventId to content
    }

    private fun add(eventId: String, content: JSONObject) {
        if (seen.add(eventId)) append(movesIn(content))
    }

    override fun send(kept: JSONObject, description: String): Deferred<Unit> {
        if (keptMoveSize(kept) > WEBXDC_MAX_UPDATE_SIZE) return failed(WebxdcMoveTooLargeException())
        val sent = CompletableDeferred<Unit>()
        if (!outgoing.trySend(Outgoing(kept, description, sent)).isSuccess) sent.completeExceptionally(IOException("The game was closed"))
        return sent
    }

    override fun stop() {
        super.stop()
        receiver?.cancel()
        // What's waiting still goes out, and the room is let go of after
        outgoing.close()
    }

    /** Sends the waiting moves, as many to an event as fit, one event at a time. */
    private suspend fun sendOutgoing(room: JoinedRoom) {
        var next: Outgoing? = null
        while (true) {
            val first = next ?: outgoing.receiveCatching().getOrNull() ?: return
            next = null
            val batch = arrayListOf(first)
            var size = keptMoveSize(first.kept)
            while (true) {
                val more = outgoing.tryReceive().getOrNull() ?: break
                val moreSize = keptMoveSize(more.kept)
                if (size + moreSize > WEBXDC_MAX_UPDATE_SIZE) {
                    next = more
                    break
                }
                batch += more
                size += moreSize
            }
            sendEvent(room, batch)
        }
    }

    private suspend fun sendEvent(room: JoinedRoom, batch: List<Outgoing>) {
        val description = batch.map { it.description }.lastOrNull { it.isNotEmpty() }.orEmpty()
        val content = JSONObject()
            .put("m.relates_to", JSONObject().put("rel_type", "m.reference").put("event_id", gameEventId))
            .put("body", description.take(200))
        if (batch.size == 1) content.put("update", batch[0].kept) else content.put("updates", JSONArray(batch.map { it.kept }))
        room.sendRaw(WEBXDC_UPDATE_EVENT_TYPE, content.toString())
            .onSuccess { batch.forEach { it.sent.complete(Unit) } }
            .onFailure { error -> batch.forEach { it.sent.completeExceptionally(error) } }
    }

    companion object {
        /** At most this many pages of the room are read for the game's moves. */
        private const val MAX_HISTORY_PAGES = 500

        private fun refersToGame(content: JSONObject, gameEventId: String): Boolean {
            val relation = content.optJSONObject("m.relates_to") ?: return false
            return relation.optString("rel_type") == "m.reference" && relation.optString("event_id") == gameEventId
        }

        private fun movesIn(content: JSONObject): List<JSONObject> =
            content.optJSONArray("updates")?.let { array -> (0 until array.length()).mapNotNull(array::optJSONObject) }
                ?: listOfNotNull(content.optJSONObject("update"))

        /** The events with the game's moves, oldest first: every event from the game's message on is read for them. */
        private suspend fun readHistory(room: JoinedRoom, gameEventId: String): List<Pair<String, JSONObject>> = withContext(Dispatchers.Default) {
            val timeline = room.createTimeline(CreateTimelineParams.HavenFocusedAll(EventId(gameEventId))).getOrThrow()
            try {
                var pages = 0
                while (pages++ < MAX_HISTORY_PAGES) {
                    if (timeline.paginate(Timeline.PaginationDirection.FORWARDS).getOrThrow()) break
                }
                timeline.timelineItems.first().mapNotNull { item ->
                    val event = (item as? MatrixTimelineItem.Event)?.event ?: return@mapNotNull null
                    val eventId = event.eventId?.value ?: return@mapNotNull null
                    val json = runCatching { event.timelineItemDebugInfoProvider().originalJson }.getOrNull() ?: return@mapNotNull null
                    val raw = runCatching { JSONObject(json) }.getOrNull() ?: return@mapNotNull null
                    if (raw.optString("type") != WEBXDC_UPDATE_EVENT_TYPE) return@mapNotNull null
                    val content = raw.optJSONObject("content")?.takeIf { refersToGame(it, gameEventId) } ?: return@mapNotNull null
                    eventId to content
                }
            } finally {
                runCatching { timeline.close() }
            }
        }

        /** The moves in a room, oldest first, as they're kept. Throws when they can't be read. */
        suspend fun read(matrixClient: MatrixClient, roomId: String, gameEventId: String): List<JSONObject> {
            val room = matrixClient.getJoinedRoom(RoomId(roomId)) ?: throw GameUnavailableException(GameProblem.Left)
            try {
                return readHistory(room, gameEventId).flatMap { (_, content) -> movesIn(content) }
            } finally {
                room.destroy()
            }
        }
    }
}

/** A JSON value (object, array, string, number, boolean or null) from its text. */
private fun parseJsonValue(text: String): Any? = JSONArray("[$text]").opt(0)

/** A JSON value's text, as JSON.stringify gives it (a lone string is quoted). */
private fun jsonValueString(value: Any?): String {
    if (value == null || value == JSONObject.NULL) return "null"
    return JSONArray().put(value).toString().removePrefix("[").removeSuffix("]")
}
