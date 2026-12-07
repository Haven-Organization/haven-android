/*
 * Copyright (c) 2026 Haven
 *
 * SPDX-License-Identifier: AGPL-3.0-only
 */

package io.element.android.libraries.matrix.impl.room

import com.google.common.truth.Truth.assertThat
import kotlinx.coroutines.test.runTest
import org.junit.Test
import org.matrix.rustcomponents.sdk.WidgetCapabilities
import org.matrix.rustcomponents.sdk.WidgetEventFilter

/** Haven: a room widget is given what it asks for only once the user agrees. */
class HavenWidgetCapabilitiesTest {
    private fun capabilities(
        read: List<WidgetEventFilter> = emptyList(),
        send: List<WidgetEventFilter> = emptyList(),
        downloadFiles: Boolean = false,
        rtc: Boolean = false,
    ) = WidgetCapabilities(
        read = read,
        send = send,
        requiresClient = true,
        updateDelayedEvent = false,
        sendDelayedEvent = false,
        downloadFiles = downloadFiles,
        rtcTransports = rtc,
        rtcLivekitGetToken = false,
        rtcLivekitDelegateDelayedLeave = false,
        sendStickyEvent = false,
        receiveStickyEvent = false,
    )

    private val asked = capabilities(
        read = listOf(WidgetEventFilter.StateWithType("m.room.member")),
        send = listOf(WidgetEventFilter.RoomMessageWithMsgtype("m.text"), WidgetEventFilter.StateWithTypeAndStateKey("m.room.name", "")),
        downloadFiles = true,
        rtc = true,
    )

    @Test
    fun `the user is told what the widget asks to do`() = runTest {
        val told = mutableListOf<List<String>>()
        HavenWidgetCapabilities.grant(asked) { told += it; true }
        assertThat(told.single()).containsExactly(
            "Read m.room.member state",
            "Send m.text messages",
            "Send m.room.name state ()",
            "Download files",
            "Join calls",
        ).inOrder()
    }

    @Test
    fun `what the user agrees to is given`() = runTest {
        assertThat(HavenWidgetCapabilities.grant(asked) { true }).isEqualTo(asked)
    }

    @Test
    fun `when the user says no, the widget gets nothing at all`() = runTest {
        val granted = HavenWidgetCapabilities.grant(asked) { false }
        assertThat(granted.read).isEmpty()
        assertThat(granted.send).isEmpty()
        assertThat(granted.downloadFiles).isFalse()
        assertThat(granted.rtcTransports).isFalse()
        assertThat(granted.requiresClient).isFalse()
    }

    @Test
    fun `a widget that asks for nothing to speak of isn't asked about`() = runTest {
        var askedUser = false
        val nothing = capabilities()
        assertThat(HavenWidgetCapabilities.grant(nothing) { askedUser = true; false }).isEqualTo(nothing)
        assertThat(askedUser).isFalse()
    }
}
