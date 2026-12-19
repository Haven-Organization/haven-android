/*
 * Copyright (c) 2026 Haven
 *
 * SPDX-License-Identifier: AGPL-3.0-only
 */

package io.element.android.libraries.mediaviewer.impl.local.player

import android.net.Uri
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.google.common.truth.Truth.assertThat
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class HavenVideoStreamsTest {
    @Test
    fun `a stream keeps its token while another player has the same video open`() {
        val uri = Uri.parse("https://example.org/one")
        val endFirst = HavenVideoStreams.register(uri, "token") {}
        val endSecond = HavenVideoStreams.register(uri, "token") {}
        endFirst()
        // Ending it again doesn't end the other's
        endFirst()
        assertThat(HavenVideoStreams.authorizationHeaders(uri)).containsExactly("Authorization", "Bearer token")
        endSecond()
        assertThat(HavenVideoStreams.isStream(uri)).isFalse()
        assertThat(HavenVideoStreams.authorizationHeaders(uri)).isEmpty()
    }

    @Test
    fun `a failed stream tells every player that has it open, once`() {
        val uri = Uri.parse("https://example.org/two")
        val failed = mutableListOf<String>()
        HavenVideoStreams.register(uri, "token") { failed += "viewer" }
        HavenVideoStreams.register(uri, "token") { failed += "window" }
        HavenVideoStreams.onPlaybackFailed(uri)
        HavenVideoStreams.onPlaybackFailed(uri)
        assertThat(failed).containsExactly("viewer", "window")
        assertThat(HavenVideoStreams.isStream(uri)).isFalse()
    }
}
