package chat.schildi.lib.preferences

import chat.schildi.lib.R
import io.element.android.libraries.ui.strings.CommonStrings

object ScPrefs {

    object SpaceUnreadCountMode {
        const val MESSAGES = "MESSAGES"
        const val CHATS = "CHATS"
        const val HIDE = "HIDE"
    }

    /** Haven: how 🔫 is drawn (same values as Haven Desktop's `Haven.gunEmojiStyle`). */
    /**
     * Haven: how formatted messages are drawn (Developer options' "Message renderer"): Element's Compose renderer,
     * SchildiChat's, or Element's legacy one (its rich text editor view).
     */
    object MessageRenderer {
        const val ELEMENT = "element"
        const val SCHILDI = "schildi"
        const val LEGACY = "legacy"
        val ALL = arrayOf(ELEMENT, SCHILDI, LEGACY)
    }

    object GunEmojiStyle {
        const val REVOLVER = "revolver"
        const val HANDGUN = "handgun"
        const val WATER_PISTOL = "water-pistol"
        val ALL = arrayOf(REVOLVER, HANDGUN, WATER_PISTOL)
    }

    /**
     * Haven: what swiping a message left or right does: one of the actions of its long-press menu (Report content aside),
     * or reacting. View source only while View source is turned on (else the swipe's default is used).
     */
    object SwipeAction {
        const val NONE = "none"
        const val REACT = "react"
        const val REPLY = "reply"
        const val REPLY_IN_THREAD = "reply_in_thread"
        const val FORWARD = "forward"
        const val EDIT = "edit"
        const val REMOVE_CAPTION = "remove_caption"
        const val END_POLL = "end_poll"
        const val PIN = "pin"
        const val COPY = "copy"
        const val COPY_LINK = "copy_link"
        const val OPEN_EXTERNAL_URL = "open_external_url"
        const val VIEW_SOURCE = "view_source"
        const val REDACT = "redact"
        val ALL = arrayOf(
            NONE, REACT, REPLY, REPLY_IN_THREAD, FORWARD, EDIT, REMOVE_CAPTION, END_POLL, PIN, COPY, COPY_LINK, OPEN_EXTERNAL_URL,
            VIEW_SOURCE, REDACT,
        )
    }

    /** Haven: from what size the send screen asks whether to re-encode a video or send the original, with Optimize media off. */
    object LargeVideoPrompt {
        const val NEVER = "never"
        val ALL = arrayOf("25", "50", "100", "200", "500", NEVER)

        /** The size in bytes (a value is in MB, 1000 × 1000 bytes), or null for never. */
        fun bytes(value: String): Long? = value.toLongOrNull()?.times(1000L * 1000L)
    }

    /** Haven: the skin tone used in the emoji picker (same values as Haven Desktop's `Haven.emojiSkinTone`). */
    object EmojiSkinTone {
        const val NONE = "none"
        const val LIGHT = "light"
        const val MEDIUM_LIGHT = "medium-light"
        const val MEDIUM = "medium"
        const val MEDIUM_DARK = "medium-dark"
        const val DARK = "dark"
        val ALL = arrayOf(NONE, LIGHT, MEDIUM_LIGHT, MEDIUM, MEDIUM_DARK, DARK)

        /** The Fitzpatrick modifier's code point, e.g. `1F3FB`, or null for none. */
        fun modifierHex(value: String): String? = when (value) {
            LIGHT -> "1F3FB"
            MEDIUM_LIGHT -> "1F3FC"
            MEDIUM -> "1F3FD"
            MEDIUM_DARK -> "1F3FE"
            DARK -> "1F3FF"
            else -> null
        }
    }

    // Developer options
    private const val SC_DEVELOPER_OPTIONS_CATEGORY_KEY = "SC_DEVELOPER_OPTIONS_CATEGORY"
    private val SC_DANGER_ZONE = ScBoolPref("SC_DANGER_ZONE", false, R.string.sc_pref_danger_zone, R.string.sc_pref_danger_zone_summary, authorsChoice = true)
    val EL_THEME = ScBoolPref("EL_THEME", true, R.string.sc_pref_el_theme_title, R.string.sc_pref_el_theme_summary, upstreamChoice = true, dependencies = SC_DANGER_ZONE.asDependencies()) // Haven: default true (SC: false)
    val SC_PUSH_INFO = ScActionablePref("SC_PUSH_INFO", R.string.sc_push_info_title, R.string.sc_push_info_summary)
    val SC_USER_CHANGED_SETTINGS = ScActionablePref("SC_USER_CHANGED_SETTINGS", R.string.sc_pref_user_changed_prefs_title, R.string.sc_pref_user_changed_prefs_summary)
    val SC_DEV_QUICK_OPTIONS = ScBoolPref("SC_DEV_QUICK_OPTIONS", false, R.string.sc_pref_dev_quick_options, authorsChoice = true)
    val READ_MARKER_DEBUG = ScBoolPref("READ_MARKER_DEBUG", false, R.string.sc_pref_debug_read_marker, authorsChoice = true, upstreamChoice = false)
    val SC_RESTORE_DEFAULTS = ScActionablePref("SC_RESTORE_DEFAULTS", R.string.sc_pref_restore_defaults, dependencies = SC_DANGER_ZONE.asDependencies())
    val SC_RESTORE_ADVANCED_THEME_DEFAULTS = ScActionablePref("SC_RESTORE_ADVANCED_THEME_DEFAULTS", R.string.sc_pref_restore_defaults)
    val SC_RESTORE_UPSTREAM = ScActionablePref("SC_RESTORE_UPSTREAM", R.string.sc_pref_restore_element, dependencies = SC_DANGER_ZONE.asDependencies())
    val SC_RESTORE_AUTHORS_CHOICE = ScActionablePref("SC_RESTORE_AUTHORS_CHOICE", R.string.sc_pref_restore_authors_choice, dependencies = SC_DANGER_ZONE.asDependencies())

