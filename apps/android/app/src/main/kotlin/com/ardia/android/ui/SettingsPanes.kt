package com.ardia.android.ui

import com.ardia.android.orloList
import com.ardia.android.orloText
import android.app.role.RoleManager
import android.content.Context
import android.content.Intent
import android.os.Build
import android.text.format.DateUtils
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import com.ardia.android.BuildConfig
import com.ardia.android.R
import com.ardia.android.browse.AddressBarPosition
import com.ardia.android.browse.Browser
import com.ardia.android.filtering.AndroidBlocking
import com.ardia.android.filtering.BlockingOverview
import com.ardia.blocking.BlockingCategory
import com.ardia.android.reading.ModelReadiness
import com.ardia.android.reading.SummaryWriterChoice
import com.ardia.android.theme.SeededSchemes
import com.ardia.android.theme.ThemeChoice
import com.ardia.android.theme.usesWallpaper
import com.ardia.android.telemetry.NativeTelemetry
import com.ardia.android.telemetry.UsageSharingRows
import com.ardia.browser.PageMediaSettings
import com.ardia.browser.PageMediaSettingsStore
import com.ardia.design.ArdiaSymbols
import com.ardia.mobile.SettingKey
import com.ardia.mobile.SettingValue
import com.ardia.mobile.TabOrigin
import kotlinx.coroutines.launch
import java.text.NumberFormat
import java.util.Calendar

private val archiveChoices get() = listOf(
    "oneHour" to orloText(R.string.orlo_after_1_hour_57cc7b),
    "fourHours" to orloText(R.string.orlo_after_4_hours_114660),
    "twelveHours" to orloText(R.string.orlo_after_12_hours_73e92f),
    "day" to orloText(R.string.orlo_after_1_day_1029ab),
    "threeDays" to orloText(R.string.orlo_after_3_days_21b626),
    "week" to orloText(R.string.orlo_after_7_days_a16601),
    "never" to orloText(R.string.orlo_never_6300ef),
)

private val swipeChoices get() = listOf(
    "screenEdges" to orloText(R.string.orlo_edges_658b15),
    "anywhere" to orloText(R.string.orlo_anywhere_911b14),
    "disabled" to orloText(R.string.orlo_off_ca7981),
)

private val skipChoices get() = listOf(10, 15, 30).map { it to orloText(R.string.orlo_seconds_f444fd, it) }

private val colorNames = listOf("plum", "blue", "purple", "pink", "red", "orange", "yellow", "green", "neutral")

private val schemeChoices get() = listOf("system" to orloText(R.string.orlo_system_6725e7), "light" to orloText(R.string.orlo_light_dbcd5e), "dark" to orloText(R.string.orlo_dark_60acc5))

private object PictureInPictureWords {
    val keepsPlaying get() = orloText(R.string.orlo_keep_playing_in_the_background_81b007)
    val keepsPlayingFooter get() = orloText(R.string.orlo_videos_and_music_keep_playing_when_you_switch_tabs_o_354684)
    val skipLength get() = orloText(R.string.orlo_skip_length_fe5f5c)
    val skipLengthFooter get() = orloText(R.string.orlo_how_far_the_skip_buttons_move_8b98f8)
}

private object PinchWords {
    val title get() = orloText(R.string.orlo_pinch_to_summarize_011f30)
    val subtitle get() = orloText(R.string.orlo_pinch_in_on_a_page_or_choose_summarize_page_in_the_p_ad87a4)
    val onDevice get() = orloText(R.string.orlo_on_this_phone_13f0c3)
    val onDeviceDetail get() = orloText(R.string.orlo_gemini_nano_on_phones_that_have_it_0a80af)
    const val chatGPT = "ChatGPT"
    val chatGPTDetail get() = orloText(R.string.orlo_your_chatgpt_plus_or_pro_plan_4cf19b)
    val onDeviceFooter get() = orloText(R.string.orlo_by_default_the_page_s_text_stays_on_this_phone_f23752)
    val chatGPTFooter get() = orloText(R.string.orlo_choosing_chatgpt_sends_the_text_orlo_extracts_from_e_318037)
    val offFooter get() = orloText(R.string.orlo_off_until_you_turn_it_on_orlo_reads_a_page_only_when_068f39)
}

