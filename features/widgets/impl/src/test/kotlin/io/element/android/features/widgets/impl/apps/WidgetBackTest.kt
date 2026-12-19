/*
 * Copyright (c) 2026 Haven
 *
 * SPDX-License-Identifier: AGPL-3.0-only
 */

package io.element.android.features.widgets.impl.apps

import com.google.common.truth.Truth.assertThat
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.json.JSONObject
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
class WidgetBackTest {
    private val oneStep = JSONObject("""{"can_go_back": true}""")

    private fun WidgetBack.answer(request: JSONObject, response: String) = onAnswer(request.getString("requestId"), JSONObject(response))

    @Test
    fun `Back is the widget's while it has steps`() {
        val back = WidgetBack()
        assertThat(back.canGoBack).isFalse()
        back.onState(oneStep)
        assertThat(back.canGoBack).isTrue()
        back.onState(JSONObject("""{"can_go_back": false}"""))
        assertThat(back.canGoBack).isFalse()
    }

    @Test
    fun `a widget loaded anew is told where it was`() {
        val restore = JSONObject("""{"can_go_back": false, "restore": true}""")
        val back = WidgetBack()
        // Answered with nothing kept too
        assertThat(back.onState(restore).length()).isEqualTo(0)
        back.onState(JSONObject("""{"can_go_back": true, "saved": "a post"}"""))
        back.onPageGone()
        assertThat(back.canGoBack).isFalse()
        assertThat(back.onState(restore).getString("saved")).isEqualTo("a post")
        // Too much to keep
        back.onState(JSONObject().put("saved", "a".repeat(WidgetBack.MAX_SAVED + 1)))
        assertThat(back.onState(restore).has("saved")).isFalse()
    }

    @Test
    fun `going back asks the widget, and takes its word for whether there's more`() = runTest {
        val back = WidgetBack()
        back.onState(oneStep)
        assertThat(
            back.goBack("widget") { request ->
                assertThat(request.getString("api")).isEqualTo("toWidget")
                assertThat(request.getString("action")).isEqualTo("software.haven.back")
                assertThat(request.getString("widgetId")).isEqualTo("widget")
                back.answer(request, """{"handled": true, "can_go_back": true}""")
            }
        ).isTrue()
        assertThat(back.canGoBack).isTrue()
        assertThat(back.goBack("widget") { back.answer(it, """{"handled": true, "can_go_back": false}""") }).isTrue()
        assertThat(back.canGoBack).isFalse()
    }

    @Test
    fun `Back leaves a widget with nothing to undo, or that doesn't answer`() = runTest {
        val back = WidgetBack()
        back.onState(oneStep)
        assertThat(back.goBack("widget") { back.answer(it, """{"handled": false, "can_go_back": false}""") }).isFalse()
        assertThat(back.canGoBack).isFalse()
        back.onState(oneStep)
        assertThat(back.goBack("widget") { back.onAnswer("another", JSONObject("""{"handled": true}""")) }).isFalse()
        assertThat(back.canGoBack).isFalse()
    }

    @Test
    fun `a second Back waits for the first`() = runTest {
        val back = WidgetBack()
        back.onState(oneStep)
        val requests = mutableListOf<JSONObject>()
        val first = async { back.goBack("widget") { requests += it } }
        val second = async { back.goBack("widget") { requests += it } }
        runCurrent()
        assertThat(requests).hasSize(1)
        back.answer(requests[0], """{"handled": true, "can_go_back": true}""")
        runCurrent()
        assertThat(requests).hasSize(2)
        back.answer(requests[1], """{"handled": true, "can_go_back": false}""")
        assertThat(first.await()).isTrue()
        assertThat(second.await()).isTrue()
    }
}