    // Appearance
    val BLACK_THEME = ScBoolPref("BLACK_THEME", false, R.string.sc_pref_black_theme_title, R.string.sc_pref_black_theme_summary, dependencies = listOf(ScPrefNotDependency(EL_THEME.toDependency())))
    val EL_TYPOGRAPHY = ScBoolPref("EL_TYPOGRAPHY", true, R.string.sc_pref_el_typography_title, R.string.sc_pref_el_typography_summary, upstreamChoice = true) // Haven: default true (SC: false)
    val TWO_INITIALS_AVATAR_FALLBACK = ScBoolPref("TWO_INITIALS_AVATAR_FALLBACK", false, R.string.sc_pref_two_initials_avatar_fallback_title, R.string.sc_pref_two_initials_avatar_fallback_summary, upstreamChoice = false, authorsChoice = true)

    // General behavior
    val FAST_TRANSITIONS = ScBoolPref("FAST_TRANSITIONS", true, R.string.sc_pref_fast_transitions_title, R.string.sc_pref_fast_transitions_summary, upstreamChoice = false)
    val NOTIFICATION_ONLY_ALERT_ONCE = ScBoolPref("NOTIFICATION_ONLY_ALERT_ONCE", false, R.string.sc_pref_notification_only_alert_once_title, R.string.sc_pref_notification_only_alert_once_summary, upstreamChoice = false)
    //val SHOW_SYNCING_INDICATOR = ScBoolPref("SHOW_SYNCING_INDICATOR", true, R.string.sc_pref_syncing_indicator_title, R.string.sc_pref_syncing_indicator_summary, upstreamChoice = true, authorsChoice = true)
    val DEBOUNCE_OFFLINE_STATE = ScBoolPref("DEBOUNCE_OFFLINE_STATE", false, R.string.sc_pref_debounce_offline_state_title, R.string.sc_pref_debounce_offline_state_summary, authorsChoice = null, upstreamChoice = false) // Haven: default false (SC: true)

    // Chat overview
    val SC_OVERVIEW_LAYOUT = ScBoolPref("SC_OVERVIEW_LAYOUT", true, R.string.sc_pref_sc_overview_layout_title, R.string.sc_pref_sc_layout_summary, upstreamChoice = false)
    val CLIENT_GENERATED_UNREAD_COUNTS = ScBoolPref("CLIENT_GENERATED_UNREAD_COUNTS", true, R.string.sc_client_generated_unread_counts_title, R.string.sc_client_generated_unread_counts_summary, upstreamChoice = true, authorsChoice = true, disabledValue = true, dependencies = SC_DANGER_ZONE.asDependencies())
    val RENDER_SILENT_UNREAD = ScBoolPref("RENDER_SILENT_UNREAD", true, R.string.sc_pref_render_silent_unread_title, R.string.sc_pref_render_silent_unread_summary, upstreamChoice = true, authorsChoice = true, disabledValue = false)
    val PIN_FAVORITES = ScBoolPref("PIN_FAVORITES", true, R.string.sc_pref_pin_favorites_title, R.string.sc_pref_pin_favorites_summary, upstreamChoice = false, authorsChoice = false) // Haven: default true (SC: false)
    val BURY_LOW_PRIORITY = ScBoolPref("BURY_LOW_PRIORITY", true, R.string.sc_pref_bury_low_priority_title, R.string.sc_pref_bury_low_priority_summary, upstreamChoice = false, authorsChoice = false) // Haven: default true (SC: false)
    val SORT_BY_UNREAD = ScBoolPref("SORT_BY_UNREAD", false, R.string.sc_pref_client_side_sort_by_unread_title, R.string.sc_pref_client_side_sort_by_unread_summary, upstreamChoice = false, authorsChoice = true)
    val SORT_WITH_SILENT_UNREAD = ScBoolPref(
        "SORT_WITH_SILENT_UNREAD",
        true,
        R.string.sc_pref_sort_with_silent_unread_title,
        R.string.sc_pref_sort_with_silent_unread_summary,
        upstreamChoice = false,
        authorsChoice = true,
        disabledValue = false,
        dependencies = listOf(
            SORT_BY_UNREAD.toDependency(),
            RENDER_SILENT_UNREAD.toDependency(),
        )
    )
    val INDICATE_UNREAD_COUNT_UNDERESTIMATES = ScBoolPref(
        "INDICATE_UNREAD_COUNT_UNDERESTIMATES",
        false,
        R.string.sc_pref_indicate_unread_count_underestimates_title,
        R.string.sc_pref_indicate_unread_count_underestimates_summary,
        upstreamChoice = false,
        authorsChoice = true,
        disabledValue = false,
        dependencies = listOf(
            RENDER_SILENT_UNREAD.toDependency(),
            SC_OVERVIEW_LAYOUT.toDependency(),
        )
    )
    val DUAL_MENTION_UNREAD_COUNTS = ScBoolPref("DUAL_MENTION_UNREAD_COUNTS", false, R.string.sc_pref_dual_mention_unread_counts_title, R.string.sc_pref_dual_mention_unread_counts_summary, authorsChoice = true, dependencies = SC_OVERVIEW_LAYOUT.asDependencies())
    val HIDE_INVITES = ScBoolPref("HIDE_INVITES", false, R.string.sc_pref_hide_invites_title, R.string.sc_pref_hide_invites_summary)
    val INBOX_BRIDGE_AVATARS = ScBoolPref("INBOX_BRIDGE_AVATARS", true, R.string.sc_pref_inbox_bridge_avatars_title, R.string.sc_pref_inbox_bridge_avatars_summary, authorsChoice = true, upstreamChoice = false, dependencies = SC_OVERVIEW_LAYOUT.asDependencies())

