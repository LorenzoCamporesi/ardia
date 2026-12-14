package com.ardia.android.sync

import com.ardia.android.R
import com.ardia.android.orloText
import android.Manifest
import android.content.Context
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.camera.view.PreviewView
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.ardia.android.theme.MaterialType
import com.ardia.design.ArdiaSymbols
import com.ardia.settings.CameraAccess
import com.ardia.settings.CameraAccessCheck
import com.ardia.settings.QrCameraSession
import com.ardia.settings.QrFrameAnalyzer
import com.ardia.settings.ScanVerdict
import com.ardia.settings.SyncCodeJudge
import com.ardia.sync.SyncJoin

fun offersSyncCodeScan(context: Context): Boolean = CameraAccessCheck.hasCamera(context)

@Composable
fun SyncCodeScanner(sync: AndroidSync, onDone: () -> Unit) {
    val context = LocalContext.current
    var access by remember { mutableStateOf(CameraAccessCheck.initial(context)) }
    var rejected by remember { mutableStateOf(false) }
    val ask = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        access = if (granted) CameraAccess.Ready else CameraAccess.Denied
    }
    LaunchedEffect(Unit) {
        if (access == CameraAccess.Checking) ask.launch(Manifest.permission.CAMERA)
    }
    LifecycleResumeEffect(access) {
        if (access == CameraAccess.Denied && CameraAccessCheck.isGranted(context)) access = CameraAccess.Ready
        onPauseOrDispose {}
    }
    Dialog(onDismissRequest = onDone, properties = DialogProperties(usePlatformDefaultWidth = false, decorFitsSystemWindows = false)) {
        Box(Modifier.fillMaxSize().background(Color.Black)) {
            if (access == CameraAccess.Ready) {
                CameraFeed(
                    lifecycle = LocalLifecycleOwner.current,
                    judge = { payload ->
                        when (payload) {
                            is ScanVerdict.Accept -> if (sync.usePhrase(payload.phrase)) onDone() else rejected = true
                            ScanVerdict.Reject -> rejected = true
                            ScanVerdict.Repeat -> Unit
                        }
                    },
                    isValid = { sync.checkPhrase(it).isValid },
                    onUnavailable = { access = CameraAccess.Unsupported },
                )
                Box(
                    Modifier
                        .align(Alignment.Center)
                        .size(248.dp)
                        .border(3.dp, Color.White.copy(alpha = 0.9f), RoundedCornerShape(28.dp)),
                )
            }
            Column(Modifier.fillMaxSize().safeDrawingPadding()) {
                Row(Modifier.fillMaxWidth().padding(8.dp), verticalAlignment = Alignment.CenterVertically) {
                    IconButton(onClick = onDone) {
                        Icon(ArdiaSymbols.xmark, contentDescription = orloText(R.string.orlo_close_7d9eb7), tint = Color.White)
                    }
                    Text(orloText(R.string.orlo_scan_the_code_on_your_mac_49c7d8), style = MaterialType.titleMedium, color = Color.White)
                }
                Box(Modifier.weight(1f).fillMaxWidth(), contentAlignment = Alignment.Center) {
                    when (access) {
                        CameraAccess.Denied -> Blocked(orloText(R.string.orlo_orlo_needs_the_camera_to_scan_the_code_you_can_turn_493503)) {
                            Button(onClick = { context.startActivity(CameraAccessCheck.appSettings(context)) }) { Text(orloText(R.string.orlo_open_settings_3f9401)) }
                        }
                        CameraAccess.Unsupported -> Blocked(orloText(R.string.orlo_this_phone_s_camera_isn_t_available_type_the_24_word_79b397))
                        else -> Unit
                    }
                }
                Text(
                    if (rejected) SyncJoin.SCAN_REJECTED else SyncJoin.MAC_HINT,
                    modifier = Modifier.fillMaxWidth().padding(horizontal = 32.dp, vertical = 24.dp),
                    style = MaterialType.bodyMedium,
                    color = Color.White,
                    textAlign = TextAlign.Center,
                )
            }
        }
    }
}

