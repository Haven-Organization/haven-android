/*
 * Copyright (c) 2026 Haven
 *
 * SPDX-License-Identifier: AGPL-3.0-only
 */

package io.element.android.features.widgets.impl.webxdc

import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.SingleIn
import io.element.android.features.widgets.impl.apps.HavenHttp
import io.element.android.features.widgets.impl.apps.HavenHttpException
import io.element.android.libraries.di.SessionScope
import io.element.android.libraries.di.annotations.SessionCoroutineScope
import io.element.android.libraries.matrix.api.MatrixClient
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import org.json.JSONArray
import org.json.JSONObject
import timber.log.Timber
import java.security.SecureRandom
import java.util.concurrent.ConcurrentHashMap

/*
 * Haven: a webxdc game's moves kept in the player's account data, so a game needs no room at all, like Haven Desktop's
 * WebxdcAccountUpdates.ts. They follow the player to their other devices, but nobody else has them.
 *
 * Account data has no append: each write is the whole log. Moves a game makes while a write is on its way go together in
 * the next. Two devices playing at once can overwrite each other's write, so each puts its own moves back when it sees a
 * log without them (unless the log was reset: each log has an id of its own, and moves of one are never put into another).
 */

/** Account data type of a game's moves, followed by its save key. */
const val WEBXDC_MOVES_TYPE_PREFIX = "software.haven.webxdc.moves."

/** The id of a game's first log: the same on every device, as two can start it at once. */
private const val FIRST_LOG = "0"
private const val MAX_RATE_LIMIT_RETRIES = 20
private const val DEFAULT_RETRY_MS = 5000L

/** How often what's synced is looked at for other devices' moves. */
private const val FOLLOW_EVERY_MS = 3000L

private fun newId(): String = ByteArray(9).also { SecureRandom().nextBytes(it) }.joinToString("") { "%02x".format(it) }

private class MovesLog(val log: String, val write: String?, val updated: Long, val moves: List<JSONObject>) {
    companion object {
        fun from(json: JSONObject?): MovesLog? {
            val log = json?.opt("log") as? String ?: return null
            val moves = json.optJSONArray("moves") ?: return null
            return MovesLog(
                log = log,
                write = json.opt("write") as? String,
                updated = json.optLong("updated"),
                moves = (0 until moves.length()).mapNotNull { moves.optJSONObject(it) }.filter { it.opt("id") is String },
            )
        }
    }
}

/** The moves kept in the account, for reading and replacing them outside of a game. */
@SingleIn(SessionScope::class)
@Inject
class AccountMovesStore(
    private val matrixClient: MatrixClient,
    private val http: HavenHttp,
    @SessionCoroutineScope internal val scope: CoroutineScope,
) {
    private val writing = ConcurrentHashMap<String, Mutex>()

    /** The latest write of each log, by save key: what's there until it's synced back. */
    val written = ConcurrentHashMap<String, JSONObject>()

    private fun typeOf(saveKey: String) = WEBXDC_MOVES_TYPE_PREFIX + saveKey

    /** Runs [action] with no write of this log on its way. */
    internal suspend fun <T> whileIdle(saveKey: String, action: suspend () -> T): T = writing.getOrPut(saveKey) { Mutex() }.withLock { action() }

    /** The log on the server. Throws when it can't be read. */
    internal suspend fun fetch(saveKey: String): JSONObject? = http.getAccountData(typeOf(saveKey))

    /** The log as last synced. */
    internal suspend fun synced(saveKey: String): String? = matrixClient.getAccountData(typeOf(saveKey)).getOrNull()

    internal suspend fun put(saveKey: String, content: JSONObject) {
        var attempt = 0
        while (true) {
            try {
                http.putAccountData(typeOf(saveKey), content)
                written[saveKey] = content
                return
            } catch (e: HavenHttpException) {
                if (e.isTooLarge) throw WebxdcMovesFullException()
                if (!e.isRateLimit || attempt++ >= MAX_RATE_LIMIT_RETRIES) throw e
                Timber.i("webxdc: writing a game's moves too fast; trying again in a moment")
                delay(e.retryAfterMs ?: DEFAULT_RETRY_MS)
            }
        }
    }

    /** The moves kept in the account for a game, oldest first. Throws when they can't be read. */
    suspend fun read(saveKey: String): List<JSONObject> = whileIdle(saveKey) {
        MovesLog.from(fetch(saveKey))?.moves.orEmpty().map { move -> JSONObject(move.toString()).apply { remove("id") } }
    }

    /** Replaces the moves kept in the account for a game (with none: resets it). */
    suspend fun replace(saveKey: String, moves: List<JSONObject>, name: String?) = whileIdle(saveKey) {
        val content = JSONObject()
            .put("log", newId())
            .put("updated", System.currentTimeMillis())
            .put("moves", JSONArray(moves.map { JSONObject(it.toString()).put("id", newId()) }))
        name?.let { content.put("name", it) }
        put(saveKey, content)
    }
}

