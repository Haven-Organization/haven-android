/*
 * Copyright (c) 2023 New Vector Ltd
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *     http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */

package chat.schildi.preferences.tweaks

import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import io.element.android.features.social.api.HavenAccountDataStore
import io.element.android.features.social.api.HavenAppsService
import io.element.android.features.widgets.api.HavenAppSettingsUi
import io.element.android.features.social.api.SocialSettings
import androidx.compose.runtime.CompositionLocalProvider
import io.element.android.libraries.emoji.api.imagepacks.EmojiPickerSettings
import io.element.android.libraries.emoji.api.imagepacks.ImagePackService
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import chat.schildi.lib.preferences.ScPref
import chat.schildi.lib.preferences.ScPrefContainer
import chat.schildi.lib.preferences.ScPrefScreen
import chat.schildi.lib.preferences.ScPreferencesStore
import chat.schildi.lib.preferences.ScPrefs
import chat.schildi.lib.preferences.forEachPreference
import com.bumble.appyx.core.modality.BuildContext
import com.bumble.appyx.core.node.Node
import com.bumble.appyx.core.plugin.Plugin
import com.bumble.appyx.core.plugin.plugins
import dev.zacsweers.metro.Assisted
import dev.zacsweers.metro.AssistedInject
import io.element.android.annotations.ContributesNode
import io.element.android.features.preferences.impl.labs.LabsPresenter
import io.element.android.libraries.architecture.NodeInputs
import io.element.android.libraries.architecture.inputs
import io.element.android.libraries.di.SessionScope
import io.element.android.libraries.di.annotations.SessionCoroutineScope
import io.element.android.libraries.preferences.api.store.AppPreferencesStore
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch
import timber.log.Timber

@ContributesNode(SessionScope::class)
@AssistedInject
class ScTweaksSettingsNode(
    @Assisted buildContext: BuildContext,
    @Assisted plugins: List<Plugin>,
    presenterFactory: ScTweaksSettingsPresenter.Factory,
    private val appPreferencesStore: AppPreferencesStore,
    private val scPreferencesStore: ScPreferencesStore,
    @SessionCoroutineScope
    private val sessionCoroutineScope: CoroutineScope,
    // Haven: Emoji & Stickers' Favorite Packs
    private val imagePackService: ImagePackService,
    // Haven: Element's lab features, in Haven's Labs screen
    private val labsPresenter: LabsPresenter,
    // Haven: Settings > Apps
    private val havenAppsService: HavenAppsService,
    private val socialSettings: SocialSettings,
    private val havenAppSettingsUi: HavenAppSettingsUi,
    private val havenAccountData: HavenAccountDataStore,
    private val emojiPickerSettings: EmojiPickerSettings,
) : Node(buildContext, plugins = plugins) {

    data class Inputs(
        val prefScreen: ScPrefScreen?,
        /** Haven: the app whose settings Settings → Apps opens at. */
        val openAppId: String? = null,
    ) : NodeInputs

    interface Callback : Plugin {
        fun navigateToScTweaks(scPrefScreen: ScPrefScreen)
    }

    private val prefScreen = inputs<Inputs>().prefScreen
    private val openAppId = inputs<Inputs>().openAppId
    val presenter = presenterFactory.create(prefScreen)

    @Composable
    override fun View(modifier: Modifier) {
        val state = presenter.present()
        val pageOverride = androidx.compose.runtime.remember { ScPageOverride() }
        // Haven: a swipe can be set to View source only while View source is turned on
        val isViewSourceEnabled by androidx.compose.runtime.remember { appPreferencesStore.isDeveloperModeEnabledFlow() }
            .collectAsState(initial = false)
        CompositionLocalProvider(
            LocalScPageOverride provides pageOverride,
            chat.schildi.components.preferences.LocalHavenHiddenListOptions provides { pref ->
                if (!isViewSourceEnabled && (pref == ScPrefs.HAVEN_SWIPE_RIGHT_ACTION || pref == ScPrefs.HAVEN_SWIPE_LEFT_ACTION)) {
                    setOf(ScPrefs.SwipeAction.VIEW_SOURCE)
                } else {
                    emptySet()
                }
            },
            LocalScCustomPrefContent provides { key ->
                when (key) {
                    ScPrefs.HAVEN_FAVORITE_PACKS.key -> HavenFavoritePacks(imagePackService)
                    ScPrefs.HAVEN_EMOJI_PICKER_GROUPING.key -> HavenEmojiPickerGrouping(emojiPickerSettings)
                    ScPrefs.HAVEN_ELEMENT_LABS.key -> HavenElementLabs(labsPresenter)
                    ScPrefs.HAVEN_APPS_SETTINGS.key -> HavenAppsSettings(havenAppsService, socialSettings, havenAppSettingsUi, havenAccountData, openAppId)
                }
            },
        ) {
            ScTweaksSettingsView(
                state = state,
                modifier = modifier,
                onBackClick = { pageOverride.onBack?.invoke() ?: navigateUp() },
                titleOverride = pageOverride.title,
                onOpenPrefScreen = this::navigateToScTweaks,
                handleScPrefAction = this::handleScPrefAction,
            )
        }
    }

    private fun navigateToScTweaks(scPrefScreen: ScPrefScreen) {
        plugins<Callback>().forEach {
            it.navigateToScTweaks(scPrefScreen)
        }
    }

    private fun handleScPrefAction(key: String) {
        when (key) {
            ScPrefs.SC_RESTORE_DEFAULTS.key -> {
                batchSetScPrefs { it.defaultValue }
                setUpstreamSettingsToPreset(false)
            }
            ScPrefs.SC_RESTORE_UPSTREAM.key -> {
                batchSetScPrefs { it.upstreamChoice }
            }
            ScPrefs.SC_RESTORE_AUTHORS_CHOICE.key -> {
                batchSetScPrefs { it.authorsChoice ?: it.defaultValue }
                setUpstreamSettingsToPreset(true)
            }
            ScPrefs.SC_RESTORE_ADVANCED_THEME_DEFAULTS.key -> {
                batchSetScPrefs(ScPrefs.scTweaksAdvancedTheming) { it.defaultValue }
                setUpstreamSettingsToPreset(false)
            }
            else -> Timber.e("Unhandled actionable pref $key")
        }
    }

    private fun batchSetScPrefs(parent: ScPrefContainer = ScPrefs.scTweaks, to: (ScPref<*>) -> Any?) {
        parent.forEachPreference { pref ->
            if (pref.sKey in ScPrefs.prefsToExcludeFromBatchSet) {
                return@forEachPreference
            }
            sessionCoroutineScope.launch {
                to(pref)?.let {
                    scPreferencesStore.setSettingTypesafe(pref, it)
                }
            }
        }
    }

    private fun setUpstreamSettingsToPreset(authorsChoice: Boolean) = sessionCoroutineScope.launch {
        // "View source" setting
        appPreferencesStore.setDeveloperModeEnabled(authorsChoice)
        // Haven: a swipe set to View source goes back to its default with it
        if (!authorsChoice) chat.schildi.lib.preferences.HavenSwipeActionsReset.onViewSourceTurnedOff(scPreferencesStore)
    }
}
