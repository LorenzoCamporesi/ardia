package com.ardia.android.sync

import android.app.job.JobInfo
import android.app.job.JobParameters
import android.app.job.JobScheduler
import android.app.job.JobService
import android.content.ComponentName
import android.content.Context
import android.net.ConnectivityManager
import android.net.Network
import android.os.SystemClock
import androidx.lifecycle.DefaultLifecycleObserver
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.ProcessLifecycleOwner
import com.ardia.android.ArdiaRustApp
import com.ardia.android.BuildConfig
import com.ardia.android.Launch
import com.ardia.android.core.CoreStore
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import org.json.JSONObject

internal class OrloBrowserDataSync(
    private val context: Context,
    private val store: CoreStore,
    private val scope: CoroutineScope,
    private val sections: () -> List<String>,
    private val incognito: StateFlow<Boolean>,
) : DefaultLifecycleObserver {
    data class Result(
        val history: String? = null,
        val bookmarks: String? = null,
        val tabs: String? = null,
    ) {
        val retry: Boolean get() = history in retryable || bookmarks in retryable || tabs in retryable
        val more: Boolean get() = history == "more" || bookmarks == "more" || tabs == "more"
        val stop: Boolean get() = history in stopReasons || bookmarks in stopReasons || tabs in stopReasons

        companion object {
            private val stopReasons = setOf("offline", "account_changed")
            private val retryable = stopReasons + "rejected"
        }
    }

    private val runs = Mutex()
    private val wake = Channel<Unit>(Channel.CONFLATED)
    private var foreground = false
    private var debounce: Job? = null
    private var poll: Job? = null
    private var retryLater: Job? = null
    private var retryAt = 0L
    private var failures = 0
    private var attached = false
    private var capturedOrigin: String? = null
    private var configurationVersion = 0L
    private val visitVersions = mutableMapOf<String?, Long>()
    private val capturedHistory = mutableMapOf<String?, Pair<Long, Long>>()
    private val tabResults = mutableMapOf<String?, String>()
    private val revisions = MutableStateFlow(0L)
    val revision: StateFlow<Long> = revisions
    private val network = context.getSystemService(ConnectivityManager::class.java)
    private var activeNetwork: Network? = null
    private val connection = object : ConnectivityManager.NetworkCallback() {
        override fun onAvailable(network: Network) {
            scope.launch(Dispatchers.Main.immediate) {
                if (!foreground || activeNetwork == network) return@launch
                activeNetwork = network
                failures = 0
                retryAt = 0L
                wake.trySend(Unit)
            }
        }

        override fun onLost(network: Network) {
            scope.launch(Dispatchers.Main.immediate) {
                if (activeNetwork == network) activeNetwork = null
            }
        }
    }

    fun attach() {
        if (attached || BuildConfig.APPLICATION_ID != OrloSyncServer.APP_ID) return
        attached = true
        scope.launch {
            for (trigger in wake) {
                if (!foreground || incognito.value || SystemClock.elapsedRealtime() < retryAt) continue
                autoRefresh()
            }
        }
        scope.launch {
            incognito.drop(1).collect { private ->
                if (!private && foreground) wake.trySend(Unit)
            }
        }
        ProcessLifecycleOwner.get().lifecycle.addObserver(this)
    }

    override fun onStart(owner: LifecycleOwner) {
        foreground = true
        failures = 0
        retryAt = 0
        activeNetwork = quietly { network?.activeNetwork }
        quietly { network?.registerDefaultNetworkCallback(connection) }
        wake.trySend(Unit)
        poll = scope.launch {
            while (true) {
                delay(POLL_MS)
                wake.trySend(Unit)
            }
        }
    }

    override fun onStop(owner: LifecycleOwner) {
        foreground = false
        quietly { network?.unregisterNetworkCallback(connection) }
        poll?.cancel()
        retryLater?.cancel()
        debounce?.cancel()
    }

    fun edited() {
        if (!foreground || incognito.value) return
        debounce?.cancel()
        debounce = scope.launch {
            delay(SETTLE_MS)
            wake.trySend(Unit)
        }
    }

    fun visited(profile: String?) {
        visitVersions[profile] = (visitVersions[profile] ?: 0L) + 1
        edited()
    }

    fun configurationChanged() {
        configurationVersion += 1
        revisions.value += 1
        failures = 0
        retryAt = 0L
        if (foreground) wake.trySend(Unit)
    }

    suspend fun refreshProfile(link: OrloPhoneLink, profile: String?): Result = runs.withLock {
        if (profile != null && profile !in sections()) return@withLock Result()
        check(!incognito.value && link.origin == activeOrigin())
        val result = exchange(link, profile, link.browserDataSettings())
        revisions.value += 1
        result
    }

    suspend fun openTabsView(link: OrloPhoneLink, profile: String?): JSONObject? = runs.withLock {
        val version = configurationVersion
        fun canRead() = !incognito.value && configurationVersion == version &&
            link.origin == activeOrigin() && (profile == null || profile in sections())
        if (!canRead()) return@withLock null
        val status = tabResults[profile].takeIf { capturedOrigin == link.origin }
        if (status == "account_changed" || status == "rejected") {
            return@withLock JSONObject().put("tabs_status", status).put("remote_tabs", org.json.JSONArray())
        }
        val rows = link.readOpenTabs(profile, refresh = false)
        if (status != null) rows.put("tabs_status", status)
        rows.takeIf { canRead() }
    }

    suspend fun <T> editHistory(change: suspend () -> T): T = runs.withLock {
        check(!incognito.value)
        val result = change()
        edited()
        result
    }

    suspend fun backgroundRefresh(): Boolean? =
        if (!foreground && !incognito.value) autoRefresh(backgroundOnly = true) else null

    private suspend fun autoRefresh(backgroundOnly: Boolean = false) = runs.withLock {
        if ((backgroundOnly && foreground) || incognito.value || BuildConfig.APPLICATION_ID != OrloSyncServer.APP_ID) return@withLock null
        val version = configurationVersion
        val origin = activeOrigin()
        val link = origin.takeIf(String::isNotEmpty)?.let { OrloPhoneLink(context, it) }
        val preferences = quietly {
            if (link != null && link.state() == "connected") link.browserDataSettings() else null
        }
        val wanted = preferences?.let { it.optBoolean("history") || it.optBoolean("bookmarks") || it.optBoolean("open_tabs") } == true
        if (!backgroundOnly) updateBackgroundJob(context, wanted)
        if (!wanted || link == null) return@withLock wanted
        var failed = false
        var more = false
        for (profile in listOf(null) + sections()) {
            if (incognito.value || origin != activeOrigin() || configurationVersion != version) break
            if (profile != null && (profile !in sections() || quietly { link.profileLink(profile) } == null)) continue
            if (incognito.value || origin != activeOrigin() || configurationVersion != version) break
            val result = quietly { exchange(link, profile, preferences) }
            failed = failed || result == null || result.retry
            more = more || result?.more == true
            if (result?.stop == true) break
        }
        revisions.value += 1
        failures = if (failed) (failures + 1).coerceAtMost(5) else 0
        retryAt = if (failed) SystemClock.elapsedRealtime() + POLL_MS * (1L shl (failures - 1)) else 0L
        if (!failed && more && foreground) {
            retryLater?.cancel()
            retryLater = scope.launch {
                delay(SETTLE_MS)
                wake.trySend(Unit)
            }
        }
        true
    }

    private suspend fun exchange(link: OrloPhoneLink, profile: String?, preferences: JSONObject): Result {
        if (capturedOrigin != link.origin) {
            capturedOrigin = link.origin
            capturedHistory.clear()
            tabResults.clear()
        }
        val stamp = configurationVersion to (visitVersions[profile] ?: 0L)
        val history = if (preferences.optBoolean("history") && !incognito.value &&
            link.origin == activeOrigin() && (profile == null || profile in sections())) {
            val status = quietly {
                OrloHistorySync(link, store.history, profile).refresh(capturedHistory[profile] != stamp).optString("status")
            } ?: "rejected"
            if (status == "synced") capturedHistory[profile] = stamp
            status
        } else null
        val bookmarks = if (!Result(history = history).stop && preferences.optBoolean("bookmarks") &&
            !incognito.value && configurationVersion == stamp.first &&
            link.origin == activeOrigin() && (profile == null || profile in sections())) {
            quietly { link.syncBookmarks(store.bookmarks, profile) } ?: "rejected"
        } else null
        val tabs = if (!Result(history, bookmarks).stop && preferences.optBoolean("open_tabs") &&
            !incognito.value && configurationVersion == stamp.first &&
            link.origin == activeOrigin() && (profile == null || profile in sections())) {
            quietly { link.readOpenTabs(profile, refresh = true).getString("tabs_status") } ?: "rejected"
        } else null
        when {
            history == "account_changed" || bookmarks == "account_changed" || tabs == "account_changed" ->
                (listOf(null) + sections()).forEach { tabResults[it] = "account_changed" }
            tabs != null -> tabResults[profile] = tabs
        }
        return Result(history, bookmarks, tabs)
    }

    private fun activeOrigin() = OrloSyncServer.effective(
        OrloSyncServerPreference(context).override(), BuildConfig.ORLO_SYNC_SERVER_URL,
    )

    private companion object {
        const val POLL_MS = 30_000L
        const val SETTLE_MS = 5_000L
    }
}

