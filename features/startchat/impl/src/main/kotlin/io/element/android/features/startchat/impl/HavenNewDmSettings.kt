/*
 * Copyright (c) 2026 Haven
 *
 * SPDX-License-Identifier: AGPL-3.0-only
 */

package io.element.android.features.startchat.impl

import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import dev.zacsweers.metro.AppScope
import dev.zacsweers.metro.ContributesBinding
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.SingleIn
import io.element.android.features.enterprise.api.SessionEnterpriseService
import io.element.android.libraries.di.SessionScope
import io.element.android.libraries.matrix.api.MatrixClient
import io.element.android.libraries.matrix.api.room.NewDmEncryptionPolicy
import io.element.android.libraries.preferences.api.store.PreferenceDataStoreFactory
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONObject
import timber.log.Timber
import java.util.concurrent.TimeUnit

/** Haven: the settings the new-DM screen starts from. */
interface HavenNewDmSettings {
    /** What the homeserver says about encrypting a new DM. Never fails: falls back to encryption on and unlocked. */
    suspend fun encryptionPolicy(): NewDmEncryptionPolicy

    /** The last "Make me the only owner" choice made on this device. */
    suspend fun onlyOwner(): Boolean

    suspend fun setOnlyOwner(onlyOwner: Boolean)
}

/** The "Make me the only owner" choice, kept for the whole device rather than per account. */
@SingleIn(AppScope::class)
@Inject
class HavenNewDmPreferences(
    preferenceDataStoreFactory: PreferenceDataStoreFactory,
) {
    private val store = preferenceDataStoreFactory.create("haven_new_dm")
    private val onlyOwnerKey = booleanPreferencesKey("only_owner")

    suspend fun onlyOwner(): Boolean = store.data.first()[onlyOwnerKey] ?: false

    suspend fun setOnlyOwner(onlyOwner: Boolean) {
        store.edit { it[onlyOwnerKey] = onlyOwner }
    }
}

@SingleIn(SessionScope::class)
@ContributesBinding(SessionScope::class)
class DefaultHavenNewDmSettings(
    private val matrixClient: MatrixClient,
    private val sessionEnterpriseService: SessionEnterpriseService,
    private val preferences: HavenNewDmPreferences,
    okHttpClient: OkHttpClient,
) : HavenNewDmSettings {
    private val httpClient = okHttpClient.newBuilder()
        .apply { interceptors().clear() }
        .callTimeout(5, TimeUnit.SECONDS)
        .build()

    private val mutex = Mutex()
    private var cached: NewDmEncryptionPolicy? = null

    override suspend fun encryptionPolicy(): NewDmEncryptionPolicy = mutex.withLock {
        cached ?: fetch().also { cached = it }
    }

    override suspend fun onlyOwner(): Boolean = preferences.onlyOwner()

    override suspend fun setOnlyOwner(onlyOwner: Boolean) = preferences.setOnlyOwner(onlyOwner)

    private suspend fun fetch(): NewDmEncryptionPolicy = coroutineScope {
        val wellKnown = async { getJson("https://${matrixClient.userIdServerName()}/.well-known/matrix/client") }
        val versions = async { getJson(matrixClient.homeserverUrl.trimEnd('/') + "/_matrix/client/versions") }
        val disabledByEnterprise = runCatching { sessionEnterpriseService.isEncryptionDisabledByHomeserver() }.getOrDefault(false)
        policyOf(wellKnown.await(), versions.await(), disabledByEnterprise)
    }

    private suspend fun getJson(url: String): JSONObject? = withContext(Dispatchers.IO) {
        runCatching {
            httpClient.newCall(Request.Builder().url(url).get().build()).execute().use { response ->
                if (response.isSuccessful) JSONObject(response.body.string()) else null
            }
        }.onFailure { Timber.w(it, "Couldn't read the server's encryption settings") }.getOrNull()
    }

    companion object {
        /** The policy from the well-known `io.element.e2ee` and the `/versions` unstable features. */
        internal fun policyOf(wellKnown: JSONObject?, versions: JSONObject?, disabledByEnterprise: Boolean): NewDmEncryptionPolicy {
            val e2ee = wellKnown?.optJSONObject("io.element.e2ee")
            val features = versions?.optJSONObject("unstable_features")
            return NewDmEncryptionPolicy(
                defaultOn = e2ee?.optBoolean("default", true) ?: true,
                forceDisabled = disabledByEnterprise || e2ee?.optBoolean("force_disable", false) == true,
                forcedOnForPrivate = features?.optBoolean("io.element.e2ee_forced.private", false) == true,
                forcedOnForTrustedPrivate = features?.optBoolean("io.element.e2ee_forced.trusted_private", false) == true,
            )
        }
    }
}
