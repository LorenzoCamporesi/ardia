package com.ardia.android.sync

import com.ardia.android.R
import com.ardia.android.orloQuantity
import com.ardia.android.orloText
import android.app.Activity
import android.content.ActivityNotFoundException
import android.net.Uri
import android.text.format.DateUtils
import androidx.activity.compose.LocalActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.IntentSenderRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import com.ardia.android.theme.MaterialType
import com.ardia.design.ArdiaSymbols
import com.ardia.mobile.DeviceKind
import com.ardia.mobile.ViewDevice
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

fun syncStatusWords(state: SyncState, now: Long = System.currentTimeMillis()): String = when (val health = state.health) {
    SyncHealth.Off -> orloText(R.string.orlo_off_ca7981)
    SyncHealth.Connecting -> orloText(R.string.orlo_connecting_72021e)
    is SyncHealth.Ok -> when {
        state.cycling -> orloText(R.string.orlo_syncing_8a046c)
        health.syncedAtMs == null -> orloText(R.string.orlo_on_130011)
        now - health.syncedAtMs < DateUtils.MINUTE_IN_MILLIS -> orloText(R.string.orlo_synced_just_now_132613)
        else -> orloText(R.string.orlo_synced_a02bef, DateUtils.getRelativeTimeSpanString(health.syncedAtMs, now, DateUtils.MINUTE_IN_MILLIS))
    }
    SyncHealth.Offline -> if (state.usesDrive) orloText(R.string.orlo_can_t_reach_google_drive_right_now_c0e388) else orloText(R.string.orlo_can_t_reach_the_sync_folder_right_now_2a10f1)
    SyncHealth.FolderProblem -> if (state.usesDrive) orloText(R.string.orlo_reconnect_google_drive_51c539) else orloText(R.string.orlo_choose_the_sync_folder_again_35f87b)
    SyncHealth.NeedsReset -> orloText(R.string.orlo_needs_to_be_set_up_again_57d253)
    SyncHealth.ChainMissing -> orloText(R.string.orlo_your_mac_stopped_syncing_to_this_folder_648fdc)
}

fun syncProblemTitle(state: SyncState): String = if (state.usesDrive) orloText(R.string.orlo_reconnect_google_drive_51c539) else orloText(R.string.orlo_choose_your_sync_folder_again_72d25c)

private val SyncState.usesDrive: Boolean get() = pairing?.usesDrive == true

@Composable
fun SyncSettingsRow(sync: AndroidSync, onOpen: () -> Unit) {
    val state by sync.state.collectAsState()
    val now by rememberMinuteClock()
    SyncRow(orloText(R.string.orlo_sync_with_your_mac_49b6dc), syncStatusWords(state, now), ArdiaSymbols.macbookAndIphone, onClick = onOpen)
}

@Composable
fun SyncSettingsPage(sync: AndroidSync) {
    val state by sync.state.collectAsState()
    val scope = rememberCoroutineScope()
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocumentTree()) { uri: Uri? ->
        if (uri != null) scope.launch { sync.useFolder(uri) }
    }
    val activity = LocalActivity.current
    val signIn = rememberLauncherForActivityResult(ActivityResultContracts.StartIntentSenderForResult()) { result ->
        val host = activity
        if (result.resultCode == Activity.RESULT_OK && host != null) {
            scope.launch { sync.finishGoogleDrive(host, result.data) }
        } else {
            sync.googleDriveCancelled()
        }
    }
    val useDrive: (() -> Unit)? = if (sync.offersGoogleDrive && activity != null) {
        {
            scope.launch {
                val pending = sync.beginGoogleDrive(activity) ?: return@launch
                try {
                    signIn.launch(IntentSenderRequest.Builder(pending).build())
                } catch (error: ActivityNotFoundException) {
                    sync.googleDriveCancelled()
                }
            }
        }
    } else {
        null
    }
    LaunchedEffect(Unit) { sync.start() }
    val legacySyncProblem = state.legacySyncProblem
    if (state.pairing == null && legacySyncProblem != null) {
        Explain(legacySyncProblem)
    } else if (state.pairing == null) {
        SetupSteps(sync, state, choose = { picker.launch(null) }, useDrive = useDrive)
    } else {
        PairedPage(sync, state, choose = { picker.launch(null) }, useDrive = useDrive)
    }
}

