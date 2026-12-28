/*
 * Copyright (c) 2026 Element Creations Ltd.
 *
 * SPDX-License-Identifier: AGPL-3.0-only OR LicenseRef-Element-Commercial.
 * Please see LICENSE files in the repository root for full details.
 */

package io.element.android.libraries.mediaplayer.impl.di

import android.content.Context
import dev.zacsweers.metro.BindingContainer
import dev.zacsweers.metro.ContributesTo
import dev.zacsweers.metro.Provides
import io.element.android.libraries.di.RoomScope
import io.element.android.libraries.di.annotations.ApplicationContext
import io.element.android.libraries.mediaplayer.impl.SimplePlayer
import io.element.android.libraries.mediaplayer.impl.background.HavenBackgroundSimplePlayer
import io.element.android.libraries.ui.strings.CommonStrings

@ContributesTo(RoomScope::class)
@BindingContainer
object SimplePlayerBindingContainer {
    // Haven: played by the app's background player, so voice messages keep playing after leaving the room
    @Provides
    fun providesSimplePlayer(
        @ApplicationContext context: Context,
    ): SimplePlayer = HavenBackgroundSimplePlayer(context, context.getString(CommonStrings.common_voice_message))
}
