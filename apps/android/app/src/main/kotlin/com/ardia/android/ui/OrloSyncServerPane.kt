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

@Composable
internal fun OrloSyncServerPane() {
    val context = LocalContext.current.applicationContext
    val preference = remember(context) { OrloSyncServerPreference(context) }
    val buildDefault = BuildConfig.ORLO_SYNC_SERVER_URL
    var stored by remember { mutableStateOf(preference.override()) }
    var draft by rememberSaveable { mutableStateOf(OrloSyncServer.effective(stored, buildDefault)) }
    val value = if (draft.isBlank()) "" else OrloSyncServer.normalize(draft)

    SettingsGroup(footer = "Sync isn’t connected yet. This setting stays on this device.") {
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
}
