/*
 * Copyright (c) 2026 Haven
 *
 * SPDX-License-Identifier: AGPL-3.0-only
 */

package io.element.android.features.startchat.impl

import com.google.common.truth.Truth.assertThat
import io.element.android.libraries.matrix.api.room.NewDmEncryptionPolicy
import org.json.JSONObject
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class HavenNewDmPolicyTest {
    @Test
    fun `nothing from the server means encryption on and unlocked`() {
        val policy = DefaultHavenNewDmSettings.policyOf(null, null, disabledByEnterprise = false)
        assertThat(policy).isEqualTo(NewDmEncryptionPolicy())
        assertThat(policy.lockedValue(onlyOwner = false)).isNull()
        assertThat(policy.initialValue(onlyOwner = false)).isTrue()
    }

    @Test
    fun `the well-known default off starts the toggle off but leaves it unlocked`() {
        val wellKnown = JSONObject("""{"io.element.e2ee": {"default": false}}""")
        val policy = DefaultHavenNewDmSettings.policyOf(wellKnown, null, disabledByEnterprise = false)
        assertThat(policy.initialValue(onlyOwner = true)).isFalse()
        assertThat(policy.lockedValue(onlyOwner = true)).isNull()
    }

    @Test
    fun `force_disable locks the toggle off`() {
        val wellKnown = JSONObject("""{"io.element.e2ee": {"force_disable": true}}""")
        val policy = DefaultHavenNewDmSettings.policyOf(wellKnown, null, disabledByEnterprise = false)
        assertThat(policy.lockedValue(onlyOwner = false)).isFalse()
        assertThat(DefaultHavenNewDmSettings.policyOf(null, null, disabledByEnterprise = true).lockedValue(false)).isFalse()
    }

    @Test
    fun `forced encryption follows the preset the owner toggle picks`() {
        val versions = JSONObject("""{"unstable_features": {"io.element.e2ee_forced.private": true}}""")
        val policy = DefaultHavenNewDmSettings.policyOf(null, versions, disabledByEnterprise = false)
        assertThat(policy.lockedValue(onlyOwner = true)).isTrue()
        assertThat(policy.lockedValue(onlyOwner = false)).isNull()
    }
}
