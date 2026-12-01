/*
 * Copyright (c) 2026 Haven
 *
 * SPDX-License-Identifier: AGPL-3.0-only
 */

package io.element.android.features.widgets.impl.worldrelay

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import io.element.android.compound.theme.ElementTheme
import io.element.android.features.social.api.WidgetApp
import io.element.android.features.social.api.widgetOrigin
import io.element.android.features.widgets.impl.R
import io.element.android.libraries.designsystem.components.preferences.PreferenceCategory
import io.element.android.libraries.designsystem.theme.components.ButtonSize
import io.element.android.libraries.designsystem.theme.components.ListItem
import io.element.android.libraries.designsystem.theme.components.OutlinedButton
import io.element.android.libraries.designsystem.theme.components.Text
import java.text.DateFormat
import java.util.Date

/**
 * Haven: an app's world relay in Settings > Apps: whether it may act as the user, and what it has done since Haven was started.
 */
@Composable
internal fun WorldRelaySettings(app: WidgetApp, name: String, consent: WorldRelayConsent, relays: WorldRelays) {
    val origin = widgetOrigin(app.url).takeIf { app.worldRelay } ?: return
    val changes by consent.changes.collectAsState()
    val current = remember(changes) { consent.get(app.id, origin) }
    val skips = remember(changes) { consent.skipsPublicJoins(app.id) }
    var showLog by remember { mutableStateOf(false) }
    PreferenceCategory(title = stringResource(R.string.world_relay_title)) {
        ListItem(
            content = {
                Text(
                    when (current) {
                        RelayConsent.Allowed -> stringResource(R.string.world_relay_allowed, name)
                        RelayConsent.Denied -> stringResource(R.string.world_relay_denied, name)
                        null -> stringResource(R.string.world_relay_asks, name)
                    }
                )
            },
        )
        Column(Modifier.padding(horizontal = 16.dp)) {
            if (current != RelayConsent.Denied) {
                OutlinedButton(
                    text = stringResource(R.string.world_relay_turn_off),
                    onClick = { consent.set(app.id, origin, RelayConsent.Denied) },
                    destructive = true,
                    size = ButtonSize.Small,
                    modifier = Modifier.padding(vertical = 4.dp),
                )
            }
            if (current != null) {
                OutlinedButton(
                    text = stringResource(R.string.world_relay_ask_again),
                    onClick = { consent.set(app.id, origin, null) },
                    size = ButtonSize.Small,
                    modifier = Modifier.padding(vertical = 4.dp),
                )
            }
            if (skips) {
                OutlinedButton(
                    text = stringResource(R.string.world_relay_ask_joins),
                    onClick = { consent.setSkipsPublicJoins(app.id, false) },
                    size = ButtonSize.Small,
                    modifier = Modifier.padding(vertical = 4.dp),
                )
            }
        }
        val log = remember(showLog) { if (showLog) relays.log(app.id).asReversed() else emptyList() }
        ListItem(
            content = { Text(stringResource(R.string.world_relay_log)) },
            supportingContent = if (showLog) {
                {
                    val time = remember { DateFormat.getTimeInstance() }
                    val refused = stringResource(R.string.world_relay_log_refused)
                    val nothing = stringResource(R.string.world_relay_log_empty)
                    Text(
                        text = log.joinToString("\n") { entry ->
                            listOfNotNull(time.format(Date(entry.at)), entry.action, entry.detail, refused.takeIf { !entry.ok }).joinToString(" ")
                        }.ifEmpty { nothing },
                        style = ElementTheme.typography.fontBodySmRegular,
                    )
                }
            } else {
                null
            },
            onClick = { showLog = !showLog },
        )
    }
}