class AccountMoves(
    private val store: AccountMovesStore,
    private val saveKey: String,
    private val name: String?,
) : WebxdcMoves() {
    private class Pending(val move: JSONObject, val kept: CompletableDeferred<Unit>)

    private val lock = Any()
    private var log: String? = null

    /** Every move of the current log that's been seen, in the log or made here. */
    private val seen = HashSet<String>()

    /** The whole log as far as this knows: what's on the server, and what's been written here since. */
    private var moves: List<JSONObject> = emptyList()

    /** Moves made here that the server took, to put back should another device write over them. */
    private val mine = LinkedHashMap<String, JSONObject>()

    /** The ids of writes made here: their echoes say nothing new. */
    private val writes = HashSet<String>()
    private val pending = ArrayList<Pending>()
    private var writing = false
    private var writeAgain = false

    /** Started from what was synced before, as the server couldn't be reached: it's asked before the first write. */
    private var stale = false
    private var follower: Job? = null

    @Volatile private var stopped = false

    override suspend fun start() {
        store.whileIdle(saveKey) {
            val synced = store.synced(saveKey)
            val current = try {
                store.fetch(saveKey)
            } catch (e: Exception) {
                if (e is kotlinx.coroutines.CancellationException) throw e
                // Not known at all: starting without them would write over them
                if (synced == null) throw e
                stale = true
                JSONObject(synced)
            }
            take(MovesLog.from(current))
            follower = store.scope.launch(Dispatchers.Default) { follow(synced) }
        }
    }

    /** Takes in what other devices write, as it's synced. */
    private suspend fun follow(from: String?) {
        var last = from
        while (store.scope.isActive) {
            delay(FOLLOW_EVERY_MS)
            val synced = store.synced(saveKey) ?: continue
            if (synced == last) continue
            last = synced
            val content = runCatching { JSONObject(synced) }.getOrNull() ?: continue
            take(MovesLog.from(content.optJSONObject("content")?.takeIf { !content.has("log") } ?: content))
        }
    }

    override fun stop() {
        stopped = true
        // What's waiting still goes out, but there's no more to follow
        follower?.cancel()
        super.stop()
    }

    override fun send(kept: JSONObject, description: String): Deferred<Unit> {
        if (keptMoveSize(kept) > WEBXDC_MAX_UPDATE_SIZE) return failed(WebxdcMoveTooLargeException())
        val move = Pending(JSONObject(kept.toString()).put("id", newId()), CompletableDeferred())
        synchronized(lock) { pending += move }
        write(again = false)
        return move.kept
    }

    /** The log as the server has it now. */
    private fun take(content: MovesLog?) {
        content ?: return
        val putBack = synchronized(lock) {
            if (content.write != null && content.write in writes) return
            // Reset, here or on another device: the game running has moves this log doesn't, until it's next opened
            if (log != null && content.log != log) mine.clear()
            log = content.log
            val fresh = content.moves.filter { seen.add(it.getString("id")) }
            // Another device's write that didn't have moves made here: put them back
            val there = content.moves.mapTo(HashSet()) { it.getString("id") }
            val missing = mine.values.filter { it.getString("id") !in there }
            moves = content.moves + missing
            append(fresh)
            missing.isNotEmpty() && !stopped
        }
        if (putBack) write(again = true)
    }

    /** Writes the log with the waiting moves, one write at a time. [again] writes it regardless. */
    private fun write(again: Boolean) {
        synchronized(lock) {
            if (again) writeAgain = true
            if (writing) return
            writing = true
        }
        store.scope.launch(Dispatchers.Default) { store.whileIdle(saveKey) { writeAll() } }
    }

    private suspend fun writeAll() {
        while (true) {
            val batch: List<Pending>
            val content: JSONObject
            val logNow: String
            synchronized(lock) {
                if (pending.isEmpty() && !writeAgain) {
                    writing = false
                    return
                }
            }
            if (stale) {
                try {
                    take(MovesLog.from(store.fetch(saveKey)))
                    stale = false
                } catch (e: Exception) {
                    fail(e)
                    continue
                }
            }
            synchronized(lock) {
                writeAgain = false
                batch = pending.toList()
                pending.clear()
                logNow = log ?: FIRST_LOG.also { log = it }
                val write = newId()
                writes += write
                content = JSONObject()
                    .put("log", logNow)
                    .put("write", write)
                    .put("updated", System.currentTimeMillis())
                    .put("moves", JSONArray(moves + batch.map { it.move }))
                name?.let { content.put("name", it) }
            }
            try {
                store.put(saveKey, content)
            } catch (e: Exception) {
                Timber.w(e, "webxdc: couldn't keep a game's moves")
                batch.forEach { it.kept.completeExceptionally(e) }
                continue
            }
            synchronized(lock) {
                val fresh = batch.map { it.move }.filter { it.getString("id") !in seen }
                if (log == logNow) {
                    val known = moves.mapTo(HashSet()) { it.getString("id") }
                    for (move in batch.map { it.move }) {
                        mine[move.getString("id")] = move
                        seen += move.getString("id")
                    }
                    moves = moves + batch.map { it.move }.filter { it.getString("id") !in known }
                }
                append(fresh)
            }
            batch.forEach { it.kept.complete(Unit) }
        }
    }

    private fun fail(error: Exception) {
        val batch = synchronized(lock) {
            writeAgain = false
            pending.toList().also { pending.clear() }
        }
        batch.forEach { it.kept.completeExceptionally(error) }
    }
}