    // Spaces
    val SPACE_NAV = ScBoolPref("SPACE_NAV", true, R.string.sc_space_nav_title, R.string.sc_space_nav_summary, upstreamChoice = false, authorsChoice = true)
    val COMPACT_ROOT_SPACES = ScBoolPref("COMPACT_ROOT_SPACES", true, R.string.sc_compact_root_spaces_title, R.string.sc_compact_root_spaces_summary, authorsChoice = true, dependencies = SPACE_NAV.asDependencies()) // Haven: default true (SC: false)
    val SPACE_UNREAD_COUNTS = ScStringListPref(
        "SPACE_UNREAD_COUNTS",
        SpaceUnreadCountMode.CHATS, // Haven: default CHATS (SC: MESSAGES)
        arrayOf(SpaceUnreadCountMode.MESSAGES, SpaceUnreadCountMode.CHATS, SpaceUnreadCountMode.HIDE),
        R.array.sc_space_unread_counts_names,
        null,
        R.string.sc_space_unread_counts_mode_title,
        dependencies = SPACE_NAV.asDependencies(),
    )
    // Haven: Emoji & Stickers (like Haven Desktop's settings tab of that name)
    val HAVEN_SEND_IMAGE_PACK_REFERENCES = ScBoolPref("HAVEN_SEND_IMAGE_PACK_REFERENCES", false, R.string.haven_send_image_pack_references_title, R.string.haven_send_image_pack_references_summary, upstreamChoice = false)
    // Haven: the voice message button in the + menu instead of beside the composer
    val HAVEN_VOICE_MESSAGE_IN_ATTACHMENTS = ScBoolPref("HAVEN_VOICE_MESSAGE_IN_ATTACHMENTS", false, R.string.haven_voice_message_in_attachments_title, R.string.haven_voice_message_in_attachments_summary, upstreamChoice = false)
    /** Haven: open videos straight in Picture-in-Picture, instead of the full player. */
    val HAVEN_VIDEO_AUTO_PIP = ScBoolPref("HAVEN_VIDEO_AUTO_PIP", false, R.string.haven_video_auto_pip_title, R.string.haven_video_auto_pip_summary, upstreamChoice = false)
    /** Haven: animated avatars as animated thumbnails (MSC2705), like Haven Desktop's settings of these names; users by "@" IDs, rooms otherwise. */
    val HAVEN_AUTOPLAY_USER_AVATARS = ScBoolPref("HAVEN_AUTOPLAY_USER_AVATARS", true, R.string.haven_autoplay_user_avatars_title, R.string.haven_autoplay_user_avatars_summary, upstreamChoice = false)
    val HAVEN_AUTOPLAY_ROOM_AVATARS = ScBoolPref("HAVEN_AUTOPLAY_ROOM_AVATARS", true, R.string.haven_autoplay_room_avatars_title, R.string.haven_autoplay_room_avatars_summary, upstreamChoice = false)
    val HAVEN_DISABLE_CUSTOM_EMOJI_PICKER = ScBoolPref("HAVEN_DISABLE_CUSTOM_EMOJI_PICKER", false, R.string.haven_disable_custom_emoji_picker_title, R.string.haven_disable_custom_emoji_picker_summary, upstreamChoice = true)
    val HAVEN_EMOJI_SKIN_TONE = ScStringListPref(
        "HAVEN_EMOJI_SKIN_TONE",
        EmojiSkinTone.NONE,
        EmojiSkinTone.ALL,
        R.array.haven_emoji_skin_tone_names,
        null,
        R.string.haven_emoji_skin_tone_title,
        R.string.haven_emoji_skin_tone_summary,
    )
    val HAVEN_LARGE_VIDEO_PROMPT = ScStringListPref(
        "HAVEN_LARGE_VIDEO_PROMPT",
        "100",
        LargeVideoPrompt.ALL,
        R.array.haven_large_video_prompt_names,
        null,
        R.string.haven_large_video_prompt_title,
        R.string.haven_large_video_prompt_summary,
    )
    // Haven: what swiping a message right and left does (see SwipeAction)
    val HAVEN_SWIPE_RIGHT_ACTION = ScStringListPref(
        "HAVEN_SWIPE_RIGHT_ACTION",
        SwipeAction.REPLY,
        SwipeAction.ALL,
        R.array.haven_swipe_action_names,
        null,
        R.string.haven_swipe_right_action_title,
    )
    val HAVEN_SWIPE_LEFT_ACTION = ScStringListPref(
        "HAVEN_SWIPE_LEFT_ACTION",
        SwipeAction.FORWARD,
        SwipeAction.ALL,
        R.array.haven_swipe_action_names,
        null,
        R.string.haven_swipe_left_action_title,
    )
    /** Haven: how 🔫 looks (Haven Desktop's `Haven.gunEmojiStyle`, same values and default). */
    val HAVEN_GUN_EMOJI_STYLE = ScStringListPref(
        "HAVEN_GUN_EMOJI_STYLE",
        GunEmojiStyle.REVOLVER,
        GunEmojiStyle.ALL,
        R.array.haven_gun_emoji_style_names,
        null,
        R.string.haven_gun_emoji_style_title,
        R.string.haven_gun_emoji_style_summary,
    )
    // Haven: Haven Desktop's "Group emoji & stickers in picker by", kept with the account (drawn by the settings screen)
    val HAVEN_EMOJI_PICKER_GROUPING = ScCustomPref("HAVEN_EMOJI_PICKER_GROUPING", R.string.haven_emoji_picker_grouping_title, R.string.haven_emoji_picker_grouping_summary)
    val HAVEN_FAVORITE_PACKS = ScCustomPref("HAVEN_FAVORITE_PACKS", R.string.haven_favorite_packs_title, R.string.haven_favorite_packs_summary)

    // Haven: Settings > Emoji & Stickers, also opened by the pickers' settings button
    val HAVEN_EMOJI_STICKERS_SCREEN = ScPrefScreen(R.string.haven_pref_emoji_stickers_title, R.string.haven_pref_emoji_stickers_summary, listOf(
        HAVEN_SEND_IMAGE_PACK_REFERENCES,
        HAVEN_DISABLE_CUSTOM_EMOJI_PICKER,
        HAVEN_EMOJI_SKIN_TONE,
        HAVEN_GUN_EMOJI_STYLE,
        HAVEN_EMOJI_PICKER_GROUPING,
        // Last, like Haven Desktop
        ScPrefCategory(R.string.haven_favorite_packs_title, null, listOf(
            HAVEN_FAVORITE_PACKS,
        )),
    ))