@Composable
private fun settingText(browser: Browser, key: SettingKey, fallback: String): String {
    val values by browser.store.settingValues.collectAsState()
    return (values[key] as? SettingValue.Text)?.v1 ?: fallback
}

@Composable
private fun settingFlag(browser: Browser, key: SettingKey, fallback: Boolean): Boolean {
    val values by browser.store.settingValues.collectAsState()
    return (values[key] as? SettingValue.Bool)?.v1 ?: fallback
}

private fun browserRoles(context: Context): RoleManager? = context.getSystemService(RoleManager::class.java)?.takeIf { it.isRoleAvailable(RoleManager.ROLE_BROWSER) }

@Composable
internal fun GeneralPane(browser: Browser, open: (SettingsPane) -> Unit) {
    val context = LocalContext.current
    val roles = remember { browserRoles(context) }
    var isDefault by remember { mutableStateOf(roles?.isRoleHeld(RoleManager.ROLE_BROWSER) == true) }
    val askDefault = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) {
        isDefault = roles?.isRoleHeld(RoleManager.ROLE_BROWSER) == true
    }
    val clearsOnExit = settingFlag(browser, SettingKey.CLEAR_DATA_ON_EXIT, false)
    if (roles != null && !isDefault) {
        SettingsGroup(header = orloText(R.string.orlo_default_browser_2b61c9)) {
            SettingsNavRow(orloText(R.string.orlo_default_browser_2b61c9), detail = orloText(R.string.orlo_make_orlo_your_default_browser_76d39a)) {
                askDefault.launch(roles.createRequestRoleIntent(RoleManager.ROLE_BROWSER))
            }
        }
    }
    SettingsGroup(header = orloText(R.string.orlo_privacy_54a57c)) {
        SettingsNavRow(orloText(R.string.orlo_clear_browsing_data_935b6a), detail = orloText(R.string.orlo_history_cookies_and_cached_files_5dc23a), divider = true) { open(SettingsPane.ClearData) }
        SettingsToggleRow(
            orloText(R.string.orlo_clear_data_on_exit_051a58),
            clearsOnExit,
            detail = orloText(R.string.orlo_closes_all_tabs_and_clears_history_archived_tabs_coo_86471c),
            divider = true,
        ) { browser.store.setFlag(SettingKey.CLEAR_DATA_ON_EXIT, it) }
        if (NativeTelemetry.isAvailable) {
            UsageSharingRows(browser) { open(SettingsPane.WhatsSent) }
        }
    }
    SettingsGroup(header = orloText(R.string.orlo_about_4efca0)) {
        SettingsNavRow(orloText(R.string.orlo_set_up_orlo_again_89dde8), detail = orloText(R.string.orlo_shows_the_welcome_screens_again_e59d8c), chevron = false, divider = true) {
            browser.store.set(SettingKey.ONBOARDING_STEP, SettingValue.Unset)
            browser.store.setFlag(SettingKey.FINISHED_ONBOARDING, false)
            browser.closeSettings()
        }
        SettingsNavRow(orloText(R.string.orlo_about_orlo_c83b6e)) { open(SettingsPane.About) }
    }
}

@Composable
internal fun TabsPane(browser: Browser) {
    val context = LocalContext.current
    val interval = settingText(browser, SettingKey.AUTO_ARCHIVE_INTERVAL, "day")
    SettingsGroup(header = orloText(R.string.orlo_clean_up_f938c3), footer = orloText(R.string.orlo_moves_tabs_you_haven_t_used_in_this_long_to_the_arch_62e221)) {
        SettingsPickerRow(orloText(R.string.orlo_archive_inactive_tabs_37e909), archiveChoices, interval) {
            browser.store.setText(SettingKey.AUTO_ARCHIVE_INTERVAL, it)
            browser.runAutoArchive()
        }
    }
    SettingsGroup(header = orloText(R.string.orlo_export_366489)) {
        SettingsNavRow(orloText(R.string.orlo_export_open_tabs_a35876), detail = orloText(R.string.orlo_share_a_list_of_every_open_tab_7b75f4), chevron = false) { exportOpenTabs(context, browser) }
    }
}

