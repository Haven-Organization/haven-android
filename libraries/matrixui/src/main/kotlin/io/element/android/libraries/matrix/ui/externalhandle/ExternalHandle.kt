/*
 * Copyright (c) 2026 Haven
 *
 * SPDX-License-Identifier: AGPL-3.0-only
 */

package io.element.android.libraries.matrix.ui.externalhandle

import androidx.annotation.DrawableRes
import io.element.android.libraries.matrix.ui.R
import org.json.JSONArray
import org.json.JSONObject

/**
 * Haven: a user's account on another network (a Fediverse handle, say), like Haven Desktop's: from an MSC4607 profile
 * connection, or, with its lab on, MSC4503's `external_handle`.
 */
data class ExternalHandle(
    /** The handle on the other network, e.g. `@alice@example.social`. */
    val handle: String,
    /** The network, e.g. `activitypub`. */
    val platform: String,
    /** The network's name, if given. */
    val platformName: String?,
    /** The network's icon (mxc://), if given. Haven's own logo is shown in its place for the networks it knows. */
    val iconMxc: String?,
    /** Their profile on the other network (http or https only). */
    val url: String?,
    val source: Source,
) {
    enum class Source { MSC4607, MSC4503 }

    /** Haven's own logo for the network, for one it knows (MSC4607 asks clients to prefer their own). */
    @get:DrawableRes
    val builtInIcon: Int?
        get() = if (source == Source.MSC4607) BUILT_IN_ICONS[platform] else null

    companion object {
        private val BUILT_IN_ICONS = mapOf(
            "activitypub" to R.drawable.haven_network_fediverse,
            "atproto" to R.drawable.haven_network_bluesky,
            "nostr" to R.drawable.haven_network_nostr,
        )
    }
}

/** Reading [ExternalHandle]s from profiles, and whether a bridge vouched for one. */
object ExternalHandles {
    const val CONNECTIONS_STABLE_KEY = "m.connections"
    const val CONNECTIONS_UNSTABLE_KEY = "fyi.cisnt.connections"
    const val EXTERNAL_HANDLE_STABLE_KEY = "m.external_handle"
    const val EXTERNAL_HANDLE_UNSTABLE_KEY = "org.matrix.msc4503.external_handle"

    /**
     * Room state the bridge bot sends in a bridged user's profile room: state key the platform, content the connection
     * with the user's ID beside it as `user_id`.
     */
    const val VERIFIED_CONNECTION_EVENT = "software.haven.verified_connection"
    val BRIDGE_EVENTS = listOf("m.bridge", "uk.half-shot.bridge")

    private const val PROFILE_ROOM_KEY = "org.matrix.msc4501.social.profile_room"
    private const val PROFILE_ROOM_ID_LEGACY_KEY = "org.matrix.msc4501.social.profile_room_id"

    /** MSC4607 caps a connection's value at 200 characters. */
    private const val MAX_VALUE_LENGTH = 200

    /**
     * The handle in a global [profile]: its first MSC4607 connection that is an account on another network, else, when
     * [msc4503Enabled] (the lab), its MSC4503 `external_handle`.
     */
    fun ofProfile(profile: JSONObject, msc4503Enabled: Boolean): ExternalHandle? =
        connectionHandle(profile) ?: if (msc4503Enabled) msc4503Handle(profile) else null

    /** The first account on another network in a profile's MSC4607 connections. */
    fun connectionHandle(profile: JSONObject): ExternalHandle? {
        val entries = profile.opt(CONNECTIONS_STABLE_KEY) as? JSONArray ?: profile.opt(CONNECTIONS_UNSTABLE_KEY) as? JSONArray ?: return null
        for (i in 0 until entries.length()) {
            val entry = entries.opt(i) as? JSONObject ?: continue
            handleOfConnection(entry)?.let { return it }
        }
        return null
    }

    /** A connection as an external handle, if it's an account on another network. */
    fun handleOfConnection(entry: JSONObject): ExternalHandle? {
        val platform = entry.field("platform") ?: return null
        val value = entry.field("value")?.takeIf { it.length <= MAX_VALUE_LENGTH } ?: return null
        return ExternalHandle(
            handle = value,
            platform = platform,
            platformName = entry.string("description"),
            iconMxc = entry.field("icon")?.takeIf { it.startsWith("mxc://") },
            url = httpUri(entry.opt("uri")),
            source = ExternalHandle.Source.MSC4607,
        )
    }

    /** A profile's MSC4503 `external_handle`. */
    fun msc4503Handle(profile: JSONObject): ExternalHandle? {
        val raw = profile.opt(EXTERNAL_HANDLE_STABLE_KEY) as? JSONObject ?: profile.opt(EXTERNAL_HANDLE_UNSTABLE_KEY) as? JSONObject ?: return null
        val handle = raw.opt("handle") as? String ?: return null
        val protocol = raw.opt("protocol") as? JSONObject ?: return null
        val id = protocol.opt("id") as? String ?: return null
        return ExternalHandle(
            handle = handle,
            platform = id,
            platformName = protocol.opt("displayname") as? String,
            iconMxc = (protocol.opt("avatar_url") as? String)?.takeIf { it.startsWith("mxc://") },
            url = httpUri(raw.opt("url")),
            source = ExternalHandle.Source.MSC4503,
        )
    }

