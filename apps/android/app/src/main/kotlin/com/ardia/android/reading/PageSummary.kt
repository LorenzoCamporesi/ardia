package com.ardia.android.reading

import com.ardia.android.R
import com.ardia.android.orloText
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.ardia.browser.ReadableContent
import com.ardia.research.PageSummaryDigest
import com.ardia.research.ResearchAnswer
import java.util.UUID
import kotlin.coroutines.CoroutineContext
import kotlin.coroutines.cancellation.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch

class PageSummary(
    val trigger: Trigger,
    val pageId: String,
    val document: Long,
    val isPrivate: Boolean,
    title: String,
    val url: String,
    private val choice: SummaryWriterChoice,
    private val model: OnDeviceModel,
    private val cloud: CloudWriter?,
    private val read: suspend () -> ReadableContent,
    private val isCurrent: () -> Boolean,
    context: CoroutineContext = Dispatchers.Main.immediate,
) {
    enum class Trigger(val raw: String) {
        Pinch("pinch"),
        Menu("menu"),
    }

    sealed interface Phase {
        data object Reading : Phase
        data object Writing : Phase
        data object Done : Phase
        data class Interrupted(val message: String) : Phase
        data class Failed(val message: String) : Phase
    }

    sealed class Writer(val outcome: String) {
        data class ChatGPT(val model: String) : Writer("chatgpt")
        data object OnDevice : Writer("on_device")
        data object Excerpts : Writer("excerpts")
    }

    val id: String = UUID.randomUUID().toString()
    var title: String by mutableStateOf(title)
        private set
    var phase: Phase by mutableStateOf<Phase>(Phase.Reading)
        private set
    var text: String by mutableStateOf("")
        private set
    var note: String? by mutableStateOf<String?>(null)
        private set
    var writer: Writer? by mutableStateOf<Writer?>(null)
        private set
    var cloudConnected: Boolean by mutableStateOf(cloud?.isConnected?.value == true)
        private set
    var sentToCloud: Boolean by mutableStateOf(false)
        private set
    var chatGPTFellBack: Boolean = false
        private set
    var modelMissing: String? = null
        private set
    var onSettled: ((PageSummary) -> Unit)? = null

    private val scope = CoroutineScope(SupervisorJob() + context)
    private var task: Job? = null
    private var content: ReadableContent? by mutableStateOf<ReadableContent?>(null)
    private var writesWithCloud = false

    val isFinished: Boolean get() = phase is Phase.Done || phase is Phase.Interrupted || phase is Phase.Failed

    val outcome: String get() = if (phase is Phase.Failed) "failed" else writer?.outcome ?: "failed"

    val firstWriter: SummaryWriterChoice get() = if (isPrivate) SummaryWriterChoice.OnDevice else choice

    val canUseChatGPTOnPrivate: Boolean
        get() = isPrivate && cloudConnected && content != null && isFinished && writer !is Writer.ChatGPT

    fun start() {
        if (task != null) return
        if (firstWriter == SummaryWriterChoice.OnDevice || !cloudConnected) scope.launch { runCatching { model.warmUp() } }
        task = scope.launch { run() }
    }

    fun retry() {
        task?.cancel()
        task = null
        content = null
        text = ""
        note = null
        writer = null
        chatGPTFellBack = false
        modelMissing = null
        phase = Phase.Reading
        start()
    }

    fun useChatGPTOnPrivate() {
        val extracted = content ?: return
        if (!canUseChatGPTOnPrivate) return
        task?.cancel()
        task = scope.launch { write(extracted, SummaryWriterChoice.ChatGPT, null) }
    }

    fun cloudConnectivityChanged(connected: Boolean) {
        cloudConnected = connected
        if (connected || !writesWithCloud) return
        val extracted = content ?: return
        task?.cancel()
        writesWithCloud = false
        task = scope.launch { write(extracted, SummaryWriterChoice.OnDevice, CLOUD_DISCONNECTED) }
    }

    fun cancel() {
        onSettled = null
        task?.cancel()
        task = null
        scope.cancel()
    }

    fun shareText(): String {
        val cleaned = ResearchAnswer.blocks(text).mapNotNull { block ->
            val line = when (block) {
                is ResearchAnswer.Block.Bullet -> "• ${ResearchAnswer.withoutCitations(block.text)}"
                else -> ResearchAnswer.withoutCitations(block.text)
            }.trim()
            line.takeIf { it.isNotEmpty() && it != "•" }
        }.joinToString("\n")
        return listOfNotNull(title.takeIf { it.isNotBlank() }, cleaned.takeIf { it.isNotBlank() }, url.takeIf { it.isNotBlank() }).joinToString("\n\n")
    }

    private suspend fun run() {
        val extracted = try {
            read()
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (error: Exception) {
            return fail(COULD_NOT_READ)
        }
        if (!isCurrent()) return
        if (extracted.title.isNotEmpty()) title = extracted.title
        if (!PageSummaryDigest.isSummarizable(extracted)) return fail(NOT_ENOUGH_TEXT)
        content = extracted
        write(extracted, firstWriter, null)
    }

    private suspend fun write(extracted: ReadableContent, using: SummaryWriterChoice, reason: String?) {
        phase = Phase.Writing
        text = ""
        note = null
        writer = null
        chatGPTFellBack = false
        modelMissing = null
        var problem = reason
        var lastPartial = ""
        val shown: (String) -> Unit = { partial ->
            if (isCurrent()) {
                if (partial.isNotBlank()) lastPartial = partial
                text = partial
            }
        }
        if (using == SummaryWriterChoice.ChatGPT) {
            val connected = cloud
            if (connected == null || !connected.isConnected.value) {
                problem = listOfNotNull(problem, CLOUD_NOT_CONNECTED).joinToString(" ")
            } else {
                writesWithCloud = true
                sentToCloud = true
                try {
                    var streamed = ""
                    val modelName = connected.stream(PageSummaryDigest.INSTRUCTIONS, PageSummaryDigest.prompt(extracted, CLOUD_CHARACTER_BUDGET)) {
                        streamed = it
                        shown(it)
                    }
                    if (!isCurrent()) return
                    if (streamed.isNotBlank()) {
                        finish(streamed, Writer.ChatGPT(modelName), orloText(R.string.orlo_written_by_chatgpt_on_your_plan_from_this_page_s_tex_f3ae44, modelName))
                        return
                    }
                    problem = CLOUD_EMPTY
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (error: Exception) {
                    currentCoroutineContext().ensureActive()
                    problem = (error as? CloudFailure)?.message ?: CLOUD_FAILED
                } finally {
                    writesWithCloud = false
                }
                chatGPTFellBack = true
                lastPartial = ""
                shown("")
            }
        }
        when (val readiness = model.readiness()) {
            ModelReadiness.Ready -> {
                val budget = model.characterBudget()
                var failure: Exception? = null
                for (share in listOf(budget, budget / 2)) {
                    try {
                        var streamed = ""
                        val prompt = model.fit(PageSummaryDigest.INSTRUCTIONS, share) { PageSummaryDigest.prompt(extracted, it) }
                        model.stream(PageSummaryDigest.INSTRUCTIONS, prompt) {
                            streamed = it
                            shown(it)
                        }
                        if (!isCurrent()) return
                        if (streamed.isNotBlank()) {
                            finish(streamed, Writer.OnDevice, onDeviceNote(problem))
                            return
                        }
                    } catch (cancelled: CancellationException) {
                        throw cancelled
                    } catch (error: Exception) {
                        currentCoroutineContext().ensureActive()
                        failure = error
                    }
                }
                if (!isCurrent()) return
                if (lastPartial.isNotBlank()) {
                    text = lastPartial
                    writer = Writer.OnDevice
                    phase = Phase.Interrupted(INCOMPLETE)
                    onSettled?.invoke(this)
                    return
                }
                val missed = model.writingFailed(failure)
                modelMissing = missed.telemetry
                quote(extracted, problem, missed.reason)
            }
            is ModelReadiness.Missing -> {
                modelMissing = readiness.telemetry
                quote(extracted, problem, readiness.reason)
            }
        }
    }

    private fun quote(extracted: ReadableContent, problem: String?, reason: String) {
        if (!isCurrent()) return
        val lines = PageExcerpts.lines(extracted)
        if (lines.isBlank()) return fail(listOfNotNull(problem, "$reason.").joinToString(" "))
        val stayed = if (sentToCloud) null else orloText(R.string.orlo_nothing_left_the_phone_7bf222)
        text = lines
        writer = Writer.Excerpts
        note = listOfNotNull(problem, orloText(R.string.orlo_so_here_are_the_page_s_key_lines_5f3217, reason), stayed).joinToString(" ")
        phase = Phase.Done
        onSettled?.invoke(this)
    }

    private fun onDeviceNote(problem: String?): String = when {
        isPrivate && sentToCloud -> orloText(R.string.orlo_chatgpt_couldn_t_finish_so_wrote_this_on_your_phone_07b4e9, model.name)
        isPrivate -> orloText(R.string.orlo_this_summary_was_written_on_your_phone_by_cae665, model.name)
        problem != null -> orloText(R.string.orlo_summarized_the_page_on_this_phone_instead_4412ec, problem, model.name)
        else -> orloText(R.string.orlo_written_on_this_phone_by_the_page_s_text_didn_t_leav_f7527b, model.name)
    }

    private fun finish(written: String, by: Writer, explained: String) {
        text = written
        writer = by
        note = explained
        phase = Phase.Done
        onSettled?.invoke(this)
    }

    private fun fail(message: String) {
        if (!isCurrent()) return
        text = ""
        phase = Phase.Failed(message)
        onSettled?.invoke(this)
    }

    companion object {
        const val CLOUD_CHARACTER_BUDGET = 24_000
        val COULD_NOT_READ get() = orloText(R.string.orlo_couldn_t_read_this_page_1f5ed5)
        val NOT_ENOUGH_TEXT get() = orloText(R.string.orlo_there_isn_t_enough_text_on_this_page_to_summarize_565500)
        val CLOUD_NOT_CONNECTED get() = orloText(R.string.orlo_chatgpt_isn_t_connected_so_this_summary_stayed_on_yo_c2a441)
        val CLOUD_EMPTY get() = orloText(R.string.orlo_chatgpt_didn_t_write_a_summary_627e2c)
        val CLOUD_FAILED get() = orloText(R.string.orlo_chatgpt_couldn_t_answer_1f1949)
        val CLOUD_DISCONNECTED get() = orloText(R.string.orlo_chatgpt_was_disconnected_3c4ff5)
        val INCOMPLETE get() = orloText(R.string.orlo_stopped_before_finishing_so_this_summary_is_incomple_b65a18)
    }
}
