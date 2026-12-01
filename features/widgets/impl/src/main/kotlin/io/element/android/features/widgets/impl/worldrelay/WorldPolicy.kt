/*
 * Copyright (c) 2026 Haven
 *
 * SPDX-License-Identifier: AGPL-3.0-only
 */

package io.element.android.features.widgets.impl.worldrelay

import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonObject
import java.net.URI
import kotlin.math.abs

/*
 * Haven: what the world relay (WorldRelay) lets its app see and send, as Haven Desktop's worldRelay/policy.ts. Pure checks,
 * with nothing of the app's taken on trust: anything not named here is refused. Keep the two the same.
 */

internal const val WORLD_TYPE = "org.matrix.msc3815.world"
internal const val CALL_MEMBER_TYPE = "org.matrix.msc3401.call.member"
internal const val AVATAR_KEY = "software.haven.world.avatar"
internal const val LEGACY_AVATAR_KEY = "software.haven.avatar"
internal const val SPACE_POINTER = "software.haven.world.space"
internal const val HOME_POINTER = "org.matrix.msc3815.world.home"
internal const val SCRIPT_GRANTS = "software.haven.world.script_grants"
internal const val EXPLORE_SERVERS = "software.haven.world.explore_servers"

private const val VIA_SCRIPT = "software.haven.world.via_script"
private const val RTC_APPLICATION = "software.haven.world"

/** What the app is told when it can't have something. */
internal class RelayException(val errcode: String, message: String, val status: Int = 403) : Exception(message)

internal fun refuse(message: String): Nothing = throw RelayException("M_FORBIDDEN", message)

private fun bad(message: String): Nothing = throw RelayException("M_INVALID_PARAM", message, 400)

// ---- Values ----

/** The text it is, or null when it isn't text. */
internal fun JsonElement?.textOrNull(): String? = (this as? JsonPrimitive)?.takeIf { it.isString }?.content

private val NUMBER = Regex("-?(0|[1-9][0-9]*)(\\.[0-9]+)?([eE][+-]?[0-9]+)?")

internal fun JsonElement?.numberOrNull(): Double? =
    (this as? JsonPrimitive)?.takeIf { !it.isString && NUMBER.matches(it.content) }?.content?.toDouble()?.takeIf { it.isFinite() }

internal fun JsonElement?.isTrue(): Boolean = this is JsonPrimitive && !isString && content == "true"

private fun JsonElement?.isGiven(): Boolean = this != null && this !is JsonNull

internal fun text(value: JsonElement?, what: String, max: Int = 1024): String {
    val s = value.textOrNull()
    return if (s.isNullOrEmpty() || s.length > max) bad("Bad $what") else s
}

internal fun optionalText(value: JsonElement?, what: String, max: Int = 1024): String? =
    if (!value.isGiven() || value.textOrNull() == "") null else text(value, what, max)

/** The whole of it has to match: unlike `$`, that takes no line break at the end. */
private fun matching(value: JsonElement?, what: String, pattern: Regex): String = text(value, what, 512).also { if (!pattern.matches(it)) bad("Bad $what") }

// No slashes, so none can be anything but one part of a path, which is encoded as well. Printable ASCII only, as they're
// shown in questions.
private val ROOM_ID = Regex("![!\"\\$-.0-9:;<=>@A-Z\\[\\]^_`a-z{|}~]+")
private val ALIAS_OR_ROOM_ID = Regex("[!#][^\\s/?\\\\]+")
private val USER_ID = Regex("@[!\"\\$-.0-9;->@-\\[\\]-~]*:[A-Za-z0-9.\\-\\[\\]:]+")
private val EVENT_ID = Regex("\\$[^\\s/?#\\\\]+")
private val SERVER_NAME = Regex("[A-Za-z0-9.\\-\\[\\]:]{1,255}")
private val MXC = Regex("mxc://(?!\\.{1,2}/)[A-Za-z0-9.\\-\\[\\]:]+/[A-Za-z0-9_-]+")
private val INSTANCE = Regex("[A-Za-z0-9_-]{1,64}")

