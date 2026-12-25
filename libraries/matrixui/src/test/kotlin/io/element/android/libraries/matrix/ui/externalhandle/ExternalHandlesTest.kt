/*
 * Copyright (c) 2026 Haven
 *
 * SPDX-License-Identifier: AGPL-3.0-only
 */

package io.element.android.libraries.matrix.ui.externalhandle

import com.google.common.truth.Truth.assertThat
import org.json.JSONObject
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class ExternalHandlesTest {
    private fun msc4503(key: String = ExternalHandles.EXTERNAL_HANDLE_UNSTABLE_KEY, url: String = "https://example.social/@old") = JSONObject().put(
        key,
        JSONObject()
            .put("handle", "@old@example.social")
            .put("protocol", JSONObject().put("id", "activitypub").put("displayname", "Fediverse").put("avatar_url", "mxc://example.org/p"))
            .put("url", url),
    )

    @Test
    fun `MSC4503 is only read with its lab on`() {
        assertThat(ExternalHandles.ofProfile(msc4503(), msc4503Enabled = false)).isNull()
        val old = ExternalHandles.ofProfile(msc4503(), msc4503Enabled = true)!!
        assertThat(old.handle).isEqualTo("@old@example.social")
        assertThat(old.platform).isEqualTo("activitypub")
        assertThat(old.platformName).isEqualTo("Fediverse")
        assertThat(old.iconMxc).isEqualTo("mxc://example.org/p")
        assertThat(old.url).isEqualTo("https://example.social/@old")
        assertThat(old.source).isEqualTo(ExternalHandle.Source.MSC4503)
    }

    @Test
    fun `the stable key, and odd links`() {
        assertThat(ExternalHandles.ofProfile(msc4503(key = ExternalHandles.EXTERNAL_HANDLE_STABLE_KEY), true)?.handle).isEqualTo("@old@example.social")
        assertThat(ExternalHandles.ofProfile(msc4503(url = "javascript:alert(1)"), true)?.url).isNull()
        assertThat(ExternalHandles.ofProfile(JSONObject(), true)).isNull()
    }
}
