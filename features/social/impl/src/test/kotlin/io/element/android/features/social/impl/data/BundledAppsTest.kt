/*
 * Copyright (c) 2026 Haven
 *
 * SPDX-License-Identifier: AGPL-3.0-only
 */

package io.element.android.features.social.impl.data

import com.google.common.truth.Truth.assertThat
import io.element.android.features.social.api.GameSource
import org.json.JSONObject
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import java.io.File
import java.io.FileNotFoundException

/** Haven: the widgets and games built into the app, named like Haven Desktop names them, so pins carry across. */
@RunWith(RobolectricTestRunner::class)
class BundledAppsTest {
    private fun parse(json: String, assets: Set<String> = emptySet()) = BundledApps.parse(JSONObject(json)) { path ->
        if (path in assets) ByteArray(1) else throw FileNotFoundException(path)
    }

    @Test
    fun `the shipped list has the bridge widgets, Buzzar and CrappyBird, with Haven Desktop's ids`() {
        // The module's tests run in its folder; the list is at the repository's root.
        val list = File("../../../bundled-apps/bundled.json").readText()
        // Every file it names is taken to be in the app, as the build puts them there
        val bundled = BundledApps.parse(JSONObject(list)) { ByteArray(1) }

        assertThat(bundled.widgets.map { it.id }).containsAtLeast("bundled:buzzar", "bundled:fediverse", "bundled:bluesky", "bundled:nostr")
        assertThat(bundled.games.map { it.id }).contains("bundled:crappybird")
        assertThat(bundled.widgets.all { it.bundled } && bundled.games.all { it.bundled }).isTrue()
        // The bridges' sites are in the app, each on a host of its own
        val fediverse = bundled.widgets.first { it.id == "bundled:fediverse" }
        assertThat(fediverse.assetRoot).isEqualTo("$BUNDLED_APPS_ASSETS/bridges/fediverse")
        assertThat(JSONObject(fediverse.contentJson).getString("url")).startsWith("https://fediverse.bundled.haven-android.invalid/index.html")
        // Opened instead of the bridges' own pages, which they put in rooms
        assertThat(fediverse.isCopyOf("https://glowers.club/widget?matrix_user_id=\$matrix_user_id&theme=\$theme&widgetId=x")).isTrue()
        assertThat(fediverse.isCopyOf("https://glowers.club/widget/other")).isFalse()
        assertThat(fediverse.isCopyOf("https://glowers.club.evil.org/widget")).isFalse()
        assertThat(bundled.widgets.filter { it.isCopyOf("https://nostr.haven.software/widget") }.map { it.id }).containsExactly("bundled:nostr")
        // Buzzar is on the web, with what it needs of the phone
        val buzzar = bundled.widgets.first { it.id == "bundled:buzzar" }
        assertThat(buzzar.assetRoot).isNull()
        assertThat(buzzar.worldRelay).isTrue()
        assertThat(buzzar.microphone).isTrue()
        assertThat(buzzar.sharedMemory).isTrue()
    }

    @Test
    fun `a widget whose site isn't in the app is left out`() {
        val bundled = parse(
            """{"bundled": [
                {"id": "here", "type": "widget", "name": "Here", "url": "sites/here/index.html"},
                {"id": "gone", "type": "widget", "name": "Gone", "url": "sites/gone/index.html"}
            ]}""",
            assets = setOf("sites/here/index.html"),
        )
        assertThat(bundled.widgets.map { it.id }).containsExactly("bundled:here")
    }

    @Test
    fun `a site in the app needs an id that can be a host name`() {
        val bundled = parse(
            """{"bundled": [{"id": "Not_A_Host", "type": "widget", "name": "Bad", "url": "sites/bad/index.html"}]}""",
            assets = setOf("sites/bad/index.html"),
        )
        assertThat(bundled.widgets).isEmpty()
    }

    @Test
    fun `what's asked of the phone is only for https sites`() {
        val bundled = parse(
            """{"bundled": [
                {"id": "secure", "type": "widget", "name": "Secure", "url": "https://example.org/",
                    "microphone": true, "shared_memory": true, "world_relay": true},
                {"id": "plain", "type": "widget", "name": "Plain", "url": "http://example.org/",
                    "microphone": true, "shared_memory": true, "world_relay": true}
            ]}""",
        )
        val secure = bundled.widgets.first { it.id == "bundled:secure" }
        val plain = bundled.widgets.first { it.id == "bundled:plain" }
        assertThat(listOf(secure.microphone, secure.sharedMemory, secure.worldRelay)).containsExactly(true, true, true)
        assertThat(listOf(plain.microphone, plain.sharedMemory, plain.worldRelay)).containsExactly(false, false, false)
    }

    @Test
    fun `entries that aren't a widget or game, have no name, or repeat an id are ignored`() {
        val bundled = parse(
            """{"bundled": [
                {"id": "game", "type": "game", "name": "Game", "url": "games/game.xdc"},
                {"id": "game", "type": "game", "name": "Again", "url": "games/again.xdc"},
                {"id": "nameless", "type": "game", "url": "games/nameless.xdc"},
                {"id": "other", "type": "other", "name": "Other", "url": "https://example.org/"},
                {"id": "script", "type": "widget", "name": "Script", "url": "javascript:alert(1)"}
            ]}""",
        )
        assertThat(bundled.games.map { it.id }).containsExactly("bundled:game")
        assertThat(bundled.games.single().source).isEqualTo(GameSource.Web("games/game.xdc"))
        assertThat(bundled.widgets).isEmpty()
    }

    @Test
    fun `a Flash game is one by its file, unless it says otherwise`() {
        val bundled = parse(
            """{"bundled": [
                {"id": "swf", "type": "game", "name": "Swf", "url": "games/a.swf"},
                {"id": "xdc", "type": "game", "name": "Xdc", "url": "games/b.xdc", "flash": true}
            ]}""",
        )
        assertThat(bundled.games.associate { it.id to it.flash }).containsExactly("bundled:swf", true, "bundled:xdc", true)
    }
}