internal fun roomIdOf(value: JsonElement?): String = matching(value, "room ID", ROOM_ID)

internal fun isRoomId(value: String): Boolean = value.length <= 512 && ROOM_ID.matches(value)

internal fun aliasOrRoomIdOf(value: JsonElement?): String = matching(value, "room", ALIAS_OR_ROOM_ID)

internal fun userIdOf(value: JsonElement?): String = matching(value, "user ID", USER_ID)

internal fun userIdOf(value: String): String = userIdOf(JsonPrimitive(value))

internal fun eventIdOf(value: JsonElement?): String = matching(value, "event ID", EVENT_ID)

internal fun serverNameOf(value: JsonElement?): String = matching(value, "server name", SERVER_NAME)

internal fun mxcOf(value: JsonElement?): String = matching(value, "media address", MXC)

internal fun instanceOf(value: JsonElement?): String = matching(value, "instance", INSTANCE)

private const val COPY_MAX = 256 * 1024
private const val MAX_DEPTH = 32

private fun hasHalfCharacter(s: String): Boolean {
    var i = 0
    while (i < s.length) {
        val c = s[i]
        when {
            c.isHighSurrogate() && i + 1 < s.length && s[i + 1].isLowSurrogate() -> i++
            c.isSurrogate() -> return true
        }
        i++
    }
    return false
}

/** Checks that what the app sent isn't too big or too deep, and is JSON through and through. */
internal fun checkPlain(value: JsonElement) {
    var left = COPY_MAX
    fun spend(size: Int) {
        left -= size
        if (left < 0) bad("Request is too big")
    }
    fun spend(s: String) {
        spend(s.length * 2)
        // Half a character is sent as "?", which isn't what would be shown in a question, and is a wildcard in ban rules
        if (hasHalfCharacter(s)) bad("Bad text")
    }
    fun check(v: JsonElement, depth: Int) {
        spend(8)
        if (depth > MAX_DEPTH) bad("Request is too deep")
        when (v) {
            is JsonObject -> v.forEach { (key, item) ->
                if (key == "__proto__") bad("Bad request")
                spend(key)
                check(item, depth + 1)
            }
            is JsonArray -> {
                spend(v.size * 8)
                v.forEach { check(it, depth + 1) }
            }
            is JsonPrimitive -> when {
                v.isString -> spend(v.content)
                v is JsonNull || v.content == "true" || v.content == "false" -> Unit
                v.numberOrNull() == null -> bad("Bad number")
            }
        }
    }
    check(value, 0)
}

internal fun limited(value: JsonElement?, what: String, maxBytes: Int): JsonObject {
    if (value !is JsonObject) bad("Bad $what")
    if (value.toString().toByteArray().size > maxBytes) bad("$what is too big")
    return value
}

private val UNSEEN = Regex("[\\p{Cc}\\p{Cf}\\p{Zl}\\p{Zp}\\p{Co}\\p{Cn}\\p{Cs}]")
private val MARKS = Regex("(\\p{M}{2})\\p{M}+")
private val QUOTES = Regex("[\"\u201c\u201d]")
private val SPACES = Regex("[\\s\\p{Z}]+")

/** Text from somewhere else, for a question: one line, its own direction, not too long, in quotes. */
internal fun quoted(value: String?, max: Int = 60): String {
    // Control, formatting (bidi, zero-width, tags), line and paragraph separators, combining floods
    val s = (value ?: "")
        .replace(UNSEEN, " ")
        .replace(MARKS, "$1")
        .replace(QUOTES, "'")
        .replace(SPACES, " ")
        .trim()
    val shown = if (s.codePointCount(0, s.length) > max) s.substring(0, s.offsetByCodePoints(0, max)) + "\u2026" else s
    return "\u201c$shown\u201d"
}