private fun exportOpenTabs(context: Context, browser: Browser) {
    val urls = browser.visibleTabs(privately = false).map { it.url }.filter { it.startsWith("https://") || it.startsWith("http://") }
    if (urls.isEmpty()) {
        browser.notice(orloText(R.string.orlo_no_open_tabs_1759fb))
        return
    }
    val send = Intent(Intent.ACTION_SEND)
        .setType("text/plain")
        .putExtra(Intent.EXTRA_SUBJECT, orloText(R.string.orlo_open_tabs_from_orlo_43cd4d))
        .putExtra(Intent.EXTRA_TEXT, urls.joinToString("\n"))
    runCatching { context.startActivity(Intent.createChooser(send, orloText(R.string.orlo_open_tabs_from_orlo_43cd4d))) }
}

@Composable
internal fun PictureInPicturePane(browser: Browser) {
    val context = LocalContext.current
    var media by remember { mutableStateOf(PageMediaSettingsStore(context.applicationContext).current) }
    val apply: (PageMediaSettings) -> Unit = { next ->
        browser.engine.setMediaSettings(next)
        media = next
    }
    SettingsGroup(footer = PictureInPictureWords.keepsPlayingFooter) {
        SettingsToggleRow(PictureInPictureWords.keepsPlaying, media.keepsPlaying) { apply(media.copy(keepsPlaying = it)) }
    }
    SettingsGroup(footer = PictureInPictureWords.skipLengthFooter) {
        SettingsPickerRow(PictureInPictureWords.skipLength, skipChoices, media.skipSeconds) { apply(media.copy(skipSeconds = it)) }
    }
}

@Composable
internal fun SearchPane(browser: Browser, open: (SettingsPane) -> Unit) {
    val engineId = settingText(browser, SettingKey.SEARCH_ENGINE, "google")
    val suggestions = settingFlag(browser, SettingKey.SEARCH_SUGGESTIONS, true)
    val engineName = remember(engineId) { browser.store.omnibox.currentEngine().name }
    SettingsGroup(header = orloText(R.string.orlo_search_engine_39c05e)) {
        SettingsNavRow(orloText(R.string.orlo_search_engine_39c05e), value = engineName, divider = true) { open(SettingsPane.SearchEngine) }
        SettingsToggleRow(orloText(R.string.orlo_search_suggestions_a39a69), suggestions, detail = orloText(R.string.orlo_suggestions_from_your_search_engine_as_you_type_ea6ba0)) {
            browser.store.setFlag(SettingKey.SEARCH_SUGGESTIONS, it)
        }
    }
}

@Composable
internal fun SearchEnginePane(browser: Browser) {
    val current = settingText(browser, SettingKey.SEARCH_ENGINE, "google")
    val engines = remember { browser.store.omnibox.engines().filter { !it.custom } }
    SettingsGroup {
        engines.forEachIndexed { index, engine ->
            SettingsCheckRow(engine.name, engine.id == current, divider = index < engines.lastIndex) {
                browser.store.setText(SettingKey.SEARCH_ENGINE, engine.id)
                browser.store.configureSearch()
            }
        }
    }
}

