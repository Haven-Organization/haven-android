/*
 * Copyright (c) 2026 Haven
 *
 * SPDX-License-Identifier: AGPL-3.0-only
 */

package io.element.android.libraries.emoji.impl.picker

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyGridScope
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.SecondaryScrollableTabRow
import androidx.compose.material3.Tab
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.produceState
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import chat.schildi.lib.R
import coil3.compose.AsyncImage
import io.element.android.compound.theme.ElementTheme
import io.element.android.compound.tokens.generated.CompoundIcons
import io.element.android.emojibasebindings.Emoji
import io.element.android.libraries.designsystem.theme.components.CircularProgressIndicator
import io.element.android.libraries.designsystem.theme.components.Icon
import io.element.android.libraries.designsystem.theme.components.Text
import io.element.android.libraries.emoji.api.imagepacks.ImagePack
import io.element.android.libraries.emoji.api.imagepacks.ImagePackService
import io.element.android.libraries.emoji.api.imagepacks.ImageUsage
import io.element.android.libraries.emoji.api.imagepacks.PackImage
import io.element.android.libraries.emoji.api.imagepacks.RecentPackImage
import io.element.android.libraries.matrix.api.core.RoomId
import io.element.android.libraries.matrix.api.media.MediaSource
import io.element.android.libraries.matrixmedia.api.MediaRequestData
import io.element.android.libraries.ui.strings.CommonStrings
import kotlinx.collections.immutable.ImmutableList
import kotlinx.collections.immutable.toImmutableList
import kotlinx.coroutines.launch

/*
 * Haven: custom emoji and stickers from image packs, in the emoji picker and the sticker picker.
 *
 * Memory, like Haven Desktop's fixes for the picker running out of memory with many packs: the pack icons on the rail
 * are always small server thumbnails (even of animated images), grid cells load small thumbnails of still images, and
 * only animated images (which a thumbnail would freeze) load the original, decoded at the cell's size. The grids are lazy,
 * so only the cells on screen load anything.
 */

/** The pack service, for the grid cells (to check whether images without the animated flag are animated). */
internal val LocalImagePackService = androidx.compose.runtime.staticCompositionLocalOf<ImagePackService?> { null }

/** One page of the emoji picker: a standard emoji category, or custom emoji (a pack, or a room's packs). */
internal sealed interface PickerPage {
    data class Unicode(val category: EmojiCategory) : PickerPage
    data class Packs(val group: PackGroup) : PickerPage

    /** Haven: Frequently Used, with custom emoji among the standard ones, like Haven Desktop. */
    data class Recent(val items: List<RecentItem>) : PickerPage
}

/** One of Frequently Used's emoji: a standard one, or a custom emoji (or sticker) from a pack. */
internal sealed interface RecentItem {
    data class Unicode(val emoji: Emoji) : RecentItem
    data class Image(val image: PackImage) : RecentItem
}

/**
 * What Frequently Used is made of, read once when the picker opens (so picking something doesn't reshuffle it): the recent
 * emoji, and the custom emoji (or stickers) picked, each with how many times, most used first.
 */
internal data class HavenRecents(val unicode: List<Pair<String, Int>>, val images: List<RecentPackImage>)

/**
 * The custom emoji or stickers in [recents] that are in [packs] (the ones this picker has: the room's and the favorite
 * ones), with how many times each was picked. One whose pack isn't there is left out, but stays recorded.
 */
internal fun resolveRecentImages(recents: List<RecentPackImage>, packs: List<ImagePack>): List<Pair<PackImage, Int>> {
    val byUrl = HashMap<String, PackImage>()
    packs.forEach { pack -> pack.images.forEach { byUrl.putIfAbsent(it.url, it) } }
    return recents.mapNotNull { recent -> byUrl[recent.mxc]?.let { it to recent.total } }
}

/**
 * Haven Desktop's Frequently Used: the recent emoji (the [limit] most used) and the custom ones, merged by how many times
 * each was picked, most first; on a tie the standard emoji first. At most [limit].
 */
