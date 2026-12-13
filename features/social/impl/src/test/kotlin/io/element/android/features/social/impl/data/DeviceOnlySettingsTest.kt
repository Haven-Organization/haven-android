/*
 * Copyright (c) 2026 Haven
 *
 * SPDX-License-Identifier: AGPL-3.0-only
 */

package io.element.android.features.social.impl.data

import com.google.common.truth.Truth.assertThat
import io.element.android.features.social.impl.msc.HavenAccountData
import io.element.android.libraries.matrix.api.HavenRawCredentials
import io.element.android.libraries.matrix.api.MatrixClient
import io.element.android.libraries.matrix.test.FakeMatrixClient
import kotlinx.coroutines.test.runTest
import okhttp3.OkHttpClient
import okhttp3.mockwebserver.Dispatcher
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.RecordedRequest
import org.json.JSONArray
import org.json.JSONObject
import org.junit.After
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import java.util.concurrent.ConcurrentHashMap

/** Haven: "Use different settings from Desktop", this device's own copy of a few settings instead of the shared ones. */
@RunWith(RobolectricTestRunner::class)
class DeviceOnlySettingsTest {
    /** The account data on the server (and, the same, in the session's store). */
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

    private fun pinned(vararg ids: String) = JSONObject().put("pinned", JSONArray(ids.toList()))

    @Test
    fun `by default the settings are the shared ones`() = runTest {
        shared[HavenAccountData.PINNED_APPS] = pinned("a").toString()
        val store = store()
        assertThat(store.deviceOnly.value).isFalse()
        assertThat(store.read(HavenAccountData.PINNED_APPS).getOrThrow().toString()).isEqualTo(pinned("a").toString())
        store.change(HavenAccountData.PINNED_APPS) { pinned("b") }.getOrThrow()
        assertThat(shared[HavenAccountData.PINNED_APPS]).isEqualTo(pinned("b").toString())
    }

    @Test
    fun `this device's own settings start from the shared ones, and changing them leaves the shared ones as they are`() = runTest {
        shared[HavenAccountData.PINNED_APPS] = pinned("a").toString()
        shared[HavenAccountData.APP_PREFERENCES] = JSONObject().put("disabled", true).toString()
        val store = store()
        store.setDeviceOnly(true).getOrThrow()
        assertThat(store.read(HavenAccountData.APP_PREFERENCES).getOrThrow()!!.getBoolean("disabled")).isTrue()

        store.change(HavenAccountData.PINNED_APPS) { pinned("a", "b") }.getOrThrow()
        assertThat(store.read(HavenAccountData.PINNED_APPS).getOrThrow().toString()).isEqualTo(pinned("a", "b").toString())
        assertThat(shared[HavenAccountData.PINNED_APPS]).isEqualTo(pinned("a").toString())
        // A change made on Desktop meanwhile doesn't show here
        shared[HavenAccountData.PINNED_APPS] = pinned("c").toString()
        assertThat(store.read(HavenAccountData.PINNED_APPS).getOrThrow().toString()).isEqualTo(pinned("a", "b").toString())
    }

    @Test
    fun `the apps themselves stay shared`() = runTest {
        val store = store()
        store.setDeviceOnly(true).getOrThrow()
        store.change(HavenAccountData.APPS_WIDGETS) { JSONObject().put("widgets", JSONArray()) }.getOrThrow()
        assertThat(shared[HavenAccountData.APPS_WIDGETS]).isNotNull()
    }

    @Test
    fun `it's kept on the device, and turning it off goes back to the shared settings`() = runTest {
        shared[HavenAccountData.FEED_FILTER] = JSONObject().put("excludedUserIds", JSONArray(listOf("@x:s"))).toString()
        store().apply {
            setDeviceOnly(true).getOrThrow()
            change(HavenAccountData.FEED_FILTER) { JSONObject() }.getOrThrow()
        }
        // The next time the app starts
        val store = store()
        assertThat(store.deviceOnly.value).isTrue()
        assertThat(store.read(HavenAccountData.FEED_FILTER).getOrThrow().toString()).isEqualTo("{}")

        store.setDeviceOnly(false).getOrThrow()
        assertThat(store.read(HavenAccountData.FEED_FILTER).getOrThrow()!!.getJSONArray("excludedUserIds").getString(0)).isEqualTo("@x:s")
    }

    @Test
    fun `it can't be turned on without the shared settings to start from`() = runTest {
        server.shutdown()
        val store = store()
        assertThat(store.setDeviceOnly(true).isFailure).isTrue()
        assertThat(store.deviceOnly.value).isFalse()
    }
}
