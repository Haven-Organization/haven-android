/*
 * Copyright (c) 2026 Haven
 *
 * SPDX-License-Identifier: AGPL-3.0-only
 */

package io.element.android.features.widgets.impl.apps

import android.app.Activity
import android.content.Intent
import androidx.core.net.toUri
import com.google.common.truth.Truth.assertThat
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf

@RunWith(RobolectricTestRunner::class)
class OpenOutsideTest {
    private val activity = Robolectric.buildActivity(Activity::class.java).get()

    private fun opened(url: String, openInApp: Boolean = false): Intent? {
        openOutside(activity, url.toUri()) { openInApp }
        return shadowOf(activity).nextStartedActivity
    }

    @Test
    fun `web pages and Nostr signers open outside, with their whole address`() {
        listOf("https://example.com/a?b=c", "nostrconnect://32f4?relay=wss%3A%2F%2Frelay.example&secret=1").forEach { url ->
            val intent = opened(url)!!
            assertThat(intent.action).isEqualTo(Intent.ACTION_VIEW)
            assertThat(intent.dataString).isEqualTo(url)
        }
    }

    @Test
    fun `nothing else does`() {
        listOf("intent://a#Intent;scheme=https;end", "file:///data/a", "content://a/b", "javascript:alert(1)", "tel:123").forEach { url ->
            assertThat(opened(url)).isNull()
        }
        assertThat(opened("https://matrix.to/#/@a:b", openInApp = true)).isNull()
    }
}
