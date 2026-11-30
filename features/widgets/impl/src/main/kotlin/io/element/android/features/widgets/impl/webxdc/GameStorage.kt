/*
 * Copyright (c) 2026 Haven
 *
 * SPDX-License-Identifier: AGPL-3.0-only
 */

package io.element.android.features.widgets.impl.webxdc

import dev.zacsweers.metro.ContributesBinding
import dev.zacsweers.metro.SingleIn
import io.element.android.features.social.api.GameApp
import io.element.android.features.social.api.GameSaves
import io.element.android.features.social.api.HavenAppsService
import io.element.android.features.social.api.HavenGameData
import io.element.android.features.social.api.gameSaveSlot
import io.element.android.features.social.api.saveKeyWith
import io.element.android.features.social.api.savesWith
import io.element.android.features.social.api.settingsOf
import io.element.android.features.widgets.impl.apps.HavenRooms
import io.element.android.libraries.di.SessionScope
import io.element.android.libraries.matrix.api.MatrixClient
import io.element.android.libraries.matrix.api.core.RoomId
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.withContext
import org.json.JSONObject
import timber.log.Timber

/** What a game keeps in one place. */
data class StoredGame(
    val saveKey: String,
    val place: GameSaves,
    val name: String? = null,
    /** Bytes of account data its save takes. */
    val saveBytes: Int = 0,
    /** Its save was too big for account data, and is in a file. */
    val saveInFile: Boolean = false,
    /** Bytes of account data its moves take. */
    val movesBytes: Int = 0,
    val moveCount: Int = 0,
) {
    val slot get() = gameSaveSlot(saveKey, place)
}

/**
 * Haven: what games keep in the user's account data (their saves, and moves when they're kept there) and in their account
 * data for rooms (saves), like Haven Desktop's gameStorage.ts. Account data can be emptied but not deleted, so emptied
 * entries are still there; they're counted as nothing.
 */
