package com.ardia.android.reading

import com.ardia.android.R
import com.ardia.android.orloText
import android.content.Intent
import android.net.Uri
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.unit.dp
import com.ardia.android.chatgpt.ChatGPTAccount
import com.ardia.android.chatgpt.ChatGPTAccountState
import com.ardia.android.talk.TalkToMeHost
import com.ardia.android.ui.LocalSettingsInk
import com.ardia.android.ui.SettingsButtonRow
import com.ardia.android.ui.SettingsGroup
import com.ardia.android.ui.SettingsHero
import com.ardia.android.ui.SettingsLayout
import com.ardia.android.ui.SettingsNavRow
import com.ardia.android.ui.SettingsPickerRow
import com.ardia.android.ui.SettingsTint
import com.ardia.android.ui.SettingsToggleRow
import com.ardia.android.ui.SettingsType
import com.ardia.android.ui.SymbolTile
import com.ardia.design.ArdiaSymbols
import com.ardia.talk.TalkToMe
import com.ardia.talk.TalkToMeVoice
import com.ardia.talk.TalkVoiceFolder
import java.util.Locale

object ChatGPTCopy {
    val TITLE get() = orloText(R.string.orlo_browse_for_me_4e7957)
    val PRIVACY get() = orloText(R.string.orlo_your_search_and_the_text_of_the_pages_it_read_go_str_4ecc01)
    val NEEDS_PLAN get() = orloText(R.string.orlo_needs_chatgpt_plus_or_pro_your_search_and_the_text_o_9e1384)
    val CONNECT get() = orloText(R.string.orlo_continue_with_chatgpt_54f199)
    val WAITING get() = orloText(R.string.orlo_waiting_for_chatgpt_d08fbd)
    val DISCONNECT_TITLE get() = orloText(R.string.orlo_disconnect_chatgpt_041dbe)
    val DISCONNECT_MESSAGE get() = orloText(R.string.orlo_browse_for_me_goes_back_to_answering_with_gemini_nan_fca0de)

    private val EFFORT_NAMES = mapOf("none" to orloText(R.string.orlo_none_dc937b), "minimal" to orloText(R.string.orlo_minimal_057b5d), "low" to "Low", "medium" to orloText(R.string.orlo_medium_8e588c), "high" to orloText(R.string.orlo_high_c4ebc6), "xhigh" to orloText(R.string.orlo_extra_high_71c922))

    fun subtitle(connected: Boolean): String = if (connected) {
        orloText(R.string.orlo_answers_come_from_your_chatgpt_plan_when_it_can_t_an_f4e194)
    } else {
        orloText(R.string.orlo_answers_are_written_on_this_phone_by_gemini_nano_whe_a7ffb3)
    }

    fun rowValue(connected: Boolean): String = if (connected) "ChatGPT" else orloText(R.string.orlo_on_this_phone_13f0c3)

    fun effortName(effort: String): String = EFFORT_NAMES[effort] ?: effort.replaceFirstChar { it.titlecase(Locale.ROOT) }
}

object TalkToMeCopy {
    val TITLE get() = orloText(R.string.orlo_talk_to_me_eeb122)
    private const val MEGABYTE = 1_000_000L

    fun size(bytes: Long): String = if (bytes >= MEGABYTE) String.format(Locale.ROOT, "%.1f MB", bytes / MEGABYTE.toDouble()) else "${maxOf(1L, Math.round(bytes / 1000.0))} KB"

    fun speed(speed: Double): String {
        val rounded = Math.round(speed * 100) / 100.0
        val shown = if (rounded == Math.floor(rounded)) rounded.toLong().toString() else rounded.toString()
        return "$shown×"
    }

    fun footer(on: Boolean, download: TalkToMeVoice.State): String {
        val parts = mutableListOf(orloText(R.string.orlo_when_an_answer_is_done_the_bar_at_its_end_plays_it_o_ea4ea4))
        if (!on && download !is TalkToMeVoice.State.Ready) {
            parts += if (download is TalkToMeVoice.State.Absent) orloText(R.string.orlo_turning_it_on_downloads_the_voice_7825f0, size(download.bytes)) else orloText(R.string.orlo_turning_it_on_downloads_the_voice_2a314b)
        }
        parts += orloText(R.string.orlo_english_only_for_now_answers_in_other_languages_aren_f5474b)
        return parts.joinToString(" ")
    }
}

@Composable
fun browseForMeRowValue(reading: Reading): String {
    val account = reading.chatGPT ?: return ChatGPTCopy.rowValue(false)
    val state by account.state.collectAsState()
    return ChatGPTCopy.rowValue(state.isConnected)
}