    // Haven: Labs, which also holds Element's lab features (drawn by the settings screen) and SchildiChat's experimental ones
    val HAVEN_ELEMENT_LABS = ScCustomPref("HAVEN_ELEMENT_LABS", R.string.haven_pref_labs_title)
    /** Haven: MSC4589 formatted display names, like Haven Desktop's `feature_msc4589_formatted_displaynames` lab. */
    val HAVEN_FORMATTED_DISPLAY_NAMES = ScBoolPref(
        "HAVEN_FORMATTED_DISPLAY_NAMES",
        false,
        R.string.haven_formatted_display_names_title,
        R.string.haven_formatted_display_names_summary,
        upstreamChoice = false,
    )

    /**
     * Haven: MSC4503 external handles, like Haven Desktop's `feature_msc4503_external_handles` lab. MSC4607 profile
     * connections, which replace them, are always read.
     */
    val HAVEN_MSC4503_EXTERNAL_HANDLES = ScBoolPref(
        "HAVEN_MSC4503_EXTERNAL_HANDLES",
        false,
        R.string.haven_msc4503_external_handles_title,
        R.string.haven_msc4503_external_handles_summary,
        upstreamChoice = false,
    )

    // Haven: the Apps framework (Apps button, pinned apps, Social, widget apps) can be turned off entirely
    // Haven: Settings > Apps (like Haven Desktop's Apps tab): turning apps off, each app, and their settings; kept in
    // account data, shared with Haven Desktop
    val HAVEN_APPS_SETTINGS = ScCustomPref("HAVEN_APPS_SETTINGS", R.string.haven_pref_apps_title)

    /** Settings → Apps (also opened at one app's settings from an app's menu). */
    val HAVEN_APPS_SCREEN = ScPrefScreen(R.string.haven_pref_apps_title, R.string.haven_pref_apps_summary, listOf(
        HAVEN_APPS_SETTINGS,
    ))
    // Haven: where the Apps button and pinned apps go on the space bar (left by default)
    val HAVEN_APPS_BUTTON_RIGHT = ScBoolPref("HAVEN_APPS_BUTTON_RIGHT", false, R.string.haven_apps_button_right_title, R.string.haven_apps_button_right_summary, upstreamChoice = false, dependencies = SPACE_NAV.asDependencies())
    val HAVEN_PINNED_APPS_RIGHT = ScBoolPref("HAVEN_PINNED_APPS_RIGHT", false, R.string.haven_pinned_apps_right_title, R.string.haven_pinned_apps_right_summary, upstreamChoice = false, dependencies = SPACE_NAV.asDependencies())
    val SPACE_SWIPE = ScBoolPref("SPACE_SWIPE", true, R.string.sc_space_swipe_title, R.string.sc_space_swipe_summary, upstreamChoice = false, authorsChoice = true, dependencies = SPACE_NAV.asDependencies())
    // Haven: past the last space on the Apps button's side, the swipe opens the Apps menu
    val HAVEN_SWIPE_TO_APPS = ScBoolPref(
        "HAVEN_SWIPE_TO_APPS", true, R.string.haven_swipe_to_apps_title, R.string.haven_swipe_to_apps_summary,
        upstreamChoice = false, dependencies = SPACE_NAV.asDependencies() + SPACE_SWIPE.asDependencies(),
    )
    val PSEUDO_SPACE_ALL_ROOMS = ScBoolPref("PSEUDO_SPACE_ALL_CHATS", false, R.string.sc_space_all_rooms_title, R.string.sc_space_all_rooms_summary, dependencies = SPACE_NAV.asDependencies()) // Haven: default false (SC: true)
    val PSEUDO_SPACE_FAVORITES = ScBoolPref("PSEUDO_SPACE_FAVORITES", false, R.string.sc_pseudo_space_favorites, null, dependencies = SPACE_NAV.asDependencies())
    val PSEUDO_SPACE_DMS = ScBoolPref("PSEUDO_SPACE_DMS", true, R.string.sc_pseudo_space_dms, null, dependencies = SPACE_NAV.asDependencies()) // Haven: default true (SC: false)
    // Haven: the joined Social profiles and groups, like Haven Desktop's Social meta space; on by default, shown once the
    // user is in one
    val HAVEN_PSEUDO_SPACE_SOCIAL = ScBoolPref("HAVEN_PSEUDO_SPACE_SOCIAL", true, R.string.haven_pseudo_space_social, R.string.haven_pseudo_space_social_summary, dependencies = SPACE_NAV.asDependencies())
    val PSEUDO_SPACE_GROUPS = ScBoolPref("PSEUDO_SPACE_GROUPS", true, R.string.sc_pseudo_space_groups, null, dependencies = SPACE_NAV.asDependencies()) // Haven: default true (SC: false)
    val PSEUDO_SPACE_SPACELESS_GROUPS = ScBoolPref("PSEUDO_SPACE_SPACELESS_GROUPS", false, R.string.sc_pseudo_space_spaceless_groups, null, dependencies = SPACE_NAV.asDependencies())
    val PSEUDO_SPACE_SPACELESS = ScBoolPref("PSEUDO_SPACE_SPACELESS", false, R.string.sc_pseudo_space_spaceless, null, dependencies = SPACE_NAV.asDependencies())
    val PSEUDO_SPACE_NOTIFICATIONS = ScBoolPref("PSEUDO_SPACE_NOTIFICATIONS", false, R.string.sc_pseudo_space_notifications, null, dependencies = SPACE_NAV.asDependencies())
    val PSEUDO_SPACE_UNREAD = ScBoolPref("PSEUDO_SPACE_UNREAD", true, R.string.sc_pseudo_space_unread, null, dependencies = SPACE_NAV.asDependencies()) // Haven: default true (SC: false)
    val PSEUDO_SPACE_INVITES = ScBoolPref("PSEUDO_SPACE_INVITES", false, R.string.sc_pseudo_space_invites, null, dependencies = listOf(SPACE_NAV.toDependency(), HIDE_INVITES.toDependency().not()), authorsChoice = true)
    val PSEUDO_SPACE_HIDE_EMPTY_UNREAD = ScBoolPref("PSEUDO_SPACE_HIDE_EMPTY_UNREAD", true, R.string.sc_pseudo_space_hide_empty_unread, null, dependencies = listOf( // Haven: default true (SC: false)
        ScPrefFulfilledForAnyDependency(listOf(PSEUDO_SPACE_NOTIFICATIONS.toDependency(), PSEUDO_SPACE_UNREAD.toDependency(), PSEUDO_SPACE_INVITES.toDependency()))
    ), authorsChoice = true)
    val ELEMENT_ROOM_LIST_FILTERS = ScBoolPref("ELEMENT_ROOM_LIST_FILTERS", false, R.string.sc_upstream_feature_flag_room_list_filters, R.string.sc_upstream_feature_flag_room_list_filters_summary, authorsChoice = false, upstreamChoice = true)
    // Chat overview settings depending on spaces
    val SNC_FAB = ScBoolPref("SNC_FAB", false, R.string.sc_pref_snc_fab_title, R.string.sc_pref_snc_fab_summary, disabledValue = true, authorsChoice = false, upstreamChoice = true, dependencies = SPACE_NAV.asDependencies()) // Haven: default false (SC: true)