// ---- What can be seen ----

internal enum class RoomKind(val id: String) { World("world"), Space("space") }

internal val READABLE_STATE = setOf(
    "m.room.create",
    "m.room.canonical_alias",
    "m.room.tombstone",
    "m.room.encryption",
    "m.room.history_visibility",
    "m.room.guest_access",
    "m.room.member",
    "m.room.name",
    "m.room.topic",
    "m.room.avatar",
    "m.room.join_rules",
    "m.room.power_levels",
    "m.policy.rule.user",
    "m.policy.rule.server",
    WORLD_TYPE,
    "software.haven.world.rules",
    "software.haven.world.call",
    "software.haven.world.map",
    "software.haven.world.moderation",
    "software.haven.world.moderation_bot",
    "org.matrix.msc3401.call",
    CALL_MEMBER_TYPE,
)

/** State of the Buzzar space, the one room that isn't a world. */
internal val READABLE_SPACE_STATE = setOf(
    "m.room.create",
    "m.room.name",
    "m.room.avatar",
    "m.room.member",
    "m.room.power_levels",
    "m.space.child",
)

private val READABLE_TIMELINE = setOf("m.room.message", "m.sticker", "m.room.redaction")

internal fun canSeeState(kind: RoomKind, type: String): Boolean = type in if (kind == RoomKind.World) READABLE_STATE else READABLE_SPACE_STATE

internal fun canSeeTimeline(type: String?): Boolean = type in READABLE_TIMELINE

private val MEMBER_KEYS = setOf("membership", "displayname", "avatar_url", "reason", AVATAR_KEY, LEGACY_AVATAR_KEY)

/** An event as it's handed over: only the fields named here. */
internal fun visibleEvent(raw: JsonObject): JsonObject = buildJsonObject {
    val type = raw["type"].textOrNull().orEmpty()
    val content = raw["content"] as? JsonObject ?: JsonObject(emptyMap())
    put("type", type)
    raw["state_key"].textOrNull()?.let { put("state_key", it) }
    put("content", if (type == "m.room.member") JsonObject(content.filterKeys { it in MEMBER_KEYS }) else content)
    for (key in listOf("sender", "event_id", "room_id", "redacts")) raw[key].textOrNull()?.let { put(key, it) }
    raw["origin_server_ts"]?.takeIf { it.numberOrNull() != null }?.let { put("origin_server_ts", it) }
    (raw["unsigned"] as? JsonObject)?.get("age")?.takeIf { it.numberOrNull() != null }?.let { age ->
        putJsonObject("unsigned") { put("age", age) }
    }
}

// ---- Account data ----

private val ACCOUNT_DATA = setOf(
    "software.haven.world.avatars",
    "software.haven.world.items",
    "software.haven.world.item_keys",
    "software.haven.world.item_clones",
    EXPLORE_SERVERS,
    SCRIPT_GRANTS,
    SPACE_POINTER,
    HOME_POINTER,
    "io.thirdroom.onboarding",
)

/** Ones that name a room, which has to be one the app may use. */
internal val ROOM_POINTERS = mapOf(SPACE_POINTER to RoomKind.Space, HOME_POINTER to RoomKind.World)
internal const val ACCOUNT_DATA_MAX = 64 * 1024

internal fun accountDataTypeOf(value: JsonElement?): String {
    val type = text(value, "account data type")
    return if (type in ACCOUNT_DATA) type else refuse("This account data isn't for this app")
}

internal fun canSeeAccountData(type: String?): Boolean = type in ACCOUNT_DATA

// ---- Sending ----

private val MESSAGE_TYPES = setOf("m.text", "m.emote", "m.notice", "m.image", "m.video", "m.audio", "m.file")
private val MESSAGE_KEYS = listOf("msgtype", "body", "format", "formatted_body", "url", "info", "filename")
private const val MESSAGE_MAX = 60 * 1024
private const val MENTIONS_MAX = 20

