/*
 * Copyright (c) 2026 Haven
 *
 * SPDX-License-Identifier: AGPL-3.0-only
 */

package io.element.android.libraries.emoji.impl.imagepacks

import com.google.common.truth.Truth.assertThat
import io.element.android.libraries.emoji.api.imagepacks.ImageUsage
import io.element.android.libraries.emoji.api.imagepacks.PackImage
import io.element.android.libraries.emoji.api.imagepacks.PackRef
import io.element.android.libraries.emoji.impl.picker.searchImages
import io.element.android.libraries.matrix.api.HavenRawCredentials
import io.element.android.libraries.matrix.api.MatrixClient
import io.element.android.libraries.matrix.api.core.RoomId
import io.element.android.libraries.matrix.test.FakeMatrixClient
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runTest
import okhttp3.OkHttpClient
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.json.JSONArray
import org.json.JSONObject
import org.junit.After
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/** Haven: custom emoji and stickers from image packs, read like Haven Desktop reads them. */
@RunWith(RobolectricTestRunner::class)
class DefaultImagePackServiceTest {
    @get:Rule
    val temporaryFolder = TemporaryFolder()

    private val server = MockWebServer()
    private val roomId = "!emotes:server.org"
    private val otherRoomId = "!other:server.org"

    @After
    fun tearDown() = server.shutdown()

    private fun state(type: String, stateKey: String, content: JSONObject) =
        JSONObject().put("type", type).put("state_key", stateKey).put("content", content)

    private fun image(url: String, vararg usage: String, body: String? = null, animated: Boolean? = null) = JSONObject().apply {
        put("url", url)
        if (usage.isNotEmpty()) put("usage", JSONArray(usage.toList()))
        body?.let { put("body", it) }
        animated?.let { put("info", JSONObject().put("org.matrix.msc4230.is_animated", it)) }
    }

    /** The sliding sync response with the rooms' pack state. */
    private fun syncWithPacks(): String {
        val emotes = JSONArray()
            // Replaced by the stable pack with the same state key
            .put(state("im.ponies.room_emotes", "", JSONObject().put("images", JSONObject().put("old", image("mxc://s/old")))))
            .put(
                state(
                    "m.room.image_pack", "",
                    JSONObject()
                        .put("pack", JSONObject().put("display_name", "Cats").put("usage", JSONArray().put("emoticon")))
                        .put(
                            "images",
                            JSONObject()
                                .put("cat", image("mxc://s/cat", body = "A cat"))
                                .put("catsticker", image("mxc://s/catsticker", "sticker", animated = true))
                                // Not usable: not mxc, or a shortcode with a colon or space
                                .put("web", image("https://tracker.example/cat.png"))
                                .put("bad:code", image("mxc://s/bad"))
                                .put("bad code", image("mxc://s/bad2")),
                        ),
                ),
            )
            .put(state("m.room.name", "", JSONObject().put("name", "Emotes")))
        val other = JSONArray()
            .put(state("m.room.image_pack", "dogs", JSONObject().put("images", JSONObject().put("dog", image("mxc://s/dog")))))
        return JSONObject()
            .put(
                "lists",
                JSONObject().put("packs", JSONObject().put("ops", JSONArray().put(JSONObject().put("room_ids", JSONArray(listOf(otherRoomId, roomId)))))),
            )
            .put(
                "rooms",
                JSONObject()
                    .put(roomId, JSONObject().put("required_state", emotes))
                    .put(otherRoomId, JSONObject().put("name", "Other").put("required_state", other)),
            )
            .toString()
    }

    private fun TestScope.service(
        accountData: MutableMap<String, String> = mutableMapOf(),
    ): DefaultImagePackService {
        val fake = FakeMatrixClient(
            getAccountDataLambda = { Result.success(accountData[it]) },
            setAccountDataLambda = { type, content ->
                accountData[type] = content
                Result.success(Unit)
            },
        )
        val homeserverUrl = server.url("/").toString()
        val client = object : MatrixClient by fake {
            override suspend fun havenRawCredentials() = Result.success(HavenRawCredentials(homeserverUrl, "secret-token"))
        }
        return DefaultImagePackService(client, OkHttpClient(), temporaryFolder.root, backgroundScope)
    }