internal fun mergeRecents(unicode: List<Pair<Emoji, Int>>, images: List<Pair<PackImage, Int>>, limit: Int = RECENT_LIMIT): List<RecentItem> {
    // Each once (the grid needs each to be unique), its most used
    val u = unicode.sortedByDescending { it.second }.distinctBy { it.first.unicode }.take(limit)
    val i = images.sortedByDescending { it.second }.distinctBy { it.first.url }
    val merged = ArrayList<RecentItem>(limit)
    var a = 0
    var b = 0
    while (merged.size < limit && (a < u.size || b < i.size)) {
        merged += if (b >= i.size || a < u.size && u[a].second >= i[b].second) {
            RecentItem.Unicode(u[a++].first)
        } else {
            RecentItem.Image(i[b++].first)
        }
    }
    return merged
}

/** How many Frequently Used shows: emoji, and stickers (two rows of four), as on Haven Desktop. */
internal const val RECENT_LIMIT = 24
internal const val RECENT_STICKERS_LIMIT = 8

/**
 * A rail button's packs: one pack, or (Haven Desktop's "By Room" grouping) every pack of one room, with a header for each.
 */
internal data class PackGroup(val packs: List<ImagePack>, val byRoom: Boolean) {
    val images: List<PackImage> get() = packs.flatMap { it.images }
}

/**
 * The packs as the rail shows them: one by one, or by room, the rooms in the order of their first pack (the room's own
 * packs come first, then the favorite ones), like Haven Desktop.
 */
internal fun groupPacks(packs: List<ImagePack>, byRoom: Boolean): List<PackGroup> =
    if (byRoom) {
        packs.groupBy { it.ref.roomId }.values.map { PackGroup(it, byRoom = true) }
    } else {
        packs.map { PackGroup(listOf(it), byRoom = false) }
    }

/**
 * Packs go right after the recent emoji, before the standard categories, like Haven Desktop. With [recents] (custom emoji
 * are on), Frequently Used is made from them instead of the recent emoji category, custom emoji among the standard ones.
 */
internal fun buildPickerPages(
    categories: List<EmojiCategory>,
    packs: List<ImagePack>,
    byRoom: Boolean = false,
    recents: HavenRecents? = null,
    skinTone: (Emoji) -> Emoji = { it },
    // The emoji before [skinTone], to find the recent ones by
    untoned: List<EmojiCategory> = categories,
): ImmutableList<PickerPage> {
    val hasRecentCategory = categories.firstOrNull()?.titleId == io.element.android.libraries.emoji.impl.R.string.emoji_picker_category_recent
    val recentCategory = categories.firstOrNull()?.takeIf { hasRecentCategory }
    val standard = if (hasRecentCategory) categories.drop(1) else categories
    val packPages = groupPacks(packs, byRoom).map { PickerPage.Packs(it) }
    val recentPage = if (recents == null) {
        recentCategory?.let { PickerPage.Unicode(it) }
    } else {
        // Each emoji by its own unicode, in the chosen skin tone, and each skin tone's by its unicode, as picked
        val byUnicode = HashMap<String, Emoji>()
        untoned.forEach { category ->
            category.emojis.forEach { emoji ->
                byUnicode.putIfAbsent(emoji.unicode, skinTone(emoji))
                emoji.skins?.forEach { skin ->
                    byUnicode.putIfAbsent(skin.unicode, Emoji(skin.hexcode, emoji.label, emoji.tags, emoji.shortcodes, skin.unicode, emoji.skins))
                }
            }
        }
        // Once each: with a skin tone chosen, an emoji and its toned one are the same emoji (the most used is kept)
        val unicode = recents.unicode.mapNotNull { (unicode, total) -> byUnicode[unicode]?.let { it to total } }.distinctBy { it.first.unicode }.ifEmpty {
            // Only the recent emoji's order is known (no totals): in that order
            recentCategory?.emojis.orEmpty().map { it to 0 }
        }
        val items = mergeRecents(unicode, resolveRecentImages(recents.images, packs))
        items.takeIf { it.isNotEmpty() }?.let { PickerPage.Recent(it) }
    }
    return (listOfNotNull(recentPage) + packPages + standard.map { PickerPage.Unicode(it) }).toImmutableList()
}