/**
 * A message for the world's chat, with only the fields named here. [isInRoom] says whether an event is in the same room, for
 * what it may reply to or edit, and [isMember] who it may mention.
 */
internal fun chatContent(value: JsonElement?, isInRoom: (String) -> Boolean, isMember: (String) -> Boolean): JsonObject {
    val given = limited(value, "Message", MESSAGE_MAX)
    val message = messageFields(given).toMutableMap()
    val relates = given["m.relates_to"]
    if (relates is JsonObject) {
        val reply = (relates["m.in_reply_to"] as? JsonObject)?.get("event_id")
        val edits = relates["event_id"].takeIf { relates["rel_type"].textOrNull() == "m.replace" }
        for (id in listOfNotNull(reply, edits)) {
            if (id.textOrNull()?.let(isInRoom) != true) refuse("That message isn't in this world")
        }
        if (!edits.textOrNull().isNullOrEmpty()) {
            message["m.relates_to"] = buildJsonObject {
                put("rel_type", "m.replace")
                put("event_id", edits!!)
            }
            message["m.new_content"] = JsonObject(messageFields(limited(given["m.new_content"], "Edit", MESSAGE_MAX)))
        } else if (!reply.textOrNull().isNullOrEmpty()) {
            message["m.relates_to"] = buildJsonObject { putJsonObject("m.in_reply_to") { put("event_id", reply!!) } }
        }
    }
    // Always there, so that servers don't look for "@room" in the text
    val mentions = (given["m.mentions"] as? JsonObject)?.get("user_ids") as? JsonArray
    val users = mentions.orEmpty().mapNotNull { it.textOrNull() }.filter(isMember).take(MENTIONS_MAX)
    message["m.mentions"] = buildJsonObject {
        if (users.isNotEmpty()) put("user_ids", JsonArray(users.map(::JsonPrimitive)))
    }
    return JsonObject(message)
}

private fun messageFields(given: JsonObject): Map<String, JsonElement> {
    val message = LinkedHashMap<String, JsonElement>()
    for (key in MESSAGE_KEYS) given[key]?.let { message[key] = it }
    if (message["msgtype"].textOrNull() !in MESSAGE_TYPES) refuse("This kind of message isn't allowed")
    text(message["body"], "message", MESSAGE_MAX)
    if ("url" in message) mxcOf(message["url"])
    (given[VIA_SCRIPT] as? JsonObject)?.let { message[VIA_SCRIPT] = it }
    return message
}

/** Whether a message says a world's script sent it. */
internal fun isFromScript(content: JsonObject): Boolean = VIA_SCRIPT in content

/** How a part of a world is asked about: once, or every time. */
internal enum class StateRule { Edit, Ask }

private val EDITABLE_STATE = mapOf(
    "m.room.name" to StateRule.Edit,
    "m.room.topic" to StateRule.Edit,
    "m.room.avatar" to StateRule.Edit,
    WORLD_TYPE to StateRule.Edit,
    "software.haven.world.rules" to StateRule.Edit,
    "software.haven.world.call" to StateRule.Edit,
    "software.haven.world.map" to StateRule.Edit,
    "software.haven.world.moderation" to StateRule.Edit,
    "m.room.join_rules" to StateRule.Ask,
    "m.room.power_levels" to StateRule.Ask,
    "m.policy.rule.user" to StateRule.Ask,
    "m.policy.rule.server" to StateRule.Ask,
)

internal fun stateRule(type: String, stateKey: String): StateRule {
    val rule = EDITABLE_STATE[type] ?: refuse("This part of a world can't be changed here")
    if (!type.startsWith("m.policy.rule.") && stateKey != "") refuse("Bad state key")
    return rule
}

internal class JoinRules(val content: JsonObject, val allowedRooms: List<String>)

private const val ALLOWED_ROOMS_MAX = 5

