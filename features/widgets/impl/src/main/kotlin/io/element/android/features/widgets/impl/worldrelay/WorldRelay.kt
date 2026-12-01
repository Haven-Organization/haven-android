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
import kotlinx.coroutines.delay
import kotlinx.coroutines.joinAll
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import timber.log.Timber
import java.util.UUID
import kotlin.coroutines.cancellation.CancellationException

/** A question for the user, in a window of Haven's own. */
internal data class RelayQuestion(
    val title: String,
    val message: String,
    val confirmLabel: String,
    val danger: Boolean = false,
    val cancelLabel: String? = null,
    /** Offers this, as a box to tick. */
    val rememberLabel: String? = null,
)

internal class RelayAnswer(val confirmed: Boolean, val remember: Boolean = false)

internal class RelayLogEntry(val at: Long, val action: String, val detail: String?, val ok: Boolean)

internal class RelayResult(val json: JsonObject, val media: Media? = null)

private const val LOG_LENGTH = 200
private const val DOWNLOADS_AT_ONCE = 6
private const val DOWNLOADS_WAITING = 2000

/** What outlives a connection, so connecting again starts none of it afresh. Used on the relay's own thread. */
internal class RelayRecord(now: () -> Long = System::currentTimeMillis) {
    val limit = RateLimit(now)
    private val entries = ArrayDeque<RelayLogEntry>()
    var uploaded = 0L

    /** Calls being left for an app that went away: joining again waits for that. */
    val leaving = ArrayList<Job>()
    var refusals = 0
    var refusedAt = 0L
    var asking = false
    private var active = 0
    private val queue = ArrayDeque<CompletableDeferred<Unit>>()

    val log: List<RelayLogEntry> get() = synchronized(entries) { entries.toList() }

    fun add(entry: RelayLogEntry) = synchronized(entries) {
        entries += entry
        if (entries.size > LOG_LENGTH) entries.removeFirst()
    }

    /** Waits until there's room for another download. */
    suspend fun <T> downloading(block: suspend () -> T): T {
        if (active >= DOWNLOADS_AT_ONCE) {
            if (queue.size >= DOWNLOADS_WAITING) refuse("Too many downloads at once")
            val turn = CompletableDeferred<Unit>()
            queue += turn
            try {
                turn.await()
            } catch (e: CancellationException) {
                // Given the place just as it was canceled: the next has it
                if (!queue.remove(turn)) downloadDone()
                throw e
            }
        } else {
            active++
        }
        try {
            return block()
        } finally {
            downloadDone()
        }
    }

    private fun downloadDone() {
        // The one that ends hands its place over
        val next = queue.removeFirstOrNull()
        if (next != null) next.complete(Unit) else active--
    }
}

/** What the user said about joining public worlds, and keeping that. */
internal interface PublicJoins {
    val skipped: Boolean

    fun skip()
}

private const val UPLOAD_MAX = 50 * 1024 * 1024
private const val ENTERS_PER_MINUTE = 30
private const val UPLOAD_TOTAL_MAX = 1024L * 1024 * 1024
private const val DOWNLOAD_MAX = 64L * 1024 * 1024
private const val THUMBNAIL_MAX = 16L * 1024 * 1024
private const val TIMELINE_LENGTH = WorldRooms.TIMELINE_LENGTH
private const val SYNC_TIMEOUT_MS = 10_000L
private const val START_TIMEOUT_MS = 60_000L
private const val JOIN_CHECK_MS = 10 * 60_000L
private const val JOIN_RETRY_MS = 5_000L
private const val MEMBERS_LOOKED_UP = 20
private const val DAY_MS = 86_400_000.0
private const val VIA_MAX = 5
private const val LIVEKIT_REPLY_MAX = 64 * 1024
private const val DELAYED = "org.matrix.msc4140"

private val PER_MINUTE = mapOf(
    "chat.send" to 60,
    "chat.typing" to 60,
    "media.download" to 1200,
    "media.thumbnail" to 1200,
    "media.upload" to 60,
    "call.membership" to 60,
    "profile.get" to 600,
    "world.enter" to ENTERS_PER_MINUTE,
    "world.leave" to 10,
    "world.join" to 20,
    "explore.state" to 120,
)
private const val PER_MINUTE_DEFAULT = 240

private val PROFILE_KEYS = listOf(
    "displayname",
    "avatar_url",
    AVATAR_KEY,
    LEGACY_AVATAR_KEY,
    "m.pronouns",
    "io.fsky.nyx.pronouns",
    "chat.commet.profile_banner",
    "m.banner_url",
)

private val SUMMARY_KEYS = listOf(
    "room_id", "name", "topic", "avatar_url", "canonical_alias", "num_joined_members", "room_type",
    "join_rule", "world_readable", "guest_can_join", "membership", "room_version",
)

private val EMPTY = JsonObject(emptyMap())

/**
 * The world relay: lets an app Haven bundles (Buzzar) act as the user in 3D worlds without signing in, as Haven Desktop's
 * worldRelay/relay.ts. The app asks for named actions, below; Haven checks each one (WorldPolicy), asks the user about those
 * that matter, and does it itself. The access token, encryption keys, OpenID tokens and every room that isn't a world stay
 * in Haven. Anything not listed is refused.
 *
 * Everything in it runs on one thread (of [scope]), between which it only waits.
 */