    // Timeline
    val PINNED_MESSAGE_OVERLAY = ScBoolPref("PINNED_MESSAGE_OVERLAY", false, R.string.sc_pref_pinned_message_overlay_title, R.string.sc_pref_pinned_message_overlay_summary, authorsChoice = false, upstreamChoice = true)
    val PINNED_MESSAGE_TOOLBAR_ACTION = ScBoolPref("PINNED_MESSAGE_TOOLBAR_ACTION", true, R.string.sc_pref_pinned_message_toolbar_title, R.string.sc_pref_pinned_message_toolbar_summary, authorsChoice = true, upstreamChoice = false, dependencies = PINNED_MESSAGE_OVERLAY.asDependencies(expect = false), disabledValue = false)
    val HIDE_CALL_TOOLBAR_ACTION = ScBoolPref("HIDE_CALL_TOOLBAR_ACTION", true, R.string.sc_pref_hide_call_toolbar_action_title, R.string.sc_pref_hide_call_toolbar_action_summary, authorsChoice = true, upstreamChoice = false) // Haven: default true (SC: false)
    val SC_TIMELINE_LAYOUT = ScBoolPref("SC_TIMELINE_LAYOUT", true, R.string.sc_pref_sc_timeline_layout_title, R.string.sc_pref_sc_layout_summary, upstreamChoice = false)
    val FLOATING_DATE = ScBoolPref("FLOATING_DATE", false, R.string.sc_pref_sc_floating_date_title, R.string.sc_pref_sc_floating_date_summary, upstreamChoice = false) // Haven: default false (SC: true)
    val PL_DISPLAY_NAME = ScBoolPref("PL_DISPLAY_NAME", false, R.string.sc_pref_pl_display_name_title, R.string.sc_pref_pl_display_name_summary_warning, authorsChoice = false, upstreamChoice = false)
    val SYNC_READ_RECEIPT_AND_MARKER = ScBoolPref("SYNC_READ_RECEIPT_AND_MARKER", false, R.string.sc_sync_read_receipt_and_marker_title, R.string.sc_sync_read_receipt_and_marker_summary, authorsChoice = true)
    val MARK_READ_REQUIRES_SEEN_UNREAD_LINE = ScBoolPref("MARK_READ_REQUIRES_SEEN_UNREAD_LINE", false, R.string.sc_pref_mark_read_requires_seen_unread_line_title, R.string.sc_pref_mark_read_requires_seen_unread_line_summary, authorsChoice = false, dependencies = SYNC_READ_RECEIPT_AND_MARKER.asDependencies())
    val PREFER_FREEFORM_REACTIONS = ScBoolPref("PREFER_FREEFORM_REACTIONS", false, R.string.sc_pref_prefer_freeform_reactions_title, R.string.sc_pref_prefer_freeform_reactions_summary, authorsChoice = false)
    val PREFER_FULLSCREEN_REACTION_SHEET = ScBoolPref("PREFER_FULLSCREEN_REACTION_SHEET", true, R.string.sc_pref_prefer_fullscreen_reaction_sheet_title, R.string.sc_pref_prefer_fullscreen_reaction_sheet_summary, authorsChoice = false, upstreamChoice = false) // Haven: default true (SC: false)
    val ALWAYS_SHOW_REACTION_SEARCH_BAR = ScBoolPref("ALWAYS_SHOW_REACTION_SEARCH_BAR", true, R.string.sc_pref_always_show_reaction_search_bar_title, R.string.sc_pref_always_show_reaction_search_bar_summary, authorsChoice = false, upstreamChoice = true) // Haven: default true (SC: false)
    val JUMP_TO_UNREAD = ScBoolPref("JUMP_TO_UNREAD", true, R.string.sc_pref_jump_to_unread_title, R.string.sc_pref_jump_to_unread_option_summary, authorsChoice = true, upstreamChoice = false) // Haven: default true (SC: false)
    //val RENDER_INLINE_IMAGES = ScBoolPref("RENDER_INLINE_IMAGES", true, R.string.sc_pref_render_inline_images_title, R.string.sc_pref_render_inline_images_summary, authorsChoice = true, upstreamChoice = false)
    val URL_PREVIEWS = ScBoolPref("URL_PREVIEWS", true, R.string.sc_url_previews_title, R.string.sc_url_previews_summary, authorsChoice = true, upstreamChoice = false) // Haven: default true (SC: false)
    val URL_PREVIEWS_IN_E2EE_ROOMS = ScBoolPref("URL_PREVIEWS_IN_E2EE_ROOMS", true, R.string.sc_url_previews_in_e2ee_rooms_title, R.string.sc_url_previews_in_e2ee_rooms_summary, authorsChoice = true, upstreamChoice = false, dependencies = URL_PREVIEWS.asDependencies(), disabledValue = false) // Haven: default true (SC: false)
    val URL_PREVIEWS_REQUIRE_EXPLICIT_LINKS = ScBoolPref("URL_PREVIEWS_REQUIRE_EXPLICIT_LINKS", true, R.string.sc_url_previews_require_explicit_links_title, R.string.sc_url_previews_require_explicit_links_summary, authorsChoice = true, dependencies = URL_PREVIEWS.asDependencies(), disabledValue = null)
    val REPLY_PREVIEW_LINE_COUNT = ScIntPref("REPLY_PREVIEW_LINE_COUNT", 2, R.string.sc_reply_preview_line_count_title, R.string.sc_reply_preview_line_count_summary, minValue = 1, authorsChoice = 4, upstreamChoice = 2) // Haven: default 2 (SC: 4)
    val FULLY_EXPAND_MESSAGE_MENU = ScBoolPref("FULLY_EXPAND_MESSAGE_MENU", true, R.string.sc_pref_fully_expand_message_menu_title, R.string.sc_pref_fully_expand_message_menu_summary, authorsChoice = true, upstreamChoice = false)
    val MESSAGE_CONTEXT_MENU_TEXT_SELECTABLE = ScBoolPref("MESSAGE_CONTEXT_MENU_TEXT_SELECTABLE", false, R.string.sc_pref_message_context_menu_text_selectable_title, R.string.sc_pref_message_context_menu_text_selectable_summary, authorsChoice = true, upstreamChoice = false) // Haven: default false (SC: true)
    val VIEW_HIDDEN_EVENTS = ScBoolPref("VIEW_HIDDEN_EVENTS", false, R.string.sc_pref_view_hidden_events_title, authorsChoice = false, upstreamChoice = false)
    val VIEW_REDACTIONS = ScBoolPref("VIEW_REDACTIONS", true, R.string.sc_pref_view_redactions_title, R.string.sc_pref_view_redactions_summary, dependencies = listOf(VIEW_HIDDEN_EVENTS.toDependency(expect = false)), disabledValue = true, upstreamChoice = true)
    val VIEW_MEMBERSHIP_EVENTS_IN_PUBLIC_ROOMS = ScBoolPref("VIEW_MEMBERSHIP_EVENTS_IN_PUBLIC_ROOMS", true, R.string.sc_pref_view_membership_events_in_public_rooms_title, R.string.sc_pref_view_membership_events_in_public_rooms_summary, dependencies = listOf(VIEW_HIDDEN_EVENTS.toDependency(expect = false)), disabledValue = true, upstreamChoice = false, authorsChoice = true) // Haven: default true (SC: false)
    // Haven: one setting for the three renderers, in Developer options (instead of SchildiChat's "Legacy message renderer"
    // and Element's "New timeline event renderer" flag); Element's Compose renderer by default
    val HAVEN_MESSAGE_RENDERER = ScStringListPref(
        "HAVEN_MESSAGE_RENDERER",
        MessageRenderer.ELEMENT,
        MessageRenderer.ALL,
        R.array.haven_message_renderer_names,
        null,
        R.string.haven_message_renderer_title,
    )
    val VERBOSE_CONVERSATION_ICONS = ScBoolPref("VERBOSE_CONVERSATION_ICONS", true, R.string.sc_pref_verbose_room_title_icons_title, R.string.sc_pref_verbose_room_title_icons_summary, authorsChoice = false, upstreamChoice = true) // Haven: default true (SC: false)

