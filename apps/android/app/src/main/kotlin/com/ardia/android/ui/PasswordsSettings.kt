package com.ardia.android.ui

import com.ardia.android.R
import com.ardia.android.orloText
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Text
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
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import com.ardia.android.ArdiaRustApp
import com.ardia.design.ArdiaSymbols
import com.ardia.logins.NativeLogins
import com.ardia.logins.PasswordsState
import java.util.concurrent.atomic.AtomicLong
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

internal object PasswordsWords {
    val title get() = orloText(R.string.orlo_passwords_be146b)
    val autofill get() = orloText(R.string.orlo_fill_passwords_from_your_desktop_588e8e)
    val fillFooter get() = orloText(R.string.orlo_only_in_orlo_including_private_tabs_requires_biometr_b43d11)
    val offerToSave get() = orloText(R.string.orlo_offer_to_save_passwords_f46f37)
    val offerToSaveFooter get() = orloText(R.string.orlo_saved_passwords_sync_to_your_desktop_no_prompts_in_p_bb0af5)
    val clearNeverSaved get() = orloText(R.string.orlo_clear_never_saved_sites_6e2f4c)
    val syncOffTitle get() = orloText(R.string.orlo_sync_is_off_d92561)
    val syncOffDetail get() = orloText(R.string.orlo_turn_on_sync_to_fill_passwords_saved_on_your_desktop_57d193)
    val setUpSync get() = orloText(R.string.orlo_set_up_sync_b4faa2)
    val syncUnavailableDetail get() = orloText(R.string.orlo_passwords_come_from_your_desktop_through_sync_which_37d0e1)
    val unsupportedTitle get() = orloText(R.string.orlo_passwords_unavailable_e23ec9)
    val unsupportedDetail get() = orloText(R.string.orlo_filling_passwords_from_your_desktop_isn_t_supported_98334d)
    val unreadDetail get() = orloText(R.string.orlo_password_settings_aren_t_available_yet_if_this_conti_cb0955)
    val leftTitle get() = orloText(R.string.orlo_passwords_are_still_on_this_phone_b625bb)
    val leftFooter get() = orloText(R.string.orlo_orlo_couldn_t_remove_your_desktop_s_passwords_from_t_7f28c5)
    val leftAction get() = orloText(R.string.orlo_remove_passwords_0e7949)
    val leftOnPhone get() = orloText(R.string.orlo_passwords_are_still_on_this_phone_remove_them_below_989e15)
    val saveFailed get() = orloText(R.string.orlo_orlo_couldn_t_save_this_setting_so_filling_is_still_34fe8f)
    val offNotSaved get() = orloText(R.string.orlo_orlo_couldn_t_save_this_setting_passwords_stay_off_a_4340aa)
    val needsScreenLock get() = orloText(R.string.orlo_set_a_screen_lock_on_this_phone_to_fill_passwords_d4b15d)
    val lockUnavailable get() = orloText(R.string.orlo_your_fingerprint_and_screen_lock_can_t_be_checked_ri_40df1e)

    fun neverSaved(count: Int): String = when (count) {
        0 -> ""
        1 -> orloText(R.string.orlo_1_site_is_never_offered_89e94c)
        else -> "%,d sites are never offered.".format(java.util.Locale.US, count)
    }
}

internal enum class PasswordsView { Ready, SyncOff, Unread, Unsupported }

internal fun passwordsView(state: PasswordsState?, syncEnabled: Boolean, syncAvailable: Boolean): PasswordsView = when {
    syncEnabled && state?.supported == true -> PasswordsView.Ready
    !syncEnabled && (!syncAvailable || state?.supported != false) -> PasswordsView.SyncOff
    state == null -> PasswordsView.Unread
    else -> PasswordsView.Unsupported
}

internal fun passwordsReadyLine(state: PasswordsState): String = when {
    state.leftOnPhone -> PasswordsWords.leftOnPhone
    state.saveFailed -> PasswordsWords.saveFailed
    state.offNotSaved -> PasswordsWords.offNotSaved
    state.needsScreenLock -> PasswordsWords.needsScreenLock
    state.lockUnavailable -> PasswordsWords.lockUnavailable
    else -> ""
}

