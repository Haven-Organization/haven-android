/*
 * Copyright (c) 2026 Haven
 *
 * SPDX-License-Identifier: AGPL-3.0-only
 */

package io.element.android.libraries.emoji.impl.picker

import com.google.common.truth.Truth.assertThat
import io.element.android.libraries.emoji.api.imagepacks.ImagePack
import io.element.android.libraries.emoji.api.imagepacks.PackRef
import org.junit.Test

/** Haven: "Group emoji & stickers in picker by", By Room or By Pack, like Haven Desktop. */
class PackGroupingTest {
    private fun pack(roomId: String, stateKey: String) =
        ImagePack(PackRef(roomId, stateKey), stateKey, iconUrl = null, roomName = roomId, images = emptyList(), roomAvatarUrl = "mxc://s/$roomId")

    // The room's own packs, then favorites, one of them from the room again
    private val packs = listOf(pack("!room", "a"), pack("!room", "b"), pack("!fav1", "c"), pack("!fav2", "d"), pack("!fav1", "e"))

    @Test
    fun `by room, a room's packs are together, the rooms in the order of their first pack`() {
        val groups = groupPacks(packs, byRoom = true)
        assertThat(groups.map { group -> group.packs.map { it.ref.stateKey } })
            .containsExactly(listOf("a", "b"), listOf("c", "e"), listOf("d")).inOrder()
        assertThat(groups.all { it.byRoom }).isTrue()
    }

    @Test
    fun `by pack, each pack is on its own, in the same order as before`() {
        val groups = groupPacks(packs, byRoom = false)
        assertThat(groups.map { group -> group.packs.single().ref.stateKey }).containsExactly("a", "b", "c", "d", "e").inOrder()
    }
}
