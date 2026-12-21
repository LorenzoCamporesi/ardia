package com.ardia.android.ui

import com.ardia.android.R
import com.ardia.android.orloText
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.Button
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import com.ardia.android.BuildConfig
import com.ardia.android.browse.Browser
import com.ardia.android.sync.OrloSyncServer
import com.ardia.android.sync.OrloSyncServerPreference
import kotlinx.coroutines.launch

@Composable
internal fun OrloSyncServerPane(browser: Browser) {
    val context = LocalContext.current.applicationContext
    val preference = remember(context) { OrloSyncServerPreference(context) }
    val buildDefault = BuildConfig.ORLO_SYNC_SERVER_URL
    var stored by remember { mutableStateOf(preference.override()) }
    var draft by rememberSaveable { mutableStateOf(OrloSyncServer.effective(stored, buildDefault)) }
    val value = if (draft.isBlank()) "" else OrloSyncServer.normalize(draft)

    SettingsGroup(footer = orloText(R.string.orlo_the_server_address_stays_on_this_device_57bb9e)) {
        Column(
            modifier = Modifier.fillMaxWidth().padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            OutlinedTextField(
                value = draft,
                onValueChange = { draft = it },
                modifier = Modifier.fillMaxWidth(),
                label = { Text(orloText(R.string.orlo_orlo_server_6a9db3)) },
                placeholder = { Text("https://sync.example.com") },
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri),
                singleLine = true,
                isError = value == null,
                supportingText = {
                    Text(if (value == null) orloText(R.string.orlo_enter_an_https_origin_without_a_path_query_or_creden_cfe235)
                    else orloText(R.string.orlo_leave_blank_and_save_to_clear_the_server_address_52129f))
                },
            )
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Button(enabled = value != null && value != stored, onClick = {
                    preference.save(value)
                    browser.orloBrowserData.configurationChanged()
                    stored = value
                    draft = value.orEmpty()
                }) { Text(orloText(R.string.orlo_save_1509f5)) }
                TextButton(enabled = stored != null, onClick = {
                    preference.save(null)
                    browser.orloBrowserData.configurationChanged()
                    stored = null
                    draft = OrloSyncServer.effective(null, buildDefault)
                }) { Text(orloText(R.string.orlo_use_build_default_0671e7)) }
            }
        }
    }
    if (value == OrloSyncServer.effective(stored, buildDefault)) {
        PairPhoneControls(OrloSyncServer.effective(stored, buildDefault), browser)
    }
}

@Composable
private fun PairPhoneControls(origin: String, browser: Browser) {
    if (origin.isEmpty()) return
    val context = LocalContext.current.applicationContext
    val link = remember(origin) { com.ardia.android.sync.OrloPhoneLink(context, origin) }
    val scope = androidx.compose.runtime.rememberCoroutineScope()
    var job by remember(link) { mutableStateOf<kotlinx.coroutines.Job?>(null) }
    var approved by remember(link) { mutableStateOf<kotlinx.coroutines.CompletableDeferred<Unit>?>(null) }
    var scanning by remember(link) { mutableStateOf(false) }
    var checked by remember(link) { mutableStateOf(false) }
    var account by remember(link) { mutableStateOf<String?>(null) }
    var status by remember(link) { mutableStateOf<String?>(null) }
    var comparison by remember(link) { mutableStateOf<String?>(null) }
    androidx.compose.runtime.DisposableEffect(link) {
        onDispose {
            job?.cancel()
            approved?.cancel()
        }
    }
    androidx.compose.runtime.LaunchedEffect(link) {
        try {
            account = link.state()
            checked = true
        } catch (cancelled: kotlinx.coroutines.CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            status = orloText(R.string.orlo_orlo_couldn_t_unlock_the_protected_account_on_this_p_375a92)
        }
    }
    fun begin(success: String = orloText(R.string.orlo_phone_paired_links), work: suspend () -> Unit) {
        if (job?.isActive == true) return
        job = scope.launch {
            status = orloText(R.string.orlo_connecting_to_your_mac_974cdb)
            try {
                work()
                browser.orloBrowserData.configurationChanged()
                status = success
            } catch (cancelled: kotlinx.coroutines.CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                status = orloText(R.string.orlo_pairing_didn_t_finish_check_the_code_server_and_both_0a4d74)
            } finally {
                approved?.cancel()
                approved = null
                comparison = null
            }
            account = try { link.state() } catch (cancelled: kotlinx.coroutines.CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                checked = false
                null
            }
        }
    }
    SettingsGroup(footer = orloText(R.string.orlo_pair_this_phone_with_the_account_already_registered_498d53)) {
        Column(Modifier.fillMaxWidth().padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            status?.let { Text(it) }
            val busy = job?.isActive == true
            when {
                account == "connected" -> Text(orloText(R.string.orlo_this_phone_is_paired_655b03))
                account == "pending" && !busy -> {
                    Button(onClick = { begin { link.finishPending() } }) { Text(orloText(R.string.orlo_retry_finishing_pairing_280a99)) }
                    TextButton(onClick = {
                        begin(orloText(R.string.orlo_pairing_checked_you_can_scan_a_new_code_if_needed_577f54)) { link.discardUnclaimed() }
                    }) { Text(orloText(R.string.orlo_check_or_clear_expired_pairing_b1256c)) }
                }
                busy -> {
                    comparison?.let { code ->
                        Text(orloText(R.string.orlo_check_that_matches_on_your_mac_531c88, code))
                        Button(onClick = {
                            approved?.complete(Unit)
                            comparison = null
                            status = orloText(R.string.orlo_waiting_for_approval_on_your_mac_c60c37)
                        }) { Text(orloText(R.string.orlo_codes_match_99188d)) }
                    }
                    TextButton(onClick = { job?.cancel(); job = null; status = orloText(R.string.orlo_pairing_cancelled_690fe8) }) { Text(orloText(R.string.orlo_cancel_19766e)) }
                }
                checked && com.ardia.android.sync.offersSyncCodeScan(context) ->
                    Button(onClick = { scanning = true }) { Text(orloText(R.string.orlo_scan_your_mac_s_code_94c04f)) }
            }
        }
    }
    if (scanning) com.ardia.android.sync.OrloPairingScanner(origin, onCode = { invite ->
        scanning = false
        begin {
            link.run(invite) { code ->
                val answer = kotlinx.coroutines.CompletableDeferred<Unit>()
                approved = answer
                comparison = code
                status = null
                answer.await()
            }
        }
    }, onDone = { scanning = false })
    if (account == "connected") {
        OrloSyncedLinksPane(link) { url ->
            browser.openSavedLink(url)
            browser.closeSettings()
        }
        OrloBrowserDataPane(link, browser)
    }

}
