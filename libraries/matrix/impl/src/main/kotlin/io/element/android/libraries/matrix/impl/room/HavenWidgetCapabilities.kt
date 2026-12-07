/*
 * Copyright (c) 2026 Haven
 *
 * SPDX-License-Identifier: AGPL-3.0-only
 */

package io.element.android.libraries.matrix.impl.room

import org.matrix.rustcomponents.sdk.WidgetCapabilities
import org.matrix.rustcomponents.sdk.WidgetEventFilter

/** Haven: a room widget gets what it asks for only once the user agrees (see JoinedRoom.havenGetWidgetDriver). */
internal object HavenWidgetCapabilities {
    /** [capabilities] if the user approves them (or they're nothing to ask about), else none at all. */
    suspend fun grant(capabilities: WidgetCapabilities, approve: suspend (List<String>) -> Boolean): WidgetCapabilities {
        val descriptions = describe(capabilities)
        return if (descriptions.isEmpty() || approve(descriptions)) {
            capabilities
        } else {
            WidgetCapabilities(
                read = emptyList(),
                send = emptyList(),
                requiresClient = false,
                updateDelayedEvent = false,
                sendDelayedEvent = false,
                downloadFiles = false,
                rtcTransports = false,
                rtcLivekitGetToken = false,
                rtcLivekitDelegateDelayedLeave = false,
                sendStickyEvent = false,
                receiveStickyEvent = false,
            )
        }
    }

    /** What the user is asked to let the widget do. */
    fun describe(capabilities: WidgetCapabilities): List<String> = buildList {
        fun describe(filter: WidgetEventFilter) = when (filter) {
            is WidgetEventFilter.MessageLikeWithType -> "${filter.eventType} events"
            is WidgetEventFilter.RoomMessageWithMsgtype -> "${filter.msgtype} messages"
            is WidgetEventFilter.StateWithType -> "${filter.eventType} state"
            is WidgetEventFilter.StateWithTypeAndStateKey -> "${filter.eventType} state (${filter.stateKey})"
            else -> filter.toString()
        }
        capabilities.read.forEach { add("Read " + describe(it)) }
        capabilities.send.forEach { add("Send " + describe(it)) }
        if (capabilities.sendDelayedEvent || capabilities.updateDelayedEvent) add("Send and update delayed events")
        if (capabilities.downloadFiles) add("Download files")
        if (capabilities.sendStickyEvent) add("Send sticky events")
        if (capabilities.receiveStickyEvent) add("Receive sticky events")
        if (capabilities.rtcTransports || capabilities.rtcLivekitGetToken || capabilities.rtcLivekitDelegateDelayedLeave) add("Join calls")
    }
}