@Composable
private fun SetupSteps(sync: AndroidSync, state: SyncState, choose: () -> Unit, useDrive: (() -> Unit)?) {
    val context = LocalContext.current
    var phrase by remember { mutableStateOf("") }
    var scanning by remember { mutableStateOf(false) }
    val canScan = remember(context) { offersSyncCodeScan(context) }
    val check = remember(phrase) { if (phrase.isBlank()) null else sync.checkPhrase(phrase) }
    Explain(
        if (useDrive != null) {
            orloText(R.string.orlo_scan_the_code_your_mac_shows_under_connect_another_d_63c5ed)
        } else {
            orloText(R.string.orlo_scan_the_code_your_mac_shows_under_connect_another_d_3e429a)
        },
    )
    SyncGroup(orloText(R.string.orlo_1_recovery_phrase_7f19e8)) {
        if (state.phraseAdded) {
            SyncRow(orloText(R.string.orlo_recovery_phrase_added_380dc9), orloText(R.string.orlo_orlo_keeps_it_in_this_phone_s_secure_storage_9d8b30), ArdiaSymbols.checkmarkShieldFill) {
                TextButton(onClick = { sync.forgetPhrase() }) { Text(orloText(R.string.orlo_change_c0bf75)) }
            }
        } else {
            if (canScan) {
                SyncRow(orloText(R.string.orlo_scan_the_code_on_your_mac_49c7d8), orloText(R.string.orlo_settings_general_sync_connect_another_device_d30bc2), ArdiaSymbols.qrcodeViewfinder, onClick = { scanning = true })
            }
            Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                OutlinedTextField(
                    value = phrase,
                    onValueChange = { phrase = it.take(1024) },
                    modifier = Modifier.fillMaxWidth(),
                    minLines = 3,
                    placeholder = { Text(orloText(R.string.orlo_enter_your_24_word_recovery_phrase_38c58a)) },
                    supportingText = { check?.let { Text(phraseWords(it.wordCount.toInt(), it.expectedWords.toInt(), it.unknownWordIndexes.map { index -> index.toInt() })) } },
                    isError = check != null && check.unknownWordIndexes.isNotEmpty(),
                    keyboardOptions = KeyboardOptions(
                        capitalization = KeyboardCapitalization.None,
                        autoCorrectEnabled = false,
                        keyboardType = KeyboardType.Password,
                        imeAction = ImeAction.Done,
                    ),
                )
                Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.CenterEnd) {
                    Button(enabled = check?.isValid == true, onClick = { if (sync.usePhrase(phrase)) phrase = "" }) { Text(orloText(R.string.orlo_use_this_phrase_6b1d38)) }
                }
            }
        }
    }
    SyncGroup(if (useDrive != null) orloText(R.string.orlo_2_where_your_mac_syncs_0d1971) else orloText(R.string.orlo_2_sync_folder_004bd4)) {
        if (useDrive != null) {
            SyncRow(
                SyncLocation.Drive.NAME,
                orloText(R.string.orlo_if_your_mac_syncs_with_google_drive_choose_the_same_df8a18),
                ArdiaSymbols.checkmarkIcloudFill,
                enabled = state.phraseAdded && !state.connecting,
                onClick = useDrive,
            )
        }
        SyncRow(
            orloText(R.string.orlo_choose_the_sync_folder_992e5e),
            orloText(R.string.orlo_the_folder_your_mac_syncs_to_for_example_in_dropbox_6f864e),
            ArdiaSymbols.folderFill,
            enabled = state.phraseAdded && !state.connecting,
            onClick = choose,
        ) {
            if (state.connecting) CircularProgressIndicator(Modifier.size(24.dp), strokeWidth = 2.dp)
        }
    }
    Problem(state.problem)
    if (scanning) SyncCodeScanner(sync, onDone = { scanning = false })
}

