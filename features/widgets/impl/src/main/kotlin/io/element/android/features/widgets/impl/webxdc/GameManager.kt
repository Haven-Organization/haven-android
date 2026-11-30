/*
 * Copyright (c) 2026 Haven
 *
 * SPDX-License-Identifier: AGPL-3.0-only
 */

package io.element.android.features.widgets.impl.webxdc

import android.content.Context
import androidx.annotation.StringRes
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.SingleIn
import io.element.android.features.social.api.AppChoice
import io.element.android.features.social.api.AppRoom
import io.element.android.features.social.api.GameApp
import io.element.android.features.social.api.GameMoves
import io.element.android.features.social.api.GameSaves
import io.element.android.features.social.api.GameSource
import io.element.android.features.social.api.HavenAppPrompts
import io.element.android.features.social.api.HavenAppsService
import io.element.android.features.social.api.gameSaveSlot
import io.element.android.features.social.api.movesWith
import io.element.android.features.social.api.saveKeyWith
import io.element.android.features.social.api.savesWith
import io.element.android.features.social.api.settingsOf
import io.element.android.features.widgets.impl.R
import io.element.android.features.widgets.impl.apps.HavenRoom
import io.element.android.features.widgets.impl.apps.HavenRooms
import io.element.android.libraries.di.SessionScope
import io.element.android.libraries.di.annotations.ApplicationContext
import io.element.android.libraries.di.annotations.SessionCoroutineScope
import io.element.android.libraries.matrix.api.MatrixClient
import io.element.android.libraries.matrix.api.core.RoomId
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.withContext
import org.json.JSONObject
import timber.log.Timber

/** Saves and stops the game, if it's running, while something it keeps is moved or cleared, and starts it again after. */
interface GamePause {
    /** Has the game, if it's running, hand over what it hasn't saved. */
    suspend fun flush()

    suspend fun whilePaused(change: suspend () -> Unit)

    /** Stops the game, if it's running, and doesn't start it again: its app is being removed. */
    suspend fun stop()

    /** For where no game is running. */
    object NotRunning : GamePause {
        override suspend fun flush() = Unit
        override suspend fun stop() = Unit
        override suspend fun whilePaused(change: suspend () -> Unit) = change()
    }
}

/**
 * Haven: changing where a game app keeps its moves and its save, and resetting it, with the questions the user is asked on
 * the way, like Haven Desktop's manageGame.tsx and gameMoves.ts.
 *
 * A room's moves are permanent events, other players' among them, so they can't be overwritten. In their place a fresh
 * copy of the game is posted, with the moves copied to it, and the old one stays as it was. A game's file is never
 * uploaded again for that, as long as it has an mxc:// URI.
 */