internal class WorldRelay(
    private val server: WorldServer,
    private val rooms: WorldRooms,
    private val record: RelayRecord,
    /** The app's name, for questions. */
    private val appName: String,
    private val scope: CoroutineScope,
    /** For what has to be done even when the app has gone. */
    private val lastingScope: CoroutineScope,
    private val ask: suspend (RelayQuestion) -> RelayAnswer?,
    /** Sends the app something it didn't ask for. */
    private val push: (JsonObject) -> Unit,
    private val publicJoins: PublicJoins? = null,
    private val awaitStarted: suspend () -> Unit = {},
    /** What's followed has changed. */
    private val onFollow: () -> Unit = {},
    private val now: () -> Long = System::currentTimeMillis,
) {
    private var currentId: String? = null
    private val done = HashSet<String>()
    private val delayIds = HashSet<String>()

    /** The calls the app is in: the world, the membership's key, and its joining. */
    private val inCalls = LinkedHashMap<Pair<String, String>, Job>()

    /** Worlds found in Explore, whose picture may be looked at. */
    private val found = HashSet<String>()

    /** People seen in the user's worlds. */
    private val people = HashSet<String>()
    private val lookedUp = HashSet<Pair<String, String>>()
    private var exploreServers: JsonArray? = null
    private var versions: JsonObject? = null
    private var stopped = false
    private var changed = CompletableDeferred<Unit>()
    private val me get() = server.userId

    private val actions: Map<String, suspend (JsonObject, RelayData?) -> RelayResult> = mapOf(
        "session" to json { session() },
        "world.enter" to json(::enter),
        "world.members" to json { p -> buildJsonObject { put("events", JsonArray(members(world(p["room_id"])))) } },
        "world.messages" to json(::messages),
        "world.join" to json(::join),
        "world.leave" to json(::leave),
        "world.create" to json(::create),
        "world.set_state" to json(::setState),
        "world.set_avatar" to json(::setWorldAvatar),
        "world.invite" to json(::invite),
        "world.kick" to json { moderate(Moderation.Kick, it) },
        "world.ban" to json { moderate(Moderation.Ban, it) },
        "world.unban" to json { moderate(Moderation.Unban, it) },
        "space.create" to json { createSpace() },
        "space.set_child" to json(::setSpaceChild),
        "chat.send" to json(::send),
        "chat.typing" to json(::typing),
        "chat.redact" to json(::redact),
        "call.membership" to json(::callMembership),
        "call.delayed" to json(::delayed),
        "call.livekit" to json(::liveKit),
        "account.get" to json(::accountData),
        "account.set" to json(::setAccountData),
        "profile.get" to json(::profile),
        "profile.set_avatar" to json(::setProfileAvatar),
        "block.list" to json { buildJsonObject { put("user_ids", ignored()) } },
        "block.set" to json(::block),
        "explore.list" to json(::explore),
        "explore.summary" to json(::summary),
        "explore.state" to json(::publicWorldState),
        "media.download" to { p, _ -> download(p, thumbnail = false) },
        "media.thumbnail" to { p, _ -> download(p, thumbnail = true) },
        "media.upload" to { p, data -> RelayResult(upload(p, data)) },
    )

    private fun json(action: suspend (JsonObject) -> JsonObject): suspend (JsonObject, RelayData?) -> RelayResult = { p, _ -> RelayResult(action(p)) }

    /** Does what the app asked, or throws a [RelayException]. */
    suspend fun run(name: String, params: JsonObject, data: RelayData? = null): RelayResult {
        live()
        val action = actions[name] ?: refuse("Not allowed")
        record.limit.take(name, PER_MINUTE[name] ?: PER_MINUTE_DEFAULT)
        var ok = false
        var detail: String? = null
        try {
            checkPlain(params)
            detail = params["room_id"].textOrNull()?.takeIf(::isRoomId)?.take(80)
            val result = action(params, data)
            // It may have been turned off while the user was asked or the server answered
            live()
            ok = true
            return result
        } catch (e: RelayException) {
            throw e
        } catch (e: CancellationException) {
            throw e
        } catch (e: ServerException) {
            throw RelayException(e.errcode ?: "M_UNKNOWN", e.serverMessage ?: "Request failed", e.status)
        } catch (e: Exception) {
            Timber.w("World relay: $name failed (${e.javaClass.simpleName})")
            throw RelayException("M_UNKNOWN", "Request failed", 500)
        } finally {
            if (!name.startsWith("media.") && name != "profile.get" && name != "chat.typing") {
                record.add(RelayLogEntry(now(), name, detail, ok))
            }
        }
    }

    /** Throws once it's been turned off: before anything that changes something. */
    private fun live() {
        if (stopped) refuse("Not connected")
    }

    fun stop() {
        if (stopped) return
        stopped = true
        rooms.followed = null
        // Leaves the calls the app is still in: once it's gone, nothing of it does
        for ((call, joining) in inCalls) {
            val (roomId, key) = call
            record.leaving += lastingScope.launch {
                // After it's joined, when that's under way: it would be joined for good
                joining.join()
                runCatching { putState(roomId, CALL_MEMBER_TYPE, key, EMPTY) }
                    .onFailure { Timber.w("World relay: couldn't leave a call (${it.javaClass.simpleName})") }
            }
        }
        inCalls.clear()
    }

    // ---- The server ----

    private suspend fun client(
        method: String,
        vararg path: String,
        query: List<Pair<String, String>> = emptyList(),
        body: JsonElement? = null,
        version: String = "v3",
    ): JsonObject = server.call(method, listOf("_matrix", "client", version) + path, query, body)

    private suspend fun getState(roomId: String, type: String, key: String = ""): JsonObject = client("GET", "rooms", roomId, "state", type, key)

    private suspend fun putState(roomId: String, type: String, key: String, content: JsonObject): JsonObject =
        client("PUT", "rooms", roomId, "state", type, key, body = content)

    private suspend fun <T> orNull(block: suspend () -> T): T? = try {
        block()
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        null
    }

    private suspend fun versions(): JsonObject = versions ?: server.call("GET", listOf("_matrix", "client", "versions")).also { versions = it }

    private fun newTxnId() = "relay${UUID.randomUUID()}"

    private suspend fun supportsDelayedEvents(): Boolean = orNull { (versions()["unstable_features"] as? JsonObject)?.get(DELAYED).isTrue() } ?: false

    // ---- Rooms ----

    /** A world the user is in. */
    private fun world(roomId: JsonElement?): WorldRoom {
        val room = rooms.rooms[roomIdOf(roomId)]
        if (room == null || rooms.kindOf(room) != RoomKind.World || room.membership != "join") refuse("That isn't a world you're in")
        return room
    }

    /** The world the app says the user is in now. */
    private fun current(roomId: JsonElement?): WorldRoom = world(roomId).also { if (it.roomId != currentId) refuse("That isn't the world you're in now") }

    /** A room for a question: what it calls itself can be anything, so with its ID. */
    private fun nameOf(room: WorldRoom): String = "${quoted(room.name)} (${room.roomId.take(80)})"

    /** Waits for sync to bring a room just joined or made. */
    private suspend fun synced(roomId: String): WorldRoom? = withTimeoutOrNull(SYNC_TIMEOUT_MS) {
        while (rooms.rooms[roomId]?.membership != "join") changed.await()
        rooms.rooms[roomId]
    }

    /** Whether a room the user is in is a world, by what the server says. Null when it doesn't say. */
    private suspend fun isWorldOnServer(roomId: String): Boolean? {
        val create = orNull { getState(roomId, "m.room.create") } ?: return null
        if (create["type"].textOrNull() != WORLD_TYPE) return false
        return try {
            getState(roomId, "m.room.encryption")
            false
        } catch (e: ServerException) {
            if (e.status == 404) true else null
        }
    }

    /**
     * Leaves a room just joined if it turns out not to be a world, even when the app has gone or been turned off meanwhile,
     * or the room takes long to come. Resolves to whether it is one, once known.
     */
    private suspend fun checkJoined(roomId: String): Boolean {
        val isWorld = withTimeoutOrNull(JOIN_CHECK_MS) {
            var known = orNull { isWorldOnServer(roomId) }
            while (known == null) {
                delay(JOIN_RETRY_MS)
                known = orNull { isWorldOnServer(roomId) }
            }
            known
        }
        if (isWorld == true) return true
        // Not known to be one is not good enough, either
        Timber.w("World relay: leaving a room that isn't a world")
        orNull { client("POST", "rooms", roomId, "leave", body = EMPTY) }
        return false
    }

    private fun pushRoom(room: WorldRoom) {
        snapshot(room)?.let { snapshot ->
            push(
                buildJsonObject {
                    put("kind", "room")
                    put("room", snapshot)
                }
            )
        }
    }

    private suspend fun askUser(question: RelayQuestion): RelayAnswer {
        val answer = ask(question)
        if (answer?.confirmed != true) refuse("You said no")
        live()
        return answer
    }

    /** Asks about this kind of thing the first time only, until the app is opened again. */
    private suspend fun askOnce(key: String, question: RelayQuestion) {
        if (key in done) return
        askUser(question)
        done += key
    }

    /** People who are in the world's call. */
    private fun inCall(room: WorldRoom): Set<String> = room.events(CALL_MEMBER_TYPE)
        .filter { !(it["content"] as? JsonObject).isNullOrEmpty() }
        .mapNotNullTo(LinkedHashSet()) { it["sender"].textOrNull() }

    /** A room's state as the app sees it. Members only as asked: worlds can have thousands. */
    private fun state(room: WorldRoom, kind: RoomKind, allMembers: Boolean): List<JsonObject> {
        val inCall = inCall(room) + me
        return room.state.entries
            .filter { (id, _) -> canSeeState(kind, id.first) && (id.first != "m.room.member" || allMembers || id.second in inCall) }
            .map { (id, event) ->
                if (id.first == "m.room.member") people += id.second
                visibleEvent(event)
            }
    }

    private fun snapshot(room: WorldRoom): JsonObject? {
        val kind = rooms.kindOf(room)
        val shown = when {
            room.membership == "join" -> kind ?: return null
            // An invite says what it's to in its stripped state
            room.membership == "invite" && room.type == WORLD_TYPE -> RoomKind.World
            else -> return null
        }
        return buildJsonObject {
            put("room_id", room.roomId)
            put("membership", room.membership)
            put("kind", shown.id)
            put("state", JsonArray(state(room, shown, allMembers = room.membership == "invite")))
        }
    }

    /** Looks up those in a world's call that aren't known yet, for their names: sync only has the members of the one entered. */
    private fun lookUpCallers(room: WorldRoom) {
        if (room.membership != "join" || rooms.kindOf(room) != RoomKind.World || room.hasMembers) return
        val missing = inCall(room).filter { room.event("m.room.member", it) == null && lookedUp.add(room.roomId to it) }.take(MEMBERS_LOOKED_UP)
        for (user in missing) {
            scope.launch {
                val content = orNull { getState(room.roomId, "m.room.member", user) } ?: return@launch
                if (stopped || rooms.rooms[room.roomId] !== room || room.event("m.room.member", user) != null) return@launch
                val event = buildJsonObject {
                    put("type", "m.room.member")
                    put("state_key", user)
                    put("sender", user)
                    put("event_id", "\$relay-member-${Integer.toHexString((room.roomId + user).hashCode())}")
                    put("origin_server_ts", now())
                    put("content", content)
                }
                rooms.put(room, event)
                pushState(room, event)
            }
        }
    }

    private fun ignored() = JsonArray(rooms.ignored.map(::JsonPrimitive))

    private suspend fun session(): JsonObject {
        if (withTimeoutOrNull(START_TIMEOUT_MS) { awaitStarted() } == null) throw RelayException("M_UNKNOWN", "Haven couldn't read your worlds", 504)
        val delayedEvents = supportsDelayedEvents()
        val capabilities = orNull { client("GET", "capabilities")["capabilities"] as? JsonObject }
        // What the server says of them, if it does: how long they can be put off
        val delayed = (capabilities?.get("m.delayed_events") ?: capabilities?.get("$DELAYED.delayed_events")) as? JsonObject
        val liveKit = orNull { ownLiveKitService() } != null
        rooms.rooms.values.toList().forEach(::lookUpCallers)
        return buildJsonObject {
            put("user_id", me)
            put("device_id", server.deviceId)
            server.displayName?.let { put("display_name", it) }
            server.avatarUrl?.let { put("avatar_url", it) }
            put("delayed_events", delayedEvents)
            if (delayed != null) {
                put("delayed_events_capability", JsonObject(delayed.filterKeys { it == "max_delay_ms" || it == "max_scheduled" }))
            }
            put("livekit", liveKit)
            put("rooms", JsonArray(rooms.rooms.values.mapNotNull(::snapshot)))
            put(
                "account_data",
                JsonArray(
                    rooms.accountData.map { (type, content) ->
                        buildJsonObject {
                            put("type", type)
                            put("content", content)
                        }
                    }
                )
            )
            put("ignored", ignored())
        }
    }

    private suspend fun enter(params: JsonObject): JsonObject {
        val roomId = params["room_id"]
        if (roomId is JsonNull) {
            follow(null)
            return EMPTY
        }
        val id = world(roomId).roomId
        val state = server.call("GET", listOf("_matrix", "client", "v3", "rooms", id, "members"))
        val chat = client(
            "GET",
            "rooms",
            id,
            "messages",
            query = listOf("dir" to "b", "limit" to TIMELINE_LENGTH.toString()),
        )
        live()
        // As it is now
        val room = world(roomId)
        (state["chunk"] as? JsonArray).orEmpty().forEach { rooms.put(room, it) }
        room.hasMembers = true
        val events = (chat["chunk"] as? JsonArray).orEmpty().filterIsInstance<JsonObject>()
        events.forEach { event -> event["event_id"].textOrNull()?.let(room::markSeen) }
        follow(id)
        return buildJsonObject {
            put("state", JsonArray(state(room, RoomKind.World, allMembers = true)))
            put("timeline", JsonArray(events.filter(::isChat).reversed().map(::visibleEvent)))
            chat["end"].textOrNull()?.let { put("prev_batch", it) }
        }
    }

    private fun follow(roomId: String?) {
        currentId = roomId
        rooms.followed = roomId
        onFollow()
    }

    private fun isChat(event: JsonObject) = canSeeTimeline(event["type"].textOrNull()) && "state_key" !in event

    private suspend fun members(room: WorldRoom): List<JsonObject> {
        val chunk = client("GET", "rooms", room.roomId, "members")["chunk"] as? JsonArray
        return chunk.orEmpty().filterIsInstance<JsonObject>().filter { it["type"].textOrNull() == "m.room.member" }.map { event ->
            event["state_key"].textOrNull()?.let { people += it }
            visibleEvent(event)
        }
    }

    private suspend fun messages(params: JsonObject): JsonObject {
        val room = current(params["room_id"])
        val response = client(
            "GET",
            "rooms",
            room.roomId,
            "messages",
            query = listOf("from" to text(params["from"], "position", 4096), "dir" to "b", "limit" to TIMELINE_LENGTH.toString()),
        )
        val events = (response["chunk"] as? JsonArray).orEmpty().filterIsInstance<JsonObject>().filter(::isChat)
        events.forEach { event -> event["event_id"].textOrNull()?.let(room::markSeen) }
        return buildJsonObject {
            put("chunk", JsonArray(events.map(::visibleEvent)))
            for (key in listOf("start", "end")) response[key].textOrNull()?.let { put(key, it) }
        }
    }

    // ---- Joining, leaving, making ----

    private fun viaOf(value: JsonElement?): List<String> = (value as? JsonArray).orEmpty().take(VIA_MAX).map(::serverNameOf)

    private suspend fun roomSummary(idOrAlias: String, via: List<String>): JsonObject? {
        val query = via.map { "via" to it }
        val stable = try {
            return client("GET", "room_summary", idOrAlias, query = query, version = "v1")
        } catch (e: ServerException) {
            e
        }
        if (stable.status != 404 || stable.errcode != "M_UNRECOGNIZED") return null
        return orNull { server.call("GET", listOf("_matrix", "client", "unstable", "im.nheko.summary", "summary", idOrAlias), query) }
    }

    private fun isEncrypted(summary: JsonObject): Boolean =
        listOf("encryption", "im.nheko.summary.encryption").any { summary[it] != null && summary[it] !is JsonNull }

    private suspend fun join(params: JsonObject): JsonObject {
        val idOrAlias = aliasOrRoomIdOf(params["room"])
        val via = viaOf(params["via"])
        val summary = orNull { roomSummary(idOrAlias, via) }
        val roomId = when {
            summary != null -> roomIdOf(summary["room_id"])
            idOrAlias.startsWith("!") -> roomIdOf(params["room"])
            else -> null
        }
        if (roomId == null || (idOrAlias.startsWith("!") && roomId != idOrAlias)) refuse("That world can't be found")
        val known = rooms.rooms[roomId]
        if (known?.membership == "join") return roomIdResult(world(JsonPrimitive(roomId)).roomId)
        val invited = known?.membership == "invite"
        // In it already, without it being known as a world yet: nothing to join, and nothing to leave
        if (summary?.get("membership").textOrNull() == "join") {
            if (isWorldOnServer(roomId) != true) refuse("That isn't a world")
            return roomIdResult(synced(roomId)?.roomId ?: refuse("That world can't be read yet"))
        }
        // Looked at before anything is joined. An invite's own word counts only where there's no other.
        val type = if (summary != null) summary["room_type"].textOrNull() else known?.type.takeIf { invited }
        if (type != WORLD_TYPE || summary?.let(::isEncrypted) == true) refuse("That isn't a world")
        // Servers the app names could say anything of the room, so its word isn't enough to not ask
        val isPublic = summary?.get("join_rule").textOrNull() == "public" && via.isEmpty()
        if (!(isPublic && publicJoins?.skipped == true)) {
            val answer = askUser(
                RelayQuestion(
                    title = "Join this world?",
                    message = "$appName wants to join ${quoted(summary?.get("name").textOrNull() ?: known?.name)} (${roomId.take(80)}) as you." +
                        if (invited) " You were invited to it." else "",
                    confirmLabel = "Join",
                    rememberLabel = "Don't ask about public worlds again".takeIf { isPublic && publicJoins != null },
                )
            )
            if (answer.remember && isPublic) publicJoins?.skip()
        }
        live()
        // Joined and checked even if the app goes meanwhile
        val isWorld = lastingScope.async {
            runCatching {
                client("POST", "join", roomId, query = via.map { "server_name" to it } + via.map { "via" to it }, body = EMPTY)
                checkJoined(roomId)
            }
        }.await().getOrThrow()
        if (!isWorld) refuse("That isn't a world")
        synced(roomId)?.let(::pushRoom)
        return roomIdResult(roomId)
    }

    private fun roomIdResult(roomId: String) = buildJsonObject { put("room_id", roomId) }

    private suspend fun leave(params: JsonObject): JsonObject {
        val room = rooms.rooms[roomIdOf(params["room_id"])]
        val invited = room?.membership == "invite"
        if (room == null || (if (invited) room.type != WORLD_TYPE else rooms.kindOf(room) != RoomKind.World)) refuse("That isn't a world")
        val additional = room.content("m.room.create")?.get("additional_creators") as? JsonArray
        val admin = room.powerLevel(me) >= 50 || room.creator == me || additional.orEmpty().any { it.textOrNull() == me }
        val alone = (room.joinedCount ?: 1) <= 1
        if (invited || admin || alone || room.joinRule != "public") {
            askUser(
                RelayQuestion(
                    title = if (invited) "Decline an invite?" else "Leave this world?",
                    message = "$appName wants to ${if (invited) "decline the invite to" else "leave"} ${nameOf(room)}." + when {
                        !invited && (admin || alone) -> " You help run it or are the only one in it: it may be lost for good."
                        else -> " You may need an invite to come back."
                    },
                    confirmLabel = if (invited) "Decline" else "Leave",
                    danger = true,
                )
            )
        }
        live()
        client("POST", "rooms", room.roomId, "leave", body = EMPTY)
        if (currentId == room.roomId) follow(null)
        return EMPTY
    }

    private suspend fun create(params: JsonObject): JsonObject {
        val world = newWorld(params)
        askUser(
            RelayQuestion(
                title = "Make a world?",
                message = "$appName wants to make a ${if (world.isPublic) "public" else "private"} world called ${quoted(world.name)}" +
                    (world.alias?.let { ", with the address ${quoted("#$it:${server.domain}", 120)}." } ?: "."),
                confirmLabel = "Make World",
            )
        )
        val response = client(
            "POST",
            "createRoom",
            body = buildJsonObject {
                put("name", world.name)
                world.topic?.let { put("topic", it) }
                world.alias?.let { put("room_alias_name", it) }
                put("preset", if (world.isPublic) "public_chat" else "private_chat")
                put("creation_content", buildJsonObject { put("type", WORLD_TYPE) })
                put("initial_state", JsonArray(world.initialState))
                world.powerLevels?.let { put("power_level_content_override", it) }
            },
        )
        val roomId = roomIdOf(response["room_id"])
        // The user has just said what goes in it
        done += "edit:$roomId"
        done += "made:$roomId"
        synced(roomId)?.let(::pushRoom)
        return roomIdResult(roomId)
    }

    private suspend fun createSpace(): JsonObject {
        askUser(
            RelayQuestion(
                title = "Make a Buzzar space?",
                message = "$appName wants to make a private space to keep your worlds in.",
                confirmLabel = "Make Space",
            )
        )
        val response = client(
            "POST",
            "createRoom",
            body = buildJsonObject {
                put("name", "Buzzar")
                put("topic", "Your Buzzar worlds. Buzzar adds the worlds you create and join here.")
                put("preset", "private_chat")
                put("creation_content", buildJsonObject { put("type", "m.space") })
                put(
                    "power_level_content_override",
                    buildJsonObject { for (key in listOf("events_default", "state_default", "invite", "kick", "ban", "redact")) put(key, 100) }
                )
            },
        )
        val roomId = roomIdOf(response["room_id"])
        done += "space:$roomId"
        return roomIdResult(roomId)
    }

    private suspend fun setSpaceChild(params: JsonObject): JsonObject {
        val space = rooms.rooms[roomIdOf(params["room_id"])]
        if (space == null || space.membership != "join" || rooms.kindOf(space) != RoomKind.Space) refuse("That isn't your Buzzar space")
        val given = limited(params["content"], "Space entry", 4096)
        val childId = roomIdOf(params["child_id"])
        if (given.isNotEmpty()) world(params["child_id"])
        return putState(space.roomId, "m.space.child", childId, given)
    }

    // ---- Changing worlds ----

    private suspend fun setState(params: JsonObject): JsonObject {
        val room = world(params["room_id"])
        val type = text(params["type"], "state type")
        val key = optionalText(params["state_key"], "state key", 512).orEmpty()
        val rule = stateRule(type, key)
        var next = limited(params["content"], "World state", 60 * 1024)
        when {
            rule == StateRule.Edit -> askOnce(
                "edit:${room.roomId}",
                RelayQuestion(
                    title = "Change this world?",
                    message = "$appName wants to change ${nameOf(room)}: its name, picture, scene, scripts or settings. Scripts run for everyone who " +
                        "enters. You won't be asked about this world again until $appName is opened again.",
                    confirmLabel = "Allow Changes",
                )
            )
            type == "m.room.join_rules" -> next = askJoinRules(room, next)
            type == "m.room.power_levels" -> next = askPowerLevels(room, next) ?: return EMPTY
            else -> next = askPolicyRule(room, type, key, next)
        }
        live()
        return putState(room.roomId, type, key, next)
    }

    private suspend fun askJoinRules(room: WorldRoom, given: JsonObject): JsonObject {
        val rules = joinRulesContent(given)
        val names = rules.allowedRooms.map { id -> rooms.rooms[id]?.let(::nameOf) ?: id.take(80) }
        val who = when {
            rules.content["join_rule"].textOrNull() == "public" -> "anyone"
            names.isEmpty() -> "people who are invited"
            else -> "people who are invited, and everyone in:\n\n${names.joinToString("\n")}"
        }
        askUser(
            RelayQuestion(
                title = "Change who can join?",
                message = "$appName wants to change who can join ${nameOf(room)} to: $who",
                confirmLabel = "Change",
                danger = true,
            )
        )
        return rules.content
    }

    /** Null when nothing would change. */
    private suspend fun askPowerLevels(room: WorldRoom, given: JsonObject): JsonObject? {
        // What the server has, as what sync last had may not be it
        suspend fun levels() = try {
            getState(room.roomId, "m.room.power_levels")
        } catch (e: ServerException) {
            if (e.status == 404) EMPTY else throw e
        }
        val before = levels()
        val changes = powerLevelChanges(before, given, me)
        if (changes.lines.isEmpty()) return null
        askUser(
            RelayQuestion(
                title = "Change permissions?",
                message = "$appName wants to change permissions in ${nameOf(room)}:\n\n${changes.lines.joinToString("\n")}",
                confirmLabel = "Change",
                danger = true,
            )
        )
        if (levels() != before) refuse("The permissions changed meanwhile")
        return changes.content
    }

    private suspend fun askPolicyRule(room: WorldRoom, type: String, key: String, given: JsonObject): JsonObject {
        val next = policyRuleContent(given, key)
        val add = next.isNotEmpty()
        // Lifting one is about who it's about now, whatever its key says
        val now = room.content(type, key)?.get("entity").textOrNull()
        if (!add && now == null) refuse("There's no such rule")
        val entity = quoted(if (add) next["entity"].textOrNull() else now, 255)
        val what = if (type.endsWith(".server")) "the server" else "the user"
        askUser(
            RelayQuestion(
                title = if (add) "Add a ban rule?" else "Remove a ban rule?",
                message = "$appName wants to ${if (add) "ban" else "lift the ban on"} $what $entity in ${nameOf(room)}.",
                confirmLabel = if (add) "Ban" else "Remove Rule",
                danger = true,
            )
        )
        return next
    }

    private fun avatarContent(value: JsonElement?): JsonObject? = if (value == null || value is JsonNull) null else limited(value, "Avatar", 8 * 1024)

    private suspend fun askAvatar() = askOnce(
        "avatar",
        RelayQuestion(
            title = "Change your avatar?",
            message = "$appName wants to change the 3D avatar people see you as. Your profile picture stays.",
            confirmLabel = "Allow",
        )
    )

    private suspend fun setWorldAvatar(params: JsonObject): JsonObject {
        val room = world(params["room_id"])
        val next = avatarContent(params["avatar"])
        askAvatar()
        // The rest of the member event is what it was, from the server rather than from the app
        val current = getState(room.roomId, "m.room.member", me)
        if (current["membership"].textOrNull() != "join") refuse("You aren't in that world")
        live()
        val rest = current - AVATAR_KEY - LEGACY_AVATAR_KEY
        return putState(room.roomId, "m.room.member", me, JsonObject(if (next == null) rest else rest + (AVATAR_KEY to next)))
    }

    private suspend fun setProfileAvatar(params: JsonObject): JsonObject {
        val next = avatarContent(params["avatar"])
        askAvatar()
        if (next != null) {
            client("PUT", "profile", me, AVATAR_KEY, body = buildJsonObject { put(AVATAR_KEY, next) })
        } else {
            client("DELETE", "profile", me, AVATAR_KEY)
        }
        return EMPTY
    }

    private suspend fun invite(params: JsonObject): JsonObject {
        val room = world(params["room_id"])
        val user = userIdOf(params["user_id"])
        askUser(
            RelayQuestion(
                title = "Invite someone?",
                message = "$appName wants to invite $user to ${nameOf(room)}.",
                confirmLabel = "Invite",
            )
        )
        return client("POST", "rooms", room.roomId, "invite", body = buildJsonObject { put("user_id", user) })
    }

    private enum class Moderation(val path: String, val title: String, val verb: String, val where: String, val label: String) {
        Kick("kick", "Remove someone?", "remove", "from", "Remove"),
        Ban("ban", "Ban someone?", "ban", "in", "Ban"),
        Unban("unban", "Unban someone?", "unban", "in", "Unban"),
    }

    private suspend fun moderate(what: Moderation, params: JsonObject): JsonObject {
        val room = world(params["room_id"])
        val user = userIdOf(params["user_id"])
        val reason = optionalText(params["reason"], "reason", 512)
        askUser(
            RelayQuestion(
                title = what.title,
                message = "$appName wants to ${what.verb} $user ${what.where} ${nameOf(room)}." + (reason?.let { "\n\nReason: ${quoted(it, 200)}" } ?: ""),
                confirmLabel = what.label,
                danger = what != Moderation.Unban,
            )
        )
        val body = buildJsonObject {
            put("user_id", user)
            if (reason != null && what != Moderation.Unban) put("reason", reason)
        }
        return client("POST", "rooms", room.roomId, what.path, body = body)
    }

    // ---- Chat ----

    private suspend fun send(params: JsonObject): JsonObject {
        val room = current(params["room_id"])
        val message = chatContent(params["content"], isInRoom = { it in room.seen }, isMember = room::isJoined)
        val txnId = "relay" + text(params["txn_id"], "transaction ID", 64)
        if (isFromScript(message)) {
            askUser(
                RelayQuestion(
                    title = "Send this message?",
                    message = "A script in ${nameOf(room)} wants to send this as you:\n\n${quoted(message["body"].textOrNull(), 500)}",
                    confirmLabel = "Send",
                )
            )
        }
        return client("PUT", "rooms", room.roomId, "send", "m.room.message", txnId, body = message)
    }

    private suspend fun typing(params: JsonObject): JsonObject {
        val room = current(params["room_id"])
        val typing = params["typing"].isTrue()
        val body = buildJsonObject {
            put("typing", typing)
            if (typing) put("timeout", 20_000)
        }
        return client("PUT", "rooms", room.roomId, "typing", me, body = body)
    }

    private suspend fun redact(params: JsonObject): JsonObject {
        val room = current(params["room_id"])
        val id = eventIdOf(params["event_id"])
        val event = client("GET", "rooms", room.roomId, "event", id)
        if (!isChat(event)) refuse("That isn't a message")
        val reason = optionalText(params["reason"], "reason", 512)
        askUser(
            RelayQuestion(
                title = "Remove a message?",
                message = "$appName wants to remove this message from ${quoted(event["sender"].textOrNull(), 120)} in ${nameOf(room)}:\n\n" +
                    quoted((event["content"] as? JsonObject)?.get("body").textOrNull(), 200) +
                    (reason?.let { "\n\nReason: ${quoted(it, 200)}" } ?: ""),
                confirmLabel = "Remove",
                danger = true,
            )
        )
        val body = buildJsonObject { reason?.let { put("reason", it) } }
        return client("PUT", "rooms", room.roomId, "redact", id, newTxnId(), body = body)
    }

    // ---- Calls ----

    private suspend fun callMembership(params: JsonObject): JsonObject {
        val next = callMemberContent(params["content"], server.deviceId)
        // Leaving a call is always fine; being in one is for the world the user is in
        val room = if (next.isNotEmpty()) current(params["room_id"]) else world(params["room_id"])
        val key = callMemberKey(me, server.deviceId, params["instance"])
        val delay = params["delay"]
        if (delay != null) return delayedLeave(room, key, next, delay)
        record.leaving.toList().joinAll()
        record.leaving.removeAll { it.isCompleted }
        live()
        val call = room.roomId to key
        if (next.isEmpty()) {
            inCalls.remove(call)
            return putState(room.roomId, CALL_MEMBER_TYPE, key, next)
        }
        // Known before it's sent, so that it's left even if the app goes meanwhile
        val joining = lastingScope.async { runCatching { putState(room.roomId, CALL_MEMBER_TYPE, key, next) } }
        inCalls[call] = joining
        return joining.await().getOrThrow()
    }

    private suspend fun delayedLeave(room: WorldRoom, key: String, content: JsonObject, delay: JsonElement): JsonObject {
        val ms = delay.numberOrNull()
        if (ms == null || ms <= 0 || ms > DAY_MS) refuse("Bad delay")
        if (content.isNotEmpty()) refuse("Only leaving can be put off")
        if (!supportsDelayedEvents()) throw RelayException("M_UNRECOGNIZED", "The server has no delayed events", 404)
        val response = try {
            server.call(
                "PUT",
                listOf("_matrix", "client", "unstable", DELAYED, "rooms", room.roomId, "delayed_event", CALL_MEMBER_TYPE, newTxnId()),
                body = buildJsonObject {
                    put("delay_ms", ms.toLong())
                    put("content", content)
                    put("state_key", key)
                },
            )
        } catch (e: ServerException) {
            if (e.errcode != "M_UNRECOGNIZED") throw e
            // Servers with an older version of it
            client("PUT", "rooms", room.roomId, "state", CALL_MEMBER_TYPE, key, query = listOf("$DELAYED.delay" to ms.toLong().toString()), body = content)
        }
        response["delay_id"].textOrNull()?.let { delayIds += it }
        return response
    }

    private suspend fun delayed(params: JsonObject): JsonObject {
        val id = text(params["delay_id"], "delay ID", 255)
        if (id !in delayIds) refuse("That isn't this app's")
        val action = params["action"].textOrNull()
        if (action != "restart" && action != "cancel" && action != "send") refuse("Not allowed")
        val path = listOf("_matrix", "client", "unstable", DELAYED, "delayed_events", id)
        val result = try {
            server.call("POST", path + action, body = EMPTY)
        } catch (e: ServerException) {
            if (e.errcode != "M_UNRECOGNIZED") throw e
            server.call("POST", path, body = buildJsonObject { put("action", action) })
        }
        if (action != "restart") delayIds -= id
        return result
    }

    /** The LiveKit service the user's homeserver offers. */
    private suspend fun ownLiveKitService(): String? {
        val foci = server.wellKnown()?.get("org.matrix.msc4143.rtc_foci") as? JsonArray
        val focus = foci.orEmpty().filterIsInstance<JsonObject>().firstOrNull { it["type"].textOrNull() == "livekit" }
        return liveKitServiceOf(focus?.get("livekit_service_url"))
    }

    /** A pass for the world's call. The service gets an OpenID token, so it isn't always ours to choose for the user. */
    private suspend fun liveKit(params: JsonObject): JsonObject {
        val room = current(params["room_id"])
        val sfuRoom = liveKitRoomName(room.roomId, params["instance"])
        val own = orNull { ownLiveKitService() }
        val address = (if (params["service"] == null) own else liveKitServiceOf(params["service"])) ?: refuse("There's no LiveKit service to use")
        if (address != own) askLiveKit(room, address)
        val token = client("POST", "user", me, "openid", "request_token", body = EMPTY)
        live()
        val body = buildJsonObject {
            put("room", sfuRoom)
            put("openid_token", token)
            put("device_id", server.deviceId)
        }
        val reply = server.liveKitPass(address, body, trusted = address == own)
            ?: throw RelayException("M_UNKNOWN", "The LiveKit service couldn't be reached.", 502)
        if (reply.status !in 200..299) throw RelayException("M_UNKNOWN", "The LiveKit service refused the call (${reply.status}).", 502)
        val pass = reply.text.takeIf { it.length <= LIVEKIT_REPLY_MAX }?.let { runCatching { Json.parseToJsonElement(it) }.getOrNull() } as? JsonObject
        val url = pass?.get("url").textOrNull()
        val jwt = pass?.get("jwt").textOrNull()
        if (url == null || jwt == null) throw RelayException("M_UNKNOWN", "The LiveKit service sent an unexpected reply.", 502)
        return buildJsonObject {
            put("url", url)
            put("jwt", jwt)
            put("service", address)
        }
    }

    private suspend fun askLiveKit(room: WorldRoom, address: String) {
        // Only one a call in this world is really on, and not something on the user's own network. Not our own say, which the
        // app writes, nor that of someone who has left.
        val by = room.events(CALL_MEMBER_TYPE).firstOrNull { event ->
            val sender = event["sender"].textOrNull()
            sender != null && sender != me && room.isJoined(sender) && saysLiveKitService(event["content"], address)
        }?.get("sender").textOrNull()
        if (by == null || !isPublicHost(address)) refuse("That LiveKit service can't be used")
        askOnce(
            "livekit:$address",
            RelayQuestion(
                title = "Use another server for this call?",
                message = "The call in ${nameOf(room)}, with ${quoted(by, 120)} in it, runs on:\n\n${quoted(address, 200)}\n\n" +
                    "That isn't your homeserver's. Joining gives that server a short-lived proof of who you are. Whoever runs it can't read your " +
                    "messages or use your account, but until it runs out they could use it to sign in as you on services that accept it, such as " +
                    "bridge widgets. They can also hear the call.",
                confirmLabel = "Join",
            )
        )
    }

    // ---- Settings, profiles, blocking ----

    private suspend fun accountData(params: JsonObject): JsonObject = client("GET", "user", me, "account_data", accountDataTypeOf(params["type"]))

    private suspend fun setAccountData(params: JsonObject): JsonObject {
        val type = accountDataTypeOf(params["type"])
        val next = limited(params["content"], "Settings", ACCOUNT_DATA_MAX)
        val pointed = next["room_id"]
        val same = rooms.accountData[type]?.get("room_id") == pointed
        when (ROOM_POINTERS[type].takeIf { pointed != null && !same }) {
            // A space becomes the Buzzar space by this very setting, so only one made here may
            RoomKind.Space -> if ("space:${roomIdOf(pointed)}" !in done) refuse("That room can't be used for this")
            RoomKind.World -> {
                val room = world(pointed)
                if ("made:${room.roomId}" !in done) {
                    askUser(
                        RelayQuestion(
                            title = "Change your Home World?",
                            message = "$appName wants ${nameOf(room)} to be the world you start in.",
                            confirmLabel = "Change",
                        )
                    )
                }
            }
            null -> Unit
        }
        if (type == SCRIPT_GRANTS) {
            askUser(
                RelayQuestion(
                    title = "Change what worlds' scripts may do?",
                    message = "$appName wants to save which worlds' scripts may read the chat or post as you. Only allow this if you just changed it " +
                        "yourself.",
                    confirmLabel = "Save",
                    danger = true,
                )
            )
        } else {
            askOnce(
                "settings",
                RelayQuestion(
                    title = "Save settings to your account?",
                    message = "$appName wants to keep its settings, like your avatars and items, in your account.",
                    confirmLabel = "Allow",
                )
            )
        }
        live()
        val response = client("PUT", "user", me, "account_data", type, body = next)
        // Used before sync brings it back
        if (type == EXPLORE_SERVERS) exploreServers = next["servers"] as? JsonArray ?: JsonArray(emptyList())
        return response
    }

    private suspend fun profile(params: JsonObject): JsonObject {
        val user = userIdOf(params["user_id"])
        val known = user == me || user in rooms.ignored || user in people ||
            rooms.rooms.values.any { rooms.kindOf(it) == RoomKind.World && (it.event("m.room.member", user) != null || user in inCall(it)) }
        if (!known) refuse("They aren't in a world with you")
        val profile = client("GET", "profile", user)
        return JsonObject(profile.filterKeys { it in PROFILE_KEYS })
    }

    private suspend fun block(params: JsonObject): JsonObject {
        val user = userIdOf(params["user_id"])
        if (user == me) refuse("That's you")
        val blocked = params["blocked"].isTrue()
        askUser(
            RelayQuestion(
                title = if (blocked) "Block someone?" else "Unblock someone?",
                message = if (blocked) {
                    "$appName wants to block $user. Their messages are hidden everywhere, in Haven too."
                } else {
                    "$appName wants to unblock $user."
                },
                confirmLabel = if (blocked) "Block" else "Unblock",
                danger = blocked,
            )
        )
        server.setBlocked(user, blocked)
        return EMPTY
    }

    // ---- Explore ----

    private suspend fun explore(params: JsonObject): JsonObject {
        val name = params["server"]?.takeIf { it !is JsonNull }?.let { serverNameOf(it).lowercase() }
        val saved = exploreServers ?: rooms.accountData[EXPLORE_SERVERS]?.get("servers") as? JsonArray
        val allowed = saved.orEmpty().mapNotNull { it.textOrNull()?.lowercase() } + server.domain.lowercase()
        if (name != null && name !in allowed) refuse("That isn't one of your Explore servers")
        val since = optionalText(params["since"], "position", 4096)
        val search = optionalText(params["search"], "search", 255)
        val response = client(
            "POST",
            "publicRooms",
            query = listOfNotNull(name?.let { "server" to it }),
            body = buildJsonObject {
                put("limit", 30)
                since?.let { put("since", it) }
                put(
                    "filter",
                    buildJsonObject {
                        put("room_types", JsonArray(listOf(JsonPrimitive(WORLD_TYPE))))
                        search?.let { put("generic_search_term", it) }
                    }
                )
            },
        )
        // Some servers ignore the type they're asked for
        val chunk = (response["chunk"] as? JsonArray).orEmpty().filter { (it as? JsonObject)?.get("room_type").textOrNull() == WORLD_TYPE }
        chunk.forEach { room -> (room as JsonObject)["room_id"].textOrNull()?.let { found += it } }
        return buildJsonObject {
            put("chunk", JsonArray(chunk))
            response["next_batch"].textOrNull()?.let { put("next_batch", it) }
        }
    }

    private suspend fun summary(params: JsonObject): JsonObject {
        val idOrAlias = aliasOrRoomIdOf(params["room"])
        val via = viaOf(params["via"])
        val summary = orNull { roomSummary(idOrAlias, via) }
        // The same for a room that isn't there and one that isn't a world
        if (summary == null || summary["room_type"].textOrNull() != WORLD_TYPE || isEncrypted(summary)) worldNotFound()
        summary["room_id"].textOrNull()?.let { found += it }
        return JsonObject(summary.filterKeys { it in SUMMARY_KEYS })
    }

    private fun worldNotFound(): Nothing = throw RelayException("M_NOT_FOUND", "World not found", 404)

    /** The scene of a world found in Explore that the user may not be in, for its picture. */
    private suspend fun publicWorldState(params: JsonObject): JsonObject {
        val id = roomIdOf(params["room_id"])
        // A directory's word isn't enough for a room the user may be in: the room's own is asked for
        if (id !in found || isWorldOnServer(id) != true) worldNotFound()
        return orNull { getState(id, WORLD_TYPE) } ?: worldNotFound()
    }

    // ---- Media ----

    private suspend fun download(params: JsonObject, thumbnail: Boolean): RelayResult {
        val (serverName, id) = mxcOf(params["mxc"]).removePrefix("mxc://").split('/')
        fun size(value: JsonElement?): String {
            val n = value.numberOrNull() ?: value.textOrNull()?.toDoubleOrNull()?.takeIf { it.isFinite() } ?: 0.0
            return (if (n == 0.0) 256 else Math.round(n).coerceIn(1, 2048)).toString()
        }
        val query = if (thumbnail) {
            listOf(
                "width" to size(params["width"]),
                "height" to size(params["height"]),
                "method" to if (params["method"].textOrNull() == "crop") "crop" else "scale",
            )
        } else {
            emptyList()
        }
        val path = listOf("_matrix", "client", "v1", "media", if (thumbnail) "thumbnail" else "download", serverName, id)
        val media = record.downloading {
            live()
            server.download(path, query, if (thumbnail) THUMBNAIL_MAX else DOWNLOAD_MAX)
        } ?: refuse("That file is too big")
        return RelayResult(EMPTY, media)
    }

    private suspend fun upload(params: JsonObject, data: RelayData?): JsonObject {
        if (data == null) refuse("Bad file")
        if (data.size > UPLOAD_MAX || record.uploaded + data.size > UPLOAD_TOTAL_MAX) refuse("That's too much to upload")
        val name = optionalText(params["name"], "file name", 255)
        val type = optionalText(params["type"], "file type", 127) ?: "application/octet-stream"
        askOnce(
            "upload",
            RelayQuestion(
                title = "Upload files?",
                message = "$appName wants to upload ${name?.let { quoted(it) } ?: "a file"} (${(data.size + 1023) / 1024} KB) to your homeserver as you. " +
                    "You won't be asked again until $appName is opened again.",
                confirmLabel = "Allow Uploads",
            )
        )
        record.uploaded += data.size
        val uri = server.upload(data, name, type)
        return buildJsonObject { put("content_uri", uri) }
    }

    // ---- What's passed on ----

    /** What sync brought. */
    fun onChanges(changes: List<WorldChange>) {
        if (stopped) return
        changes.forEach(::onChange)
        changed.complete(Unit)
        changed = CompletableDeferred()
    }

    private fun onChange(change: WorldChange) {
        when (change) {
            is WorldChange.Room -> {
                pushRoom(change.room)
                lookUpCallers(change.room)
            }
            is WorldChange.Gone -> {
                if (change.roomId == currentId) currentId = null
                if (change.wasWorld) pushOf("gone", change.roomId)
            }
            is WorldChange.State -> {
                pushState(change.room, change.event)
                if (change.event["type"].textOrNull() == CALL_MEMBER_TYPE) lookUpCallers(change.room)
            }
            is WorldChange.Timeline -> if (isFollowed(change.room)) pushOf("timeline", change.room.roomId, "event" to visibleEvent(change.event))
            is WorldChange.Reset -> if (isFollowed(change.room)) pushOf("reset", change.room.roomId)
            is WorldChange.Typing -> if (isFollowed(change.room)) {
                pushOf("typing", change.room.roomId, "user_ids" to JsonArray(change.room.typing.map(::JsonPrimitive)))
            }
            is WorldChange.AccountData -> push(
                buildJsonObject {
                    put("kind", "account_data")
                    put("type", change.type)
                    put("content", change.content)
                }
            )
            is WorldChange.Ignored -> push(
                buildJsonObject {
                    put("kind", "ignored")
                    put("user_ids", ignored())
                }
            )
        }
    }

    private fun isFollowed(room: WorldRoom) = room.roomId == currentId && room.membership == "join" && rooms.kindOf(room) == RoomKind.World

    private fun pushState(room: WorldRoom, event: JsonObject) {
        val kind = rooms.kindOf(room) ?: return
        val type = event["type"].textOrNull() ?: return
        if (room.membership != "join" || !canSeeState(kind, type)) return
        val key = event["state_key"].textOrNull()
        if (type == "m.room.member" && room.roomId != currentId && key != me && key !in inCall(room)) return
        pushOf("state", room.roomId, "event" to visibleEvent(event))
    }

    private fun pushOf(kind: String, roomId: String, extra: Pair<String, JsonElement>? = null) = push(
        buildJsonObject {
            put("kind", kind)
            put("room_id", roomId)
            extra?.let { (key, value) -> put(key, value) }
        }
    )
}