@Composable
internal fun BrowseForMeSettingsPane(reading: Reading) {
    val account = reading.chatGPT
    val state = account?.state?.collectAsState()?.value
    val talk by reading.talk.collectAsState()
    val connected = state?.isConnected == true
    LaunchedEffect(account) { account?.refreshModels() }
    DisposableEffect(account) { onDispose { account?.clearProblem() } }
    SettingsHero(ChatGPTCopy.TITLE, ChatGPTCopy.subtitle(connected)) { SymbolTile(ArdiaSymbols.sparkles, SettingsTint.nightShade, SettingsLayout.heroTile) }
    if (account != null && state != null) ChatGPTGroup(reading, account, state)
    talk?.let { TalkToMeGroups(it) }
}

@Composable
private fun ChatGPTGroup(reading: Reading, account: ChatGPTAccount, state: ChatGPTAccountState) {
    val context = LocalContext.current
    val ink = LocalSettingsInk.current
    var confirmsDisconnect by remember { mutableStateOf(false) }
    val connection = state.connection
    if (state.isConnected && connection != null) {
        val model = connection.model
        SettingsGroup(footer = ChatGPTCopy.PRIVACY) {
            SettingsNavRow("ChatGPT", value = state.accountLabel, chevron = false, divider = true)
            if (connection.models.size > 1 && model != null) {
                SettingsPickerRow(orloText(R.string.orlo_model_5e2c61), connection.models.map { it.slug to it.displayName }, model.slug, divider = true) { account.choose(it) }
            } else if (model != null) {
                SettingsNavRow(orloText(R.string.orlo_model_5e2c61), value = model.displayName, chevron = false, divider = true)
            }
            if (model != null && model.efforts.isNotEmpty()) {
                val automatic = model.defaultEffort?.let { orloText(R.string.orlo_automatic_63bd49, ChatGPTCopy.effortName(it)) } ?: orloText(R.string.orlo_automatic_d461a4)
                val options = listOf("" to automatic) + model.efforts.map { it to ChatGPTCopy.effortName(it) }
                SettingsPickerRow(orloText(R.string.orlo_thinking_a20d12), options, connection.effort.orEmpty(), divider = true) { account.chooseEffort(it.ifEmpty { null }) }
            }
            SettingsNavRow(orloText(R.string.orlo_check_usage_156701), opensOutside = true, divider = true) {
                runCatching { context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(ChatGPTAccount.USAGE_URL)).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }
            }
            SettingsButtonRow(orloText(R.string.orlo_disconnect_chatgpt_c4e46d), destructive = true, busy = state.isDisconnecting) { confirmsDisconnect = true }
        }
    } else {
        SettingsGroup(footer = ChatGPTCopy.NEEDS_PLAN) {
            SettingsButtonRow(if (state.isSigningIn) ChatGPTCopy.WAITING else ChatGPTCopy.CONNECT, busy = state.isSigningIn || state.isDisconnecting) {
                context.findActivity()?.let { reading.connectChatGPT(it) }
            }
        }
    }
    state.problem?.let {
        Text(it, modifier = Modifier.padding(horizontal = 32.dp).padding(bottom = 12.dp).semantics { liveRegion = LiveRegionMode.Polite }, style = SettingsType.footnote, color = ink.destructive)
    }
    if (confirmsDisconnect) {
        AlertDialog(
            onDismissRequest = { confirmsDisconnect = false },
            title = { Text(ChatGPTCopy.DISCONNECT_TITLE) },
            text = { Text(ChatGPTCopy.DISCONNECT_MESSAGE) },
            confirmButton = {
                TextButton(onClick = {
                    confirmsDisconnect = false
                    reading.disconnectChatGPT()
                }) { Text(orloText(R.string.orlo_disconnect_acfc5b), color = ink.destructive) }
            },
            dismissButton = { TextButton(onClick = { confirmsDisconnect = false }) { Text(orloText(R.string.orlo_cancel_19766e)) } },
        )
    }
}

