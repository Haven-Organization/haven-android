/*
 * Copyright (c) 2026 Haven
 *
 * SPDX-License-Identifier: AGPL-3.0-only
 */

package io.element.android.features.social.impl.data

import com.google.common.truth.Truth.assertThat
import io.element.android.features.social.impl.msc.HavenAccountData
import io.element.android.libraries.emoji.api.imagepacks.ImageUsage
import io.element.android.libraries.emoji.api.imagepacks.RecentPackImage
import io.element.android.libraries.matrix.api.HavenRawCredentials
import io.element.android.libraries.matrix.api.MatrixClient
import io.element.android.libraries.matrix.test.FakeMatrixClient
import kotlinx.coroutines.test.runTest
import okhttp3.OkHttpClient
import okhttp3.mockwebserver.Dispatcher
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.RecordedRequest
import org.json.JSONObject
import org.junit.After
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import java.util.concurrent.ConcurrentHashMap

/** Haven: the custom emoji and stickers picked, in Haven Desktop's `Haven.recentPackImages`. */
@RunWith(RobolectricTestRunner::class)
class RecentPackImagesTest {
    private val shared = ConcurrentHashMap<String, String>()

    private val server = MockWebServer().apply {
        dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                val type = request.requestUrl!!.pathSegments.last()
                return shared[type]?.let { MockResponse().setBody(it) } ?: MockResponse().setResponseCode(404).setBody("{\"errcode\":\"M_NOT_FOUND\"}")
            }
        }
        start()
    }

    @After
    fun tearDown() = server.shutdown()

    private fun store(): DefaultHavenAccountDataStore {
        val homeserverUrl = server.url("/").toString()
        val client = object : MatrixClient by FakeMatrixClient(
            getAccountDataLambda = { type -> Result.success(shared[type]) },
            setAccountDataLambda = { type, content -> Result.success(Unit).also { shared[type] = content } },
        ) {
            override suspend fun havenRawCredentials() = Result.success(HavenRawCredentials(homeserverUrl, "token"))
        }
        return DefaultHavenAccountDataStore(client, SocialHttpApi(client, OkHttpClient()), RuntimeEnvironment.getApplication())
    }

    private fun settings() = JSONObject(shared[HavenAccountData.ELEMENT_WEB_SETTINGS]!!)

    @Test
    fun `a pick goes first, counted, kept apart by kind, and Desktop's other settings stay`() = runTest {
        shared[HavenAccountData.ELEMENT_WEB_SETTINGS] = JSONObject().put("Haven.emojiPickerGrouping", "pack").toString()
        val recents = DefaultRecentPackImages(store(), backgroundScope)
        recents.record(ImageUsage.Emoticon, "mxc://s/a")
        recents.record(ImageUsage.Emoticon, "mxc://s/b")
        recents.record(ImageUsage.Emoticon, "mxc://s/a")
        recents.record(ImageUsage.Sticker, "mxc://s/s")

        val stored = settings()
        assertThat(stored.getString("Haven.emojiPickerGrouping")).isEqualTo("pack")
        val emoticon = stored.getJSONObject("Haven.recentPackImages").getJSONArray("emoticon")
        assertThat(emoticon.getJSONObject(0).getString("mxc")).isEqualTo("mxc://s/a")
        assertThat(emoticon.getJSONObject(0).getInt("total")).isEqualTo(2)
        assertThat(emoticon.getJSONObject(1).getString("mxc")).isEqualTo("mxc://s/b")
        assertThat(recents.get(ImageUsage.Sticker)).containsExactly(RecentPackImage("mxc://s/s", 1))
    }

    @Test
    fun `read most used first, then most recently used`() = runTest {
        val emoticon = """[{"mxc": "mxc://s/new", "total": 1}, {"mxc": "mxc://s/often", "total": 4}, {"mxc": "mxc://s/old", "total": 1}]"""
        shared[HavenAccountData.ELEMENT_WEB_SETTINGS] = JSONObject("""{"Haven.recentPackImages": {"emoticon": $emoticon, "sticker": []}}""").toString()
        val recents = DefaultRecentPackImages(store(), backgroundScope)
        assertThat(recents.get(ImageUsage.Emoticon).map { it.mxc }).containsExactly("mxc://s/often", "mxc://s/new", "mxc://s/old").inOrder()
    }

    @Test
    fun `this device's own settings don't take them away from Desktop`() = runTest {
        val store = store()
        store.setDeviceOnly(true).getOrThrow()
        DefaultRecentPackImages(store, backgroundScope).record(ImageUsage.Sticker, "mxc://s/s")
        assertThat(settings().getJSONObject("Haven.recentPackImages").getJSONArray("sticker").length()).isEqualTo(1)
    }
}
