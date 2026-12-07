/*
 * Copyright (c) 2025 Element Creations Ltd.
 *
 * SPDX-License-Identifier: AGPL-3.0-only OR LicenseRef-Element-Commercial.
 * Please see LICENSE files in the repository root for full details.
 */

package io.element.android.libraries.preferences.test

import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import androidx.datastore.preferences.core.Preferences
import chat.schildi.lib.preferences.ScAppStateStore
import java.io.File

class FakeScAppStateStore(
    private var spaceSelection: List<String> = emptyList(),
    private var lastPushProvider: String? = null,
    private var lastPushGateway: String? = null,
    private var lastPushDistributor: String? = null,
    private var lastPushDistributorName: String? = null,
) : ScAppStateStore {
    override val store: DataStore<Preferences> by lazy {
        PreferenceDataStoreFactory.create { File.createTempFile("test", ".preferences_pb") }
    }

    override suspend fun persistSpaceSelection(selection: List<String>) {
        spaceSelection = selection
    }

    override suspend fun loadInitialSpaceSelection(): List<String> = spaceSelection

    override suspend fun onPushReceived(provider: String?) {
        lastPushProvider = provider
    }

    override suspend fun setPushGateway(gateway: String?) {
        lastPushGateway = gateway
    }

    override suspend fun setPushDistributor(distributor: String?, name: String?) {
        lastPushDistributor = distributor
        lastPushDistributorName = name
    }

    override suspend fun formatLastPushTs(): String = "None"

    override suspend fun lastPushProvider(): String = lastPushProvider ?: "None"

    override suspend fun lastPushGateway(): String = lastPushGateway ?: "None"

    override suspend fun lastPushDistributor(): String? = lastPushDistributor

    override suspend fun lastPushDistributorName(): String? = lastPushDistributorName
}