/**
 * The thumbnail size to ask the server for, in px. Only a few fixed sizes, so the same thumbnail is cached once and reused
 * by the rail, the pickers and the emoji in messages (which also ask for 96px), and is quick to load the next time.
 */
internal fun thumbnailPx(sizePx: Int): Long = if (sizePx <= 96) 96L else 320L

/** A still thumbnail of [image], for showing it [size] big. */
@Composable
internal fun packThumbnailModel(url: String, size: Dp): MediaRequestData {
    val px = with(LocalDensity.current) { size.roundToPx() }
    return MediaRequestData(MediaSource(url), MediaRequestData.Kind.Thumbnail(thumbnailPx(px)))
}

/** A rail button's icon: the pack's, or for a room's packs the room's avatar (else its first pack's icon), named after it. */
@Composable
internal fun PackTabIcon(group: PackGroup) {
    val first = group.packs.first()
    if (group.byRoom) {
        RailIcon(iconUrl = first.roomAvatarUrl ?: first.iconUrl, name = first.roomName ?: first.displayName)
    } else {
        RailIcon(iconUrl = first.iconUrl, name = first.displayName)
    }
}

@Composable
private fun RailIcon(iconUrl: String?, name: String) {
    if (iconUrl == null) {
        Text(name.take(1), style = ElementTheme.typography.fontBodyLgMedium)
        return
    }
    AsyncImage(
        // Always a (still) thumbnail: every rail icon loads as soon as the picker opens
        model = packThumbnailModel(iconUrl, RailIconSize),
        contentDescription = name,
        contentScale = ContentScale.Crop,
        modifier = Modifier
            .size(RailIconSize)
            .clip(RoundedCornerShape(6.dp)),
    )
}

@Composable
internal fun PackImageCell(
    image: PackImage,
    imageSize: Dp,
    onClick: (PackImage) -> Unit,
    modifier: Modifier = Modifier,
) {
    Box(
        modifier = modifier
            .clip(RoundedCornerShape(8.dp))
            .clickable { onClick(image) }
            .padding(4.dp),
        contentAlignment = Alignment.Center,
    ) {
        // Whether it's animated: the pack's flag, or else (older packs) a one-time check of the image itself, kept on the
        // device, like Haven Desktop. Until known, a still thumbnail (most images are still).
        val service = LocalImagePackService.current
        var animated by remember(image.url) { mutableStateOf(service?.knownAnimated(image) ?: image.isAnimated) }
        if (service != null && service.knownAnimated(image) == null) {
            LaunchedEffect(image.url) { animated = service.isAnimated(image) }
        }
        // The still thumbnail shows quickly; an animated image then loads its original over it (decoded at the cell's
        // size), so the grid isn't left empty while the GIFs download. As a file, like the timeline's stickers: some
        // are tens of MB, too big to hold in memory (they stayed frozen), and the file stays cached on the device.
        // Once the original is in, the thumbnail goes: it would show through the animation's transparent parts.
        var originalLoaded by remember(image.url) { mutableStateOf(false) }
        if (!(animated && originalLoaded)) {
            AsyncImage(
                model = packThumbnailModel(image.url, imageSize),
                contentDescription = image.label,
                contentScale = ContentScale.Fit,
                modifier = Modifier.size(imageSize),
            )
        }
        if (animated) {
            AsyncImage(
                onSuccess = { originalLoaded = true },
                model = MediaRequestData(
                    source = MediaSource(image.url),
                    kind = MediaRequestData.Kind.File(
                        fileName = image.shortcode,
                        mimeType = image.mimetype ?: "application/octet-stream",
                    ),
                ),
                contentDescription = image.label.takeIf { originalLoaded },
                contentScale = ContentScale.Fit,
                modifier = Modifier.size(imageSize),
            )
        }
    }
}