@Composable
internal fun PasswordsPane(syncOffered: Boolean, openSync: (() -> Unit)? = null) {
    val context = LocalContext.current
    val app = context.applicationContext
    val sync = (app as? ArdiaRustApp)?.sync?.collectAsState()?.value
    val syncEnabled = sync?.state?.collectAsState()?.value?.isEnabled == true
    val scope = rememberCoroutineScope()
    var state by remember { mutableStateOf<PasswordsState?>(null) }
    var removing by remember { mutableStateOf(false) }
    val latest = remember { AtomicLong() }
    val ask: (suspend () -> PasswordsState) -> Unit = { action ->
        val asked = latest.incrementAndGet()
        scope.launch {
            val read = runCatching { withContext(Dispatchers.IO) { action() } }.getOrNull()
            if (read != null && asked == latest.get()) state = read
        }
    }
    val changes by NativeLogins.changes.collectAsState()
    LaunchedEffect(changes, syncEnabled) { ask { NativeLogins.state(app) } }
    LifecycleEventEffect(Lifecycle.Event.ON_RESUME) { ask { NativeLogins.state(app) } }
    val shown = state
    val view = passwordsView(shown, syncEnabled, syncOffered)
    when {
        view == PasswordsView.Ready && shown != null -> {
            SettingsGroup(footer = PasswordsWords.fillFooter) {
                SettingsToggleRow(PasswordsWords.autofill, on = shown.providerEnabled, detail = passwordsReadyLine(shown).ifEmpty { null }) { on ->
                    ask { NativeLogins.setEnabled(app, on) }
                }
            }
            if (shown.providerEnabled) {
                SettingsGroup(footer = listOf(PasswordsWords.offerToSaveFooter, PasswordsWords.neverSaved(shown.neverSaved)).filter { it.isNotEmpty() }.joinToString(" ")) {
                    SettingsToggleRow(PasswordsWords.offerToSave, on = shown.offersToSave, divider = shown.neverSaved > 0) { on ->
                        ask { NativeLogins.setOffersToSave(app, on) }
                    }
                    if (shown.neverSaved > 0) {
                        SettingsButtonRow(PasswordsWords.clearNeverSaved) { ask { NativeLogins.clearNeverSaved(app) } }
                    }
                }
            }
        }
        view == PasswordsView.SyncOff && syncOffered && openSync != null -> {
            SettingsGroup(header = PasswordsWords.syncOffTitle, footer = PasswordsWords.syncOffDetail) {
                SettingsNavRow(PasswordsWords.setUpSync, onClick = openSync)
            }
        }
        else -> SettingsEmptyState(
            title = if (view == PasswordsView.SyncOff) PasswordsWords.syncOffTitle else PasswordsWords.unsupportedTitle,
            message = when (view) {
                PasswordsView.SyncOff -> if (syncOffered) PasswordsWords.syncOffDetail else PasswordsWords.syncUnavailableDetail
                PasswordsView.Unread -> PasswordsWords.unreadDetail
                else -> PasswordsWords.unsupportedDetail
            },
        )
    }
    if (shown?.leftOnPhone == true) {
        SettingsGroup(header = PasswordsWords.leftTitle, footer = PasswordsWords.leftFooter) {
            SettingsButtonRow(PasswordsWords.leftAction, destructive = true, enabled = !removing, busy = removing) {
                removing = true
                val asked = latest.incrementAndGet()
                scope.launch {
                    val read = runCatching { withContext(Dispatchers.IO) { NativeLogins.removeFromPhone(app) } }.getOrNull()
                    if (read != null && asked == latest.get()) state = read
                    removing = false
                }
            }
        }
    }
}

@Composable
private fun SettingsEmptyState(title: String, message: String) {
    val ink = LocalSettingsInk.current
    Column(
        Modifier
            .fillMaxWidth()
            .padding(start = 24.dp, end = 24.dp, top = 64.dp)
            .semantics(mergeDescendants = true) {
                heading()
                contentDescription = "$title. $message"
            },
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Symbol(ArdiaSymbols.lockFill, size = 44.dp, tint = ink.tertiary)
        Text(title, style = SettingsType.title3.copy(fontWeight = FontWeight.SemiBold), color = ink.label, textAlign = TextAlign.Center)
        Text(message, style = SettingsType.subheadline, color = ink.secondary, textAlign = TextAlign.Center)
    }
}