internal fun joinRulesContent(value: JsonElement?): JoinRules {
    val given = limited(value, "Join rule", 8 * 1024)
    val rule = given["join_rule"].textOrNull()
    if (rule == "public" || rule == "invite") return JoinRules(buildJsonObject { put("join_rule", rule) }, emptyList())
    val allow = given["allow"] as? JsonArray
    if (rule != "restricted" || allow == null || allow.size > ALLOWED_ROOMS_MAX) refuse("This join rule isn't allowed")
    val rooms = allow.map { entry ->
        if ((entry as? JsonObject)?.get("type").textOrNull() == "m.room_membership") roomIdOf((entry as JsonObject)["room_id"]) else refuse("Bad join rule")
    }
    val content = buildJsonObject {
        put("join_rule", "restricted")
        put(
            "allow",
            buildJsonArray {
                rooms.forEach { id ->
                    add(
                        buildJsonObject {
                            put("type", "m.room_membership")
                            put("room_id", id)
                        }
                    )
                }
            }
        )
    }
    return JoinRules(content, rooms)
}

/** A ban rule, which has to be kept under its own entity's key: another's would replace that one. */
internal fun policyRuleContent(value: JsonElement?, stateKey: String): JsonObject {
    val given = limited(value, "Rule", 8 * 1024)
    if (given.isEmpty()) return given
    val entity = text(given["entity"], "entity", 255)
    if (stateKey != "rule:$entity") refuse("Bad state key")
    if (given["recommendation"].textOrNull() != "m.ban") refuse("This kind of rule isn't allowed")
    val reason = optionalText(given["reason"], "reason", 512)
    return buildJsonObject {
        put("entity", entity)
        put("recommendation", "m.ban")
        reason?.let { put("reason", it) }
    }
}

private val LEVELS = listOf("ban", "kick", "invite", "redact", "state_default", "events_default")
private const val LEVEL_MAX = 1000
private const val ADMIN = 100
private const val MODERATOR = 50

private fun level(value: JsonElement?): Int {
    val n = value.numberOrNull()
    return if (n != null && n % 1.0 == 0.0 && abs(n) <= LEVEL_MAX) n.toInt() else bad("Bad permission level")
}

private fun levelIn(levels: JsonElement?, key: String): Double? = (levels as? JsonObject)?.get(key).numberOrNull()

private fun shown(level: Double?): String = when {
    level == null -> "default"
    level % 1.0 == 0.0 && abs(level) < 1e15 -> level.toLong().toString()
    else -> level.toString()
}

private const val MAX_CHANGES = 12

internal class PowerLevelChanges(val content: JsonObject, val lines: List<String>)

/**
 * Every difference a change of permissions makes, a line each, for the question. Refuses one that lowers an admin or me,
 * changes what everyone else starts with, or is too long to be read.
 */