    // Advanced theming options - Light theme
    val BUBBLE_BG_LIGHT_OUTGOING = ScColorPref("BUBBLE_BG_LIGHT_OUTGOING", R.string.sc_pref_bubble_color_outgoing_title, defaultValue = 0xFFD9F2E4.toInt(), upstreamChoice = ScColorPref.FOLLOW_THEME_VALUE) // Haven: pale brand green (SC: follow theme)
    val BUBBLE_BG_LIGHT_INCOMING = ScColorPref("BUBBLE_BG_LIGHT_INCOMING", R.string.sc_pref_bubble_color_incoming_title)
    // Advanced theming options - Dark theme
    val BUBBLE_BG_DARK_OUTGOING = ScColorPref("BUBBLE_BG_DARK_OUTGOING", R.string.sc_pref_bubble_color_outgoing_title, defaultValue = 0xFF105C64.toInt(), upstreamChoice = ScColorPref.FOLLOW_THEME_VALUE) // Haven: brand teal (SC: follow theme)
    val BUBBLE_BG_DARK_INCOMING = ScColorPref("BUBBLE_BG_DARK_INCOMING", R.string.sc_pref_bubble_color_incoming_title)

    // Tests to be removed before release
    /*
    val SC_TEST = ScStringListPref("TEST", "b", arrayOf("a", "b", "c"), arrayOf("A", "B", "C"), null, R.string.test)
     */

    // Separate collection so we can restore defaults for these only
    val scTweaksAdvancedTheming = ScPrefCollection(
        R.string.sc_pref_screen_advanced_theming_summary,
        listOf(
            ScPrefCategory(R.string.sc_theme_category_light, null, listOf(
                BUBBLE_BG_LIGHT_INCOMING,
                BUBBLE_BG_LIGHT_OUTGOING,
            )),
            ScPrefCategory(R.string.sc_theme_category_dark, null, listOf(
                BUBBLE_BG_DARK_INCOMING,
                BUBBLE_BG_DARK_OUTGOING,
            )),
        )
    )