@Composable
private fun CameraFeed(
    lifecycle: LifecycleOwner,
    judge: (ScanVerdict) -> Unit,
    isValid: (String) -> Boolean,
    onUnavailable: () -> Unit,
) {
    val held = remember { CameraHold() }
    val verdicts = remember { SyncCodeJudge(isValid) }
    AndroidView(
        modifier = Modifier.fillMaxSize(),
        factory = { context ->
            PreviewView(context).also { view ->
                val analyzer = QrFrameAnalyzer { payload -> judge(verdicts.judge(payload)) }
                held.analyzer = analyzer
                held.session = QrCameraSession(context, lifecycle, view, analyzer, onUnavailable).also(QrCameraSession::start)
            }
        },
    )
    DisposableEffect(held) {
        onDispose { held.close() }
    }
}

@Composable
private fun Blocked(text: String, action: (@Composable () -> Unit)? = null) {
    Column(Modifier.padding(32.dp), horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(16.dp)) {
        Text(text, style = MaterialType.bodyLarge, color = Color.White, textAlign = TextAlign.Center)
        action?.invoke()
    }
}

private class CameraHold {
    var session: QrCameraSession? = null
    var analyzer: QrFrameAnalyzer? = null

    fun close() {
        session?.close()
        analyzer?.close()
        session = null
        analyzer = null
    }
}

@Composable
internal fun OrloPairingScanner(origin: String, onCode: (OrloPairingCode) -> Unit, onDone: () -> Unit) {
    val context = LocalContext.current
    val currentCode = androidx.compose.runtime.rememberUpdatedState(onCode)
    val hold = remember { CameraHold() }
    var access by remember { mutableStateOf(CameraAccessCheck.initial(context)) }
    var received by remember { mutableStateOf(false) }
    var rejected by remember { mutableStateOf(false) }
    val permission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        access = if (granted) CameraAccess.Ready else CameraAccess.Denied
    }
    LaunchedEffect(Unit) {
        if (access == CameraAccess.Checking) permission.launch(Manifest.permission.CAMERA)
    }
    LifecycleResumeEffect(access) {
        if (access == CameraAccess.Denied && CameraAccessCheck.isGranted(context)) access = CameraAccess.Ready
        onPauseOrDispose {}
    }
    val lifecycle = LocalLifecycleOwner.current
    DisposableEffect(hold) { onDispose { hold.close() } }
    Dialog(onDismissRequest = onDone, properties = DialogProperties(
        usePlatformDefaultWidth = false,
        securePolicy = androidx.compose.ui.window.SecureFlagPolicy.SecureOn,
    )) {
        Box(Modifier.fillMaxSize().background(Color.Black)) {
            if (access == CameraAccess.Ready) {
                AndroidView(
                    modifier = Modifier.fillMaxSize(),
                    factory = { viewContext ->
                        PreviewView(viewContext).also { view ->
                            val analyzer = QrFrameAnalyzer { text ->
                                if (!received) {
                                    val code = OrloPairingCode.parse(text, origin)
                                    if (code != null) {
                                        received = true
                                        currentCode.value(code)
                                    } else {
                                        rejected = true
                                    }
                                }
                            }
                            hold.analyzer = analyzer
                            hold.session = QrCameraSession(viewContext, lifecycle, view, analyzer) {
                                access = CameraAccess.Unsupported
                            }.also(QrCameraSession::start)
                        }
                    },
                )
            }
            Column(Modifier.fillMaxSize().safeDrawingPadding().padding(16.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    IconButton(onClick = onDone) {
                        Icon(ArdiaSymbols.xmark, contentDescription = orloText(R.string.orlo_close_7d9eb7), tint = Color.White)
                    }
                    Text(orloText(R.string.orlo_scan_the_code_from_orlo_on_your_mac_cb6b01), color = Color.White)
                }
                Box(Modifier.weight(1f).fillMaxWidth(), contentAlignment = Alignment.Center) {
                    when (access) {
                        CameraAccess.Ready -> Box(Modifier.size(248.dp).border(3.dp, Color.White, RoundedCornerShape(28.dp)))
                        CameraAccess.Denied -> Blocked(orloText(R.string.orlo_allow_camera_access_to_scan_the_mac_s_pairing_code_027186)) {
                            Button(onClick = { context.startActivity(CameraAccessCheck.appSettings(context)) }) { Text(orloText(R.string.orlo_open_settings_3f9401)) }
                        }
                        CameraAccess.Unsupported -> Blocked(orloText(R.string.orlo_this_phone_s_camera_is_unavailable_540326))
                        else -> Unit
                    }
                }
                if (rejected) Text(orloText(R.string.orlo_this_code_isn_t_for_the_orlo_server_saved_on_this_ph_0a9c4e), color = Color.White)
            }
        }
    }
}