@Composable
private fun PairedPage(sync: AndroidSync, state: SyncState, choose: () -> Unit, useDrive: (() -> Unit)?) {
    val scope = rememberCoroutineScope()
    val now by rememberMinuteClock()
    var confirmStop by remember { mutableStateOf(false) }
    var naming by remember { mutableStateOf(false) }
    val pairing = state.pairing ?: return
    SyncGroup {
        SyncRow(orloText(R.string.orlo_status_920e41), syncStatusWords(state, now), ArdiaSymbols.clockArrowCirclepath) {
            if (state.cycling || state.connecting) {
                CircularProgressIndicator(Modifier.size(24.dp), strokeWidth = 2.dp)
            } else if (state.health is SyncHealth.Ok || state.health == SyncHealth.Offline) {
                TextButton(onClick = { scope.launch { sync.cycleNow() } }) { Text(orloText(R.string.orlo_sync_now_885e8f)) }
            }
        }
        if (state.pending > 0u) {
            val positiveQuantity = if (state.pending == 1uL) 1 else 2
            SyncRow(
                orloText(R.string.orlo_waiting_to_send_175b1f),
                orloQuantity(R.plurals.orlo_pending_changes, positiveQuantity, state.pending.toString()),
            )
        }
    }
    healthAdvice(state.health, pairing.usesDrive)?.let { Explain(it) }
    if (pairing.usesDrive) {
        SyncGroup(orloText(R.string.orlo_syncs_through_bdcd3e)) {
            val reconnect = state.health == SyncHealth.FolderProblem
            SyncRow(
                SyncLocation.Drive.NAME,
                if (reconnect) orloText(R.string.orlo_reconnect_your_google_account_3ae4a2) else orloText(R.string.orlo_signed_in_to_your_mac_s_google_account_4fa535),
                ArdiaSymbols.checkmarkIcloudFill,
                enabled = !state.connecting && useDrive != null,
                onClick = useDrive,
            ) {
                if (state.connecting) CircularProgressIndicator(Modifier.size(24.dp), strokeWidth = 2.dp)
            }
            SyncRow(orloText(R.string.orlo_use_a_folder_instead_d5916d), null, ArdiaSymbols.folderFill, enabled = !state.connecting, onClick = choose)
        }
    } else {
        SyncGroup(orloText(R.string.orlo_folder_74ccd4)) {
            SyncRow(pairing.folderName.ifEmpty { orloText(R.string.orlo_sync_folder_bf5e35) }, orloText(R.string.orlo_change_folder_0eb4a7), ArdiaSymbols.folderFill, enabled = !state.connecting, onClick = choose) {
                if (state.connecting) CircularProgressIndicator(Modifier.size(24.dp), strokeWidth = 2.dp)
            }
            if (useDrive != null) {
                SyncRow(orloText(R.string.orlo_use_google_drive_instead_a6bd7c), null, ArdiaSymbols.checkmarkIcloudFill, enabled = !state.connecting, onClick = useDrive)
            }
        }
    }
    SyncGroup(orloText(R.string.orlo_this_phone_154bf5)) {
        SyncRow(pairing.deviceName.ifEmpty { sync.deviceName }, orloText(R.string.orlo_name_your_mac_sees_bba760), ArdiaSymbols.iphone, onClick = { naming = true })
    }
    val devices = state.view?.devices.orEmpty().filter { !it.isCurrent }
    if (devices.isNotEmpty()) {
        SyncGroup(orloText(R.string.orlo_devices_4ba512)) {
            devices.forEach { DeviceRow(it, now) }
        }
    }
    Problem(state.problem)
    Box(Modifier.fillMaxWidth().padding(24.dp), contentAlignment = Alignment.CenterEnd) {
        OutlinedButton(enabled = !state.stopping, onClick = { confirmStop = true }) { Text(if (state.stopping) orloText(R.string.orlo_stopping_bbe857) else orloText(R.string.orlo_stop_syncing_ae5059)) }
    }
    if (confirmStop) {
        AlertDialog(
            onDismissRequest = { confirmStop = false },
            title = { Text(orloText(R.string.orlo_stop_syncing_5b462d)) },
            text = { Text(if (pairing.usesDrive) orloText(R.string.orlo_this_phone_leaves_sync_forgets_its_recovery_phrase_a_bf8073) else orloText(R.string.orlo_this_phone_leaves_sync_and_forgets_its_recovery_phra_b0b4af)) },
            confirmButton = {
                TextButton(onClick = {
                    confirmStop = false
                    scope.launch { sync.stop() }
                }) { Text(orloText(R.string.orlo_stop_syncing_ae5059)) }
            },
            dismissButton = { TextButton(onClick = { confirmStop = false }) { Text(orloText(R.string.orlo_cancel_19766e)) } },
        )
    }
    if (naming) {
        var name by remember { mutableStateOf(pairing.deviceName) }
        AlertDialog(
            onDismissRequest = { naming = false },
            title = { Text(orloText(R.string.orlo_phone_name_5fa5ab)) },
            text = {
                OutlinedTextField(
                    value = name,
                    onValueChange = { name = it.take(SyncPairing.LONGEST_NAME) },
                    singleLine = true,
                    keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.Words, imeAction = ImeAction.Done),
                )
            },
            confirmButton = {
                TextButton(enabled = SyncPairing.cleanDeviceName(name).isNotEmpty(), onClick = {
                    naming = false
                    sync.setDeviceName(name)
                }) { Text(orloText(R.string.orlo_save_1509f5)) }
            },
            dismissButton = { TextButton(onClick = { naming = false }) { Text(orloText(R.string.orlo_cancel_19766e)) } },
        )
    }
}

