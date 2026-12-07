/*
 * Copyright (c) 2026 Haven
 *
 * SPDX-License-Identifier: AGPL-3.0-only
 */

package io.element.android.libraries.matrix.impl.auth

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.google.common.truth.Truth.assertThat
import io.element.android.libraries.sessionstorage.test.observer.FakeSessionObserver
import kotlinx.coroutines.test.runTest
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/** Haven: "Hide device info from server", on the login screen. */
@RunWith(RobolectricTestRunner::class)
class DefaultHavenDeviceInfoPrivacyTest {
    private val context: Context = ApplicationProvider.getApplicationContext()

    private fun create(sessionObserver: FakeSessionObserver = FakeSessionObserver()) = DefaultHavenDeviceInfoPrivacy(context, sessionObserver)

    @Test
    fun `it's off unless chosen`() {
        val privacy = create()
        assertThat(privacy.hideForNextLogin.value).isFalse()
        assertThat(privacy.isHidden("@alice:server.org")).isFalse()
        assertThat(privacy.isHiddenForAny).isFalse()
    }

    @Test
    fun `the choice for the next login and the accounts it was used for are kept after a restart`() {
        create().apply {
            setHideForNextLogin(true)
            setHidden("@alice:server.org", true)
        }

        val restarted = create()
        assertThat(restarted.hideForNextLogin.value).isTrue()
        assertThat(restarted.isHidden("@alice:server.org")).isTrue()
        assertThat(restarted.isHidden("@bob:server.org")).isFalse()
    }

    @Test
    fun `requests that could be for any account hide it while any account or the next login does`() {
        val privacy = create()
        privacy.setHideForNextLogin(true)
        assertThat(privacy.isHiddenForAny).isTrue()

        privacy.setHideForNextLogin(false)
        privacy.setHidden("@alice:server.org", true)
        assertThat(privacy.isHiddenForAny).isTrue()

        privacy.setHidden("@alice:server.org", false)
        assertThat(privacy.isHiddenForAny).isFalse()
    }

    @Test
    fun `an account is forgotten once it's logged out`() = runTest {
        val sessionObserver = FakeSessionObserver()
        val privacy = create(sessionObserver)
        privacy.setHidden("@alice:server.org", true)
        privacy.setHidden("@bob:server.org", true)

        sessionObserver.onSessionDeleted("@alice:server.org", wasLastSession = false)

        assertThat(privacy.isHidden("@alice:server.org")).isFalse()
        assertThat(privacy.isHidden("@bob:server.org")).isTrue()
        assertThat(create().isHidden("@alice:server.org")).isFalse()
    }
}