    val scTweaks = ScPrefScreen(R.string.sc_pref_tweaks_title, null, listOf<AbstractScPref>(
        ScPrefScreen(R.string.sc_pref_category_general, R.string.sc_pref_category_general_summary, listOf(
            ScPrefCategory(R.string.sc_pref_category_general_appearance, null, listOf(
                BLACK_THEME,
                EL_TYPOGRAPHY,
                TWO_INITIALS_AVATAR_FALLBACK,
                ScPrefScreen(R.string.sc_pref_screen_advanced_theming_title, R.string.sc_pref_screen_advanced_theming_summary, listOf(
                    SC_RESTORE_ADVANCED_THEME_DEFAULTS,
                    scTweaksAdvancedTheming,
                ))
            )),
            ScPrefCategory(R.string.sc_pref_category_general_behaviour, null, listOf(
                FAST_TRANSITIONS,
            )),
        )),
        ScPrefScreen(R.string.sc_pref_category_chat_overview, null, listOf(
            SC_OVERVIEW_LAYOUT,
            ELEMENT_ROOM_LIST_FILTERS,
            SNC_FAB,
            HIDE_INVITES,
            INBOX_BRIDGE_AVATARS,
            ScPrefCategory(R.string.sc_pref_category_chat_sorting, null, listOf(
                SORT_BY_UNREAD,
                SORT_WITH_SILENT_UNREAD,
                PIN_FAVORITES,
                BURY_LOW_PRIORITY,
            )),
            ScPrefCategory(R.string.sc_pref_category_unread_counts, null, listOf(
                RENDER_SILENT_UNREAD,
                DUAL_MENTION_UNREAD_COUNTS,
            )),
        )),
        ScPrefScreen(R.string.sc_pref_category_spaces, null, listOf(
            SPACE_NAV,
            SPACE_UNREAD_COUNTS,
            SPACE_SWIPE,
            HAVEN_SWIPE_TO_APPS,
            COMPACT_ROOT_SPACES,
            HAVEN_APPS_BUTTON_RIGHT,
            HAVEN_PINNED_APPS_RIGHT,
            ScPrefScreen(R.string.sc_pseudo_spaces_title, R.string.sc_pseudo_spaces_summary_experimental, listOf(
                ScPrefCategory(R.string.sc_pseudo_spaces_title, null, listOf(
                    PSEUDO_SPACE_ALL_ROOMS,
                    PSEUDO_SPACE_FAVORITES,
                    PSEUDO_SPACE_DMS,
                    PSEUDO_SPACE_GROUPS,
                    HAVEN_PSEUDO_SPACE_SOCIAL,
                    PSEUDO_SPACE_SPACELESS_GROUPS,
                    PSEUDO_SPACE_SPACELESS,
                    PSEUDO_SPACE_NOTIFICATIONS,
                    PSEUDO_SPACE_UNREAD,
                    PSEUDO_SPACE_INVITES,
                )),
                ScPrefCategory(R.string.sc_pref_category_general_behaviour, null, listOf(
                    PSEUDO_SPACE_HIDE_EMPTY_UNREAD,
                )),
            ), dependencies = SPACE_NAV.asDependencies())
        )),
        ScPrefScreen(R.string.sc_pref_category_timeline, null, listOf(
            SC_TIMELINE_LAYOUT,
            //RENDER_INLINE_IMAGES,
            FLOATING_DATE,
            HIDE_CALL_TOOLBAR_ACTION,
            HAVEN_VOICE_MESSAGE_IN_ATTACHMENTS,
            HAVEN_VIDEO_AUTO_PIP,
            HAVEN_AUTOPLAY_USER_AVATARS,
            HAVEN_AUTOPLAY_ROOM_AVATARS,
            VERBOSE_CONVERSATION_ICONS,
            REPLY_PREVIEW_LINE_COUNT,
            HAVEN_SWIPE_RIGHT_ACTION,
            HAVEN_SWIPE_LEFT_ACTION,
            ScPrefCategory(R.string.sc_pref_category_timeline_event_visibility, null, listOf(
                VIEW_REDACTIONS,
                VIEW_MEMBERSHIP_EVENTS_IN_PUBLIC_ROOMS,
            )),
            ScPrefCategory(R.string.sc_url_previews_title, null, listOf(
                URL_PREVIEWS,
                URL_PREVIEWS_IN_E2EE_ROOMS,
                URL_PREVIEWS_REQUIRE_EXPLICIT_LINKS,
            )),
            ScPrefCategory(R.string.sc_pref_category_pinned_messages, null, listOf(
                PINNED_MESSAGE_OVERLAY,
                PINNED_MESSAGE_TOOLBAR_ACTION,
            )),
            ScPrefCategory(R.string.sc_pref_category_message_context_menu, null, listOf(
                MESSAGE_CONTEXT_MENU_TEXT_SELECTABLE,
                FULLY_EXPAND_MESSAGE_MENU,
            )),
            ScPrefCategory(R.string.sc_pref_category_reactions, null, listOf(
                PREFER_FREEFORM_REACTIONS,
                PREFER_FULLSCREEN_REACTION_SHEET,
                ALWAYS_SHOW_REACTION_SEARCH_BAR,
            )),
        )),
        HAVEN_EMOJI_STICKERS_SCREEN,
        // Haven: like Haven Desktop's Apps tab
        HAVEN_APPS_SCREEN,
        ScPrefScreen(R.string.sc_pref_category_notifications, null, listOf(
            NOTIFICATION_ONLY_ALERT_ONCE,
        )),
        // Haven: "Labs", with Element's lab features too (instead of a separate Labs entry)
        ScPrefScreen(R.string.haven_pref_labs_title, R.string.sc_pref_screen_experimental_summary, listOf(
            HAVEN_ELEMENT_LABS,
            ScPrefCategory(R.string.haven_pref_category_profiles, null, listOf(
                HAVEN_FORMATTED_DISPLAY_NAMES,
                HAVEN_MSC4503_EXTERNAL_HANDLES,
            )),
            ScPrefCategory(R.string.sc_pref_category_unread_counts, null, listOf(
                INDICATE_UNREAD_COUNT_UNDERESTIMATES,
            )),
            ScPrefCategory(R.string.sc_pref_category_timeline, null, listOf(
                PL_DISPLAY_NAME,
                JUMP_TO_UNREAD,
            )),
            ScPrefCategory(R.string.sc_pref_category_general_behaviour, null, listOf(
                //SHOW_SYNCING_INDICATOR,
                DEBOUNCE_OFFLINE_STATE,
                SYNC_READ_RECEIPT_AND_MARKER,
                MARK_READ_REQUIRES_SEEN_UNREAD_LINE,
            )),
        )),
        ScPrefCategory(R.string.sc_pref_category_debug_infos, null, listOf(
            SC_USER_CHANGED_SETTINGS,
            SC_PUSH_INFO,
        )),
        ScPrefCategoryCollapsed(SC_DEVELOPER_OPTIONS_CATEGORY_KEY, CommonStrings.common_developer_options, prefs = listOf(
            SC_DEV_QUICK_OPTIONS,
            VIEW_HIDDEN_EVENTS,
            READ_MARKER_DEBUG,
            SC_DANGER_ZONE,
            ScPrefScreen(R.string.sc_pref_chamber_of_secrets_title, null, listOf(
                ScDisclaimerPref("SC_CHAMBER_OF_SECRETS_DISCLAIMER", R.string.sc_pref_chamber_of_secrets_summary),
                EL_THEME,
                CLIENT_GENERATED_UNREAD_COUNTS,
            ), dependencies = SC_DANGER_ZONE.asDependencies()),
            SC_RESTORE_DEFAULTS,
            SC_RESTORE_UPSTREAM,
            SC_RESTORE_AUTHORS_CHOICE,
        ), authorsChoice = true),
    ))

