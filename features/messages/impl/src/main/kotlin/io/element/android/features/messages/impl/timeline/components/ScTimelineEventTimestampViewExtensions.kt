package io.element.android.features.messages.impl.timeline.components

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.AccessTime
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.unit.dp
import chat.schildi.theme.ScTheme
import io.element.android.compound.theme.ElementTheme
import io.element.android.libraries.designsystem.theme.components.Icon
import io.element.android.libraries.designsystem.theme.components.LinearProgressIndicator
import io.element.android.libraries.designsystem.theme.components.Text
import io.element.android.libraries.matrix.api.timeline.item.event.LocalEventSendState
import io.element.android.libraries.ui.strings.CommonStrings

/** Haven: how far media being sent has uploaded, from 0 to 1, or null if it isn't uploading (or can't tell). */
internal fun LocalEventSendState?.uploadFraction(): Float? =
    (this as? LocalEventSendState.Sending.MediaWithProgress)
        ?.takeIf { it.total > 0 }
        ?.let { (it.progress.toFloat() / it.total).coerceIn(0f, 1f) }

@Composable
internal fun RowScope.ScTimestampIcon(
    sendState: LocalEventSendState?,
) {
    // Haven: media being uploaded has its progress in a row of its own (HavenUploadProgressRow) instead
    if (sendState.uploadFraction() != null) return
    if (ScTheme.scTimeline && sendState is LocalEventSendState.Sending) {
        Spacer(modifier = Modifier.width(2.dp))
        Icon(
            modifier = Modifier.size(15.dp),
            imageVector = Icons.Outlined.AccessTime,
            contentDescription = stringResource(id = CommonStrings.common_sending),
            tint = MaterialTheme.colorScheme.secondary,
        )
    }
}

/**
 * Haven: a row along the bottom of media being uploaded, with a bar and the percentage uploaded (like Haven Desktop's
 * upload bar). Nothing when it isn't uploading.
 */
@Composable
internal fun HavenUploadProgressRow(
    sendState: LocalEventSendState?,
    modifier: Modifier = Modifier,
) {
    val fraction = sendState.uploadFraction() ?: return
    val percent = (fraction * 100).toInt()
    val description = stringResource(id = CommonStrings.common_sending) + " $percent%"
    Row(
        modifier = modifier
            .fillMaxWidth()
            .background(ElementTheme.colors.bgSubtleSecondary.copy(alpha = 0.9f))
            .padding(horizontal = 10.dp, vertical = 6.dp)
            .clearAndSetSemantics { contentDescription = description },
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        LinearProgressIndicator(
            progress = { fraction },
            modifier = Modifier
                .weight(1f)
                .height(4.dp),
            color = ElementTheme.colors.iconAccentPrimary,
            trackColor = ElementTheme.colors.bgCanvasDefault,
        )
        Text(
            text = "$percent%",
            style = ElementTheme.typography.fontBodyXsMedium,
            color = ElementTheme.colors.textPrimary,
        )
    }
}
