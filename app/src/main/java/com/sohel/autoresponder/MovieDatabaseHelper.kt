package com.sohel.autoresponder

import android.content.ContentValues
import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlin.math.max
import kotlin.math.min

data class MovieItem(
    val id: Long = 0L,
    val title: String,
    val link: String,
    val size: String
)

data class UserRecord(
    val sender: String,
    val displayName: String,
    val platform: String,
    val isBanned: Boolean,
    val lastSeen: Long,
    val msgCount: Int,
    val seenHeader: Boolean = false,
    val seenFooter: Boolean = false,
    val tgChatId: Long = 0L
)

data class FaqRule(
    val id: Long = 0L,
    val keywords: String,
    val reply: String
)

data class ForceChannel(
    val id: Long = 0L,
    val channelId: String,
    val title: String,
    val inviteLink: String,
    val mode: String // "direct" or "request"
)

data class NotFoundRecord(
    val queryNorm: String,
    val displayQuery: String,
    val platform: String,
    val reqCount: Int,
    val lastSeen: Long
)

data class BrokenLinkReport(
    val id: Long,
    val movieId: Long,
    val title: String,
    val link: String,
    val reporter: String,
    val reportCount: Int,
    val lastReported: Long
)

data class DailyAnalytics(
    val dateKey: String,
    val totalReplies: Int,
    val newUsers: Int,
    val waReplies: Int,
    val tgReplies: Int
)

data class SearchStat(
    val displayQuery: String,
    val searchCount: Int
)

