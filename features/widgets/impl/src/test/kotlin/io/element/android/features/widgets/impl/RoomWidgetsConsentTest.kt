/*
 * Copyright (c) 2026 Haven
 *
 * SPDX-License-Identifier: AGPL-3.0-only
 */

package io.element.android.features.widgets.impl

import com.google.common.truth.Truth.assertThat
import io.element.android.libraries.matrix.api.MatrixClient
import io.element.android.libraries.matrix.api.core.RoomId
import io.element.android.libraries.matrix.test.A_SESSION_ID
import io.element.android.libraries.matrix.test.FakeMatrixClient
import kotlinx.coroutines.test.runTest
import org.json.JSONObject
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/** Haven: a room widget someone else added loads only once the user says yes, remembered like Element remembers it. */
@RunWith(RobolectricTestRunner::class)
class RoomWidgetsConsentTest {
    private val roomId = RoomId("!room:server.org")

    /** The room account data, by room and type. */
    private val roomAccountData = mutableMapOf<Pair<RoomId, String>, String>()

    private val client = object : MatrixClient by FakeMatrixClient() {
        override suspend fun getRoomAccountData(roomId: RoomId, eventType: String): String? = roomAccountData[roomId to eventType]

        override suspend fun setRoomAccountData(roomId: RoomId, eventType: String, content: String): Result<Unit> {
            roomAccountData[roomId to eventType] = content
            return Result.success(Unit)
        }
    }

    private fun widget(sender: String, eventId: String? = "\$widget") = RoomWidget(
        roomId = roomId,
        widgetId = "w",
        eventId = eventId,
        sender = sender,
        name = "Widget",
        type = "m.custom",
        url = "https://example.org/",
        avatarUrl = null,
        data = JSONObject(),
    )

    @Test
    fun `a widget the user added loads without asking`() = runTest {
        assertThat(RoomWidgets(client).isLoadAllowed(widget(sender = A_SESSION_ID.value))).isTrue()
    }

    @Test
    fun `someone else's widget needs a yes, which is remembered for that widget only`() = runTest {
        val widgets = RoomWidgets(client)
        val theirs = widget(sender = "@eve:server.org")
        assertThat(widgets.isLoadAllowed(theirs)).isFalse()

        widgets.allowLoad(theirs).getOrThrow()
        assertThat(widgets.isLoadAllowed(theirs)).isTrue()
        // In Element's room account data, so Element and Haven Desktop know too
        assertThat(JSONObject(roomAccountData.getValue(roomId to "im.vector.setting.allowed_widgets")).getBoolean("\$widget")).isTrue()
        // A changed widget is a new state event: asked again
        assertThat(widgets.isLoadAllowed(widget(sender = "@eve:server.org", eventId = "\$changed"))).isFalse()
    }

    @Test
    fun `a yes given in Element counts, and other widgets' yeses are kept`() = runTest {
        roomAccountData[roomId to "im.vector.setting.allowed_widgets"] = JSONObject().put("\$other", true).toString()
        val widgets = RoomWidgets(client)
        widgets.allowLoad(widget(sender = "@eve:server.org")).getOrThrow()
        val allowed = JSONObject(roomAccountData.getValue(roomId to "im.vector.setting.allowed_widgets"))
        assertThat(allowed.getBoolean("\$other")).isTrue()
        assertThat(allowed.getBoolean("\$widget")).isTrue()
    }
}
