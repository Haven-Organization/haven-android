/*
 * Copyright (c) 2026 Haven
 *
 * SPDX-License-Identifier: AGPL-3.0-only
 */

package io.element.android.libraries.matrix.ui.externalhandle

import com.google.common.truth.Truth.assertThat
import io.element.android.libraries.matrix.ui.R
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class ExternalHandlesTest {
    private val user = "@fedi_alice_example.social:example.org"
    private val bot = "@fediverse:example.org"
    private val profileRoom = "!profile:example.org"

    private fun connection(
        platform: String? = "activitypub",
        value: String? = "@alice@example.social",
        uri: String? = "https://example.social/@alice",
        unstable: Boolean = false,
    ) = JSONObject().apply {
        val prefix = if (unstable) "org.matrix.msc4607." else ""
        platform?.let { put(prefix + "platform", it) }
        value?.let { put(prefix + "value", it) }
        uri?.let { put("uri", it) }
        put("description", "Fediverse")
        put(prefix + "icon", "mxc://example.org/icon")
    }

    private fun profile(vararg connections: JSONObject, key: String = ExternalHandles.CONNECTIONS_STABLE_KEY) =
        JSONObject().put(key, JSONArray(connections.toList())).put("org.matrix.msc4501.social.profile_room", JSONObject().put("room_id", profileRoom))

    private val msc4503 = JSONObject().put(
        ExternalHandles.EXTERNAL_HANDLE_UNSTABLE_KEY,
        JSONObject()
            .put("handle", "@old@example.social")
            .put("protocol", JSONObject().put("id", "activitypub").put("displayname", "Fediverse").put("avatar_url", "mxc://example.org/p"))
            .put("url", "https://example.social/@old"),
    )

    @Test
    fun `the first connection with a platform and a value is the handle`() {
        val handle = ExternalHandles.ofProfile(profile(connection(platform = null), connection(unstable = true)), msc4503Enabled = false)!!
        assertThat(handle.handle).isEqualTo("@alice@example.social")
        assertThat(handle.platform).isEqualTo("activitypub")
        assertThat(handle.platformName).isEqualTo("Fediverse")
        assertThat(handle.iconMxc).isEqualTo("mxc://example.org/icon")
        assertThat(handle.url).isEqualTo("https://example.social/@alice")
        assertThat(handle.source).isEqualTo(ExternalHandle.Source.MSC4607)
        assertThat(handle.builtInIcon).isEqualTo(R.drawable.haven_network_fediverse)
    }

    @Test
    fun `the unstable connections field, long values and odd links`() {
        assertThat(ExternalHandles.ofProfile(profile(connection(), key = ExternalHandles.CONNECTIONS_UNSTABLE_KEY), false)?.handle)
            .isEqualTo("@alice@example.social")
        assertThat(ExternalHandles.ofProfile(profile(connection(value = "a".repeat(201))), false)).isNull()
        assertThat(ExternalHandles.ofProfile(profile(connection(uri = "javascript:alert(1)")), false)?.url).isNull()
        assertThat(ExternalHandles.ofProfile(profile(connection(platform = "matrix")), false)?.builtInIcon).isNull()
    }

    @Test
    fun `MSC4503 is only read with its lab on, and MSC4607 wins`() {
        assertThat(ExternalHandles.ofProfile(msc4503, msc4503Enabled = false)).isNull()
        val old = ExternalHandles.ofProfile(msc4503, msc4503Enabled = true)!!
        assertThat(old.handle).isEqualTo("@old@example.social")
        assertThat(old.source).isEqualTo(ExternalHandle.Source.MSC4503)
        assertThat(old.builtInIcon).isNull()
        val both = profile(connection()).put(ExternalHandles.EXTERNAL_HANDLE_UNSTABLE_KEY, msc4503.get(ExternalHandles.EXTERNAL_HANDLE_UNSTABLE_KEY))
        assertThat(ExternalHandles.ofProfile(both, msc4503Enabled = true)?.handle).isEqualTo("@alice@example.social")
    }

    @Test
    fun `the profile room in either shape`() {
        assertThat(ExternalHandles.profileRoomId(profile(connection()))).isEqualTo(profileRoom)
        assertThat(ExternalHandles.profileRoomId(JSONObject().put("org.matrix.msc4501.social.profile_room_id", "!old:example.org"))).isEqualTo("!old:example.org")
        assertThat(ExternalHandles.profileRoomId(JSONObject())).isNull()
    }

    private fun verified(
        sender: String = bot,
        userId: String = user,
        content: JSONObject = connection(unstable = true),
        stateKey: String = "activitypub",
    ) = JSONObject()
        .put("type", ExternalHandles.VERIFIED_CONNECTION_EVENT)
        .put("state_key", stateKey)
        .put("sender", sender)
        .put("content", content.put("user_id", userId))
        .toString()

    private fun bridge(bot: String = this.bot, protocol: String = "activitypub", type: String = "m.bridge") = JSONObject()
        .put("type", type)
        .put("state_key", "x")
        .put("sender", bot)
        .put("content", JSONObject().put("bridgebot", bot).put("protocol", JSONObject().put("id", protocol)))
        .toString()

    private val handle = ExternalHandles.connectionHandle(profile(connection()))

    @Test
    fun `a handle the platform's bridge bot vouched for`() {
        assertThat(ExternalHandles.vouchOf(user, handle, verified(), listOf(bridge())))
            .isEqualTo(ExternalHandles.Vouch("@alice@example.social", "activitypub", bot))
        assertThat(ExternalHandles.vouchOf(user, handle, verified(), listOf(bridge(type = "uk.half-shot.bridge")))?.handle).isEqualTo("@alice@example.social")
    }

    @Test
    fun `not vouched for`() {
        val bridges = listOf(bridge())
        // No event, or an empty one
        assertThat(ExternalHandles.vouchOf(user, handle, null, bridges)).isNull()
        assertThat(ExternalHandles.vouchOf(user, handle, JSONObject().put("type", ExternalHandles.VERIFIED_CONNECTION_EVENT)
            .put("state_key", "activitypub").put("sender", bot).put("content", JSONObject()).toString(), bridges)).isNull()
        // For someone else
        assertThat(ExternalHandles.vouchOf(user, handle, verified(userId = "@bob:example.org"), bridges)).isNull()
        // Sent by the user, someone who isn't the bridge bot, or a bot on another server
        assertThat(ExternalHandles.vouchOf(user, handle, verified(sender = user), bridges + bridge(bot = user))).isNull()
        assertThat(ExternalHandles.vouchOf(user, handle, verified(sender = "@admin:example.org"), bridges)).isNull()
        assertThat(ExternalHandles.vouchOf(user, handle, verified(sender = "@fediverse:other.org"), listOf(bridge(bot = "@fediverse:other.org"))))
            .isNull()
        // The bot bridges another platform
        assertThat(ExternalHandles.vouchOf(user, handle, verified(), listOf(bridge(protocol = "atproto")))).isNull()
        // A different handle, link or platform
        assertThat(ExternalHandles.vouchOf(user, handle, verified(content = connection(value = "@eve@example.social")), bridges)).isNull()
        assertThat(ExternalHandles.vouchOf(user, handle, verified(content = connection(uri = "https://evil.example/@alice")), bridges)).isNull()
        assertThat(ExternalHandles.vouchOf(user, handle, verified(content = connection(platform = "atproto")), bridges)).isNull()
        // MSC4503 handles are never vouched for
        assertThat(ExternalHandles.vouchOf(user, handle!!.copy(source = ExternalHandle.Source.MSC4503), verified(), bridges)).isNull()
    }

    @Test
    fun `the bridge bot a server names in its well-known`() {
        val wellKnown = JSONObject().put(
            ExternalHandles.WELL_KNOWN_BRIDGE_BOTS_KEY,
            JSONObject().put("activitypub", bot).put("atproto", "@bluesky:other.org").put("nostr", 5),
        )
        assertThat(ExternalHandles.bridgeBotOf(wellKnown, "example.org", "activitypub")).isEqualTo(bot)
        // On another server, not a string, not named, or no well-known
        assertThat(ExternalHandles.bridgeBotOf(wellKnown, "example.org", "atproto")).isNull()
        assertThat(ExternalHandles.bridgeBotOf(wellKnown, "example.org", "nostr")).isNull()
        assertThat(ExternalHandles.bridgeBotOf(wellKnown, "example.org", "matrix")).isNull()
        assertThat(ExternalHandles.bridgeBotOf(JSONObject(), "example.org", "activitypub")).isNull()
        assertThat(ExternalHandles.bridgeBotOf(null, "example.org", "activitypub")).isNull()
        assertThat(ExternalHandles.wellKnownUrl("example.org:8448")).isEqualTo("https://example.org/.well-known/matrix/client")
        assertThat(ExternalHandles.wellKnownUrl("example.org")).isEqualTo("https://example.org/.well-known/matrix/client")
    }
}