class MovieDatabaseHelper private constructor(context: Context) :
    SQLiteOpenHelper(context.applicationContext, "movies_v4.db", null, 2) {

    @Volatile
    private var cachedMovies: List<MovieItem>? = null

    companion object {
        @Volatile
        private var instance: MovieDatabaseHelper? = null

        fun getInstance(context: Context): MovieDatabaseHelper {
            return instance ?: synchronized(this) {
                instance ?: MovieDatabaseHelper(context.applicationContext).also { instance = it }
            }
        }

        private val NOISE_WORDS = setOf(
            "full", "movie", "movies", "film", "films", "download", "link", "links",
            "send", "please", "pls", "plz", "give", "me", "hd", "4k", "1080p", "720p",
            "480p", "360p", "hindi", "dubbed", "dual", "audio", "webrip", "bluray",
            "webdl", "free", "watch", "online", "chahiye", "de", "do", "bhejo",
            "bhai", "bro", "sir", "new", "latest", "file", "video",
            "দাও", "লিংক", "মুভি", "ডাউনলোড"
        )

        private val PUNCT_REGEX = Regex("[._\\-()\\[\\]{}|,:;!?]+")
        private val SPACE_REGEX = Regex("\\s+")

        fun cleanQuery(raw: String): String {
            val base = raw.trim().removePrefix("/").lowercase()
            if (base.isEmpty()) return ""
            val normalized = base.replace(PUNCT_REGEX, " ").replace(SPACE_REGEX, " ").trim()
            val tokens = normalized.split(" ").filter { it.isNotBlank() }
            val filtered = tokens.filter { it !in NOISE_WORDS }
            return if (filtered.isNotEmpty()) filtered.joinToString(" ") else normalized
        }

        fun normalizeTitle(title: String): String {
            return title.lowercase().replace(PUNCT_REGEX, " ").replace(SPACE_REGEX, " ").trim()
        }
    }

    override fun onCreate(db: SQLiteDatabase) {
        db.execSQL(
            """CREATE TABLE IF NOT EXISTS movies (
                id INTEGER PRIMARY KEY AUTOINCREMENT,
                title TEXT,
                link TEXT,
                size TEXT
            )"""
        )
        db.execSQL(
            """CREATE TABLE IF NOT EXISTS users (
                sender TEXT PRIMARY KEY,
                display_name TEXT DEFAULT '',
                platform TEXT,
                is_banned INTEGER DEFAULT 0,
                last_seen INTEGER,
                msg_count INTEGER DEFAULT 1,
                seen_header INTEGER DEFAULT 0,
                seen_footer INTEGER DEFAULT 0,
                tg_chat_id INTEGER DEFAULT 0
            )"""
        )
        createUpgradeTables(db)
        seedDefaultFaqs(db)
    }

    private fun createUpgradeTables(db: SQLiteDatabase) {
        db.execSQL(
            """CREATE TABLE IF NOT EXISTS faqs (
                id INTEGER PRIMARY KEY AUTOINCREMENT,
                keywords TEXT,
                reply TEXT
            )"""
        )
        db.execSQL(
            """CREATE TABLE IF NOT EXISTS force_channels (
                id INTEGER PRIMARY KEY AUTOINCREMENT,
                channel_id TEXT,
                title TEXT,
                invite_link TEXT,
                mode TEXT DEFAULT 'direct'
            )"""
        )
        db.execSQL(
            """CREATE TABLE IF NOT EXISTS join_requests (
                user_id INTEGER,
                channel_id TEXT,
                requested_at INTEGER,
                PRIMARY KEY (user_id, channel_id)
            )"""
        )
        db.execSQL(
            """CREATE TABLE IF NOT EXISTS not_found_logs (
                query_norm TEXT PRIMARY KEY,
                display_query TEXT,
                platform TEXT,
                req_count INTEGER DEFAULT 1,
                last_seen INTEGER
            )"""
        )
        db.execSQL(
            """CREATE TABLE IF NOT EXISTS broken_reports (
                id INTEGER PRIMARY KEY AUTOINCREMENT,
                movie_id INTEGER,
                title TEXT,
                link TEXT,
                reporter TEXT,
                report_count INTEGER DEFAULT 1,
                last_reported INTEGER
            )"""
        )
        db.execSQL(
            """CREATE TABLE IF NOT EXISTS analytics_daily (
                date_key TEXT PRIMARY KEY,
                total_replies INTEGER DEFAULT 0,
                new_users INTEGER DEFAULT 0,
                wa_replies INTEGER DEFAULT 0,
                tg_replies INTEGER DEFAULT 0
            )"""
        )
        db.execSQL(
            """CREATE TABLE IF NOT EXISTS search_stats (
                query_norm TEXT PRIMARY KEY,
                display_query TEXT,
                search_count INTEGER DEFAULT 1,
                last_searched INTEGER
            )"""
        )
    }

    private fun seedDefaultFaqs(db: SQLiteDatabase) {
        val c = db.rawQuery("SELECT COUNT(*) FROM faqs", null)
        val count = if (c.moveToFirst()) c.getInt(0) else 0
        c.close()
        if (count == 0) {
            val cv = ContentValues().apply {
                put("keywords", "how to download,help,tutorial,open nahi ho raha")
                put(
                    "reply",
                    "ℹ️ *How to Download:*\n1. Send movie name (e.g. /avatar) or /latest\n2. Reply with the number or tap a button\n3. Open the link in Chrome/1DM to stream or download!"
                )
            }
            db.insert("faqs", null, cv)
        }
    }

    override fun onUpgrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) {
        if (oldVersion < 2) {
            val alterQueries = listOf(
                "ALTER TABLE users ADD COLUMN display_name TEXT DEFAULT ''",
                "ALTER TABLE users ADD COLUMN seen_header INTEGER DEFAULT 0",
                "ALTER TABLE users ADD COLUMN seen_footer INTEGER DEFAULT 0",
                "ALTER TABLE users ADD COLUMN tg_chat_id INTEGER DEFAULT 0"
            )
            for (q in alterQueries) {
                try {
                    db.execSQL(q)
                } catch (_: Exception) {
                }
            }
            createUpgradeTables(db)
            seedDefaultFaqs(db)
        }
    }

    // ==================== MOVIES ====================

    fun replaceAllMovies(items: List<MovieItem>) {
        val db = writableDatabase
        db.beginTransaction()
        try {
            db.delete("movies", null, null)
            for (item in items) {
                val cv = ContentValues().apply {
                    put("title", item.title)
                    put("link", item.link)
                    put("size", item.size)
                }
                db.insert("movies", null, cv)
            }
            db.setTransactionSuccessful()
        } finally {
            db.endTransaction()
        }
        invalidateCache()
    }

    fun invalidateCache() {
        cachedMovies = null
    }

    fun getAllMovies(): List<MovieItem> {
        cachedMovies?.let { return it }
        val results = mutableListOf<MovieItem>()
        val db = readableDatabase
        val cursor = db.rawQuery("SELECT id, title, link, size FROM movies ORDER BY id ASC", null)
        while (cursor.moveToNext()) {
            results.add(
                MovieItem(
                    id = cursor.getLong(0),
                    title = cursor.getString(1) ?: "",
                    link = cursor.getString(2) ?: "",
                    size = cursor.getString(3) ?: ""
                )
            )
        }
        cursor.close()
        cachedMovies = results
        return results
    }

    fun getMovieById(id: Long): MovieItem? {
        val all = getAllMovies()
        return all.firstOrNull { it.id == id }
    }

    fun getLatestMovies(limit: Int = 10): List<MovieItem> {
        val all = getAllMovies()
        return all.asReversed().take(limit)
    }

    fun getRandomMovie(): MovieItem? {
        val all = getAllMovies()
        if (all.isEmpty()) return null
        return all.random()
    }

    fun searchMoviesSmart(rawQuery: String, maxResults: Int = 30): List<MovieItem> {
        val cleaned = cleanQuery(rawQuery)
        if (cleaned.isEmpty()) return emptyList()
        val qTokens = cleaned.split(" ").filter { it.isNotBlank() }

        val scored = mutableListOf<Pair<Double, MovieItem>>()
        for (item in getAllMovies()) {
            val rawLower = item.title.lowercase()
            val normTitle = normalizeTitle(item.title)
            var score = 0.0

            if (normTitle == cleaned || rawLower == cleaned) {
                score = 1.0
            } else if (normTitle.contains(cleaned) || rawLower.contains(cleaned)) {
                score = 0.93
            } else {
                var matchedTokens = 0
                for (tok in qTokens) {
                    if (normTitle.contains(tok)) matchedTokens++
                }
                val tokenRatio = if (qTokens.isNotEmpty()) matchedTokens.toDouble() / qTokens.size else 0.0
                val sim = similarity(cleaned, normTitle.take(min(normTitle.length, cleaned.length + 12)))
                score = max(tokenRatio * 0.86, sim)
            }

            if (score >= 0.45) {
                scored.add(Pair(score, item))
            }
        }

        return scored.sortedByDescending { it.first }
            .take(maxResults)
            .map { it.second }
    }

    private fun similarity(s1: String, s2: String): Double {
        val longer = if (s1.length > s2.length) s1 else s2
        val shorter = if (s1.length > s2.length) s2 else s1
        if (longer.isEmpty()) return 1.0
        val editDist = levenshtein(longer, shorter)
        return (longer.length - editDist).toDouble() / longer.length.toDouble()
    }

    private fun levenshtein(a: String, b: String): Int {
        val dp = IntArray(b.length + 1) { it }
        for (i in 1..a.length) {
            var prev = i - 1
            dp[0] = i
            for (j in 1..b.length) {
                val temp = dp[j]
                val cost = if (a[i - 1] == b[j - 1]) 0 else 1
                dp[j] = minOf(dp[j] + 1, dp[j - 1] + 1, prev + cost)
                prev = temp
            }
        }
        return dp[b.length]
    }

    fun getCount(): Int {
        val db = readableDatabase
        val cursor = db.rawQuery("SELECT COUNT(*) FROM movies", null)
        val count = if (cursor.moveToFirst()) cursor.getInt(0) else 0
        cursor.close()
        return count
    }

    // ==================== USERS & HEADER/FOOTER TRACKING ====================

    /**
     * Logs or updates a user. Returns true if this is a brand-new user.
     */
    fun logOrUpdateUser(
        sender: String,
        displayName: String,
        platform: String,
        tgChatId: Long = 0L
    ): Boolean {
        val db = writableDatabase
        val now = System.currentTimeMillis()
        val cursor = db.rawQuery("SELECT msg_count FROM users WHERE sender = ?", arrayOf(sender))
        val isNew: Boolean
        if (cursor.moveToFirst()) {
            isNew = false
            val count = cursor.getInt(0) + 1
            val cv = ContentValues().apply {
                if (displayName.isNotBlank()) put("display_name", displayName)
                put("platform", platform)
                put("last_seen", now)
                put("msg_count", count)
                if (tgChatId != 0L) put("tg_chat_id", tgChatId)
            }
            db.update("users", cv, "sender = ?", arrayOf(sender))
        } else {
            isNew = true
            val cv = ContentValues().apply {
                put("sender", sender)
                put("display_name", displayName.ifBlank { sender })
                put("platform", platform)
                put("is_banned", 0)
                put("last_seen", now)
                put("msg_count", 1)
                put("seen_header", 0)
                put("seen_footer", 0)
                put("tg_chat_id", tgChatId)
            }
            db.insert("users", null, cv)
        }
        cursor.close()
        return isNew
    }

    fun isUserBanned(sender: String): Boolean {
        val db = readableDatabase
        val cursor = db.rawQuery("SELECT is_banned FROM users WHERE sender = ?", arrayOf(sender))
        val banned = if (cursor.moveToFirst()) cursor.getInt(0) == 1 else false
        cursor.close()
        return banned
    }

    fun setUserBanned(sender: String, banned: Boolean) {
        val db = writableDatabase
        val cv = ContentValues().apply {
            put("is_banned", if (banned) 1 else 0)
        }
        val updated = db.update("users", cv, "sender = ?", arrayOf(sender))
        if (updated == 0 && banned) {
            cv.put("sender", sender)
            cv.put("display_name", sender)
            cv.put("platform", "Manual")
            cv.put("last_seen", System.currentTimeMillis())
            cv.put("msg_count", 0)
            db.insert("users", null, cv)
        }
    }

    fun hasSeenHeader(sender: String): Boolean {
        val db = readableDatabase
        val c = db.rawQuery("SELECT seen_header FROM users WHERE sender = ?", arrayOf(sender))
        val seen = if (c.moveToFirst()) c.getInt(0) == 1 else false
        c.close()
        return seen
    }

    fun markHeaderSeen(sender: String) {
        val db = writableDatabase
        val cv = ContentValues().apply { put("seen_header", 1) }
        db.update("users", cv, "sender = ?", arrayOf(sender))
    }

    fun hasSeenFooter(sender: String): Boolean {
        val db = readableDatabase
        val c = db.rawQuery("SELECT seen_footer FROM users WHERE sender = ?", arrayOf(sender))
        val seen = if (c.moveToFirst()) c.getInt(0) == 1 else false
        c.close()
        return seen
    }

    fun markFooterSeen(sender: String) {
        val db = writableDatabase
        val cv = ContentValues().apply { put("seen_footer", 1) }
        db.update("users", cv, "sender = ?", arrayOf(sender))
    }

    fun getAllUsers(filter: String = "", limit: Int = 150): List<UserRecord> {
        val list = mutableListOf<UserRecord>()
        val db = readableDatabase
        val cursor = if (filter.isBlank()) {
            db.rawQuery(
                "SELECT sender, display_name, platform, is_banned, last_seen, msg_count, seen_header, seen_footer, tg_chat_id FROM users ORDER BY last_seen DESC LIMIT ?",
                arrayOf(limit.toString())
            )
        } else {
            val like = "%${filter.trim()}%"
            db.rawQuery(
                "SELECT sender, display_name, platform, is_banned, last_seen, msg_count, seen_header, seen_footer, tg_chat_id FROM users WHERE sender LIKE ? OR display_name LIKE ? OR platform LIKE ? ORDER BY last_seen DESC LIMIT ?",
                arrayOf(like, like, like, limit.toString())
            )
        }
        while (cursor.moveToNext()) {
            val s = cursor.getString(0) ?: ""
            val dn = cursor.getString(1)?.takeIf { it.isNotBlank() } ?: s
            list.add(
                UserRecord(
                    sender = s,
                    displayName = dn,
                    platform = cursor.getString(2) ?: "",
                    isBanned = cursor.getInt(3) == 1,
                    lastSeen = cursor.getLong(4),
                    msgCount = cursor.getInt(5),
                    seenHeader = cursor.getInt(6) == 1,
                    seenFooter = cursor.getInt(7) == 1,
                    tgChatId = cursor.getLong(8)
                )
            )
        }
        cursor.close()
        return list
    }

    fun getTotalUserCount(): Int {
        val c = readableDatabase.rawQuery("SELECT COUNT(*) FROM users", null)
        val count = if (c.moveToFirst()) c.getInt(0) else 0
        c.close()
        return count
    }

    fun getBannedSenders(): List<String> {
        val list = mutableListOf<String>()
        val c = readableDatabase.rawQuery("SELECT sender FROM users WHERE is_banned = 1", null)
        while (c.moveToNext()) list.add(c.getString(0))
        c.close()
        return list
    }

    fun getAllTelegramChatIds(): List<Long> {
        val list = mutableListOf<Long>()
        val c = readableDatabase.rawQuery(
            "SELECT DISTINCT tg_chat_id FROM users WHERE tg_chat_id != 0 AND is_banned = 0",
            null
        )
        while (c.moveToNext()) {
            val id = c.getLong(0)
            if (id != 0L) list.add(id)
        }
        c.close()
        return list
    }

    // ==================== CUSTOM FAQ ====================

    fun addFaq(keywords: String, reply: String) {
        val cv = ContentValues().apply {
            put("keywords", keywords.trim())
            put("reply", reply.trim())
        }
        writableDatabase.insert("faqs", null, cv)
    }

    fun deleteFaq(id: Long) {
        writableDatabase.delete("faqs", "id = ?", arrayOf(id.toString()))
    }

    fun getAllFaqs(): List<FaqRule> {
        val list = mutableListOf<FaqRule>()
        val c = readableDatabase.rawQuery("SELECT id, keywords, reply FROM faqs ORDER BY id DESC", null)
        while (c.moveToNext()) {
            list.add(FaqRule(c.getLong(0), c.getString(1) ?: "", c.getString(2) ?: ""))
        }
        c.close()
        return list
    }

    fun replaceAllFaqs(rules: List<FaqRule>) {
        val db = writableDatabase
        db.beginTransaction()
        try {
            db.delete("faqs", null, null)
            for (r in rules) {
                val cv = ContentValues().apply {
                    put("keywords", r.keywords)
                    put("reply", r.reply)
                }
                db.insert("faqs", null, cv)
            }
            db.setTransactionSuccessful()
        } finally {
            db.endTransaction()
        }
    }

    fun findMatchingFaq(message: String, requireStrictMatch: Boolean): String? {
        val raw = message.trim().lowercase()
        val withoutSlash = raw.removePrefix("/").trim()
        if (withoutSlash.isEmpty()) return null

        val isSlash = raw.startsWith("/")
        for (faq in getAllFaqs()) {
            val keys = faq.keywords.split(",").map { it.trim().lowercase() }.filter { it.isNotEmpty() }
            for (k in keys) {
                if (withoutSlash == k) return faq.reply
                if (isSlash && withoutSlash.contains(k)) return faq.reply
                if (!requireStrictMatch && k.length >= 4 && withoutSlash.contains(k)) return faq.reply
                // On WhatsApp without slash, match multi-word FAQ phrases (e.g. "how to download") safely
                if (requireStrictMatch && k.contains(" ") && raw.contains(k)) return faq.reply
            }
        }
        return null
    }

    // ==================== FORCE JOIN CHANNELS & JOIN REQUESTS ====================

    fun addForceChannel(channelId: String, title: String, inviteLink: String, mode: String) {
        val cv = ContentValues().apply {
            put("channel_id", channelId.trim())
            put("title", title.trim().ifBlank { "Main Channel" })
            put("invite_link", inviteLink.trim())
            put("mode", if (mode == "request") "request" else "direct")
        }
        writableDatabase.insert("force_channels", null, cv)
    }

    fun deleteForceChannel(id: Long) {
        writableDatabase.delete("force_channels", "id = ?", arrayOf(id.toString()))
    }

    fun getAllForceChannels(): List<ForceChannel> {
        val list = mutableListOf<ForceChannel>()
        val c = readableDatabase.rawQuery(
            "SELECT id, channel_id, title, invite_link, mode FROM force_channels ORDER BY id ASC",
            null
        )
        while (c.moveToNext()) {
            list.add(
                ForceChannel(
                    id = c.getLong(0),
                    channelId = c.getString(1) ?: "",
                    title = c.getString(2) ?: "Channel",
                    inviteLink = c.getString(3) ?: "",
                    mode = c.getString(4) ?: "direct"
                )
            )
        }
        c.close()
        return list
    }

    fun replaceAllForceChannels(channels: List<ForceChannel>) {
        val db = writableDatabase
        db.beginTransaction()
        try {
            db.delete("force_channels", null, null)
            for (ch in channels) {
                val cv = ContentValues().apply {
                    put("channel_id", ch.channelId)
                    put("title", ch.title)
                    put("invite_link", ch.inviteLink)
                    put("mode", ch.mode)
                }
                db.insert("force_channels", null, cv)
            }
            db.setTransactionSuccessful()
        } finally {
            db.endTransaction()
        }
    }

    fun recordJoinRequest(userId: Long, channelId: String) {
        val cv = ContentValues().apply {
            put("user_id", userId)
            put("channel_id", channelId.trim())
            put("requested_at", System.currentTimeMillis())
        }
        writableDatabase.insertWithOnConflict("join_requests", null, cv, SQLiteDatabase.CONFLICT_REPLACE)
    }

    fun hasJoinRequest(userId: Long, channelId: String): Boolean {
        val c = readableDatabase.rawQuery(
            "SELECT 1 FROM join_requests WHERE user_id = ? AND channel_id = ?",
            arrayOf(userId.toString(), channelId.trim())
        )
        val ok = c.moveToFirst()
        c.close()
        return ok
    }

    // ==================== NOT-FOUND DEMAND TRACKER ====================

    fun logNotFound(query: String, platform: String) {
        val norm = cleanQuery(query)
        if (norm.length < 2) return
        val db = writableDatabase
        val now = System.currentTimeMillis()
        val c = db.rawQuery("SELECT req_count FROM not_found_logs WHERE query_norm = ?", arrayOf(norm))
        if (c.moveToFirst()) {
            val count = c.getInt(0) + 1
            val cv = ContentValues().apply {
                put("req_count", count)
                put("platform", platform)
                put("last_seen", now)
            }
            db.update("not_found_logs", cv, "query_norm = ?", arrayOf(norm))
        } else {
            val cv = ContentValues().apply {
                put("query_norm", norm)
                put("display_query", query.trim().removePrefix("/").trim())
                put("platform", platform)
                put("req_count", 1)
                put("last_seen", now)
            }
            db.insert("not_found_logs", null, cv)
        }
        c.close()
    }

    fun getNotFoundLogs(limit: Int = 80): List<NotFoundRecord> {
        val list = mutableListOf<NotFoundRecord>()
        val c = readableDatabase.rawQuery(
            "SELECT query_norm, display_query, platform, req_count, last_seen FROM not_found_logs ORDER BY req_count DESC, last_seen DESC LIMIT ?",
            arrayOf(limit.toString())
        )
        while (c.moveToNext()) {
            list.add(
                NotFoundRecord(
                    queryNorm = c.getString(0) ?: "",
                    displayQuery = c.getString(1) ?: "",
                    platform = c.getString(2) ?: "",
                    reqCount = c.getInt(3),
                    lastSeen = c.getLong(4)
                )
            )
        }
        c.close()
        return list
    }

    fun deleteNotFound(queryNorm: String) {
        writableDatabase.delete("not_found_logs", "query_norm = ?", arrayOf(queryNorm))
    }

    fun clearNotFoundLogs() {
        writableDatabase.delete("not_found_logs", null, null)
    }

    fun pruneFoundFromNotFoundLogs() {
        val logs = getNotFoundLogs(200)
        for (log in logs) {
            if (searchMoviesSmart(log.queryNorm, 1).isNotEmpty()) {
                deleteNotFound(log.queryNorm)
            }
        }
    }

    // ==================== BROKEN LINK REPORTS ====================

    fun logBrokenReport(movieId: Long, title: String, link: String, reporter: String) {
        val db = writableDatabase
        val now = System.currentTimeMillis()
        val c = db.rawQuery(
            "SELECT id, report_count FROM broken_reports WHERE link = ? OR (movie_id = ? AND movie_id > 0)",
            arrayOf(link, movieId.toString())
        )
        if (c.moveToFirst()) {
            val id = c.getLong(0)
            val count = c.getInt(1) + 1
            val cv = ContentValues().apply {
                put("report_count", count)
                put("reporter", reporter)
                put("last_reported", now)
            }
            db.update("broken_reports", cv, "id = ?", arrayOf(id.toString()))
        } else {
            val cv = ContentValues().apply {
                put("movie_id", movieId)
                put("title", title)
                put("link", link)
                put("reporter", reporter)
                put("report_count", 1)
                put("last_reported", now)
            }
            db.insert("broken_reports", null, cv)
        }
        c.close()
    }

    fun getBrokenReports(): List<BrokenLinkReport> {
        val list = mutableListOf<BrokenLinkReport>()
        val c = readableDatabase.rawQuery(
            "SELECT id, movie_id, title, link, reporter, report_count, last_reported FROM broken_reports ORDER BY report_count DESC, last_reported DESC",
            null
        )
        while (c.moveToNext()) {
            list.add(
                BrokenLinkReport(
                    id = c.getLong(0),
                    movieId = c.getLong(1),
                    title = c.getString(2) ?: "",
                    link = c.getString(3) ?: "",
                    reporter = c.getString(4) ?: "",
                    reportCount = c.getInt(5),
                    lastReported = c.getLong(6)
                )
            )
        }
        c.close()
        return list
    }

    fun deleteBrokenReport(id: Long) {
        writableDatabase.delete("broken_reports", "id = ?", arrayOf(id.toString()))
    }

    fun clearBrokenReports() {
        writableDatabase.delete("broken_reports", null, null)
    }

    // ==================== DAILY ANALYTICS & TOP SEARCHES ====================

    private fun todayKey(): String {
        return SimpleDateFormat("yyyy-MM-dd", Locale.US).format(Date())
    }

    fun recordReplyAnalytics(platform: String, isNewUser: Boolean) {
        val db = writableDatabase
        val key = todayKey()
        val c = db.rawQuery(
            "SELECT total_replies, new_users, wa_replies, tg_replies FROM analytics_daily WHERE date_key = ?",
            arrayOf(key)
        )
        val isTg = platform.contains("Telegram", ignoreCase = true)
        if (c.moveToFirst()) {
            val total = c.getInt(0) + 1
            val newU = c.getInt(1) + if (isNewUser) 1 else 0
            val wa = c.getInt(2) + if (!isTg) 1 else 0
            val tg = c.getInt(3) + if (isTg) 1 else 0
            val cv = ContentValues().apply {
                put("total_replies", total)
                put("new_users", newU)
                put("wa_replies", wa)
                put("tg_replies", tg)
            }
            db.update("analytics_daily", cv, "date_key = ?", arrayOf(key))
        } else {
            val cv = ContentValues().apply {
                put("date_key", key)
                put("total_replies", 1)
                put("new_users", if (isNewUser) 1 else 0)
                put("wa_replies", if (!isTg) 1 else 0)
                put("tg_replies", if (isTg) 1 else 0)
            }
            db.insert("analytics_daily", null, cv)
        }
        c.close()
    }

    fun getTodayAnalytics(): DailyAnalytics {
        val key = todayKey()
        val c = readableDatabase.rawQuery(
            "SELECT total_replies, new_users, wa_replies, tg_replies FROM analytics_daily WHERE date_key = ?",
            arrayOf(key)
        )
        val res = if (c.moveToFirst()) {
            DailyAnalytics(key, c.getInt(0), c.getInt(1), c.getInt(2), c.getInt(3))
        } else {
            DailyAnalytics(key, 0, 0, 0, 0)
        }
        c.close()
        return res
    }

    fun recordSearchStat(query: String) {
        val norm = cleanQuery(query)
        if (norm.length < 2) return
        val db = writableDatabase
        val now = System.currentTimeMillis()
        val c = db.rawQuery("SELECT search_count FROM search_stats WHERE query_norm = ?", arrayOf(norm))
        if (c.moveToFirst()) {
            val cnt = c.getInt(0) + 1
            val cv = ContentValues().apply {
                put("search_count", cnt)
                put("last_searched", now)
            }
            db.update("search_stats", cv, "query_norm = ?", arrayOf(norm))
        } else {
            val cv = ContentValues().apply {
                put("query_norm", norm)
                put("display_query", norm)
                put("search_count", 1)
                put("last_searched", now)
            }
            db.insert("search_stats", null, cv)
        }
        c.close()
    }

    fun getTopSearches(limit: Int = 5): List<SearchStat> {
        val list = mutableListOf<SearchStat>()
        val c = readableDatabase.rawQuery(
            "SELECT display_query, search_count FROM search_stats ORDER BY search_count DESC, last_searched DESC LIMIT ?",
            arrayOf(limit.toString())
        )
        while (c.moveToNext()) {
            list.add(SearchStat(c.getString(0) ?: "", c.getInt(1)))
        }
        c.close()
        return list
    }
}
