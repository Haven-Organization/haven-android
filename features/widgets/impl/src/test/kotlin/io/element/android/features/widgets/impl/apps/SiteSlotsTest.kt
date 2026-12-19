/*
 * Copyright (c) 2026 Haven
 *
 * SPDX-License-Identifier: AGPL-3.0-only
 */

package io.element.android.features.widgets.impl.apps

import com.google.common.truth.Truth.assertThat
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/** Haven: the place each account's bundled widgets keep their things in. */
@RunWith(RobolectricTestRunner::class)
class SiteSlotsTest {
    private fun SiteSlots.saved() = SiteSlots.from(toJson())

    @Test
    fun `accounts have places of their own, which they keep`() {
        val slots = SiteSlots.from(null)
        val alice = slots.slotFor("@alice:a")
        val bob = slots.slotFor("@bob:b")
        assertThat(alice).isNotEqualTo(bob)
        assertThat(slots.saved().slotFor("@alice:a")).isEqualTo(alice)
        assertThat(slots.saved().slotFor("@bob:b")).isEqualTo(bob)
    }

    @Test
    fun `the place all accounts used before is emptied, and nobody's until then`() {
        val slots = SiteSlots.from(null)
        assertThat(slots.toEmpty).containsExactly(0)
        assertThat(slots.slotFor("@alice:a")).isEqualTo(1)
        slots.emptied(0)
        assertThat(slots.saved().toEmpty).isEmpty()
        assertThat(slots.saved().slotFor("@bob:b")).isEqualTo(0)
    }

    @Test
    fun `a signed out account's place is emptied before anyone has it, itself included`() {
        val slots = SiteSlots.from(null).apply { emptied(0) }
        slots.slotFor("@alice:a")
        slots.slotFor("@bob:b")
        slots.keepOnly(setOf("@bob:b"))
        val later = slots.saved()
        assertThat(later.toEmpty).containsExactly(0)
        assertThat(later.slotFor("@alice:a")).isEqualTo(2)
        assertThat(later.slotFor("@bob:b")).isEqualTo(1)
    }
}
