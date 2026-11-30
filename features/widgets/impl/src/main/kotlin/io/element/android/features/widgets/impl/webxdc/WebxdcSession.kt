/*
 * Copyright (c) 2026 Haven
 *
 * SPDX-License-Identifier: AGPL-3.0-only
 */

package io.element.android.features.widgets.impl.webxdc

import android.os.Handler
import android.os.Looper
import android.util.Base64
import io.element.android.features.social.api.GameSaves
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import org.json.JSONArray
import org.json.JSONObject
import timber.log.Timber
import kotlin.time.Duration.Companion.seconds

/**
 * One run of a game, like Haven Desktop's WebxdcSession: passes its moves (see WebxdcMoves) and its save both ways. Talks
 * to the game's pages with the `xdc.*` messages of Desktop's sandbox runtime; [post] sends one to the game.
 */
class WebxdcSession(
    private val scope: CoroutineScope,
    private val moves: WebxdcMoves,
    private val saves: WebxdcSaves,
    private val saveKey: String,
    private val savesPlace: GameSaves,
    /** The game's name, kept with its save. */
    private val name: String?,
    save: WebxdcSave?,
    private val post: (JSONObject) -> Unit,
    /** A move couldn't be kept. `full`: there's no room left for it in the player's account. */
    private val onSendFailed: (full: Boolean) -> Unit,
    /** The game made its first move of a run whose moves are kept nowhere. */
    private val onUnkeptMove: ((LocalMoves) -> Unit)?,
    /** Null for a game that's not in a room: it has no other players. */
    private val realtime: WebxdcRealtime?,
) {
    /** The save the game's next page starts from: the one loaded, then each one the game sends. */
    @Volatile
    var save: WebxdcSave? = save
        private set

    /** The last save the game sent: true once kept (or when there was nothing to keep). */
    @Volatile
    private var stored: Deferred<Boolean> = CompletableDeferred(true)
    private val flushes = HashMap<Int, CompletableDeferred<Unit>>()
    private var nextFlushId = 1
    private var saidUnkept = false
    private var lastSent: Deferred<Unit>? = null
    private val main = Handler(Looper.getMainLooper())

    @Volatile private var stopped = false

    fun stop() {
        if (stopped) return
        stopped = true
        realtime?.leave()
        moves.stop()
    }

    /** Waits (a while) for the moves on their way to be kept. */
    suspend fun settle() {
        withTimeoutOrNull(15.seconds) { lastSent?.join() }
    }

    /** Gives the game a message, in the order they're given, on the main thread as the web view needs. */
    private fun send(message: JSONObject) {
        main.post { if (!stopped) post(message) }
    }

    /** A message from the game's page (see webxdc_page_guard.js and webxdc_shim.js). */
    fun handle(message: JSONObject) {
        if (stopped) return
        when (message.optString("type")) {
            "xdc.listen" -> {
                moves.listen(message.optInt("serial", 0)) { updates: JSONArray ->
                    send(JSONObject().put("type", "xdc.updates").put("updates", updates))
                }
                send(JSONObject().put("type", "xdc.listening"))
            }
            "xdc.sendUpdate" -> {
                val kept = keepMove(message.optJSONObject("update")) ?: return
                val sent = moves.send(kept, message.optString("descr"))
                lastSent = sent
                if (moves is LocalMoves && !saidUnkept) {
                    saidUnkept = true
                    onUnkeptMove?.invoke(moves)
                }
                scope.launch {
                    try {
                        sent.await()
                    } catch (e: Exception) {
                        if (e is kotlinx.coroutines.CancellationException) throw e
                        Timber.w(e, "webxdc: couldn't keep a move")
                        onSendFailed(e is WebxdcMovesFullException)
                    }
                }
            }
            "xdc.save" -> {
                val data = cleanWebxdcSave(message.optJSONObject("data"))
                if (data != null) save = WebxdcSave(data, System.currentTimeMillis())
                stored = saves.store(saveKey, data, name, savesPlace)
            }
            "xdc.flushed" -> flushes.remove(message.optInt("id"))?.complete(Unit)
            // Realtime channels (see WebxdcRealtime): packets travel as base64 between the page and here.
            "xdc.rtJoin" -> scope.launch {
                val joined = runCatching {
                    realtime?.join { data -> send(JSONObject().put("type", "xdc.realtime").put("data", Base64.encodeToString(data, Base64.NO_WRAP))) }
                }.onFailure { Timber.i(it, "webxdc: no realtime channel here") }.getOrNull() ?: false
                if (!joined) send(JSONObject().put("type", "xdc.realtimeUnavailable"))
            }
            "xdc.rtSend" -> {
                val data = message.opt("data") as? String ?: return
                runCatching { Base64.decode(data, Base64.DEFAULT) }.getOrNull()?.let { realtime?.send(it) }
            }
            "xdc.rtLeave" -> realtime?.leave()
            "xdc.crash" -> Timber.w("webxdc: the game reported an error: %s", message.optString("message").take(500))
        }
    }

    /** Asks the game for its save now (the Save button, and before closing it): whether it's kept. */
    suspend fun saveNow(): Boolean {
        if (stopped) return false
        val id = nextFlushId++
        val flushed = CompletableDeferred<Unit>()
        flushes[id] = flushed
        post(JSONObject().put("type", "xdc.flush").put("id", id))
        // A game that never answers (still loading, or stuck) shouldn't hold up closing it.
        withTimeoutOrNull(3.seconds) { flushed.await() }
        flushes.remove(id)
        return withTimeoutOrNull(30.seconds) { stored.await() } ?: false
    }
}
