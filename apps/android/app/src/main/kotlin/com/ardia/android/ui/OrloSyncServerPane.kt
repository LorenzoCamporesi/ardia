package com.ardia.android.ui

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
import com.ardia.android.sync.OrloSyncServer
import com.ardia.android.sync.OrloSyncServerPreference
import kotlinx.coroutines.launch

@Composable
internal fun OrloSyncServerPane() {
    val context = LocalContext.current.applicationContext
    val preference = remember(context) { OrloSyncServerPreference(context) }
    val buildDefault = BuildConfig.ORLO_SYNC_SERVER_URL
    var stored by remember { mutableStateOf(preference.override()) }
    var draft by rememberSaveable { mutableStateOf(OrloSyncServer.effective(stored, buildDefault)) }
    val value = if (draft.isBlank()) "" else OrloSyncServer.normalize(draft)

    SettingsGroup(footer = "The server address stays on this device.") {
        Column(
            modifier = Modifier.fillMaxWidth().padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            OutlinedTextField(
                value = draft,
                onValueChange = { draft = it },
                modifier = Modifier.fillMaxWidth(),
                label = { Text("Orlo Server") },
                placeholder = { Text("https://sync.example.com") },
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri),
                singleLine = true,
                isError = value == null,
                supportingText = {
                    Text(if (value == null) "Enter an HTTPS origin without a path, query, or credentials."
                    else "Leave blank and save to clear the server address.")
                },
            )
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Button(enabled = value != null && value != stored, onClick = {
                    preference.save(value)
                    stored = value
                    draft = value.orEmpty()
                }) { Text("Save") }
                TextButton(enabled = stored != null, onClick = {
                    preference.save(null)
                    stored = null
                    draft = OrloSyncServer.effective(null, buildDefault)
                }) { Text("Use build default") }
            }
        }
    }
    if (value == OrloSyncServer.effective(stored, buildDefault)) {
        PairPhoneControls(OrloSyncServer.effective(stored, buildDefault))
    }
}

@Composable
private fun PairPhoneControls(origin: String) {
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
            status = "Orlo couldn't unlock the protected account on this phone."
        }
    }
    fun begin(success: String = "Phone paired. Browser data sync is not enabled yet.", work: suspend () -> Unit) {
        if (job?.isActive == true) return
        job = scope.launch {
            status = "Connecting to your Mac…"
            try {
                work()
                status = success
            } catch (cancelled: kotlinx.coroutines.CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                status = "Pairing didn't finish. Check the code, server and both confirmations."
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
    SettingsGroup(footer = "Pair this phone with the account already registered on your Mac.") {
        Column(Modifier.fillMaxWidth().padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            status?.let { Text(it) }
            val busy = job?.isActive == true
            when {
                account == "connected" -> Text("This phone is paired.")
                account == "pending" && !busy -> {
                    Button(onClick = { begin { link.finishPending() } }) { Text("Retry finishing pairing") }
                    TextButton(onClick = {
                        begin("Pairing checked. You can scan a new code if needed.") { link.discardUnclaimed() }
                    }) { Text("Check or Clear Expired Pairing") }
                }
                busy -> {
                    comparison?.let { code ->
                        Text("Check that $code matches on your Mac.")
                        Button(onClick = {
                            approved?.complete(Unit)
                            comparison = null
                            status = "Waiting for approval on your Mac…"
                        }) { Text("Codes Match") }
                    }
                    TextButton(onClick = { job?.cancel(); job = null; status = "Pairing cancelled." }) { Text("Cancel") }
                }
                checked && com.ardia.android.sync.offersSyncCodeScan(context) ->
                    Button(onClick = { scanning = true }) { Text("Scan Your Mac’s Code") }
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
}