@Composable
internal fun PackImageGrid(
    images: List<PackImage>,
    onSelect: (PackImage) -> Unit,
    modifier: Modifier = Modifier,
    cellSize: Dp = 48.dp,
    imageSize: Dp = 32.dp,
) {
    PackGrid(modifier, cellSize) { packImageItems(images, imageSize, onSelect) }
}

/** A rail button's page: its pack's images, or a room's packs one after another, each under a header with its name. */
@Composable
internal fun PackGroupGrid(
    group: PackGroup,
    onSelect: (PackImage) -> Unit,
    modifier: Modifier = Modifier,
    cellSize: Dp = 48.dp,
    imageSize: Dp = 32.dp,
) {
    PackGrid(modifier, cellSize) {
        group.packs.forEach { pack ->
            if (group.byRoom) {
                item(key = "header/${pack.ref.roomId}/${pack.ref.stateKey}", span = { GridItemSpan(maxLineSpan) }) {
                    Text(
                        text = pack.displayName,
                        style = ElementTheme.typography.fontBodySmMedium,
                        color = ElementTheme.colors.textSecondary,
                        modifier = Modifier.padding(top = 8.dp, bottom = 4.dp),
                    )
                }
            }
            packImageItems(pack.images, imageSize, onSelect)
        }
    }
}

@Composable
private fun PackGrid(modifier: Modifier, cellSize: Dp, content: LazyGridScope.() -> Unit) {
    LazyVerticalGrid(
        modifier = modifier.fillMaxSize(),
        columns = GridCells.Adaptive(minSize = cellSize),
        contentPadding = PaddingValues(vertical = 10.dp, horizontal = 16.dp),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalArrangement = Arrangement.spacedBy(2.dp),
        content = content,
    )
}

private fun LazyGridScope.packImageItems(images: List<PackImage>, imageSize: Dp, onSelect: (PackImage) -> Unit) {
    items(images, key = { "${it.pack.roomId}/${it.pack.stateKey}/${it.shortcode}" }) { image ->
        PackImageCell(image = image, imageSize = imageSize, onClick = onSelect, modifier = Modifier.aspectRatio(1f))
    }
}

/** Custom emoji matching a search, like Haven Desktop: on the name, description or shortcode. */
internal fun List<ImagePack>.searchImages(query: String): List<PackImage> {
    val q = query.trim()
    if (q.isEmpty()) return emptyList()
    return flatMap { it.images }
        .filter { it.shortcode.contains(q, ignoreCase = true) || it.label.contains(q, ignoreCase = true) }
        .sortedWith(
            compareByDescending<PackImage> { it.shortcode.contains(q, ignoreCase = true) }
                .thenByDescending { it.shortcode.startsWith(q, ignoreCase = true) }
                .thenBy { it.shortcode.length }
        )
        .take(60)
}

/** [emoji] in the chosen skin tone (by its Fitzpatrick modifier), when it has that variant. */
internal fun Emoji.withSkinTone(modifierHex: String?): Emoji {
    if (modifierHex == null) return this
    val skin = skins?.firstOrNull { skin ->
        val tones = skin.hexcode.split('-').filter { it in SKIN_TONE_MODIFIERS }
        tones.isNotEmpty() && tones.all { it == modifierHex }
    } ?: return this
    return Emoji(skin.hexcode, label, tags, shortcodes, skin.unicode, skins)
}

private val SKIN_TONE_MODIFIERS = setOf("1F3FB", "1F3FC", "1F3FD", "1F3FE", "1F3FF")