private object BlockingWords {
    val header get() = orloText(R.string.orlo_content_blocking_32c7f8)
    val ads get() = orloText(R.string.orlo_block_ads_c4bd17)
    val trackers get() = orloText(R.string.orlo_block_trackers_7bb507)
    val cookieBanners get() = orloText(R.string.orlo_block_cookie_banners_6ce9e2)
    val turnOn get() = orloText(R.string.orlo_turn_on_content_blocking_b807ea)
    val offFooter get() = orloText(R.string.orlo_content_blocking_is_off_so_ads_trackers_and_cookie_b_236040)
    val update get() = orloText(R.string.orlo_update_filter_lists_6471eb)
    val trustedHeader get() = orloText(R.string.orlo_trusted_sites_ce8970)
    val trustedFooter get() = orloText(R.string.orlo_ads_trackers_and_cookie_banners_load_on_these_sites_8fd73d)
    val unblock get() = orloText(R.string.orlo_block_again_a448e8)
    val offline get() = orloText(R.string.orlo_you_re_offline_filter_lists_update_when_you_re_back_d8d36b)
}

private fun listsFooter(overview: BlockingOverview, now: Long): String {
    val numbers = NumberFormat.getIntegerInstance()
    val lists = if (overview.listCount == 1) orloText(R.string.orlo_1_filter_list_959077) else orloText(R.string.orlo_filter_lists_619b4d, numbers.format(overview.listCount))
    val rules = if (overview.ruleCount == 1) orloText(R.string.orlo_1_rule_343bb3) else orloText(R.string.orlo_rules_a0c236, numbers.format(overview.ruleCount))
    val updated = when {
        overview.isUpdating -> orloText(R.string.orlo_updating_dfe40e)
        overview.lastUpdated != null -> orloText(R.string.orlo_updated_c41acf, DateUtils.getRelativeTimeSpanString(overview.lastUpdated, now, DateUtils.MINUTE_IN_MILLIS))
        else -> null
    }
    val trouble = overview.problem ?: if (overview.isOffline) BlockingWords.offline else null
    return listOfNotNull("$lists, $rules.", updated, trouble).joinToString(" ")
}

@Composable
private fun ContentBlockingGroups(blocking: AndroidBlocking) {
    val overview by blocking.overview.collectAsState()
    val scope = rememberCoroutineScope()
    val now = remember(overview.lastUpdated, overview.isUpdating) { System.currentTimeMillis() }
    SettingsGroup(header = BlockingWords.header, footer = if (overview.isEnabled) listsFooter(overview, now) else BlockingWords.offFooter) {
        if (!overview.isEnabled) {
            SettingsButtonRow(BlockingWords.turnOn) { blocking.turnOn() }
        } else {
            SettingsToggleRow(BlockingWords.ads, overview.blocksAds, divider = true) { blocking.setCategory(BlockingCategory.ADS, it) }
            SettingsToggleRow(BlockingWords.trackers, overview.blocksTrackers, divider = true) { blocking.setCategory(BlockingCategory.TRACKERS, it) }
            SettingsToggleRow(BlockingWords.cookieBanners, overview.hidesCookieBanners, divider = true) { blocking.setCategory(BlockingCategory.COOKIE_BANNERS, it) }
            SettingsButtonRow(BlockingWords.update, busy = overview.isUpdating) { scope.launch { blocking.updateNow() } }
        }
    }
    if (overview.isEnabled && overview.trustedSites.isNotEmpty()) {
        SettingsGroup(header = BlockingWords.trustedHeader, footer = BlockingWords.trustedFooter) {
            overview.trustedSites.forEachIndexed { index, host ->
                SettingsNavRow(host, value = BlockingWords.unblock, chevron = false, divider = index < overview.trustedSites.lastIndex) {
                    blocking.blockOnSiteAgain(host)
                }
            }
        }
    }
}