@SingleIn(SessionScope::class)
@Inject
class GameManager(
    @ApplicationContext private val context: Context,
    private val matrixClient: MatrixClient,
    private val appsService: HavenAppsService,
    private val rooms: HavenRooms,
    private val files: GameFiles,
    private val storage: GameStorage,
    private val saves: WebxdcSaves,
    private val accountMoves: AccountMovesStore,
    @SessionCoroutineScope private val sessionScope: CoroutineScope,
) {
    /** A place for moves, or a room the game has yet to be posted in. */
    private sealed interface Target {
        data class Place(val moves: GameMoves) : Target

        data class NewPost(val room: HavenRoom) : Target
    }

    private enum class Answer { Copy, Skip, Overwrite, Post, Account, Room, Never, All, Moves }

    private fun text(@StringRes id: Int, vararg args: Any) = context.getString(id, *args)

    fun movesOf(app: GameApp): GameMoves = app.movesWith(appsService.settingsOf(app.id))

    fun savesOf(app: GameApp): GameSaves = savesWith(appsService.settingsOf(app.id))

    fun startMoves(place: GameMoves, saveKey: String, name: String?): WebxdcMoves = when (place) {
        is GameMoves.Room -> RoomMoves(sessionScope, matrixClient, place.roomId, place.eventId)
        GameMoves.Account -> AccountMoves(accountMoves, saveKey, name)
        GameMoves.None -> LocalMoves()
    }

    /** What the game's save and moves are kept under, reading its file for it if it's never been opened. */
    private suspend fun requireSaveKey(app: GameApp): String =
        app.saveKeyWith(appsService.settingsOf(app.id)) ?: files.withFile(app) { webxdcSaveKey(it) }

    private suspend fun roomName(roomId: String): String = rooms.get(roomId)?.room?.name ?: text(R.string.games_room_not_in)

    suspend fun describe(moves: GameMoves): String = when (moves) {
        GameMoves.Account -> text(R.string.games_my_account)
        GameMoves.None -> text(R.string.games_none)
        is GameMoves.Room -> runCatching { roomName(moves.roomId) }.getOrElse { text(R.string.games_a_room) }
    }

    suspend fun describe(saves: GameSaves): String = when (saves) {
        GameSaves.Account -> text(R.string.games_my_account)
        is GameSaves.Room -> runCatching { roomName(saves.roomId) }.getOrElse { text(R.string.games_a_room) }
    }

    /** The change is run to its end, even if the game's page is left meanwhile. */
    private suspend fun whilePaused(pause: GamePause, change: suspend () -> Unit) = withContext(NonCancellable) { pause.whilePaused(change) }

    private suspend fun attempt(prompts: HavenAppPrompts, @StringRes title: Int, action: suspend () -> Unit) {
        try {
            action()
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Timber.e(e, "webxdc: couldn't change what a game keeps")
            val reason = when {
                e is WebxdcMovesFullException -> R.string.games_account_full
                e is GameUnavailableException && e.problem != GameProblem.Download -> R.string.games_message_gone
                else -> R.string.games_check_connection
            }
            prompts.error(text(title), text(reason))
        } finally {
            storage.noteChange()
        }
    }

    private suspend fun readMoves(place: GameMoves, saveKey: String): List<JSONObject> = when (place) {
        is GameMoves.Room -> RoomMoves.read(matrixClient, place.roomId, place.eventId)
        GameMoves.Account -> accountMoves.read(saveKey)
        GameMoves.None -> emptyList()
    }

    /** Puts moves at a place that has none, or (in the account) in place of those there. */
    private suspend fun writeMoves(place: GameMoves, saveKey: String, moves: List<JSONObject>, name: String) {
        when (place) {
            GameMoves.Account -> accountMoves.replace(saveKey, moves, name)
            is GameMoves.Room -> {
                val log = RoomMoves(sessionScope, matrixClient, place.roomId, place.eventId)
                try {
                    // Queued together: they go out as many to an event as fit, in order
                    val sent = moves.map { log.send(it, "") }
                    log.open()
                    sent.awaitAll()
                } finally {
                    log.stop()
                }
            }
            GameMoves.None -> Unit
        }
    }

    /** [made]: the moves of a game that keeps none, to keep there. */
    private suspend fun movesTo(app: GameApp, target: Target, prompts: HavenAppPrompts, pause: GamePause, made: (() -> List<JSONObject>)? = null) {
        val from = movesOf(app)
        if (target is Target.Place && target.moves == from) return
        val saveKey = requireSaveKey(app)
        suspend fun read() = made?.invoke() ?: readMoves(from, saveKey)
        // In a room the user left, they can't be read: there's nothing to offer to copy
        val fromLeft = from is GameMoves.Room && rooms.isIn(from.roomId) == false
        val moves = if (fromLeft && made == null) emptyList() else read()

        // Moves the user was just offered to keep are copied without asking again
        var copy = made != null
        var to = target
        if (made == null && moves.isNotEmpty() && target != Target.Place(GameMoves.None)) {
            val choice = prompts.choose(
                text(R.string.games_copy_moves_title),
                text(R.string.games_copy_moves_text, app.name, describe(from)),
                listOf(
                    AppChoice(Answer.Copy, text(R.string.games_copy_moves), primary = true),
                    AppChoice(Answer.Skip, text(R.string.games_switch_without_copying)),
                ),
            ) ?: return
            copy = choice == Answer.Copy
        }
        if (copy && target is Target.Place && readMoves(target.moves, saveKey).isNotEmpty()) {
            val room = (target.moves as? GameMoves.Room)?.let { rooms.get(it.roomId) }
            val choice = prompts.choose(
                text(R.string.games_moves_there_title),
                if (room != null) text(R.string.games_moves_there_room, room.room.name) else text(R.string.games_moves_there_account),
                listOf(
                    if (room != null) {
                        AppChoice(Answer.Overwrite, text(R.string.games_new_game_there), primary = true)
                    } else {
                        AppChoice(Answer.Overwrite, text(R.string.games_overwrite), destructive = true)
                    },
                    AppChoice(Answer.Skip, text(R.string.games_switch_without_copying)),
                ),
            ) ?: return
            if (choice == Answer.Skip) copy = false else if (room != null) to = Target.NewPost(room)
        }
        if (to is Target.NewPost) {
            val name = to.room.room.name
            var content = text(if (copy) R.string.games_post_text_moves else R.string.games_post_text, name)
            // The key to its encrypted file would be where anyone there can read it
            if (app.source is GameSource.Event && !to.room.isEncrypted) content += "\n\n" + text(R.string.games_post_exposes_key, name)
            prompts.choose(
                text(R.string.games_post_title, app.name, name),
                content,
                listOf(AppChoice(Answer.Post, text(R.string.games_post), primary = true)),
            ) ?: return
        }
        whilePaused(pause) {
            saves.whenSaved(saveKey)
            // Any made while the questions were open are copied too
            val latest = if (copy) read() else emptyList()
            val place = when (val t = to) {
                is Target.NewPost -> postGame(t.room.roomId, app)
                is Target.Place -> t.moves
            }
            if (latest.isNotEmpty()) writeMoves(place, saveKey, latest, app.name)
            // Choosing again is also having it say so again when a move isn't kept
            appsService.changeSettings(app.id) { it.copy(moves = place, warnUnkept = null) }.getOrThrow()
        }
    }

    /** Posts the game in a room, uploading its file only if it isn't anywhere a message can point at. */
    private suspend fun postGame(roomId: String, app: GameApp): GameMoves.Room {
        val content = when (val source = app.source) {
            is GameSource.Mxc -> fileContent(app, source.url, app.size)
            is GameSource.Event -> {
                val message = files.message(source.roomId, source.eventId).content ?: throw GameUnavailableException(GameProblem.Missing)
                JSONObject(message.toString()).apply { listOf("m.relates_to", "m.mentions", "m.new_content").forEach(::remove) }
            }
            is GameSource.Web -> {
                val bytes = files.withFile(app) { it.readBytes() }
                val url = matrixClient.uploadMedia(mimeTypeOf(app), bytes).getOrThrow()
                fileContent(app, url, bytes.size.toLong())
            }
        }
        val room = matrixClient.getJoinedRoom(RoomId(roomId)) ?: throw GameUnavailableException(GameProblem.Left)
        val eventId = try {
            room.sendRaw("m.room.message", content.put("m.mentions", JSONObject()).toString()).getOrThrow()
        } finally {
            room.destroy()
        }
        return GameMoves.Room(roomId, eventId)
    }

    private fun mimeTypeOf(app: GameApp) = app.mimeType ?: if (app.flash) "application/x-shockwave-flash" else "application/x-webxdc"

    private fun fileContent(app: GameApp, url: String, size: Long?): JSONObject {
        val fileName = app.fileName ?: (app.name + if (app.flash) ".swf" else ".xdc")
        return JSONObject()
            .put("msgtype", "m.file")
            .put("body", fileName)
            .put("filename", fileName)
            .put("url", url)
            .put("info", JSONObject().put("mimetype", mimeTypeOf(app)).apply { size?.let { put("size", it) } })
    }

    suspend fun switchMoves(app: GameApp, to: GameMoves, prompts: HavenAppPrompts, pause: GamePause) =
        attempt(prompts, R.string.games_switch_moves_failed) { movesTo(app, Target.Place(to), prompts, pause) }

    /** Has the user pick a room for the game's moves. [made]: those of a game that keeps none, to keep there. */
    suspend fun chooseRoomForMoves(app: GameApp, prompts: HavenAppPrompts, pause: GamePause, made: (() -> List<JSONObject>)? = null) =
        attempt(prompts, R.string.games_switch_moves_failed) {
            val candidates = rooms.list().filter { !it.isSpace && it.maySendMessage(rooms.me) }
            val picked = prompts.pickRoom(text(R.string.games_moves_room_title, app.name), text(R.string.games_moves_room_text), candidates.map { it.room })
                ?: return@attempt
            val room = candidates.first { it.roomId == picked.roomId }
            val there = messageIn(room.roomId, app)
            movesTo(app, there?.let { Target.Place(it) } ?: Target.NewPost(room), prompts, pause, made)
        }

    /** The game's message in a room that's known here, if it's been shared there: its moves' or its origin's. */
    private suspend fun messageIn(roomId: String, app: GameApp): GameMoves.Room? {
        val moves = movesOf(app) as? GameMoves.Room
        val source = app.source as? GameSource.Event
        val eventId = moves?.takeIf { it.roomId == roomId }?.eventId
            ?: source?.takeIf { it.roomId == roomId }?.eventId
            ?: app.origin?.takeIf { it.roomId == roomId }?.eventId
            ?: return null
        // One that's been deleted isn't there to keep moves with
        val there = try {
            files.message(roomId, eventId)
            true
        } catch (e: GameUnavailableException) {
            if (e.problem == GameProblem.Download) throw e
            false
        }
        return if (there) GameMoves.Room(roomId, eventId) else null
    }

    /** A game whose moves are kept nowhere has made one: says so, and offers to keep them, with those made so far. */
    suspend fun offerToKeepMoves(app: GameApp, moves: LocalMoves, prompts: HavenAppPrompts, pause: GamePause) {
        if (appsService.settingsOf(app.id).warnUnkept == false) return
        val choice = prompts.choose(
            text(R.string.games_unkept_title, app.name),
            text(R.string.games_unkept_text),
            listOf(
                AppChoice(Answer.Account, text(R.string.games_unkept_account), text(R.string.games_unkept_account_caption), primary = true),
                AppChoice(Answer.Room, text(R.string.games_unkept_room), text(R.string.games_unkept_room_caption)),
                AppChoice(Answer.Never, text(R.string.games_unkept_never)),
            ),
        )
        when (choice) {
            Answer.Account -> attempt(prompts, R.string.games_keep_moves_failed) {
                movesTo(app, Target.Place(GameMoves.Account), prompts, pause) { moves.kept }
            }
            Answer.Room -> chooseRoomForMoves(app, prompts, pause) { moves.kept }
            Answer.Never -> attempt(prompts, R.string.games_keep_moves_failed) {
                appsService.changeSettings(app.id) { it.copy(warnUnkept = false) }.getOrThrow()
            }
            else -> Unit
        }
    }

    suspend fun switchSaves(app: GameApp, to: GameSaves, prompts: HavenAppPrompts, pause: GamePause) =
        attempt(prompts, R.string.games_switch_saves_failed) {
            val from = savesOf(app)
            val saveKey = requireSaveKey(app)
            if (gameSaveSlot(saveKey, from) == gameSaveSlot(saveKey, to)) return@attempt
            // What the game hasn't saved yet counts too
            pause.flush()
            saves.whenSaved(saveKey)
            var copy = false
            val canRead = from !is GameSaves.Room || rooms.isIn(from.roomId) == true
            val thereAlready = saves.has(saveKey, to)
            if (canRead && saves.has(saveKey, from)) {
                val there = describe(to)
                val choice = prompts.choose(
                    text(R.string.games_copy_save_title),
                    text(if (thereAlready) R.string.games_copy_save_text else R.string.games_copy_save_text_none, app.name, describe(from), there),
                    listOf(
                        AppChoice(Answer.Copy, text(R.string.games_copy_save), primary = true),
                        AppChoice(Answer.Skip, text(if (thereAlready) R.string.games_use_save_there else R.string.games_start_over_there)),
                    ),
                ) ?: return@attempt
                copy = choice == Answer.Copy
            }
            if (copy && thereAlready) {
                val choice = prompts.choose(
                    text(R.string.games_save_there_title),
                    text(R.string.games_save_there_text, describe(to)),
                    listOf(
                        AppChoice(Answer.Overwrite, text(R.string.games_overwrite), destructive = true),
                        AppChoice(Answer.Skip, text(R.string.games_switch_without_copying)),
                    ),
                ) ?: return@attempt
                copy = choice == Answer.Overwrite
            }
            whilePaused(pause) {
                saves.whenSaved(saveKey)
                // Read once the game has been stopped, so it's the latest
                if (copy) {
                    val save = saves.load(saveKey, from) ?: error("The save to copy couldn't be read")
                    check(saves.store(saveKey, save.data, app.name, to).await()) { "The save couldn't be copied" }
                }
                appsService.changeSettings(app.id) { it.copy(saves = to) }.getOrThrow()
            }
        }

    suspend fun chooseRoomForSaves(app: GameApp, prompts: HavenAppPrompts, pause: GamePause) =
        attempt(prompts, R.string.games_switch_saves_failed) {
            val candidates = rooms.list().filter { !it.isSpace }.map { it.room }
            val room = prompts.pickRoom(text(R.string.games_saves_room_title, app.name), text(R.string.games_saves_room_text), candidates) ?: return@attempt
            switchSaves(app, GameSaves.Room(room.roomId), prompts, pause)
        }

    /** Asks what to reset, and resets the game: the save it's using, and its moves in the account. */
    suspend fun reset(app: GameApp, prompts: HavenAppPrompts, pause: GamePause) = attempt(prompts, R.string.games_reset_failed) {
        val saveKey = app.saveKeyWith(appsService.settingsOf(app.id)) ?: return@attempt
        val stored = storage.inUse(app)
        val hasMoves = stored.any { it.movesBytes > 0 }
        val hasSave = stored.any { it.saveBytes > 0 }
        if (!hasMoves && !hasSave) return@attempt
        val place = savesOf(app)
        val notes = buildList {
            add(text(R.string.games_cant_be_undone))
            if (place is GameSaves.Room) add(text(R.string.games_reset_room_save, describe(place)))
            if (movesOf(app) is GameMoves.Room && !app.flash) add(text(R.string.games_reset_room_moves))
        }
        val choice = prompts.choose(
            text(R.string.games_reset_title, app.name),
            notes.joinToString("\n\n"),
            buildList<AppChoice<Answer>> {
                if (hasMoves && hasSave) add(AppChoice(Answer.All, text(R.string.games_delete_save_and_moves), destructive = true))
                if (hasMoves) add(AppChoice(Answer.Moves, text(R.string.games_delete_moves), destructive = !hasSave))
                if (!hasMoves) add(AppChoice(Answer.All, text(R.string.games_delete_save), destructive = true))
            },
        ) ?: return@attempt
        whilePaused(pause) {
            saves.whenSaved(saveKey)
            // Looked up again: stopping the game may have saved it
            storage.clear(storage.inUse(app), save = choice == Answer.All, moves = true)
        }
    }

    /** Asks whether to clear what a game keeps in one place (Settings > Apps > Game data), and clears it. */
    suspend fun clear(game: StoredGame, prompts: HavenAppPrompts) = attempt(prompts, R.string.games_reset_failed) {
        val choice = prompts.choose(
            text(R.string.games_clear_title, game.name ?: text(R.string.games_unknown)),
            text(R.string.games_cant_be_undone),
            buildList<AppChoice<Answer>> {
                add(AppChoice(Answer.All, text(R.string.games_delete_everything), destructive = true))
                if (game.saveBytes > 0 && game.movesBytes > 0) add(AppChoice(Answer.Moves, text(R.string.games_delete_moves)))
            },
        ) ?: return@attempt
        saves.whenSaved(game.saveKey)
        storage.clear(listOf(game), save = choice == Answer.All, moves = true)
    }

    /** The places offered for a game's moves: the account, nowhere, its room now, and the room it came from. */
    suspend fun movesPlaces(app: GameApp): List<GameMoves> = buildList {
        add(GameMoves.Account)
        add(GameMoves.None)
        (movesOf(app) as? GameMoves.Room)?.let { add(it) }
        app.origin?.takeIf { rooms.isIn(it.roomId) == true }?.let { GameMoves.Room(it.roomId, it.eventId) }?.takeIf { it !in this }?.let { add(it) }
    }

    /** The places offered for a game's save, with whether each has one: those, and any other room with a save of it. */
    suspend fun savesPlaces(app: GameApp): List<Pair<GameSaves, Boolean>> {
        val stored = app.saveKeyWith(appsService.settingsOf(app.id))?.let { storage.of(it) }.orEmpty().filter { it.saveBytes > 0 }.map { it.place }
        val places = LinkedHashSet<GameSaves>()
        places += GameSaves.Account
        savesOf(app).let { if (it is GameSaves.Room) places += it }
        app.origin?.takeIf { rooms.isIn(it.roomId) == true }?.let { places += GameSaves.Room(it.roomId) }
        stored.forEach { if (it is GameSaves.Room && rooms.isIn(it.roomId) == true) places += it }
        return places.map { it to (it in stored) }
    }

    suspend fun room(roomId: String): AppRoom? = runCatching { rooms.get(roomId)?.room }.getOrNull()
}