    /** The MSC4501 profile room a [profile] links to, in the current `{room_id}` shape or the legacy plain ID. */
    fun profileRoomId(profile: JSONObject): String? {
        (profile.opt(PROFILE_ROOM_KEY) as? JSONObject)?.let { return (it.opt("room_id") as? String)?.takeIf(String::isNotEmpty) }
        return (profile.opt(PROFILE_ROOM_ID_LEGACY_KEY) as? String)?.takeIf(String::isNotEmpty)
    }

    /** A bridge bot's word for a user's handle on [platform]: their profile room says [bot] vouched for [handle]. */
    data class Vouch(val handle: String, val platform: String, val bot: String)

    /**
     * The vouch for [handle], when it's from MSC4607 and the bridge vouched for it in [userId]'s profile room, whose state
     * is [verifiedEvent] (the [VERIFIED_CONNECTION_EVENT] with the handle's platform as state key) and [bridgeEvents] (its
     * bridge state), as whole events' raw JSON. Only when the event is for [userId], sent by the bot the room's bridge
     * state names as that platform's bridge bot, on the user's own server and not the user, and holds the same handle,
     * platform and link.
     *
     * Power level alone doesn't count: a local user is admin of their own profile room, and could vouch for any handle.
     * Neither does this alone, as the room's bridge state is theirs to set too: the user's homeserver must also name the
     * bot (see [bridgeBotOf]).
     */
    fun vouchOf(userId: String, handle: ExternalHandle?, verifiedEvent: String?, bridgeEvents: List<String>): Vouch? {
        if (handle == null || handle.source != ExternalHandle.Source.MSC4607 || verifiedEvent == null) return null
        val event = runCatching { JSONObject(verifiedEvent) }.getOrNull() ?: return null
        if (event.optString("type") != VERIFIED_CONNECTION_EVENT || event.opt("state_key") != handle.platform) return null
        val content = event.optJSONObject("content") ?: return null
        if (content.opt("user_id") != userId) return null
        val sender = event.opt("sender") as? String ?: return null
        if (sender == userId || serverOf(sender) != serverOf(userId)) return null
        val isPlatformBot = bridgeEvents.any { json ->
            val bridge = runCatching { JSONObject(json) }.getOrNull() ?: return@any false
            val bridgeContent = bridge.optJSONObject("content") ?: return@any false
            bridge.optString("type") in BRIDGE_EVENTS &&
                bridgeContent.opt("bridgebot") == sender &&
                bridgeContent.optJSONObject("protocol")?.opt("id") == handle.platform
        }
        if (!isPlatformBot) return null
        val vouched = handleOfConnection(content) ?: return null
        val same = vouched.handle == handle.handle && vouched.platform == handle.platform && vouched.url == handle.url
        return if (same) Vouch(handle.handle, handle.platform, sender) else null
    }

    /** Where a homeserver names its bridge bots, in its client well-known: `{ "<platform>": "<bot's Matrix ID>" }`. */
    const val WELL_KNOWN_BRIDGE_BOTS_KEY = "software.haven.bridge_bots"

    /** The client well-known of [server] (a server name, its port left out), where it names its bridge bots. */
    fun wellKnownUrl(server: String) = "https://" + server.replace(Regex(":\\d+$"), "") + "/.well-known/matrix/client"

    /**
     * The bridge bot [server] names for [platform] in its client [wellKnown], under [WELL_KNOWN_BRIDGE_BOTS_KEY]; only an
     * account on that server, as it can't speak for anyone else's. Only the server's admin can change it, so a user can't
     * name a bot of their own.
     */
    fun bridgeBotOf(wellKnown: JSONObject?, server: String, platform: String): String? {
        val bot = wellKnown?.optJSONObject(WELL_KNOWN_BRIDGE_BOTS_KEY)?.opt(platform) as? String ?: return null
        return bot.takeIf { it.startsWith("@") && serverOf(it) == server }
    }

    /** The server name of a Matrix ID. */
    fun serverOf(userId: String) = userId.substringAfter(':', "")

    /** One of MSC4607's fields in a connection: the stable name, or the unstable one. */
    private fun JSONObject.field(name: String): String? = string(name) ?: string("org.matrix.msc4607.$name")

    private fun JSONObject.string(name: String): String? = (opt(name) as? String)?.takeIf(String::isNotEmpty)

    /** A link to open: only http(s). */
    private fun httpUri(value: Any?): String? {
        val text = value as? String ?: return null
        val uri = runCatching { java.net.URI(text) }.getOrNull() ?: return null
        val scheme = uri.scheme?.lowercase()
        return text.takeIf { (scheme == "https" || scheme == "http") && !uri.host.isNullOrEmpty() }
    }
}
