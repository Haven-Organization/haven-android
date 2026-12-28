/*
 * Copyright (c) 2026 Haven
 *
 * SPDX-License-Identifier: AGPL-3.0-only
 */

package io.element.android.features.social.impl.ui

import com.google.common.truth.Truth.assertThat
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/** A topic's HTML from `m.topic` (Matrix 1.15), as the bridges send bios with custom emoji. */
@RunWith(RobolectricTestRunner::class)
class HtmlTopicTest {
    private fun text(mimetype: String?, body: String) = JSONObject().put("body", body).apply { mimetype?.let { put("mimetype", it) } }

    private fun content(vararg texts: JSONObject) = JSONObject()
        .put("topic", ":fox:")
        .put("m.topic", JSONObject().put("m.text", JSONArray(texts.toList())))

    @Test
    fun `the html entry is used`() {
        val html = "<p><img data-mx-emoticon src=\"mxc://example.org/fox\" alt=\":fox:\"></p>"
        assertThat(htmlTopic(content(text("text/html", html), text("text/plain", ":fox:")))).isEqualTo(html)
    }

    @Test
    fun `no html entry gives null`() {
        assertThat(htmlTopic(content(text("text/plain", ":fox:"), text(null, ":fox:")))).isNull()
    }

    @Test
    fun `a plain topic gives null`() {
        assertThat(htmlTopic(JSONObject().put("topic", "hello"))).isNull()
    }
}
