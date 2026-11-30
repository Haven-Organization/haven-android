/*
 * Copyright (c) 2026 Haven
 *
 * SPDX-License-Identifier: AGPL-3.0-only
 */

package io.element.android.features.widgets.impl.webxdc

import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.SingleIn
import io.element.android.features.social.api.GameSaves
import io.element.android.features.social.api.gameSaveSlot
import io.element.android.features.widgets.impl.apps.HavenHttp
import io.element.android.features.widgets.impl.apps.HavenHttpException
import io.element.android.libraries.di.SessionScope
import io.element.android.libraries.di.annotations.SessionCoroutineScope
import io.element.android.libraries.matrix.api.MatrixClient
import io.element.android.libraries.matrix.api.core.RoomId
import io.element.android.libraries.matrix.api.media.MediaSource
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.async
import org.json.JSONObject
import timber.log.Timber
import java.security.MessageDigest
import java.util.concurrent.ConcurrentHashMap

/*
 * Saves, like Haven Desktop's: a game saves the way any web page does, in localStorage. In the sandbox that's filled
 * from the player's save when the game starts and sent back a moment after it changes (see webxdc_page_guard.js). The
 * save is kept in the player's account data, or their account data for a room, so it follows them to other devices and
 * to Haven Desktop. Only one the server won't take there goes up as a file: every save of that kind leaves another file
 * behind, which players can't delete.
 */

/** Account data type of a game's save, followed by its save key. */
const val WEBXDC_SAVE_TYPE_PREFIX = "software.haven.webxdc.save."

/** What a browser gives a page's localStorage. */
private const val MAX_SAVE_SIZE = 5 * 1024 * 1024

/** A game's save: its localStorage, and when it was kept (ms). */
class WebxdcSave(val data: JSONObject, val updated: Long)

/** Only string keys and values, as localStorage holds. Null if it's not a save, or too big. */
internal fun cleanWebxdcSave(data: JSONObject?): JSONObject? {
    data ?: return null
    val out = JSONObject()
    for (key in data.keys()) {
        val value = data.opt(key)
        if (value is String) out.put(key, value)
    }
    return out.takeIf { it.toString().toByteArray().size <= MAX_SAVE_SIZE }
}

@SingleIn(SessionScope::class)
@Inject
class WebxdcSaves(
    private val matrixClient: MatrixClient,
    private val http: HavenHttp,
    @SessionCoroutineScope private val scope: CoroutineScope,
) {
    /** The last content written of each save, by slot: what's there until it's synced back. */
    val written = ConcurrentHashMap<String, Pair<GameSaves, JSONObject>>()

    /** The saves on their way to the server, by slot. They go on once the game is closed. */
    private val saving = ConcurrentHashMap<String, Deferred<Boolean>>()

    private fun roomOf(saves: GameSaves) = (saves as? GameSaves.Room)?.roomId

    /** The save's content: the server's, or when it can't be reached, what's known here. */
    private suspend fun content(saveKey: String, saves: GameSaves): JSONObject? {
        val type = WEBXDC_SAVE_TYPE_PREFIX + saveKey
        return try {
            http.getAccountData(type, roomOf(saves))
        } catch (e: Exception) {
            if (e is kotlinx.coroutines.CancellationException || e is HavenHttpException) throw e
            Timber.w(e, "webxdc: couldn't reach the server for a save")
            val known = written[gameSaveSlot(saveKey, saves)]?.second?.toString()
                ?: roomOf(saves)?.let { matrixClient.getRoomAccountData(RoomId(it), type) }
                ?: matrixClient.getAccountData(type).getOrNull().takeIf { saves == GameSaves.Account }
                ?: throw e
            JSONObject(known).let { it.optJSONObject("content")?.takeIf { _ -> !known.contains("\"updated\"") } ?: it }
        }
    }

    /** The player's save for a game, or null when there's none. Throws when it can't be read. */
    suspend fun load(saveKey: String, saves: GameSaves = GameSaves.Account): WebxdcSave? {
        val content = content(saveKey, saves) ?: return null
        val url = content.optString("url").takeIf { it.startsWith("mxc://") }
        val data = if (url != null) {
            val bytes = matrixClient.matrixMediaLoader.loadMediaContent(MediaSource(url)).getOrThrow()
            cleanWebxdcSave(runCatching { JSONObject(bytes.decodeToString()) }.getOrNull())
        } else {
            cleanWebxdcSave(content.optJSONObject("data"))
        }
        return data?.let { WebxdcSave(it, content.optLong("updated", 0)) }
    }

    /** Whether a game has a save at a place. */
    suspend fun has(saveKey: String, saves: GameSaves): Boolean = (load(saveKey, saves)?.data?.length() ?: 0) > 0

    /** Keeps the player's save for a game, after any on its way. False when it's too big, not a save, or couldn't be kept. */
    fun store(saveKey: String, data: JSONObject?, name: String?, saves: GameSaves = GameSaves.Account): Deferred<Boolean> {
        val save = cleanWebxdcSave(data) ?: return CompletableDeferred(false)
        val slot = gameSaveSlot(saveKey, saves)
        synchronized(saving) {
            val before = saving[slot]
            return scope.async {
                before?.join()
                runCatching { write(saveKey, save, name, saves) }
                    .onFailure { Timber.w(it, "webxdc: couldn't keep a save") }
                    .isSuccess
            }.also { next ->
                saving[slot] = next
                next.invokeOnCompletion { saving.remove(slot, next) }
            }
        }
    }

    /** Waits for the saves of a game on their way. */
    suspend fun whenSaved(saveKey: String) {
        saving.filterKeys { it == saveKey || it.startsWith("$saveKey@") }.values.forEach { it.join() }
    }

    private suspend fun write(saveKey: String, save: JSONObject, name: String?, saves: GameSaves) {
        val content = JSONObject().put("updated", System.currentTimeMillis())
        name?.let { content.put("name", it) }
        try {
            put(saveKey, saves, JSONObject(content.toString()).put("data", save))
            return
        } catch (e: HavenHttpException) {
            if (!e.isTooLarge) throw e
        }
        val bytes = save.toString().toByteArray()
        val sha256 = MessageDigest.getInstance("SHA-256").digest(bytes).copyOf(16).joinToString("") { "%02x".format(it) }
        // The same save isn't uploaded again
        val before = runCatching { content(saveKey, saves) }.getOrNull()
        val url = before?.optString("url")?.takeIf { it.startsWith("mxc://") && before.optString("sha256") == sha256 }
            ?: matrixClient.uploadMedia("application/json", bytes).getOrThrow()
        put(saveKey, saves, content.put("url", url).put("sha256", sha256))
    }

    private suspend fun put(saveKey: String, saves: GameSaves, content: JSONObject) {
        http.putAccountData(WEBXDC_SAVE_TYPE_PREFIX + saveKey, content, roomOf(saves))
        written[gameSaveSlot(saveKey, saves)] = saves to content
    }

    /**
     * Forgets the player's save for a game. An empty save, rather than none, so it's newer than the copies their devices
     * keep (see webxdc_page_guard.js), which would otherwise bring the save back.
     */
    suspend fun clear(saveKey: String, saves: GameSaves) {
        whenSaved(saveKey)
        put(saveKey, saves, JSONObject().put("updated", System.currentTimeMillis()).put("data", JSONObject()))
    }
}