    @Test
    fun `a room's packs are read from its state, keeping only usable images`() = runTest {
        server.enqueue(MockResponse().setBody(syncWithPacks()))
        val packs = service().allJoinedRoomPacks(forceRefresh = true)

        val request = server.takeRequest()
        assertThat(request.path).isEqualTo("/_matrix/client/unstable/org.matrix.simplified_msc3575/sync?timeout=0")
        assertThat(request.getHeader("Authorization")).isEqualTo("Bearer secret-token")

        // In the room list's order
        assertThat(packs.map { it.ref }).containsExactly(PackRef(otherRoomId, "dogs"), PackRef(roomId, "")).inOrder()
        val cats = packs.first { it.ref.roomId == roomId }
        assertThat(cats.displayName).isEqualTo("Cats")
        assertThat(cats.roomName).isEqualTo("Emotes")
        assertThat(cats.images.map { it.shortcode }).containsExactly("cat", "catsticker")
        val cat = cats.images.first { it.shortcode == "cat" }
        assertThat(cat.label).isEqualTo("A cat")
        // The pack's usage, unless the image has its own
        assertThat(cat.usages).containsExactly(ImageUsage.Emoticon)
        val sticker = cats.images.first { it.shortcode == "catsticker" }
        assertThat(sticker.usages).containsExactly(ImageUsage.Sticker)
        assertThat(sticker.isAnimated).isTrue()
        // With no usage at all, both; with no name, the state key
        val dogs = packs.first { it.ref.roomId == otherRoomId }
        assertThat(dogs.displayName).isEqualTo("dogs")
        assertThat(dogs.images.single().usages).containsExactly(ImageUsage.Emoticon, ImageUsage.Sticker)
    }

    @Test
    fun `the room's packs and the favourites are offered, each once, with only images for the use`() = runTest {
        server.enqueue(MockResponse().setBody(syncWithPacks()))
        val accountData = mutableMapOf<String, String>()
        val service = service(accountData)
        service.setFavoriteRefs(setOf(PackRef(otherRoomId, "dogs"), PackRef(roomId, ""))).getOrThrow()
        // Both the stable and the unstable type, for other clients
        assertThat(accountData.keys).containsExactly("m.image_pack.rooms", "im.ponies.emote_rooms")
        assertThat(service.favoriteRefs()).containsExactly(PackRef(otherRoomId, "dogs"), PackRef(roomId, ""))

        val emoticons = service.packsFor(RoomId(roomId), ImageUsage.Emoticon)
        assertThat(emoticons.map { it.ref }).containsExactly(PackRef(roomId, ""), PackRef(otherRoomId, "dogs")).inOrder()
        assertThat(emoticons.first().images.map { it.shortcode }).containsExactly("cat")

        val stickers = service.packsFor(RoomId(roomId), ImageUsage.Sticker)
        assertThat(stickers.first().images.map { it.shortcode }).containsExactly("catsticker")
    }

    @Test
    fun `the packs are there straight away after a restart`() = runTest {
        server.enqueue(MockResponse().setBody(syncWithPacks()))
        service().allJoinedRoomPacks(forceRefresh = true)

        // The server's gone: the saved copy is shown
        server.shutdown()
        val restarted = service().allJoinedRoomPacks(forceRefresh = false)
        assertThat(restarted.map { it.ref }).containsExactly(PackRef(otherRoomId, "dogs"), PackRef(roomId, ""))
    }

    @Test
    fun `a search finds custom emoji by shortcode or description, shortcode matches first`() {
        fun image(shortcode: String, body: String? = null) =
            PackImage(PackRef(roomId, ""), shortcode, "mxc://s/$shortcode", body, ImageUsage.entries.toSet(), null, null, false)
        val pack = io.element.android.libraries.emoji.api.imagepacks.ImagePack(
            ref = PackRef(roomId, ""),
            displayName = "Pack",
            iconUrl = null,
            roomName = null,
            images = listOf(image("dog", body = "A cat's friend"), image("bigcat"), image("cat"), image("other")),
        )
        assertThat(listOf(pack).searchImages(" cat ").map { it.shortcode }).containsExactly("cat", "bigcat", "dog").inOrder()
        assertThat(listOf(pack).searchImages("  ")).isEmpty()
    }

