package com.sohel.autoresponder

import android.content.Context
import java.util.concurrent.ConcurrentHashMap

data class UserSession(
    val query: String,
    val results: List<MovieItem>,
    var page: Int = 0,
    var lastActive: Long = System.currentTimeMillis()
)

data class BotReply(
    val text: String,
    val session: UserSession? = null,
    val singleItem: MovieItem? = null,
    val isList: Boolean = false,
    val isMovieDelivery: Boolean = false
)

object BotEngine {

    const val PAGE_SIZE = 6
    const val SESSION_TIMEOUT_MS = 10 * 60_000L

    val userSessions = ConcurrentHashMap<String, UserSession>()

    private val TG_IGNORE_WORDS = setOf(
        "hi", "hello", "hey", "hii", "hiii", "ok", "okay", "k", "kk",
        "thanks", "thank you", "thx", "ty", "bye", "gm", "gn",
        "good morning", "good night", "hmm", "hmmm", "yes", "no",
        "ha", "haan", "na", "nahi", "nice", "good", "wow", "lol"
    )

    fun hasActiveSession(senderKey: String): Boolean {
        val s = userSessions[senderKey] ?: return false
        return (System.currentTimeMillis() - s.lastActive) < SESSION_TIMEOUT_MS
    }

    fun getSession(senderKey: String): UserSession? {
        val s = userSessions[senderKey] ?: return null
        if (System.currentTimeMillis() - s.lastActive >= SESSION_TIMEOUT_MS) {
            userSessions.remove(senderKey)
            return null
        }
        return s
    }