@SingleIn(SessionScope::class)
@ContributesBinding(SessionScope::class)
class GameStorage(
    private val matrixClient: MatrixClient,
    private val appsService: HavenAppsService,
    private val rooms: HavenRooms,
    private val saves: WebxdcSaves,
    private val moves: AccountMovesStore,
    private val files: GameFiles,
) : HavenGameData {
    private val _changes = MutableStateFlow(0)

    /** Changes when something was cleared or copied here, so lists of it are read again. */
    val changes: StateFlow<Int> = _changes.asStateFlow()

    fun noteChange() {
        _changes.value++
    }

    /** Everything games keep, by game and place, the ones taking most first. */
    suspend fun list(): List<StoredGame> = withContext(Dispatchers.Default) {
        // By place (null for the account) and type: as synced, with what was written here and isn't synced yet over it
        val contents = HashMap<Pair<String?, String>, JSONObject>()
        matrixClient.getGlobalAccountData().getOrNull().orEmpty().forEach { event ->
            if (isGameData(event.eventType)) contentOf(event.content)?.let { contents[null to event.eventType] = it }
        }
        val chosen = appsService.appSettings.value.values.mapNotNull { (it.saves as? GameSaves.Room)?.roomId }
        val roomIds = (runCatching { rooms.list().map { it.roomId } }.getOrElse { emptyList() } + chosen).distinct()
        for (roomId in roomIds) {
            matrixClient.getRoomAccountData(RoomId(roomId)).getOrNull().orEmpty().forEach { event ->
                if (event.eventType.startsWith(WEBXDC_SAVE_TYPE_PREFIX)) contentOf(event.content)?.let { contents[roomId to event.eventType] = it }
            }
        }
        fun over(roomId: String?, type: String, content: JSONObject) {
            val key = roomId to type
            if ((contents[key]?.optLong("updated") ?: -1) < content.optLong("updated")) contents[key] = content
        }
        saves.written.forEach { (slot, written) ->
            over((written.first as? GameSaves.Room)?.roomId, WEBXDC_SAVE_TYPE_PREFIX + slot.substringBefore('@'), written.second)
        }
        moves.written.forEach { (saveKey, content) -> over(null, WEBXDC_MOVES_TYPE_PREFIX + saveKey, content) }

        val games = HashMap<String, StoredGame>()
        fun change(saveKey: String, place: GameSaves, change: (StoredGame) -> StoredGame) {
            val slot = gameSaveSlot(saveKey, place)
            games[slot] = change(games[slot] ?: StoredGame(saveKey, place))
        }
        for ((key, content) in contents) {
            val (roomId, type) = key
            val place = roomId?.let { GameSaves.Room(it) } ?: GameSaves.Account
            val name = content.opt("name") as? String
            val bytes = content.toString().toByteArray().size
            if (type.startsWith(WEBXDC_SAVE_TYPE_PREFIX)) {
                val hasData = (content.optJSONObject("data")?.length() ?: 0) > 0
                if (!hasData && content.opt("url") !is String) continue
                change(type.removePrefix(WEBXDC_SAVE_TYPE_PREFIX), place) { it.copy(name = it.name ?: name, saveBytes = bytes, saveInFile = !hasData) }
            } else if (roomId == null) {
                val count = content.optJSONArray("moves")?.length() ?: 0
                if (count == 0) continue
                change(type.removePrefix(WEBXDC_MOVES_TYPE_PREFIX), place) { it.copy(name = it.name ?: name, movesBytes = bytes, moveCount = count) }
            }
        }
        val names = appsService.gameApps.value.mapNotNull { item -> item.app.saveKeyWith(appsService.settingsOf(item.id))?.let { it to item.name } }.toMap()
        games.values.map { it.copy(name = names[it.saveKey] ?: it.name) }.sortedByDescending { it.saveBytes + it.movesBytes }
    }

    private fun isGameData(type: String) = type.startsWith(WEBXDC_SAVE_TYPE_PREFIX) || type.startsWith(WEBXDC_MOVES_TYPE_PREFIX)

    private fun contentOf(json: String): JSONObject? = runCatching { JSONObject(json) }.getOrNull()?.let { content ->
        content.optJSONObject("content")?.takeIf { !content.has("updated") } ?: content
    }

    private fun saveKeyOf(app: GameApp) = app.saveKeyWith(appsService.settingsOf(app.id))

    /** What a game keeps, in each place. */
    suspend fun of(saveKey: String): List<StoredGame> = list().filter { it.saveKey == saveKey }

    /** What a game app keeps where it keeps it now: the save it's using, and its moves in the account. */
    suspend fun inUse(app: GameApp): List<StoredGame> {
        val saveKey = saveKeyOf(app) ?: return emptyList()
        val slot = gameSaveSlot(saveKey, savesWith(appsService.settingsOf(app.id)))
        return of(saveKey).map { if (it.slot == slot) it else it.copy(saveBytes = 0) }.filter { it.saveBytes > 0 || it.movesBytes > 0 }
    }

    /** Forgets some of what a game keeps: each of these. */
    suspend fun clear(stored: List<StoredGame>, save: Boolean, moves: Boolean) {
        try {
            for (game in stored) {
                if (save && game.saveBytes > 0) saves.clear(game.saveKey, game.place)
                if (moves && game.movesBytes > 0) this.moves.replace(game.saveKey, emptyList(), null)
            }
        } finally {
            noteChange()
        }
    }

    override suspend fun hasData(app: GameApp): Boolean = saveKeyOf(app)?.let { of(it).isNotEmpty() } ?: false

    override suspend fun deleteData(app: GameApp) {
        val saveKey = saveKeyOf(app) ?: return
        saves.whenSaved(saveKey)
        clear(of(saveKey), save = true, moves = true)
    }

    override suspend fun forget(appId: String) {
        runCatching { files.forget(appId) }.onFailure { Timber.w(it, "Couldn't uncache a game") }
    }
}