@Composable
internal fun SiteSettingsPane(browser: Browser) {
    val swipe = settingText(browser, SettingKey.SWIPE_NAVIGATION, "screenEdges")
    val collapses = settingFlag(browser, SettingKey.COLLAPSE_BOTTOM_BAR, true)
    ContentBlockingGroups(browser.blocking)
    SettingsGroup(header = orloText(R.string.orlo_browsing_bd6eb3)) {
        SettingsPickerRow(
            orloText(R.string.orlo_swipe_to_navigate_2082ab),
            swipeChoices,
            swipe,
            leading = { SymbolTile(ArdiaSymbols.handDrawFill, SettingsTint.swipe) },
            divider = true,
        ) { browser.store.setText(SettingKey.SWIPE_NAVIGATION, it) }
        SettingsToggleRow(
            orloText(R.string.orlo_collapse_address_bar_3eea33),
            collapses,
            detail = orloText(R.string.orlo_show_a_compact_bar_while_scrolling_down_at_the_top_o_3f6304),
            leading = { SymbolTile(ArdiaSymbols.platterFilledBottomAndArrowDownIphone, SettingsTint.bottomBar) },
        ) { browser.store.setFlag(SettingKey.COLLAPSE_BOTTOM_BAR, it) }
    }
}

@Composable
internal fun ExperimentalPane(browser: Browser, open: (SettingsPane) -> Unit) {
    SettingsGroup {
        SettingsNavRow(orloText(R.string.orlo_browse_for_me_4e7957), value = com.ardia.android.reading.browseForMeRowValue(browser.reading), divider = true) { open(SettingsPane.BrowseForMe) }
        SettingsNavRow(PinchWords.title, value = pinchRowValue(browser)) { open(SettingsPane.PinchToSummarize) }
    }
}

@Composable
private fun pinchRowValue(browser: Browser): String {
    val reading = browser.reading
    val on by reading.choices.summariesOn.collectAsState()
    val writer by reading.choices.writer.collectAsState()
    val cloud by reading.cloud.collectAsState()
    val connected = cloud?.isConnected?.collectAsState()?.value == true
    return when {
        !on -> orloText(R.string.orlo_off_ca7981)
        writer == SummaryWriterChoice.ChatGPT && cloud != null -> if (connected) PinchWords.chatGPT else orloText(R.string.orlo_chatgpt_not_connected_49801c)
        else -> PinchWords.onDevice
    }
}

@Composable
internal fun PinchToSummarizePane(browser: Browser) {
    val reading = browser.reading
    val on by reading.choices.summariesOn.collectAsState()
    val writer by reading.choices.writer.collectAsState()
    val cloud by reading.cloud.collectAsState()
    val connected = cloud?.isConnected?.collectAsState()?.value == true
    var readiness by remember { mutableStateOf<ModelReadiness?>(null) }
    LaunchedEffect(reading) { readiness = reading.modelReadiness() }
    val choosesChatGPT = cloud != null && writer == SummaryWriterChoice.ChatGPT
    SettingsHero(PinchWords.title, PinchWords.subtitle) { SymbolTile(ArdiaSymbols.sparkles, SettingsTint.nightShade, SettingsLayout.heroTile) }
    SettingsGroup(footer = if (on) null else PinchWords.offFooter) {
        SettingsToggleRow(PinchWords.title, on) { reading.turnSummaries(it) }
    }
    if (on) {
        val footer = when {
            cloud == null -> listOfNotNull(PinchWords.onDeviceFooter, readinessNote(reading.model.name, readiness)).joinToString(" ")
            choosesChatGPT -> PinchWords.chatGPTFooter
            else -> "${PinchWords.onDeviceFooter} ${PinchWords.chatGPTFooter}"
        }
        SettingsGroup(footer = footer) {
            SettingsCheckRow(PinchWords.onDevice, !choosesChatGPT, detail = PinchWords.onDeviceDetail, divider = cloud != null) {
                reading.chooseWriter(SummaryWriterChoice.OnDevice)
            }
            if (cloud != null) {
                SettingsCheckRow(PinchWords.chatGPT, choosesChatGPT, detail = PinchWords.chatGPTDetail, enabled = connected) {
                    reading.chooseWriter(SummaryWriterChoice.ChatGPT)
                }
            }
        }
    }
}