/** The sticker picker: Haven Desktop's sticker tab, with the rail showing only the packs. */
@Composable
internal fun StickerPickerView(
    roomId: RoomId?,
    imagePackService: ImagePackService,
    onSelectSticker: (PackImage) -> Unit,
    modifier: Modifier = Modifier,
    byRoom: Boolean = false,
    onOpenSettings: (() -> Unit)? = null,
    // Haven Desktop's Frequently Used, first, once a sticker has been sent (null: none)
    recentStickers: List<RecentPackImage>? = null,
) {
    val packsUpdate by imagePackService.updates.collectAsState()
    val packs by produceState<ImmutableList<ImagePack>?>(null, roomId, packsUpdate) {
        value = imagePackService.packsFor(roomId, ImageUsage.Sticker).toImmutableList()
    }
    val current = remember(packs, byRoom) { packs?.let { groupPacks(it, byRoom) } }
    val recent = remember(packs, recentStickers) {
        packs?.let { resolveRecentImages(recentStickers.orEmpty(), it).take(RECENT_STICKERS_LIMIT).map { (image, _) -> image } }.orEmpty()
    }
    // The pages after Frequently Used's, if there is one
    val offset = if (recent.isEmpty()) 0 else 1
    Column(modifier) {
        when {
            current == null -> Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) { CircularProgressIndicator() }
            current.isEmpty() -> Box(Modifier.fillMaxSize().padding(24.dp), contentAlignment = Alignment.Center) {
                Text(
                    text = stringResource(R.string.haven_no_sticker_packs),
                    style = ElementTheme.typography.fontBodyMdRegular,
                    color = ElementTheme.colors.textSecondary,
                    textAlign = TextAlign.Center,
                )
            }
            else -> {
                val pagerState = rememberPagerState { current.size + offset }
                val scope = rememberCoroutineScope()
                SecondaryScrollableTabRow(
                    selectedTabIndex = pagerState.currentPage.coerceAtMost(current.size + offset - 1),
                    edgePadding = 0.dp,
                    minTabWidth = PackRailTabMinWidth,
                ) {
                    if (offset > 0) {
                        Tab(
                            selected = pagerState.currentPage == 0,
                            onClick = { scope.launch { pagerState.scrollToPage(0) } },
                            icon = { RecentTabIcon() },
                        )
                    }
                    current.forEachIndexed { index, group ->
                        Tab(
                            selected = pagerState.currentPage == index + offset,
                            // Straight to the page: animating through the packs in between would start loading all of theirs too
                            onClick = { scope.launch { pagerState.scrollToPage(index + offset) } },
                            icon = { PackTabIcon(group) },
                        )
                    }
                    if (onOpenSettings != null) {
                        PickerSettingsTab(onOpenSettings)
                    }
                }
                HorizontalPager(state = pagerState, beyondViewportPageCount = 1, modifier = Modifier.fillMaxWidth()) { page ->
                    // Bigger cells for stickers, 4 or so per row like Haven Desktop
                    if (page < offset) {
                        PackImageGrid(images = recent, onSelect = onSelectSticker, cellSize = 76.dp, imageSize = 68.dp)
                    } else {
                        PackGroupGrid(
                            group = current[page - offset],
                            onSelect = onSelectSticker,
                            cellSize = 76.dp,
                            imageSize = 68.dp,
                        )
                    }
                }
            }
        }
    }
}

/** Frequently Used's rail icon, the recent emoji's. */
@Composable
internal fun RecentTabIcon() {
    Icon(
        resourceId = io.element.android.compound.R.drawable.ic_compound_history,
        contentDescription = stringResource(io.element.android.libraries.emoji.impl.R.string.emoji_picker_category_recent),
    )
}

/** The settings button at the end of the pickers' rail, like Haven Desktop's: opens Settings > Emoji & Stickers. */
@Composable
internal fun PickerSettingsTab(onClick: () -> Unit) {
    Tab(
        selected = false,
        onClick = onClick,
        icon = { Icon(imageVector = CompoundIcons.Settings(), contentDescription = stringResource(CommonStrings.common_settings)) },
    )
}

private val RailIconSize = 28.dp

/** About the width of the emoji picker's stock category tabs, rather than Material's 90dp scrollable-tab minimum. */
private val PackRailTabMinWidth = 40.dp
