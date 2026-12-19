/*
 * Copyright (c) 2026 Haven
 *
 * SPDX-License-Identifier: AGPL-3.0-only
 */

package io.element.android.features.widgets.impl.apps

import com.google.common.truth.Truth.assertThat
import io.element.android.libraries.matrix.api.core.DeviceId
import io.element.android.libraries.matrix.test.FakeMatrixClient
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment

@RunWith(RobolectricTestRunner::class)
class AppPermissionMemoryTest {
    private fun memory(deviceId: String = "DEVICE") =
        AppPermissionMemory(RuntimeEnvironment.getApplication(), FakeMatrixClient(deviceId = DeviceId(deviceId)))

    @Test
    fun `has nothing when nothing was remembered`() {
        val memory = memory()
        assertThat(memory.rememberedFor("app")).isEmpty()
        assertThat(memory.capabilities("app", null)).isEmpty()
        assertThat(memory.identity("app", null)).isNull()
        assertThat(memory.microphone("app", "https://site.example")).isNull()
    }

    @Test
    fun `finds capabilities remembered with no room and in a room, and forgets one place's`() {
        val memory = memory()
        memory.rememberCapabilities("app", null, listOf("Read messages"))
        memory.rememberCapabilities("app", "!room:server", listOf("Send messages"))
        memory.rememberCapabilities("app", "!room:server", listOf("Send messages", "Download files"))

        assertThat(memory.rememberedFor("app")).containsExactly(
            RememberedInPlace(null, listOf("Read messages"), null),
            RememberedInPlace("!room:server", listOf("Send messages", "Download files"), null),
        ).inOrder()
        assertThat(memory.capabilities("app", "!room:server")).containsExactly("Send messages", "Download files")

        memory.forget("app", "!room:server", RememberedChoice.Capabilities)
        assertThat(memory.rememberedFor("app")).containsExactly(RememberedInPlace(null, listOf("Read messages"), null))
        assertThat(memory.capabilities("app", "!room:server")).isEmpty()
    }

    @Test
    fun `doesn't take another app's whose id starts the same`() {
        val memory = memory()
        memory.rememberCapabilities("app-two", null, listOf("Read messages"))
        memory.setIdentity("app|x", null, true)
        assertThat(memory.rememberedFor("app")).isEmpty()
        memory.forgetAll("app")
        assertThat(memory.rememberedFor("app-two")).hasSize(1)
        assertThat(memory.identity("app|x", null)).isTrue()
    }

    @Test
    fun `finds and forgets confirming identity, a refusal too`() {
        val memory = memory()
        memory.setIdentity("app", null, false)
        memory.setIdentity("app", "!room:server", true)
        assertThat(memory.rememberedFor("app")).containsExactly(
            RememberedInPlace(null, emptyList(), false),
            RememberedInPlace("!room:server", emptyList(), true),
        ).inOrder()

        memory.forget("app", null, RememberedChoice.Identity)
        assertThat(memory.identity("app", null)).isNull()
        assertThat(memory.rememberedFor("app")).containsExactly(RememberedInPlace("!room:server", emptyList(), true))
    }

    @Test
    fun `the microphone answer is the site's, and Ask again about everything forgets it all`() {
        val memory = memory()
        memory.setMicrophone("app", "https://site.example", false)
        assertThat(memory.microphone("app", "https://site.example")).isFalse()
        // Another site is another question
        assertThat(memory.microphone("app", "https://other.example")).isNull()

        memory.rememberCapabilities("app", null, listOf("Read messages"))
        memory.setIdentity("app", null, true)
        memory.forgetAll("app")
        assertThat(memory.rememberedFor("app")).isEmpty()
        assertThat(memory.microphone("app", "https://site.example")).isNull()
    }

    @Test
    fun `another login of the user's asks again`() {
        memory("OLD").rememberCapabilities("app", null, listOf("Read messages"))
        val current = memory("NEW")
        assertThat(current.rememberedFor("app")).isEmpty()
        current.setIdentity("app", null, true)
        assertThat(memory("OLD").rememberedFor("app")).isEmpty()
    }
}