private fun readinessNote(name: String, readiness: ModelReadiness?): String? = when (readiness) {
    is ModelReadiness.Missing -> if (readiness.isDownloading) orloText(R.string.orlo_is_downloading_until_then_you_ll_see_the_page_s_key_9f12ba, name) else orloText(R.string.orlo_you_ll_see_the_page_s_key_lines_instead_218a67, readiness.reason)
    else -> null
}

@Composable
internal fun AppearancePane(browser: Browser) {
    val addressBar by browser.addressBar.position.collectAsState()
    SettingsGroup(header = orloText(R.string.orlo_toolbar_451aa5)) {
        SettingsPickerRow(
            orloText(R.string.orlo_address_bar_position_3d783b),
            listOf(AddressBarPosition.Top to orloText(R.string.orlo_top_d5cdfc), AddressBarPosition.Bottom to orloText(R.string.orlo_bottom_479ad2)),
            addressBar,
        ) { browser.addressBar.set(it) }
    }

    val values by browser.store.settingValues.collectAsState()
    val choice = ThemeChoice(
        color = (values[SettingKey.COLOR] as? SettingValue.Text)?.v1,
        wallpaperColors = (values[SettingKey.DYNAMIC_COLORS] as? SettingValue.Bool)?.v1,
        scheme = (values[SettingKey.SCHEME_CHOICE] as? SettingValue.Text)?.v1 ?: "matchMac",
    )
    val wallpaper = choice.usesWallpaper()
    val offersWallpaper = Build.VERSION.SDK_INT >= Build.VERSION_CODES.S
    SettingsGroup(header = orloText(R.string.orlo_color_6b7319), footer = if (wallpaper) orloText(R.string.orlo_uses_your_device_wallpaper_colors_f63717) else null) {
        if (offersWallpaper) {
            SettingsToggleRow(orloText(R.string.orlo_dynamic_colors_b1d0a5), wallpaper, divider = !wallpaper) { on ->
                browser.store.setFlag(SettingKey.DYNAMIC_COLORS, on)
                if (!on && choice.color !in colorNames) browser.store.setText(SettingKey.COLOR, "plum")
            }
        }
        if (!wallpaper) {
            Row(Modifier.fillMaxWidth().padding(horizontal = 11.dp, vertical = 10.dp), verticalAlignment = Alignment.CenterVertically) {
                colorNames.forEach { name ->
                    Box(Modifier.weight(1f), contentAlignment = Alignment.Center) {
                        ColorSwatch(Color(SeededSchemes.all[name]?.seed ?: 0xFF888888), name.replaceFirstChar { it.uppercase() }, choice.color == name) {
                            browser.store.setText(SettingKey.COLOR, name)
                            browser.store.setFlag(SettingKey.DYNAMIC_COLORS, false)
                        }
                    }
                }
            }
        }
    }
    val scheme = if (choice.scheme == "matchMac") "system" else choice.scheme
    SettingsGroup(header = orloText(R.string.orlo_light_or_dark_9c2599), footer = orloText(R.string.orlo_system_follows_this_device_bd04b9)) {
        schemeChoices.forEachIndexed { index, (id, title) ->
            SettingsCheckRow(title, scheme == id, divider = index < schemeChoices.lastIndex) { browser.store.setText(SettingKey.SCHEME_CHOICE, id) }
        }
    }
}

private enum class ClearRange(@androidx.annotation.StringRes private val label: Int, @androidx.annotation.StringRes private val timePhrase: Int) {
    LastHour(R.string.orlo_last_hour_fb4408, R.string.orlo_from_the_last_hour_193459),
    Today(R.string.orlo_today_2b065c, R.string.orlo_from_today_7e5b81),
    TodayAndYesterday(R.string.orlo_today_and_yesterday_80bb55, R.string.orlo_from_today_and_yesterday_f16da0),
    AllTime(R.string.orlo_all_time_476adf, R.string.orlo_from_all_time_577f9f);

    val title: String get() = orloText(label)
    val phrase: String get() = orloText(timePhrase)
}

