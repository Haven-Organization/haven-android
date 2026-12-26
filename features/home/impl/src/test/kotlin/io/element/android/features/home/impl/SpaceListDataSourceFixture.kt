package io.element.android.features.home.impl

import android.content.Context
import chat.schildi.features.home.spaces.SpaceListDataSource
import chat.schildi.lib.preferences.PreviewScPreferencesStore
import chat.schildi.lib.preferences.ScPreferencesStore
import io.element.android.features.home.impl.datasource.RoomListRoomSummaryFactory
import io.element.android.features.home.impl.datasource.aRoomListRoomSummaryFactory
import io.element.android.libraries.matrix.api.MatrixClient
import io.element.android.libraries.matrix.test.FakeMatrixClient
import io.element.android.tests.testutils.testCoroutineDispatchers
import io.mockk.mockk
import kotlinx.coroutines.test.TestScope

fun TestScope.aSpaceListDataSource(
    client: MatrixClient = FakeMatrixClient(),
    roomListRoomSummaryFactory: RoomListRoomSummaryFactory = aRoomListRoomSummaryFactory(),
    scPreferencesStore: ScPreferencesStore = PreviewScPreferencesStore,
    context: Context = mockk(relaxed = true),
) = SpaceListDataSource(
    client = client,
    roomListService = client.roomListService,
    roomListRoomSummaryFactory = roomListRoomSummaryFactory,
    coroutineDispatchers = testCoroutineDispatchers(),
    scPreferencesStore = scPreferencesStore,
    context = context,
    socialRoomIndex = object : io.element.android.features.social.api.SocialRoomIndex {
        override val socialRoomIds = kotlinx.coroutines.flow.flowOf(emptySet<io.element.android.libraries.matrix.api.core.RoomId>())
        override suspend fun isJoinedSocialRoom(roomId: io.element.android.libraries.matrix.api.core.RoomId) = false
    },
)
