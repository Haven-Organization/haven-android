/*
 * Copyright (c) 2026 Haven
 *
 * SPDX-License-Identifier: AGPL-3.0-only
 */

package io.element.android.features.widgets.impl.webxdc

import android.util.Base64
import io.element.android.libraries.matrix.api.core.EventId
import io.element.android.libraries.matrix.api.room.JoinedRoom
import io.element.android.libraries.matrix.api.timeline.MatrixTimelineItem
import io.element.android.libraries.matrix.api.timeline.Timeline
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import org.json.JSONArray
import org.json.JSONObject
import timber.log.Timber
import kotlin.time.Duration.Companion.seconds

/** The text fields of an update kept besides its payload, as Haven Desktop keeps them. */
private val TEXT_FIELDS = listOf("info", "summary", "document", "href")

/**
 * One run of a game, like Haven Desktop's WebxdcSession and WebxdcUpdates: the moves made in its room (events of
 * [WEBXDC_UPDATE_EVENT_TYPE] referencing the game's file event), sent and received for the game's `window.webxdc`,
 * and its save. Talks to the game's pages with the `xdc.*` messages of Desktop's sandbox runtime; [post] sends one to
 * the game.
 */
class WebxdcSession(
    private val scope: CoroutineScope,
    private val room: JoinedRoom,
    private val gameEventId: EventId,
    private val saves: WebxdcSaves,
    val saveKey: String,
    save: WebxdcSave?,
    private val post: (JSONObject) -> Unit,
    private val onSendFailed: () -> Unit,
    private val realtime: WebxdcRealtime,
) {
    /** The save the game's next page starts from: the one loaded, then each one the game sends. */
    @Volatile
    var save: WebxdcSave? = save
        private set

    private val mutex = Mutex()
    private val updates = ArrayList<JSONObject>()
    private val seen = HashSet<String>()
    private val buffered = ArrayList<Pair<String, JSONObject>>()
    private var loaded = false
    private val historyLoaded = CompletableDeferred<Unit>()
    private var listening = false

    /** The last save the game sent: true once kept (or when there was nothing to keep). */
    @Volatile
    private var stored: CompletableDeferred<Boolean> = CompletableDeferred(true)
    private val flushes = HashMap<Int, CompletableDeferred<Unit>>()
    private var nextFlushId = 1

    private val outgoing = Channel<Pair<JSONObject, String>>(Channel.UNLIMITED)
    private var jobs = emptyList<Job>()

    /**
     * Starts receiving moves: those already made, read from [history] (a timeline focused on the game's event, paged
     * forwards to the present; closed when done), then each new one as it comes.
     */
    fun start(history: Timeline) {
        jobs = listOf(
            scope.launch {
                room.havenMessageLikeEvents(WEBXDC_UPDATE_EVENT_TYPE).collect { event ->
                    val content = runCatching { JSONObject(event.contentJson) }.getOrNull() ?: return@collect
                    if (!refersToGame(content)) return@collect
                    val fresh = mutex.withLock {
                        if (!loaded) {
                            buffered += event.eventId.value to content
                            null
                        } else {
                            add(event.eventId.value, content)
                        }
                    }
                    fresh?.let { deliver(it) }
                }
            },
            scope.launch { loadHistory(history) },
            scope.launch { sendOutgoing() },
        )
    }

    fun stop() {
        realtime.leave()
        jobs.forEach { it.cancel() }
        outgoing.close()
    }

    private suspend fun loadHistory(timeline: Timeline) {
        try {
            withContext(Dispatchers.Default) {
                // Every event from the game's on (each page is a request): its moves are all after it.
                var pages = 0
                while (pages++ < MAX_HISTORY_PAGES) {
                    val reachedEnd = timeline.paginate(Timeline.PaginationDirection.FORWARDS).getOrNull() ?: break
                    if (reachedEnd) break
                }
                val items = timeline.timelineItems.first()
                val history = items.mapNotNull { item ->
                    val event = (item as? MatrixTimelineItem.Event)?.event ?: return@mapNotNull null
                    val eventId = event.eventId?.value ?: return@mapNotNull null
                    val json = runCatching { event.timelineItemDebugInfoProvider().originalJson }.getOrNull() ?: return@mapNotNull null
                    val raw = runCatching { JSONObject(json) }.getOrNull() ?: return@mapNotNull null
                    if (raw.optString("type") != WEBXDC_UPDATE_EVENT_TYPE) return@mapNotNull null
                    val content = raw.optJSONObject("content") ?: return@mapNotNull null
                    if (!refersToGame(content)) return@mapNotNull null
                    eventId to content
                }
                mutex.withLock {
                    history.forEach { (id, content) -> add(id, content) }
                    buffered.forEach { (id, content) -> add(id, content) }
                    buffered.clear()
                    loaded = true
                }
            }
        } catch (e: Exception) {
            if (e is kotlinx.coroutines.CancellationException) throw e
            Timber.w(e, "webxdc: couldn't read the game's moves")
            mutex.withLock { loaded = true }
        } finally {
            runCatching { timeline.close() }
            historyLoaded.complete(Unit)
        }
    }

    private fun refersToGame(content: JSONObject): Boolean {
        val relation = content.optJSONObject("m.relates_to") ?: return false
        return relation.optString("rel_type") == "m.reference" && relation.optString("event_id") == gameEventId.value
    }

    /** Keeps an event's moves, unless already kept. Returns the new ones. Call with [mutex] held. */
    private fun add(eventId: String, content: JSONObject): List<JSONObject> {
        if (!seen.add(eventId)) return emptyList()
        val list = content.optJSONArray("updates")?.let { array -> (0 until array.length()).map { array.opt(it) } }
            ?: listOf(content.opt("update"))
        val kept = ArrayList<JSONObject>()
        for (update in list) {
            val fields = update as? JSONObject ?: continue
            val payload: Any? = when {
                fields.opt("payload_json") is String -> runCatching { parseJsonValue(fields.getString("payload_json")) }.getOrElse { continue }
                fields.has("payload") -> fields.opt("payload")
                else -> continue
            }
            val stored = JSONObject().put("payload", payload ?: JSONObject.NULL).put("serial", updates.size + 1)
            for (field in TEXT_FIELDS) {
                (fields.opt(field) as? String)?.let { stored.put(field, it) }
            }
            updates += stored
            kept += stored
        }
        return kept
    }

    private suspend fun deliver(fresh: List<JSONObject>) {
        if (fresh.isEmpty()) return
        val message = mutex.withLock {
            if (!listening) return
            JSONObject().put("type", "xdc.updates").put("updates", withMaxSerial(fresh, updates.size))
        }
        post(message)
    }

    private fun withMaxSerial(list: List<JSONObject>, maxSerial: Int) = JSONArray().apply {
        list.forEach { put(JSONObject(it.toString()).put("max_serial", maxSerial)) }
    }

    /** A message from the game's page (see webxdc_page_guard.js and webxdc_shim.js). */
    fun handle(message: JSONObject) {
        when (message.optString("type")) {
            "xdc.listen" -> scope.launch {
                historyLoaded.await()
                val serial = message.optInt("serial", 0).coerceAtLeast(0)
                val reply = mutex.withLock {
                    listening = true
                    val since = updates.drop(serial)
                    JSONObject().put("type", "xdc.updates").put("updates", withMaxSerial(since, updates.size))
                }
                post(reply)
                post(JSONObject().put("type", "xdc.listening"))
            }
            "xdc.sendUpdate" -> {
                val update = message.optJSONObject("update")
                if (update == null || !update.has("payload")) return
                val kept = JSONObject().put("payload_json", jsonValueString(update.opt("payload")))
                for (field in TEXT_FIELDS) {
                    (update.opt(field) as? String)?.let { kept.put(field, it) }
                }
                if (kept.toString().toByteArray().size > WEBXDC_MAX_UPDATE_SIZE) {
                    onSendFailed()
                    return
                }
                outgoing.trySend(kept to message.optString("descr"))
            }
            "xdc.save" -> {
                val data = cleanWebxdcSave(message.optJSONObject("data"))
                if (data != null) save = WebxdcSave(data, System.currentTimeMillis())
                val result = CompletableDeferred<Boolean>()
                stored = result
                scope.launch { result.complete(runCatching { saves.store(saveKey, data) }.getOrDefault(false)) }
            }
            "xdc.flushed" -> flushes.remove(message.optInt("id"))?.complete(Unit)
            // Realtime channels (see WebxdcRealtime): packets travel as base64 between the page and here.
            "xdc.rtJoin" -> scope.launch {
                val joined = runCatching {
                    realtime.join { data -> post(JSONObject().put("type", "xdc.realtime").put("data", Base64.encodeToString(data, Base64.NO_WRAP))) }
                }.onFailure { Timber.i(it, "webxdc: no realtime channel here") }.getOrDefault(false)
                if (!joined) post(JSONObject().put("type", "xdc.realtimeUnavailable"))
            }
            "xdc.rtSend" -> {
                val data = message.opt("data") as? String ?: return
                runCatching { Base64.decode(data, Base64.DEFAULT) }.getOrNull()?.let(realtime::send)
            }
            "xdc.rtLeave" -> realtime.leave()
            "xdc.crash" -> Timber.w("webxdc: the game reported an error: %s", message.optString("message").take(500))
        }
    }

    /** Asks the game for its save now (the Save button, and before closing it): whether it's kept. */
    suspend fun saveNow(): Boolean {
        val id = nextFlushId++
        val flushed = CompletableDeferred<Unit>()
        flushes[id] = flushed
        post(JSONObject().put("type", "xdc.flush").put("id", id))
        // A game that never answers (still loading, or stuck) shouldn't hold up closing it.
        withTimeoutOrNull(3.seconds) { flushed.await() }
        flushes.remove(id)
        return withTimeoutOrNull(30.seconds) { stored.await() } ?: false
    }

    /** Sends the waiting moves, as many to an event as fit, one event at a time. */
    private suspend fun sendOutgoing() {
        for (first in outgoing) {
            val batch = arrayListOf(first)
            var size = first.first.toString().toByteArray().size
            while (true) {
                val next = outgoing.tryReceive().getOrNull() ?: break
                val nextSize = next.first.toString().toByteArray().size
                if (size + nextSize > WEBXDC_MAX_UPDATE_SIZE) {
                    sendEvent(batch)
                    batch.clear()
                    size = 0
                }
                batch += next
                size += nextSize
            }
            if (batch.isNotEmpty()) sendEvent(batch)
        }
    }

    private suspend fun sendEvent(batch: List<Pair<JSONObject, String>>) {
        val description = batch.map { it.second }.lastOrNull { it.isNotEmpty() }.orEmpty()
        val content = JSONObject()
            .put("m.relates_to", JSONObject().put("rel_type", "m.reference").put("event_id", gameEventId.value))
            .put("body", description.take(200))
        if (batch.size == 1) content.put("update", batch[0].first) else content.put("updates", JSONArray(batch.map { it.first }))
        room.sendRaw(WEBXDC_UPDATE_EVENT_TYPE, content.toString()).onFailure {
            Timber.w(it, "webxdc: couldn't send a move")
            onSendFailed()
        }
    }

    private companion object {
        /** At most this many pages of the room are read for the game's moves. */
        const val MAX_HISTORY_PAGES = 500
    }
}

/** A JSON value (object, array, string, number, boolean or null) from its text. */
private fun parseJsonValue(text: String): Any? = JSONArray("[$text]").opt(0)

/** A JSON value's text, as JSON.stringify gives it (a lone string is quoted). */
private fun jsonValueString(value: Any?): String {
    if (value == null || value == JSONObject.NULL) return "null"
    return JSONArray().put(value).toString().removePrefix("[").removeSuffix("]")
}