@Composable
private fun TalkToMeGroups(host: TalkToMeHost) {
    val talk = host.talk
    val settings by talk.settings.collectAsState()
    var confirmsRemoval by remember { mutableStateOf(false) }
    LaunchedEffect(host) { talk.refresh() }
    val download = settings.download
    val ready = download is TalkToMeVoice.State.Ready
    SettingsGroup(footer = TalkToMeCopy.footer(settings.on, download)) {
        SettingsToggleRow(TalkToMeCopy.TITLE, settings.on, divider = settings.on && !ready) { host.setOn(it) }
        if (settings.on) DownloadRows(talk, download)
    }
    if (settings.on && download is TalkToMeVoice.State.Ready) {
        SettingsGroup {
            SettingsPickerRow(orloText(R.string.orlo_speed_c372fe), TalkToMe.SPEEDS.map { it to TalkToMeCopy.speed(it) }, settings.speed) { talk.setSpeed(it) }
        }
        SettingsGroup(header = orloText(R.string.orlo_voice_87bf2b), footer = orloText(R.string.orlo_tap_a_voice_to_hear_it_7897f8)) {
            TalkVoiceFolder.VOICES.forEachIndexed { index, name ->
                val value = when (name) {
                    settings.sampling -> orloText(R.string.orlo_playing_deaf6f)
                    settings.voice -> orloText(R.string.orlo_chosen_c6da33)
                    else -> null
                }
                SettingsNavRow(name, detail = TalkToMe.ACCENTS[name], value = value, chevron = false, divider = index < TalkVoiceFolder.VOICES.lastIndex) { talk.sample(name) }
            }
        }
        SettingsGroup {
            SettingsNavRow(orloText(R.string.orlo_voice_download_965939), value = TalkToMeCopy.size(download.bytes), chevron = false, divider = true)
            SettingsButtonRow(orloText(R.string.orlo_remove_voice_download_caf9fe), destructive = true) { confirmsRemoval = true }
        }
    }
    if (confirmsRemoval) {
        val ink = LocalSettingsInk.current
        AlertDialog(
            onDismissRequest = { confirmsRemoval = false },
            title = { Text(orloText(R.string.orlo_remove_the_voice_download_b0bfbc)) },
            text = { Text(orloText(R.string.orlo_talk_to_me_turns_off_you_can_download_the_voice_agai_1fd692)) },
            confirmButton = {
                TextButton(onClick = {
                    confirmsRemoval = false
                    talk.removeDownload()
                }) { Text(orloText(R.string.orlo_remove_c3812f), color = ink.destructive) }
            },
            dismissButton = { TextButton(onClick = { confirmsRemoval = false }) { Text(orloText(R.string.orlo_cancel_19766e)) } },
        )
    }
}

@Composable
private fun DownloadRows(talk: TalkToMe, download: TalkToMeVoice.State) {
    val ink = LocalSettingsInk.current
    when (download) {
        TalkToMeVoice.State.Checking -> Row(
            Modifier.fillMaxWidth().heightIn(min = SettingsLayout.rowMinHeight).padding(horizontal = SettingsLayout.rowInset).semantics { contentDescription = orloText(R.string.orlo_checking_for_the_voice_c01fcb) },
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            CircularProgressIndicator(Modifier.size(18.dp), color = ink.secondary, strokeWidth = 2.dp)
            Text(orloText(R.string.orlo_checking_for_the_voice_c01fcb), style = SettingsType.body, color = ink.secondary)
        }
        is TalkToMeVoice.State.Absent -> SettingsButtonRow(orloText(R.string.orlo_download_voice_b9da7e, TalkToMeCopy.size(download.bytes))) { talk.startDownload() }
        is TalkToMeVoice.State.Downloading -> {
            val percent = "${Math.round(download.fraction * 100)}%"
            Column(
                Modifier.fillMaxWidth().padding(horizontal = SettingsLayout.rowInset, vertical = 12.dp).semantics { stateDescription = percent },
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(orloText(R.string.orlo_downloading_voice_dc4bac), modifier = Modifier.weight(1f), style = SettingsType.body, color = ink.label)
                    Text(percent, style = SettingsType.body, color = ink.secondary)
                }
                Box(Modifier.fillMaxWidth().height(4.dp).clip(RoundedCornerShape(2.dp))) {
                    LinearProgressIndicator(progress = { download.fraction.toFloat().coerceIn(0f, 1f) }, modifier = Modifier.fillMaxWidth().height(4.dp), color = ink.accent, trackColor = ink.tertiary)
                }
            }
            SettingsButtonRow(orloText(R.string.orlo_cancel_download_c0c05b), divider = false) { talk.cancelDownload() }
        }
        is TalkToMeVoice.State.Failed -> {
            Text(
                download.message,
                modifier = Modifier.fillMaxWidth().padding(horizontal = SettingsLayout.rowInset, vertical = 12.dp).semantics { liveRegion = LiveRegionMode.Polite },
                style = SettingsType.body,
                color = ink.destructive,
            )
            SettingsButtonRow(orloText(R.string.orlo_try_again_df0fe9)) { talk.startDownload() }
        }
        is TalkToMeVoice.State.Ready -> Unit
    }
}