internal fun powerLevelChanges(before: JsonObject, after: JsonElement?, me: String): PowerLevelChanges {
    val given = limited(after, "Permissions", 60 * 1024)
    val lines = ArrayList<String>()
    val content = LinkedHashMap<String, JsonElement>()
    val base = levelIn(before, "users_default") ?: 0.0
    val known = setOf("users", "events", "notifications", "users_default") + LEVELS
    for (key in before.keys + given.keys) {
        if (key in known) continue
        // Others' own (Synapse has "historical"): kept as they are
        val was = before[key]
        if (was == null || was != given[key]) refuse("This permission can't be changed here")
        content[key] = was
    }
    // Old rooms can have levels written as text, which can't be compared here
    for (levels in listOf(before, before["users"], before["events"], before["notifications"])) {
        if (levels is JsonObject && levels.values.any { it.textOrNull() != null }) refuse("This world's permissions can't be changed here")
    }
    val givenDefault = given["users_default"]
    if ((if (givenDefault == null) 0.0 else level(givenDefault).toDouble()) != base) refuse("What everyone starts with can't be changed here")
    if (base != 0.0 || givenDefault != null) content["users_default"] = JsonPrimitive(base.toInt())

    val users = when (val value = given["users"]) {
        null -> JsonObject(emptyMap())
        is JsonObject -> value
        else -> bad("Bad permissions")
    }
    content["users"] = users
    for (id in (before["users"] as? JsonObject)?.keys.orEmpty() + users.keys) {
        val from = levelIn(before["users"], id) ?: base
        val to = users[id]?.let { level(it).toDouble() } ?: base
        if (from == to) continue
        if (to < from && (id == me || from >= ADMIN)) refuse("An admin's permissions can't be lowered here")
        lines += "${userIdOf(id)}: ${shown(from)} → ${shown(to)}"
    }
    for (key in LEVELS) {
        val from = levelIn(before, key)
        val to = given[key]?.let { level(it).toDouble() }
        given[key]?.let { content[key] = it }
        if (from != to) lines += "$key: ${shown(from)} → ${shown(to)}"
    }
    for (group in listOf("events", "notifications")) {
        val next = given[group]
        if (next != null && next !is JsonObject) bad("Bad permissions")
        val entries = next as? JsonObject
        entries?.let { content[group] = it }
        for (key in (before[group] as? JsonObject)?.keys.orEmpty() + entries?.keys.orEmpty()) {
            val from = levelIn(before[group], key)
            val to = entries?.get(key)?.let { level(it).toDouble() }
            if (from != to) lines += "${quoted(key)}: ${shown(from)} → ${shown(to)}"
        }
    }
    if (lines.size > MAX_CHANGES) refuse("That's too many changes at once")
    return PowerLevelChanges(JsonObject(content), lines)
}

private val OPEN_EVENTS = setOf("m.room.message", "m.sticker", "org.matrix.msc3401.call", CALL_MEMBER_TYPE, "org.matrix.msc3815.member.world")
private val ALIAS = Regex("[A-Za-z0-9._=\\-/]+")
private const val INITIAL_STATE_MAX = 20

internal class NewWorld(
    val name: String,
    val topic: String?,
    val alias: String?,
    val isPublic: Boolean,
    val initialState: List<JsonObject>,
    val powerLevels: JsonObject?,
)

/** What a new world is made of: never encrypted, and nothing but a world. */
internal fun newWorld(value: JsonElement?): NewWorld {
    val given = limited(value, "World", 60 * 1024)
    val initialState = (given["initial_state"] as? JsonArray).orEmpty().take(INITIAL_STATE_MAX).map { event ->
        val content = (event as? JsonObject)?.get("content") as? JsonObject ?: bad("Bad world")
        val type = text(event["type"], "state type")
        if (stateRule(type, "") != StateRule.Edit) refuse("A world can't be made with that")
        buildJsonObject {
            put("type", type)
            put("state_key", "")
            put("content", content)
        }
    }
    if (initialState.none { it["type"].textOrNull() == WORLD_TYPE }) refuse("That isn't a world")
    val powerLevels = given["power_levels"]?.let { newWorldLevels(limited(it, "Permissions", 8 * 1024)) }
    val alias = optionalText(given["alias"], "address", 200)
    if (alias != null && !ALIAS.matches(alias)) bad("Bad address")
    return NewWorld(
        name = text(given["name"], "name", 255),
        topic = optionalText(given["topic"], "topic", 4096),
        alias = alias,
        isPublic = given["is_public"].isTrue(),
        initialState = initialState,
        powerLevels = powerLevels,
    )
}

/** What a new world is like, not who is who in it: nobody else starts with more than others do. */
private fun newWorldLevels(levels: JsonObject): JsonObject = buildJsonObject {
    for (key in LEVELS) {
        val value = levels[key]?.let(::level) ?: continue
        if (key !in setOf("invite", "events_default") && value < MODERATOR) refuse("That world isn't safe")
        put(key, value)
    }
    (levels["events"] as? JsonObject)?.let { events ->
        putJsonObject("events") {
            // What everyone may do in a world by default: talk and be in its call, not change it
            for ((type, value) in events) {
                val level = level(value)
                if (level < MODERATOR && type !in OPEN_EVENTS) refuse("That world isn't safe")
                put(type, level)
            }
        }
    }
}

