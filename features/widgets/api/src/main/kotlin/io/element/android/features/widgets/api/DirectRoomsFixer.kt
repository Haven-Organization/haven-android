/*
 * Copyright (c) 2026 Haven
 *
 * SPDX-License-Identifier: AGPL-3.0-only
 */

package io.element.android.features.widgets.api

/**
 * Haven: lists as direct chats (in the user's `m.direct`) the rooms they joined from an invite marked as one (`is_direct`)
 * that aren't listed, such as the bridges' Notifications rooms, which can be joined without the invite being accepted in
 * an app. Accepting such an invite in an app is what lists it, normally.
 */
interface DirectRoomsFixer {
    /** Keeps checking the rooms the user joins, for the session. */
    suspend fun run()
}
