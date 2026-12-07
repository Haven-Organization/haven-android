/*
 * Copyright (c) 2026 Haven
 *
 * SPDX-License-Identifier: AGPL-3.0-only
 */

package io.element.android.libraries.emoji.test

import io.element.android.libraries.emoji.api.imagepacks.ImagePack
import io.element.android.libraries.emoji.api.imagepacks.ImagePackService
import io.element.android.libraries.emoji.api.imagepacks.ImageUsage
import io.element.android.libraries.emoji.api.imagepacks.PackRef
import io.element.android.libraries.matrix.api.core.RoomId

/** Haven: an [ImagePackService] with no image packs, for tests that don't use custom emoji or stickers. */
class FakeImagePackService(
    private val packs: List<ImagePack> = emptyList(),
) : ImagePackService {
    private var favoriteRefs: Set<PackRef> = emptySet()

    override suspend fun packsFor(roomId: RoomId?, usage: ImageUsage): List<ImagePack> = packs

    override suspend fun allJoinedRoomPacks(forceRefresh: Boolean): List<ImagePack> = packs

    override suspend fun favoriteRefs(): Set<PackRef> = favoriteRefs

    override suspend fun setFavoriteRefs(refs: Set<PackRef>): Result<Unit> {
        favoriteRefs = refs
        return Result.success(Unit)
    }
}
