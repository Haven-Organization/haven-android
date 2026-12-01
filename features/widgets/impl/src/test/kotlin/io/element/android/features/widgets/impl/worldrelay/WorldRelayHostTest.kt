/*
 * Copyright (c) 2026 Haven
 *
 * SPDX-License-Identifier: AGPL-3.0-only
 */

package io.element.android.features.widgets.impl.worldrelay

import com.google.common.truth.Truth.assertThat
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.JsonPrimitive
import org.junit.Test

/** The same as Haven Desktop's host.test.ts, but for what the page checks (see [WorldRelayBridge.script]). */
@OptIn(ExperimentalCoroutinesApi::class)
class WorldRelayHostTest {
    private val posted = ArrayList<RelayMessage>()
    private val asked = ArrayList<RelayQuestion>()
    private var answer: RelayAnswer? = RelayAnswer(true)
    private var consent: RelayConsent? = null
    private val record = RelayRecord { 0 }
    private var now = 0L
    private val names get() = posted.map { it::class.simpleName }

    private fun TestScope.host() = WorldRelayHost(
        appName = "Buzzar",
        consent = object : RelayConsents {
            override fun get() = consent
            override fun set(value: RelayConsent?) {
                consent = value
            }
        },
        record = record,
        scope = backgroundScope,
        ask = {
            asked += it
            answer
        },
        post = { posted += it },
        connect = { scope, ask, push ->
            WorldRelay(FakeServer(), WorldRooms("@me:example.org"), record, "Buzzar", scope, backgroundScope, ask, push)
        },
        now = { now },
    )

    private fun TestScope.hello(host: WorldRelayHost, version: Int? = RELAY_VERSION) {
        host.hello(version, "buzzar.example")
        runCurrent()
    }

    @Test
    fun `asks once, and connects`() = runTest {
        val host = host()
        hello(host)
        assertThat(names).containsExactly("Asking", "Connected").inOrder()
        assertThat(asked.single().message).contains("buzzar.example")
        assertThat(consent).isEqualTo(RelayConsent.Allowed)
        // Again at once doesn't start anything afresh, but is seen to later
        hello(host)
        assertThat(posted).hasSize(2)
        now = 5000
        advanceTimeBy(5000)
        runCurrent()
        assertThat(names).containsExactly("Asking", "Connected", "Connected").inOrder()
        assertThat(asked).hasSize(1)
        hello(host, version = 2)
        assertThat(posted.last()).isEqualTo(RelayMessage.Refused)
    }

    @Test
    fun `refuses when the user says no, or said so in settings`() = runTest {
        answer = RelayAnswer(false)
        val host = host()
        hello(host)
        assertThat(names).containsExactly("Asking", "Refused").inOrder()
        assertThat(consent).isNull()
        // "Not now" isn't asked about again while the app is open
        now = 5000
        hello(host)
        consent = RelayConsent.Denied
        now = 10_000
        hello(host)
        assertThat(asked).hasSize(1)
        assertThat(names).containsExactly("Asking", "Refused", "Refused", "Refused").inOrder()
    }

    @Test
    fun `remembers a no that's to be remembered`() = runTest {
        answer = RelayAnswer(false, remember = true)
        hello(host())
        assertThat(consent).isEqualTo(RelayConsent.Denied)
    }

    @Test
    fun `ends at once when it's turned off, or anything else loads in the frame`() = runTest {
        val host = host()
        hello(host)
        consent = RelayConsent.Denied
        host.onConsentChanged()
        assertThat(names).containsExactly("Asking", "Connected", "Refused").inOrder()
        consent = RelayConsent.Allowed
        now = 5000
        hello(host)
        host.frameLoaded()
        runCurrent()
        assertThat(names.takeLast(2)).containsExactly("Connected", "Refused").inOrder()
        // Nothing is left to end
        host.frameLoaded()
        runCurrent()
        assertThat(posted).hasSize(5)
    }

    @Test
    fun `answers the connection it has, and no other`() = runTest {
        val host = host()
        hello(host)
        val id = (posted.last() as RelayMessage.Connected).connection
        host.request(id + 1, JsonPrimitive(7), "block.list", json("{}"), null)
        runCurrent()
        assertThat(posted).hasSize(2)
        host.request(id, JsonPrimitive(7), "block.list", json("{}"), null)
        host.request(id, JsonPrimitive(8), "nothing", json("{}"), null)
        runCurrent()
        val answers = posted.filterIsInstance<RelayMessage.ForApp>().map { it.message }
        assertThat(answers.first { it["id"] == JsonPrimitive(7) }["result"]).isEqualTo(json("""{"user_ids": []}"""))
        assertThat(answers.first { it["id"] == JsonPrimitive(8) }["error"].toString()).contains("M_FORBIDDEN")
    }

    @Test
    fun `stops asking for a while after three refusals, and after connecting again`() = runTest {
        consent = RelayConsent.Allowed
        answer = null
        val host = host()
        hello(host)
        val ask = """{"user_id": "@bad:example.org", "blocked": true}"""
        fun request() {
            val id = posted.filterIsInstance<RelayMessage.Connected>().last().connection
            host.request(id, JsonPrimitive(1), "block.set", json(ask), null)
            runCurrent()
        }
        repeat(5) { request() }
        assertThat(asked).hasSize(3)
        now = 30_000
        hello(host)
        request()
        assertThat(asked).hasSize(3)
        now = 70_000
        request()
        assertThat(asked).hasSize(4)
    }
}