private inline fun <T> quietly(work: () -> T): T? = try {
    work()
} catch (cancelled: CancellationException) {
    throw cancelled
} catch (_: Exception) {
    null
}

private const val ORLO_BROWSER_DATA_JOB = 0x5a11e

private fun updateBackgroundJob(context: Context, wanted: Boolean) {
    quietly {
        val scheduler = context.getSystemService(JobScheduler::class.java) ?: return
        if (!wanted) {
            if (scheduler.getPendingJob(ORLO_BROWSER_DATA_JOB) != null) scheduler.cancel(ORLO_BROWSER_DATA_JOB)
        } else if (scheduler.getPendingJob(ORLO_BROWSER_DATA_JOB) == null) {
            scheduler.schedule(
                JobInfo.Builder(ORLO_BROWSER_DATA_JOB, ComponentName(context, OrloBrowserDataJobService::class.java))
                    .setRequiredNetworkType(JobInfo.NETWORK_TYPE_ANY)
                    .setRequiresBatteryNotLow(true)
                    .setPeriodic(900_000L, 300_000L)
                    .setPersisted(true)
                    .build(),
            )
        }
    }
}

class OrloBrowserDataJobService : JobService() {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private var running: Job? = null

    override fun onStartJob(params: JobParameters): Boolean {
        val app = application as? ArdiaRustApp ?: return false
        running?.cancel()
        running = scope.launch(Dispatchers.Main) {
            val browser = (app.launch.first { it !is Launch.Opening } as? Launch.Ready)?.browser
            val wanted = quietly { browser?.orloBrowserData?.backgroundRefresh() }
            jobFinished(params, false)
            if (wanted == false) updateBackgroundJob(applicationContext, false)
        }
        return true
    }

    override fun onStopJob(params: JobParameters): Boolean {
        running?.cancel()
        return false
    }

    override fun onDestroy() {
        scope.cancel()
        super.onDestroy()
    }
}
