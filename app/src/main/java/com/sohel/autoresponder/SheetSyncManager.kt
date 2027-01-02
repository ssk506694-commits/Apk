package com.sohel.autoresponder

import android.content.Context
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.BufferedReader
import java.io.InputStreamReader
import java.net.HttpURLConnection
import java.net.URL

data class SyncSummary(
    val totalItems: Int,
    val sheetsSynced: Int,
    val failedSheets: Int
)

object SheetSyncManager {

    suspend fun syncFromGoogleSheet(context: Context, sheetUrlsText: String): Result<Int> {
        val res = syncFromGoogleSheets(context, sheetUrlsText)
        return res.map { it.totalItems }
    }

    suspend fun syncFromGoogleSheets(context: Context, sheetUrlsText: String): Result<SyncSummary> =
        withContext(Dispatchers.IO) {
            try {
                val urls = sheetUrlsText.lines()
                    .map { it.trim() }
                    .filter { it.startsWith("http", ignoreCase = true) }
                    .distinct()

                if (urls.isEmpty()) {
                    return@withContext Result.failure(IllegalArgumentException("No valid Google Sheet URL found."))
                }

                val allItems = mutableListOf<MovieItem>()
                val seenKeys = HashSet<String>()
                var syncedCount = 0
                var failedCount = 0
                var lastError = ""

                for (rawUrl in urls) {
                    try {
                        val csvUrl = buildCsvUrl(rawUrl)
                        val conn = URL(csvUrl).openConnection() as HttpURLConnection
                        conn.requestMethod = "GET"
                        conn.connectTimeout = 20000
                        conn.readTimeout = 20000
                        conn.instanceFollowRedirects = true
                        conn.setRequestProperty("User-Agent", "SmartAutoBot/7.0")

                        val code = conn.responseCode
                        if (code !in 200..299) {
                            failedCount++
                            lastError = "HTTP $code"
                            conn.disconnect()
                            continue
                        }

                        val reader = BufferedReader(InputStreamReader(conn.inputStream, Charsets.UTF_8))
                        var line: String?
                        var checkedFirstLine = false
                        var isHtmlError = false

                        while (reader.readLine().also { line = it } != null) {
                            val raw = line ?: ""
                            if (raw.isBlank()) continue

                            if (!checkedFirstLine) {
                                checkedFirstLine = true
                                val low = raw.trim().lowercase()
                                if (low.startsWith("<!doctype") || low.startsWith("<html")) {
                                    isHtmlError = true
                                    break
                                }
                            }

                            val cols = parseCsvLine(raw)
                            if (cols.size >= 2) {
                                val title = cols[0].trim()
                                val link = cols[1].trim()
                                val size = if (cols.size >= 4) cols[3].trim() else ""

                                if (title.equals("name", ignoreCase = true) && link.equals("link", ignoreCase = true)) {
                                    continue
                                }
                                if (title.equals("title", ignoreCase = true) && link.equals("link", ignoreCase = true)) {
                                    continue
                                }

                                if (title.isNotBlank() && link.startsWith("http", ignoreCase = true)) {
                                    val dedupKey = "${title.lowercase()}|$link"
                                    if (seenKeys.add(dedupKey)) {
                                        allItems.add(MovieItem(0L, title, link, size))
                                    }
                                }
                            }
                        }
                        reader.close()
                        conn.disconnect()

                        if (isHtmlError) {
                            failedCount++
                            lastError = "Sheet is private or returned HTML (set sharing to Anyone with link)"
                        } else {
                            syncedCount++
                        }
                    } catch (e: Exception) {
                        failedCount++
                        lastError = e.message ?: "Network error"
                    }
                }

                if (allItems.isEmpty()) {
                    val reason = if (lastError.isNotBlank()) lastError else "No valid rows found (DB preserved)"
                    return@withContext Result.failure(IllegalStateException(reason))
                }

                val db = MovieDatabaseHelper.getInstance(context)
                db.replaceAllMovies(allItems)
                db.pruneFoundFromNotFoundLogs()

                val prefs = context.getSharedPreferences("bot_prefs", Context.MODE_PRIVATE)
                prefs.edit().putLong("last_sync_time", System.currentTimeMillis()).apply()

                Result.success(SyncSummary(allItems.size, syncedCount, failedCount))
            } catch (e: Exception) {
                Result.failure(e)
            }
        }

    private fun buildCsvUrl(sheetUrl: String): String {
        if (sheetUrl.contains("/export?format=csv") || sheetUrl.contains("output=csv")) {
            return sheetUrl
        }
        val gidMatch = Regex("[#?&]gid=(\\d+)").find(sheetUrl)
        val gidSuffix = if (gidMatch != null) "&gid=${gidMatch.groupValues[1]}" else ""

        return if (sheetUrl.contains("/edit")) {
            sheetUrl.substringBefore("/edit") + "/export?format=csv$gidSuffix"
        } else {
            sheetUrl
        }
    }

    private fun parseCsvLine(line: String): List<String> {
        val result = mutableListOf<String>()
        val sb = StringBuilder()
        var inQuotes = false
        var i = 0
        while (i < line.length) {
            val ch = line[i]
            when {
                ch == '"' -> {
                    if (inQuotes && i + 1 < line.length && line[i + 1] == '"') {
                        sb.append('"')
                        i++
                    } else {
                        inQuotes = !inQuotes
                    }
                }
                ch == ',' && !inQuotes -> {
                    result.add(sb.toString())
                    sb.clear()
                }
                else -> sb.append(ch)
            }
            i++
        }
        result.add(sb.toString())
        return result
    }
}