private fun ClearRange.since(now: Long): Long? {
    val midnight = Calendar.getInstance().apply {
        timeInMillis = now
        set(Calendar.HOUR_OF_DAY, 0)
        set(Calendar.MINUTE, 0)
        set(Calendar.SECOND, 0)
        set(Calendar.MILLISECOND, 0)
    }
    return when (this) {
        ClearRange.LastHour -> now - 3_600_000L
        ClearRange.Today -> midnight.timeInMillis
        ClearRange.TodayAndYesterday -> midnight.apply { add(Calendar.DAY_OF_YEAR, -1) }.timeInMillis
        ClearRange.AllTime -> null
    }
}

private data class ClearChoice(val history: Boolean, val cache: Boolean, val cookies: Boolean, val archive: Boolean) {
    val isEmpty: Boolean get() = !history && !cache && !cookies && !archive
}

private fun joinList(items: List<String>): String = orloList(items)

private fun clearNames(choice: ClearChoice): List<String> = buildList {
    if (choice.history) add(orloText(R.string.orlo_history_0e7696))
    if (choice.cache) add(orloText(R.string.orlo_cache_a76ce8))
    if (choice.cookies) add(orloText(R.string.orlo_cookies_141395))
    if (choice.archive) add(orloText(R.string.orlo_archived_tabs_69bf56))
}

private fun websiteDataIgnoresRange(choice: ClearChoice, range: ClearRange) = range != ClearRange.AllTime && (choice.cache || choice.cookies)

private fun clearTitle(choice: ClearChoice, range: ClearRange): String {
    if (!websiteDataIgnoresRange(choice, range)) return orloText(R.string.orlo_clear_b2b6d0, joinList(clearNames(choice)), range.phrase)
    val websiteData = buildList {
        if (choice.cache) add(orloText(R.string.orlo_cache_a76ce8))
        if (choice.cookies) add(orloText(R.string.orlo_cookies_141395))
    }
    val allTime = orloText(R.string.orlo_from_all_time_c25503, joinList(websiteData))
    return if (choice.history) orloText(R.string.orlo_clear_history_and_ac4dfa, range.phrase, allTime) else orloText(R.string.orlo_clear_996f95, allTime)
}

private fun clearMessage(choice: ClearChoice) =
    if (choice.cookies) orloText(R.string.orlo_you_ll_be_signed_out_of_websites_open_tabs_stay_open_579ada) else orloText(R.string.orlo_open_tabs_stay_open_and_you_stay_signed_in_to_websit_a0653f)

private fun clearFooter(choice: ClearChoice, range: ClearRange, syncOffered: Boolean): String {
    if (choice.isEmpty) return orloText(R.string.orlo_choose_what_to_clear_028ed4)
    val lines = mutableListOf<String>()
    if (choice.history) lines += if (syncOffered) orloText(R.string.orlo_history_clears_from_this_phone_your_mac_s_history_st_0772fa) else orloText(R.string.orlo_history_clears_from_this_phone_23a5d1)
    lines += if (choice.cookies) orloText(R.string.orlo_clearing_cookies_signs_you_out_of_websites_a5244c) else orloText(R.string.orlo_you_ll_stay_signed_in_to_websites_b2ac26)
    if (websiteDataIgnoresRange(choice, range)) {
        val names = listOfNotNull(if (choice.cache) orloText(R.string.orlo_the_cache_06d89d) else null, if (choice.cookies) orloText(R.string.orlo_cookies_and_site_data_a39cf7) else null)
        lines += orloText(R.string.orlo_clear_full_period, joinList(names))
    }
    return lines.joinToString(" ")
}