    // Haven: show the Turtle tweaks sub-screens directly in the main settings list,
    // and group the remaining entries (debug infos, developer options) under "Advanced".
    val havenSettingsScreens: List<ScPrefScreen> = scTweaks.prefs.filterIsInstance<ScPrefScreen>()
    val havenAdvancedScreen = ScPrefScreen(R.string.haven_pref_advanced_title, null, scTweaks.prefs.filterNot { it is ScPrefScreen })

    val prefsToExcludeFromBatchSet = listOf(
        SC_DEVELOPER_OPTIONS_CATEGORY_KEY,
    )

    val devQuickTweaksOverview = listOf(
        ELEMENT_ROOM_LIST_FILTERS, // Used to be: ScUpstreamFeatureFlagAliasPref(FeatureFlags.RoomListFilters, R.string.sc_upstream_feature_flag_room_list_filters),
        SNC_FAB.copy(titleRes = R.string.sc_pref_snc_fab_title_short),
        RENDER_SILENT_UNREAD,
        INDICATE_UNREAD_COUNT_UNDERESTIMATES.copy(titleRes = R.string.sc_pref_indicate_unread_count_underestimates_title_short),
        INBOX_BRIDGE_AVATARS,
        // Timeline settings that don't reload live while the room is open
        ScPrefCategory(R.string.sc_pref_category_timeline_short, null, listOf(
            VIEW_REDACTIONS,
            VIEW_MEMBERSHIP_EVENTS_IN_PUBLIC_ROOMS.copy(titleRes = R.string.sc_pref_view_membership_events_in_public_rooms_title_short),
            VIEW_HIDDEN_EVENTS,
            SYNC_READ_RECEIPT_AND_MARKER.copy(titleRes = R.string.sc_sync_read_receipt_and_marker_title_short),
            MARK_READ_REQUIRES_SEEN_UNREAD_LINE.copy(titleRes = R.string.sc_pref_mark_read_requires_seen_unread_line_title_short),
        )),
        ScPrefCategory(R.string.sc_pref_category_chat_sorting, null, listOf(
            SORT_BY_UNREAD,
            SORT_WITH_SILENT_UNREAD,
            PIN_FAVORITES,
            BURY_LOW_PRIORITY,
        )),
        ScPrefCategory(R.string.sc_pref_category_general_appearance, null, listOf(
            SC_OVERVIEW_LAYOUT.copy(titleRes = R.string.sc_pref_sc_layout_title),
            BLACK_THEME,
            EL_THEME,
            EL_TYPOGRAPHY,
            TWO_INITIALS_AVATAR_FALLBACK,
        )),
        ScPrefCategory(R.string.sc_pref_category_spaces, null, listOf(
            SPACE_NAV,
            COMPACT_ROOT_SPACES,
            ScPrefCategory(R.string.sc_pseudo_spaces_title, null, listOf(
                PSEUDO_SPACE_ALL_ROOMS,
                PSEUDO_SPACE_FAVORITES,
                PSEUDO_SPACE_DMS,
                PSEUDO_SPACE_GROUPS,
                HAVEN_PSEUDO_SPACE_SOCIAL,
                PSEUDO_SPACE_SPACELESS_GROUPS.copy(titleRes = R.string.sc_pseudo_space_spaceless_groups_short),
                PSEUDO_SPACE_SPACELESS.copy(titleRes = R.string.sc_pseudo_space_spaceless_short),
                PSEUDO_SPACE_NOTIFICATIONS.copy(titleRes = R.string.sc_pseudo_space_notifications_short),
                PSEUDO_SPACE_UNREAD,
                PSEUDO_SPACE_INVITES,
                PSEUDO_SPACE_HIDE_EMPTY_UNREAD,
            ), dependencies = SPACE_NAV.asDependencies()),
        )),
        ScPrefCategory(R.string.sc_pref_category_misc, null, listOf(
            HIDE_INVITES,
            DUAL_MENTION_UNREAD_COUNTS.copy(titleRes = R.string.sc_pref_dual_mention_unread_counts_title_short),
            CLIENT_GENERATED_UNREAD_COUNTS,
        )),
    )

    val devQuickTweaksTimeline = listOf(
        BLACK_THEME,
        EL_THEME,
        EL_TYPOGRAPHY,
        SC_TIMELINE_LAYOUT.copy(titleRes = R.string.sc_pref_sc_layout_title),
        HIDE_CALL_TOOLBAR_ACTION,
        VERBOSE_CONVERSATION_ICONS,
        PINNED_MESSAGE_OVERLAY.copy(titleRes = R.string.sc_pref_pinned_message_overlay_title_short),
        PINNED_MESSAGE_TOOLBAR_ACTION.copy(titleRes = R.string.sc_pref_pinned_message_toolbar_title_short),
        //RENDER_INLINE_IMAGES,
        MESSAGE_CONTEXT_MENU_TEXT_SELECTABLE.copy(titleRes = R.string.sc_pref_message_context_menu_text_selectable_title_short),
        ScPrefCategory(R.string.sc_pref_category_reactions, null, listOf(
            PREFER_FREEFORM_REACTIONS,
            PREFER_FULLSCREEN_REACTION_SHEET,
            ALWAYS_SHOW_REACTION_SEARCH_BAR,
        )),
        ScPrefCategory(R.string.sc_pref_screen_experimental_title, null, listOf(
            URL_PREVIEWS,
            URL_PREVIEWS_IN_E2EE_ROOMS.copy(titleRes = R.string.sc_url_previews_in_e2ee_rooms_title_short),
            URL_PREVIEWS_REQUIRE_EXPLICIT_LINKS.copy(titleRes = R.string.sc_url_previews_require_explicit_links_title_short),
            PL_DISPLAY_NAME,
            READ_MARKER_DEBUG,
        )),
    )
}