    fun processMessage(
        context: Context,
        senderKey: String,
        displayName: String,
        platform: String,
        message: String,
        tgChatId: Long = 0L,
        allowDirectSearch: Boolean = false,
        isTelegramFormat: Boolean = false
    ): BotReply? {
        val trimmed = message.trim()
        if (trimmed.isEmpty()) return null

        val lower = trimmed.lowercase()
        val prefs = context.getSharedPreferences("bot_prefs", Context.MODE_PRIVATE)
        val db = MovieDatabaseHelper.getInstance(context)

        if (db.isUserBanned(senderKey)) return null

        if (trimmed.equals("/fetch", ignoreCase = true)) {
            val isNew = db.logOrUpdateUser(senderKey, displayName, platform, tgChatId)
            db.recordReplyAnalytics(platform, isNew)
            return BotReply(
                decorateHeaderFooter(
                    context,
                    senderKey,
                    "🔄 Sheet sync runs automatically from the app (every 6 hours)."
                )
            )
        }

        val session = getSession(senderKey)

        // Pagination & Numeric Selection
        if (session != null && (lower == "next" || lower == "n" || lower == "more")) {
            val maxPage = (session.results.size - 1) / PAGE_SIZE
            session.lastActive = System.currentTimeMillis()
            val isNew = db.logOrUpdateUser(senderKey, displayName, platform, tgChatId)
            db.recordReplyAnalytics(platform, isNew)
            return if (session.page < maxPage) {
                session.page++
                BotReply(
                    text = formatResultList(session, isTelegramFormat),
                    session = session,
                    isList = true
                )
            } else {
                BotReply("You are already on the last page.", session = session, isList = true)
            }
        }

        if (session != null && (lower == "prev" || lower == "back" || lower == "b")) {
            session.lastActive = System.currentTimeMillis()
            val isNew = db.logOrUpdateUser(senderKey, displayName, platform, tgChatId)
            db.recordReplyAnalytics(platform, isNew)
            return if (session.page > 0) {
                session.page--
                BotReply(
                    text = formatResultList(session, isTelegramFormat),
                    session = session,
                    isList = true
                )
            } else {
                BotReply("You are already on page 1.", session = session, isList = true)
            }
        }

        val num = trimmed.toIntOrNull()
        if (session != null && num != null) {
            session.lastActive = System.currentTimeMillis()
            val isNew = db.logOrUpdateUser(senderKey, displayName, platform, tgChatId)
            db.recordReplyAnalytics(platform, isNew)
            val idx = num - 1
            return if (idx in session.results.indices) {
                val chosen = session.results[idx]
                BotReply(
                    text = decorateHeaderFooter(context, senderKey, formatSingleItem(chosen)),
                    singleItem = chosen,
                    isMovieDelivery = true
                )
            } else {
                BotReply("Please reply with a valid number between 1 and ${session.results.size}.")
            }
        }

        // /latest works on BOTH WhatsApp & Telegram
        if (lower == "/latest" || (allowDirectSearch && lower == "latest")) {
            val isNew = db.logOrUpdateUser(senderKey, displayName, platform, tgChatId)
            db.recordReplyAnalytics(platform, isNew)
            val latest = db.getLatestMovies(10)
            if (latest.isEmpty()) {
                return BotReply(
                    decorateHeaderFooter(context, senderKey, "📭 Movie database is empty right now.")
                )
            }
            val newSession = UserSession("Latest 10 Additions", latest, 0, System.currentTimeMillis())
            userSessions[senderKey] = newSession
            return BotReply(
                text = decorateHeaderFooter(
                    context,
                    senderKey,
                    formatResultList(newSession, isTelegramFormat)
                ),
                session = newSession,
                isList = true
            )
        }

        // /random works on BOTH WhatsApp & Telegram
        if (lower == "/random" || (allowDirectSearch && lower == "random")) {
            val isNew = db.logOrUpdateUser(senderKey, displayName, platform, tgChatId)
            db.recordReplyAnalytics(platform, isNew)
            val rand = db.getRandomMovie()
                ?: return BotReply(
                    decorateHeaderFooter(context, senderKey, "📭 Movie database is empty right now.")
                )
            return BotReply(
                text = decorateHeaderFooter(
                    context,
                    senderKey,
                    "🎲 *Random Pick for You!*\n\n${formatSingleItem(rand)}"
                ),
                singleItem = rand,
                isMovieDelivery = true
            )
        }

        // Custom FAQ Check (works on WhatsApp & Telegram)
        if (prefs.getBoolean("faq_enabled", true)) {
            val faqReply = db.findMatchingFaq(trimmed, requireStrictMatch = !allowDirectSearch)
            if (faqReply != null) {
                val isNew = db.logOrUpdateUser(senderKey, displayName, platform, tgChatId)
                db.recordReplyAnalytics(platform, isNew)
                return BotReply(decorateHeaderFooter(context, senderKey, faqReply))
            }
        }

        // Command vs Direct Search Gate
        val isCommand = trimmed.startsWith("/")
        if (!isCommand && !allowDirectSearch) {
            return null
        }
        if (!isCommand && allowDirectSearch) {
            if (lower.length < 2 || lower in TG_IGNORE_WORDS) return null
        }

        val rawQuery = trimmed.removePrefix("/").trim()
        if (rawQuery.isEmpty()) return null

        val cleanedQuery = MovieDatabaseHelper.cleanQuery(rawQuery)
        if (cleanedQuery.isEmpty()) return null

        // Log bot user & analytics
        val isNew = db.logOrUpdateUser(senderKey, displayName, platform, tgChatId)
        db.recordReplyAnalytics(platform, isNew)
        db.recordSearchStat(cleanedQuery)

        val matches = db.searchMoviesSmart(cleanedQuery, 30)
        if (matches.isEmpty()) {
            db.logNotFound(cleanedQuery, platform)
            val notFound = listOf(
                "🔍 No match found for '$cleanedQuery'\n━━━━━━━━━━━━━━━━━━━━\nTry a shorter keyword like /avatar or /latest",
                "❌ Couldn't find '$cleanedQuery'\nPlease check the spelling or try /latest.",
                "😕 Sorry, no results for '$cleanedQuery'. Try typing just one main word."
            )
            return BotReply(decorateHeaderFooter(context, senderKey, notFound.random()))
        }

        if (matches.size == 1) {
            val single = matches[0]
            return BotReply(
                text = decorateHeaderFooter(context, senderKey, formatSingleItem(single)),
                singleItem = single,
                isMovieDelivery = true
            )
        }

        val newSession = UserSession(cleanedQuery, matches, 0, System.currentTimeMillis())
        userSessions[senderKey] = newSession
        return BotReply(
            text = decorateHeaderFooter(
                context,
                senderKey,
                formatResultList(newSession, isTelegramFormat)
            ),
            session = newSession,
            isList = true
        )
    }

    fun decorateHeaderFooter(context: Context, senderKey: String, body: String): String {
        val prefs = context.getSharedPreferences("bot_prefs", Context.MODE_PRIVATE)
        val db = MovieDatabaseHelper.getInstance(context)

        var headerToAdd = ""
        if (prefs.getBoolean("header_enabled", false)) {
            val hText = prefs.getString("header_text", "")?.trim() ?: ""
            if (hText.isNotEmpty()) {
                val onceOnly = prefs.getBoolean("header_once_only", false)
                if (!onceOnly) {
                    headerToAdd = hText
                } else if (!db.hasSeenHeader(senderKey)) {
                    headerToAdd = hText
                    db.markHeaderSeen(senderKey)
                }
            }
        }

        var footerToAdd = ""
        if (prefs.getBoolean("footer_enabled", false)) {
            val fText = prefs.getString("footer_text", "")?.trim() ?: ""
            if (fText.isNotEmpty()) {
                val onceOnly = prefs.getBoolean("footer_once_only", false)
                if (!onceOnly) {
                    footerToAdd = fText
                } else if (!db.hasSeenFooter(senderKey)) {
                    footerToAdd = fText
                    db.markFooterSeen(senderKey)
                }
            }
        }

        val sb = StringBuilder()
        if (headerToAdd.isNotEmpty()) {
            sb.append(headerToAdd).append("\n\n")
        }
        sb.append(body)
        if (footerToAdd.isNotEmpty()) {
            sb.append("\n\n").append(footerToAdd)
        }
        return sb.toString().trim()
    }