// ---- Calls ----

/** This device's membership key in an instance of a world's LiveKit call. */
internal fun callMemberKey(userId: String, deviceId: String, instance: JsonElement?): String =
    "_${userId}_${deviceId}_$RTC_APPLICATION${instanceOf(instance)}"

/** The room name LiveKit knows an instance by. */
internal fun liveKitRoomName(roomId: String, instance: JsonElement?): String {
    val id = instanceOf(instance)
    return if (id == "main") roomId else "$roomId|$id"
}

internal fun callMemberContent(value: JsonElement?, deviceId: String): JsonObject {
    val given = limited(value, "Call membership", 16 * 1024)
    if (given.isEmpty()) return given
    if (given["application"].textOrNull() != RTC_APPLICATION || given["device_id"].textOrNull() != deviceId) refuse("Bad call membership")
    return given
}

/** A LiveKit service's address: https, with no sign-in, query or fragment. */
internal fun liveKitServiceOf(value: JsonElement?): String? {
    val s = value.textOrNull()?.takeIf { it.length <= 512 } ?: return null
    val uri = runCatching { URI(s).normalize() }.getOrNull() ?: return null
    val host = uri.host?.lowercase() ?: return null
    if (!"https".equals(uri.scheme, ignoreCase = true) || uri.rawUserInfo != null || uri.rawQuery != null || uri.rawFragment != null) return null
    if (".." in uri.rawPath.orEmpty().split('/')) return null
    if (uri.port != -1 && uri.port !in 1..65535) return null
    val port = if (uri.port == -1 || uri.port == 443) "" else ":${uri.port}"
    return ("https://$host$port" + uri.rawPath.orEmpty()).trimEnd('/')
}

private val PRIVATE_HOST =
    Regex("(^|.*\\.)(localhost|local|internal|intranet|lan|home|corp|private|test|invalid|onion|home\\.arpa)", RegexOption.IGNORE_CASE)
private val NUMERIC_HOST = Regex("[\\d.]+")

/** Whether an address is out on the internet, by its name: never something on the user's own network. */
internal fun isPublicHost(address: String): Boolean {
    val host = runCatching { URI(address).host }.getOrNull()?.trimEnd('.') ?: return false
    return "." in host && ":" !in host && !NUMERIC_HOST.matches(host) && !PRIVATE_HOST.matches(host)
}

/** Whether someone in a call says it's on this service, by the call's own state. */
internal fun saysLiveKitService(content: JsonElement?, address: String): Boolean {
    if (content !is JsonObject) return false
    return listOf("foci_preferred", "rtc_transports").flatMap { (content[it] as? JsonArray).orEmpty() }.any { transport ->
        transport is JsonObject && transport["type"].textOrNull() == "livekit" && liveKitServiceOf(transport["livekit_service_url"]) == address
    }
}

// ---- How often ----

/** At most so many of each action a minute, refilled steadily. */
internal class RateLimit(private val now: () -> Long = System::currentTimeMillis) {
    private class Bucket(var left: Double, var at: Long)

    private val buckets = HashMap<String, Bucket>()

    @Synchronized
    fun take(action: String, perMinute: Int) {
        val now = now()
        val bucket = buckets.getOrPut(action) { Bucket(perMinute.toDouble(), now) }
        bucket.left = minOf(perMinute.toDouble(), bucket.left + (now - bucket.at) / 60_000.0 * perMinute)
        bucket.at = now
        if (bucket.left < 1) throw RelayException("M_LIMIT_EXCEEDED", "Too many requests", 429)
        bucket.left -= 1
    }
}