@Composable
internal fun ClearDataPane(browser: Browser, syncOffered: Boolean, done: () -> Unit) {
    val ink = LocalSettingsInk.current
    val scope = rememberCoroutineScope()
    var range by remember { mutableStateOf(ClearRange.Today) }
    var history by remember { mutableStateOf(true) }
    var cache by remember { mutableStateOf(true) }
    var cookies by remember { mutableStateOf(false) }
    var archive by remember { mutableStateOf(false) }
    var clearing by remember { mutableStateOf(false) }
    var confirming by remember { mutableStateOf(false) }
    val choice = ClearChoice(history, cache, cookies, archive && range == ClearRange.AllTime)
    SettingsGroup {
        SettingsPickerRow(orloText(R.string.orlo_time_range_b8fde6), ClearRange.entries.map { it to it.title }, range) { range = it }
    }
    SettingsGroup(header = orloText(R.string.orlo_clear_83b12c), footer = clearFooter(choice, range, syncOffered)) {
        SettingsToggleRow(orloText(R.string.orlo_history_0e7696), history, divider = true) { history = it }
        SettingsToggleRow(orloText(R.string.orlo_cache_a76ce8), cache, divider = true) { cache = it }
        SettingsToggleRow(orloText(R.string.orlo_cookies_and_site_data_652165), cookies, divider = range == ClearRange.AllTime) { cookies = it }
        if (range == ClearRange.AllTime) SettingsToggleRow(orloText(R.string.orlo_archived_tabs_69bf56), archive) { archive = it }
    }
    SettingsGroup {
        SettingsButtonRow(orloText(R.string.orlo_clear_data_a69151), destructive = true, enabled = !choice.isEmpty, busy = clearing) { confirming = true }
    }
    if (confirming) {
        AlertDialog(
            onDismissRequest = { confirming = false },
            title = { Text(clearTitle(choice, range)) },
            text = { Text(clearMessage(choice)) },
            confirmButton = {
                TextButton(onClick = {
                    confirming = false
                    clearing = true
                    val from = range.since(System.currentTimeMillis())
                    scope.launch {
                        browser.clearBrowsingData(from, choice.history, choice.cookies, choice.cache)
                        if (choice.archive) browser.clearArchive()
                        clearing = false
                        browser.notice(orloText(R.string.orlo_cleared_browsing_data_66f042))
                        done()
                    }
                }) { Text(orloText(R.string.orlo_clear_data_b3f9fe), color = ink.destructive) }
            },
            dismissButton = { TextButton(onClick = { confirming = false }) { Text(orloText(R.string.orlo_cancel_19766e)) } },
        )
    }
}

private val aboutLinks get() = listOf(
    Triple(orloText(R.string.orlo_based_on_ardia_150ffa), "https://ardia.dev", ArdiaSymbols.globe),
    Triple(orloText(R.string.orlo_source_code_bc47da), "https://github.com/LorenzoCamporesi/ardia", ArdiaSymbols.chevronLeftForwardslashChevronRight),
)

@Composable
internal fun AboutPane(browser: Browser, syncOffered: Boolean) {
    val ink = LocalSettingsInk.current
    Column(Modifier.fillMaxWidth().padding(top = 8.dp), horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Image(painterResource(R.drawable.orlo_logo), contentDescription = null, modifier = Modifier.size(88.dp))
        Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(1.dp)) {
            Text("Volta", modifier = Modifier.semantics { heading() }, style = SettingsType.title, color = ink.label)
            Text(orloText(R.string.orlo_version_838a8b, BuildConfig.VERSION_NAME, BuildConfig.VERSION_CODE), style = SettingsType.subheadline, color = ink.secondary)
        }
    }
    SettingsGroup(footer = if (syncOffered) orloText(R.string.orlo_no_accounts_your_data_stays_on_your_devices_and_in_t_4f4ad4) else orloText(R.string.orlo_no_accounts_your_data_stays_on_this_phone_ef83f2)) {
        aboutLinks.forEachIndexed { index, (title, url, vector) ->
            SettingsNavRow(
                title,
                leading = { Symbol(vector, size = 22.dp, tint = ink.accent) },
                opensOutside = true,
                divider = index < aboutLinks.lastIndex,
            ) {
                browser.closeSettings()
                browser.openTab(url, TabOrigin.LINK, isPrivate = false)
            }
        }
    }
}