    fun formatResultList(session: UserSession, isTelegramFormat: Boolean = false): String {
        val start = session.page * PAGE_SIZE
        val end = minOf(start + PAGE_SIZE, session.results.size)
        val totalPages = ((session.results.size - 1) / PAGE_SIZE) + 1

        val headers = listOf(
            "🔍 *Search Results:* '${session.query}'",
            "🎬 *Found Matches:* '${session.query}'",
            "✨ *Top Picks for:* '${session.query}'",
            "🍿 *Movie List:* '${session.query}'"
        )

        val dividers = listOf(
            "━━━━━━━━━━━━━━━━━━━━",
            "────────────────────",
            "════════════════════"
        )
        val div = dividers.random()

        val sb = StringBuilder()
        sb.append(headers.random()).append("\n")
        if (totalPages > 1) {
            sb.append("📄 _Page ${session.page + 1} of ${totalPages}_\n")
        }
        sb.append(div).append("\n")

        val icons = listOf("🎥", "🎞️", "🎬", "📽️")
        val rowIcon = icons.random()
        for (i in start until end) {
            val item = session.results[i]
            val sizeStr = if (item.size.isNotBlank()) " _(${item.size})_" else ""
            sb.append("${i + 1}. $rowIcon _${item.title}_$sizeStr\n")
        }

        sb.append(div).append("\n")
        if (isTelegramFormat) {
            sb.append("👇 Tap a number button below to get the link instantly.")
        } else {
            val footers = listOf(
                "👉 Reply with a number *(${start + 1}-$end)* to get the link.",
                "📩 Send the number *(${start + 1}-$end)* for instant download link.",
                "⚡ Type a number from *${start + 1}* to *$end* to unlock the file."
            )
            sb.append(footers.random())
            if (end < session.results.size) {
                sb.append("\n➡️ Type *next* for more results.")
            }
            if (session.page > 0) {
                sb.append("\n⬅️ Type *prev* for previous page.")
            }
        }
        return sb.toString().trim()
    }

    fun formatSingleItem(item: MovieItem): String {
        val sizeLine = if (item.size.isNotBlank()) item.size else "N/A"
        val templates = listOf(
            "🎬 *${item.title}*\n━━━━━━━━━━━━━━━━━━━━\n📦 *Size:* $sizeLine\n▶️ *Play & Download Link:*\n${item.link}\n━━━━━━━━━━━━━━━━━━━━\n🍿 _Enjoy the show!_",
            "⭐ *${item.title}*\n════════════════════\n📦 *Size:* $sizeLine\n⬇️ *Play & Download Link:*\n${item.link}\n════════════════════\n✨ _Happy Watching!_",
            "🎟️ *${item.title}*\n────────────────────\n💾 *File Size:* $sizeLine\n🔗 *Watch / Download:*\n${item.link}\n────────────────────\n🔥 _Grab your popcorn!_",
            "🚀 *${item.title}*\n━━━━━━━━━━━━━━━━━━━━\n📂 *Size:* $sizeLine\n▶️ *Direct Link:*\n${item.link}\n━━━━━━━━━━━━━━━━━━━━\n🎉 _Stream & enjoy anytime!_",
            "💎 *${item.title}*\n────────────────────\n📦 *Size:* $sizeLine\n🌐 *Play & Download:*\n${item.link}\n────────────────────\n🍿 _Thanks for requesting!_",
            "🎞️ *${item.title}*\n════════════════════\n🗂️ *Size:* $sizeLine\n📥 *Download Link:*\n${item.link}\n════════════════════\n🌟 _Hope you like it!_",
            "👑 *${item.title}*\n━━━━━━━━━━━━━━━━━━━━\n📦 *Size:* $sizeLine\n▶️ *Play & Download Link:*\n${item.link}\n━━━━━━━━━━━━━━━━━━━━\n🙌 _Have a great time watching!_",
            "✨ *${item.title}*\n────────────────────\n📦 *Size:* $sizeLine\n🔗 *Play & Download Link:*\n${item.link}\n────────────────────\n🎬 _Sit back & enjoy the movie!_"
        )
        return templates.random()
    }
}
