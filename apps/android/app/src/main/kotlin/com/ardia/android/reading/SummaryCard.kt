package com.ardia.android.reading

import com.ardia.android.R
import com.ardia.android.orloText
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.paneTitle
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.ardia.android.theme.MaterialType
import com.ardia.android.ui.Bar
import com.ardia.android.ui.BarIconButton
import com.ardia.android.ui.Symbol
import com.ardia.design.ArdiaSymbols

fun copyText(context: Context, label: String, text: String) {
    val clipboard = context.getSystemService(ClipboardManager::class.java) ?: return
    clipboard.setPrimaryClip(ClipData.newPlainText(label, text))
}

fun shareText(context: Context, text: String, subject: String?) {
    val send = Intent(Intent.ACTION_SEND).apply {
        type = "text/plain"
        putExtra(Intent.EXTRA_TEXT, text)
        if (!subject.isNullOrBlank()) putExtra(Intent.EXTRA_SUBJECT, subject)
    }
    context.startActivity(Intent.createChooser(send, null).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
}

@Composable
fun SummaryCard(session: PageSummary, onClose: () -> Unit, modifier: Modifier = Modifier) {
    val scheme = MaterialTheme.colorScheme
    val context = LocalContext.current
    val phase = session.phase
    Box(modifier.fillMaxWidth().windowInsetsPadding(WindowInsets.navigationBars).padding(start = 12.dp, end = 12.dp, bottom = Bar.height + Bar.inset * 2), contentAlignment = Alignment.BottomCenter) {
        Column(
            Modifier
                .widthIn(max = 560.dp)
                .fillMaxWidth()
                .shadow(8.dp, RoundedCornerShape(28.dp))
                .clip(RoundedCornerShape(28.dp))
                .background(scheme.surfaceContainerHigh)
                .semantics { paneTitle = orloText(R.string.orlo_page_summary_d6842d) }
                .padding(start = 20.dp, end = 8.dp, top = 8.dp, bottom = 12.dp),
        ) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                Symbol(ArdiaSymbols.sparkles, size = 20.dp, tint = scheme.primary)
                Text(session.title.ifBlank { orloText(R.string.orlo_summary_8e76a9) }, modifier = Modifier.weight(1f), style = MaterialType.titleMedium, color = scheme.onSurface, maxLines = 1, overflow = TextOverflow.Ellipsis)
                BarIconButton(ArdiaSymbols.xmark, orloText(R.string.orlo_close_summary_369f10), onClose, tint = scheme.onSurfaceVariant, size = 20.dp)
            }
            Column(
                Modifier
                    .padding(end = 12.dp)
                    .heightIn(max = 360.dp)
                    .verticalScroll(rememberScrollState())
                    .semantics { liveRegion = LiveRegionMode.Polite },
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                when (phase) {
                    PageSummary.Phase.Reading -> Working(orloText(R.string.orlo_reading_the_page_dfbc53))
                    PageSummary.Phase.Writing -> if (session.text.isBlank()) Working(writingLabel(session)) else AnswerBlocks(session.text, body = MaterialType.bodyMedium)
                    PageSummary.Phase.Done, is PageSummary.Phase.Interrupted -> AnswerBlocks(session.text, body = MaterialType.bodyMedium)
                    is PageSummary.Phase.Failed -> Text(phase.message, style = MaterialType.bodyMedium, color = scheme.onSurfaceVariant)
                }
                if (phase is PageSummary.Phase.Interrupted) Text(phase.message, style = MaterialType.bodySmall, color = scheme.error)
                session.note?.takeIf { session.isFinished }?.let { Text(it, style = MaterialType.bodySmall, color = scheme.onSurfaceVariant) }
                if (session.isPrivate && session.isFinished && session.writer !is PageSummary.Writer.ChatGPT) {
                    Text(orloText(R.string.orlo_incognito_pages_are_summarized_on_this_phone_34e13a), style = MaterialType.bodySmall, color = scheme.onSurfaceVariant)
                }
            }
            if (session.isFinished) {
                Row(Modifier.padding(top = 8.dp, end = 12.dp), horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                    if (phase is PageSummary.Phase.Failed || phase is PageSummary.Phase.Interrupted) {
                        FilledTonalButton(onClick = session::retry) { Text(orloText(R.string.orlo_try_again_df0fe9)) }
                    }
                    if (session.text.isNotBlank()) {
                        TextButton(onClick = { copyText(context, orloText(R.string.orlo_summary_8e76a9), session.shareText()) }) { Text(orloText(R.string.orlo_copy_e21f93)) }
                        TextButton(onClick = { shareText(context, session.shareText(), session.title) }) { Text(orloText(R.string.orlo_share_29887a)) }
                    }
                    if (session.canUseChatGPTOnPrivate) {
                        TextButton(onClick = session::useChatGPTOnPrivate) { Text(orloText(R.string.orlo_use_chatgpt_f8f99c)) }
                    }
                }
                if (session.canUseChatGPTOnPrivate) {
                    Text(orloText(R.string.orlo_use_chatgpt_sends_this_page_s_text_to_chatgpt_on_you_bb9df4), modifier = Modifier.padding(end = 12.dp), style = MaterialType.bodySmall, color = scheme.onSurfaceVariant)
                }
            }
        }
    }
}

private fun writingLabel(session: PageSummary): String = if (session.sentToCloud && session.writer == null && !session.chatGPTFellBack) orloText(R.string.orlo_writing_with_chatgpt_64805b) else orloText(R.string.orlo_writing_the_summary_53ee49)

@Composable
fun Working(label: String) {
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp), modifier = Modifier.padding(vertical = 8.dp)) {
        CircularProgressIndicator(Modifier.size(18.dp), strokeWidth = 2.dp)
        Text(label, style = MaterialType.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}