@Composable
private fun DeviceRow(device: ViewDevice, now: Long) {
    val vector = if (device.kind == DeviceKind.MAC) ArdiaSymbols.macbook else ArdiaSymbols.iphone
    val seen = device.lastSeen?.let { orloText(R.string.orlo_seen_cd6490, DateUtils.getRelativeTimeSpanString(it, now, DateUtils.MINUTE_IN_MILLIS)) }
    SyncRow(device.name.ifEmpty { if (device.kind == DeviceKind.MAC) "Mac" else orloText(R.string.orlo_phone_63dceb) }, seen, vector)
}

private fun healthAdvice(health: SyncHealth, drive: Boolean): String? = when (health) {
    SyncHealth.FolderProblem -> if (drive) orloText(R.string.orlo_orlo_can_t_open_google_drive_tap_google_drive_below_915ca3) else orloText(R.string.orlo_orlo_can_t_open_the_sync_folder_choose_it_again_belo_db6e69)
    SyncHealth.NeedsReset -> orloText(R.string.orlo_this_phone_s_sync_data_can_t_be_read_stop_syncing_th_dbf715)
    SyncHealth.ChainMissing -> if (drive) orloText(R.string.orlo_your_mac_s_sync_data_is_gone_from_google_drive_turn_9573c2) else orloText(R.string.orlo_your_mac_s_sync_data_is_gone_from_this_folder_turn_s_3d18a3)
    SyncHealth.Offline -> orloText(R.string.orlo_orlo_will_try_again_in_a_minute_9d85ba)
    else -> null
}

private fun phraseWords(count: Int, expected: Int, unknown: List<Int>): String = when {
    unknown.isNotEmpty() -> orloText(R.string.orlo_check_word_d0481d, unknown.first() + 1)
    count < expected -> orloText(R.string.orlo_of_words_b7284c, count, expected)
    count > expected -> orloText(R.string.orlo_words_the_code_has_60cba4, count, expected)
    else -> orloText(R.string.orlo_words_69ca52, expected)
}

@Composable
private fun rememberMinuteClock() = remember { mutableLongStateOf(System.currentTimeMillis()) }.also { clock ->
    LaunchedEffect(Unit) {
        while (true) {
            delay(30_000)
            clock.longValue = System.currentTimeMillis()
        }
    }
}

@Composable
private fun Explain(text: String) {
    Text(text, modifier = Modifier.padding(horizontal = 32.dp, vertical = 8.dp), style = MaterialType.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
}

@Composable
private fun Problem(text: String?) {
    if (text == null) return
    Text(text, modifier = Modifier.padding(horizontal = 32.dp, vertical = 8.dp), style = MaterialType.bodyMedium, color = MaterialTheme.colorScheme.error)
}

@Composable
private fun SyncGroup(title: String? = null, content: @Composable () -> Unit) {
    if (title != null) {
        Text(title, modifier = Modifier.padding(start = 32.dp, top = 16.dp, bottom = 8.dp), style = MaterialType.titleSmall, color = MaterialTheme.colorScheme.primary)
    }
    Column(
        Modifier
            .padding(horizontal = 16.dp, vertical = 4.dp)
            .fillMaxWidth()
            .clip(RoundedCornerShape(20.dp))
            .background(MaterialTheme.colorScheme.surfaceContainerLowest),
    ) { content() }
}

@Composable
private fun SyncRow(
    title: String,
    detail: String? = null,
    vector: ImageVector? = null,
    enabled: Boolean = true,
    onClick: (() -> Unit)? = null,
    trailing: (@Composable () -> Unit)? = null,
) {
    val scheme = MaterialTheme.colorScheme
    val alpha = if (enabled) 1f else 0.38f
    Row(
        Modifier
            .fillMaxWidth()
            .then(if (onClick != null) Modifier.clickable(enabled = enabled, onClick = onClick) else Modifier)
            .heightIn(min = if (detail != null) 72.dp else 56.dp)
            .padding(horizontal = 16.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(16.dp),
    ) {
        if (vector != null) {
            Box(Modifier.size(40.dp).clip(CircleShape).background(scheme.secondaryContainer), contentAlignment = Alignment.Center) {
                androidx.compose.material3.Icon(vector, contentDescription = null, modifier = Modifier.size(22.dp), tint = scheme.onSecondaryContainer.copy(alpha = alpha))
            }
        }
        Column(Modifier.weight(1f)) {
            Text(title, style = MaterialType.bodyLarge, color = scheme.onSurface.copy(alpha = alpha))
            if (detail != null) Text(detail, style = MaterialType.bodyMedium, color = scheme.onSurfaceVariant.copy(alpha = alpha))
        }
        trailing?.invoke()
    }
}
