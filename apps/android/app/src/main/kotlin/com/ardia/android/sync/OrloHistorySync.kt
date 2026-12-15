package com.ardia.android.sync

import android.content.Context
import com.ardia.android.BuildConfig
import com.ardia.mobile.History
import com.ardia.mobile.Visit
import com.ardia.mobile.VisitCursor
import org.json.JSONArray
import org.json.JSONObject

internal class OrloHistorySync(
    private val link: OrloPhoneLink,
    private val history: History,
    private val profile: String? = null,
) {
    suspend fun cached(): JSONObject = execute(JSONObject().put("action", "read"))

    suspend fun refresh(includeLocal: Boolean = true): JSONObject {
        val now = System.currentTimeMillis()
        val visits = JSONArray()
        if (!includeLocal) return executeRefresh(now, visits)
        var before: VisitCursor? = null
        repeat(MAX_PAGES) {
            val page = history.orloPage(before, "", PAGE_SIZE, profile, false)
            page.asSequence()
                .filter { it.spaceId == orloNativeSpace(profile) && it.visitedMs in (now - RETENTION_MS)..now }
                .take(MAX_VISITS - visits.length())
                .forEach { visit ->
                    visits.put(JSONObject()
                        .put("url", visit.url)
                        .put("title", visit.title)
                        .put("visited_at_ms", visit.visitedMs)
                        .put("space_id", visit.spaceId)
                        .put("private", false))
                }
            val oldest = page.lastOrNull()
            if (oldest == null || page.size < PAGE_SIZE.toInt()
                || oldest.visitedMs < now - RETENTION_MS || visits.length() >= MAX_VISITS
            ) return executeRefresh(now, visits)
            before = VisitCursor(oldest.visitedMs, oldest.id)
        }
        return executeRefresh(now, visits)
    }

    private suspend fun executeRefresh(now: Long, visits: JSONArray): JSONObject =
        execute(JSONObject().put("action", "refresh").put("now_ms", now).put("visits", visits))

    suspend fun forget(url: String, throughMs: Long): JSONObject = erase(url, null, throughMs)

    suspend fun eraseVisit(visit: Visit): JSONObject {
        require(visit.spaceId == orloNativeSpace(profile)) { "This visit does not belong to the paired regular profile." }
        return eraseSyncedVisit(visit.url, visit.visitedMs)
    }

    suspend fun eraseSyncedVisit(url: String, atMs: Long): JSONObject = erase(url, atMs, atMs)

    suspend fun clear(fromMs: Long?, throughMs: Long): JSONObject = erase(null, fromMs, throughMs)

    private suspend fun erase(url: String?, fromMs: Long?, throughMs: Long): JSONObject =
        execute(JSONObject().put("action", "erase")
            .put("url", url ?: JSONObject.NULL)
            .put("from_ms", fromMs ?: JSONObject.NULL)
            .put("through_ms", throughMs))

    private suspend fun execute(command: JSONObject): JSONObject =
        link.withNativeCredential { root, origin, account, token, epoch, key ->
            JSONObject(com.ardia.mobile.orloSyncHistory(root, origin, account, token, epoch, key, profile, command.toString()))
        }

    companion object {
        fun create(context: Context, history: History, profile: String? = null): OrloHistorySync? {
            val app = context.applicationContext
            val origin = OrloSyncServer.effective(
                OrloSyncServerPreference(app).override(), BuildConfig.ORLO_SYNC_SERVER_URL,
            )
            if (origin.isEmpty()) return null
            return OrloHistorySync(OrloPhoneLink(app, origin), history, profile)
        }


        const val PAGE_SIZE = 200u
        const val MAX_PAGES = 10
        const val MAX_VISITS = 2_000
        const val RETENTION_MS = 90L * 86_400_000
    }
}

internal fun orloNativeSpace(profile: String?): String = "orlo-section:${profile ?: "default"}"