    @Test
    fun `animated images are told from still ones by their bytes`() {
        fun bytes(vararg values: Int) = ByteArray(values.size) { values[it].toByte() }
        val png = bytes(0x89, 'P'.code, 'N'.code, 'G'.code, 0x0D, 0x0A, 0x1A, 0x0A)
        fun chunk(type: String) = bytes(0, 0, 0, 0) + type.toByteArray() + bytes(0, 0, 0, 0)
        // An APNG's acTL chunk comes before the image data
        assertThat(AnimatedImageSniffer.isAnimated(png + chunk("IHDR") + chunk("acTL"))).isTrue()
        assertThat(AnimatedImageSniffer.isAnimated(png + chunk("IHDR") + chunk("IDAT") + chunk("acTL"))).isFalse()

        val webpHeader = "RIFF".toByteArray() + bytes(0, 0, 0, 0) + "WEBPVP8X".toByteArray() + bytes(0, 0, 0, 0)
        assertThat(AnimatedImageSniffer.isAnimated(webpHeader + bytes(0x02, 0, 0, 0))).isTrue()
        assertThat(AnimatedImageSniffer.isAnimated(webpHeader + bytes(0x00, 0, 0, 0))).isFalse()

        // A GIF with two images, and with one
        val gifHeader = "GIF89a".toByteArray() + bytes(1, 0, 1, 0, 0, 0, 0)
        val frame = bytes(0x2C, 0, 0, 0, 0, 1, 0, 1, 0, 0, 2, 1, 0, 0)
        assertThat(AnimatedImageSniffer.isAnimated(gifHeader + frame + frame + bytes(0x3B))).isTrue()
        assertThat(AnimatedImageSniffer.isAnimated(gifHeader + frame + bytes(0x3B))).isFalse()
        assertThat(AnimatedImageSniffer.isAnimated("not an image".toByteArray())).isFalse()
    }

    @Test
    fun `image pack references name the pack's own room and its servers, not for the destination's own packs`() = runTest {
        fun image(roomId: String, shortcode: String) =
            PackImage(PackRef(roomId, "pack"), shortcode, "mxc://s/$shortcode", null, setOf(ImageUsage.Emoticon), null, null, false)
        val space = "!space:example.org"
        val private = "!private:example.org"
        val destination = "!chat:example.org"
        val images = listOf(image(space, "wave"), image(space, "wave"), image(private, "secret"), image(destination, "local"))
        val json = buildImageSourcePacks(images, destination) { roomId ->
            when (roomId) {
                space -> listOf("example.org", "other.net")
                else -> null
            }
        }
        val packs = JSONObject(json!!)
        // Only the shareable pack's image, once; not the private room's, nor the destination's own
        assertThat(packs.keys().asSequence().toList()).containsExactly("mxc://s/wave")
        val wave = packs.getJSONObject("mxc://s/wave")
        assertThat(wave.getString("room_id")).isEqualTo(space)
        assertThat(wave.getString("state_key")).isEqualTo("pack")
        assertThat(wave.getString("shortcode")).isEqualTo("wave")
        assertThat(wave.getJSONArray("via").toString()).isEqualTo(JSONArray(listOf("example.org", "other.net")).toString())
        // Only the destination's own packs: nothing to send
        assertThat(buildImageSourcePacks(listOf(image(destination, "local")), destination) { listOf("example.org") }).isNull()
    }

    @Test
    fun `the servers of a matrix to link`() {
        assertThat(viaFromPermalink("https://matrix.to/#/!a:b.org/\$e?via=b.org&via=c.net&via=d%3A8448"))
            .containsExactly("b.org", "c.net", "d:8448").inOrder()
        assertThat(viaFromPermalink("https://matrix.to/#/#alias:b.org")).isEmpty()
    }
}
