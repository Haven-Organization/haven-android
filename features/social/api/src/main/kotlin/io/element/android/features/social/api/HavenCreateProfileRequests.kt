/*
 * Copyright (c) 2026 Haven
 *
 * SPDX-License-Identifier: AGPL-3.0-only
 */

package io.element.android.features.social.api

import io.element.android.libraries.matrix.api.core.SessionId
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.asSharedFlow

/**
 * Haven: asks the app to open Social's Create Profile screen, for a widget's `software.haven.create_profile` request
 * (the Fediverse/Bluesky/Nostr bridge widgets send it when a user without a profile room reposts). Any widget can ask,
 * wherever it's shown, so it goes through here to the logged-in flow of [SessionId], which opens the screen.
 */
object HavenCreateProfileRequests {
    private val requests = MutableSharedFlow<SessionId>(extraBufferCapacity = 1)

    /** The sessions Create Profile was asked for, for the logged-in flow to open it. */
    val requested: SharedFlow<SessionId> = requests.asSharedFlow()

    /** Opens Create Profile for [sessionId]; false when the app has nowhere to open it. */
    fun request(sessionId: SessionId): Boolean = requests.subscriptionCount.value > 0 && requests.tryEmit(sessionId)
}
