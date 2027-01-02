package com.sohel.autoresponder

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import org.json.JSONArray
import org.json.JSONObject
import java.util.concurrent.ConcurrentHashMap

class TelegramBotService : Service() {

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private var pollingJob: Job? = null
    private val pendingQueries = ConcurrentHashMap<Long, String>()

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_STOP_TG_BOT) {
            stopBotClean()
            return START_NOT_STICKY
        }

        val prefs = getSharedPreferences("bot_prefs", MODE_PRIVATE)
        val token = prefs.getString("tg_bot_token", "")?.trim() ?: ""
        val enabled = prefs.getBoolean("tg_bot_enabled", false)

        if (!enabled || token.isBlank()) {
            stopBotClean()
            return START_NOT_STICKY
        }

        startForegroundNotification("Starting Telegram Bot...")
        startPollingLoop(token)
        return START_STICKY
    }

    override fun onDestroy() {
        super.onDestroy()
        isRunning = false
        liveStatus = "Stopped"
        pollingJob?.cancel()
        scope.cancel()
    }

    private fun stopBotClean() {
        isRunning = false
        liveStatus = "Stopped"
        pollingJob?.cancel()
        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N) {
                stopForeground(STOP_FOREGROUND_REMOVE)
            } else {
                @Suppress("DEPRECATION")
                stopForeground(true)
            }
        } catch (_: Exception) {
        }
        stopSelf()
    }

    private fun startForegroundNotification(statusText: String) {
        liveStatus = statusText
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val channelId = "smart_autobot_tg_channel"
            val channel = NotificationChannel(
                channelId,
                "Smart AutoBot Telegram Engine",
                NotificationManager.IMPORTANCE_LOW
            )
            val nm = getSystemService(NotificationManager::class.java)
            nm?.createNotificationChannel(channel)

            val notification = Notification.Builder(this, channelId)
                .setContentTitle("Telegram Movie Bot")
                .setContentText(statusText)
                .setSmallIcon(R.drawable.ic_bot)
                .setOngoing(true)
                .build()

            try {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
                    startForeground(102, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC)
                } else {
                    startForeground(102, notification)
                }
            } catch (e: Exception) {
                e.printStackTrace()
            }
        }
    }

    private fun startPollingLoop(token: String) {
        pollingJob?.cancel()
        isRunning = true

        pollingJob = scope.launch {
            val me = TelegramApiClient.getMe(token)
            val botUsername = me?.optJSONObject("result")?.optString("username", "") ?: ""
            if (botUsername.isNotBlank()) {
                startForegroundNotification("Running as @$botUsername")
            } else {
                startForegroundNotification("Running (reconnecting...)")
            }

            val prefs = getSharedPreferences("bot_prefs", MODE_PRIVATE)
            var offset = prefs.getLong("tg_last_offset", 0L)
            var backoffMs = 2000L

            while (isActive && prefs.getBoolean("tg_bot_enabled", false)) {
                val activeToken = prefs.getString("tg_bot_token", "")?.trim() ?: ""
                if (activeToken.isBlank()) break

                val updates = TelegramApiClient.getUpdates(activeToken, offset, timeoutSec = 25)
                if (updates == null) {
                    delay(backoffMs)
                    backoffMs = (backoffMs * 2).coerceAtMost(15000L)
                    continue
                }
                backoffMs = 2000L

                for (i in 0 until updates.length()) {
                    val upd = updates.optJSONObject(i) ?: continue
                    val updateId = upd.optLong("update_id", 0L)
                    if (updateId >= offset) {
                        offset = updateId + 1
                        prefs.edit().putLong("tg_last_offset", offset).apply()
                    }
                    launch {
                        try {
                            handleUpdate(activeToken, upd)
                        } catch (e: Exception) {
                            e.printStackTrace()
                        }
                    }
                }
            }
            isRunning = false
            liveStatus = "Stopped"
        }
    }

    private suspend fun handleUpdate(token: String, upd: JSONObject) {
        val db = MovieDatabaseHelper.getInstance(applicationContext)

        // 1. Handle Request-to-Join events (saves verification immediately even before admin approval!)
        val joinReq = upd.optJSONObject("chat_join_request")
        if (joinReq != null) {
            val chatId = joinReq.optJSONObject("chat")?.optLong("id", 0L) ?: 0L
            val userId = joinReq.optJSONObject("from")?.optLong("id", 0L) ?: 0L
            if (chatId != 0L && userId != 0L) {
                db.recordJoinRequest(userId, chatId.toString())
            }
            return
        }

        // 2. Handle Inline Button Callbacks
        val cb = upd.optJSONObject("callback_query")
        if (cb != null) {
            handleCallback(token, cb)
            return
        }

        // 3. Handle Text Messages
        val msg = upd.optJSONObject("message") ?: return
        val text = msg.optString("text", "").trim()
        if (text.isEmpty()) return

        val chat = msg.optJSONObject("chat") ?: return
        val chatId = chat.optLong("id", 0L)
        val chatType = chat.optString("type", "private")
        val from = msg.optJSONObject("from") ?: return
        val userId = from.optLong("id", 0L)
        if (chatId == 0L || userId == 0L) return

        val firstName = from.optString("first_name", "")
        val lastName = from.optString("last_name", "")
        val username = from.optString("username", "")
        val displayName = buildString {
            append(firstName)
            if (lastName.isNotBlank()) append(" ").append(lastName)
            if (username.isNotBlank()) append(" (@$username)")
        }.trim().ifBlank { "TG User $userId" }

        val senderKey = "tg_$userId"
        if (db.isUserBanned(senderKey)) return

        val prefs = getSharedPreferences("bot_prefs", MODE_PRIVATE)

        // /start command
        if (text.equals("/start", ignoreCase = true) || text.startsWith("/start ", ignoreCase = true)) {
            val isNew = db.logOrUpdateUser(senderKey, displayName, "Telegram Bot", chatId)
            db.recordReplyAnalytics("Telegram Bot", isNew)

            val defaultWelcome = "👋 Welcome to Movie Bot!\n\n🎬 Just type any movie name to search (no / needed).\n🆕 Send /latest for last 10 added movies.\n🎲 Send /random for a random suggestion."
            val customStart = prefs.getString("tg_start_msg", "")?.trim().orEmpty().ifBlank { defaultWelcome }
            val decorated = BotEngine.decorateHeaderFooter(applicationContext, senderKey, customStart)
            TelegramApiClient.sendMessage(token, chatId, decorated)
            return
        }

        // In groups, only respond to / commands
        val directAllowed = (chatType == "private") && prefs.getBoolean("tg_direct_search", true)
        if (chatType != "private" && !text.startsWith("/")) return

        // Multi-Channel Force Join / Request-to-Join Check
        val missingChannels = checkMissingForceChannels(token, userId)
        if (missingChannels.isNotEmpty()) {
            db.logOrUpdateUser(senderKey, displayName, "Telegram Bot", chatId)
            pendingQueries[userId] = text
            sendForceJoinPrompt(token, chatId, missingChannels)
            return
        }

        deliverSearchOrCommand(token, chatId, userId, senderKey, displayName, text, directAllowed)
    }

    private suspend fun handleCallback(token: String, cb: JSONObject) {
        val cbId = cb.optString("id", "")
        val data = cb.optString("data", "")
        val from = cb.optJSONObject("from") ?: return
        val userId = from.optLong("id", 0L)
        val msg = cb.optJSONObject("message")
        val chatId = msg?.optJSONObject("chat")?.optLong("id", 0L) ?: userId
        val messageId = msg?.optLong("message_id", 0L) ?: 0L

        val firstName = from.optString("first_name", "")
        val username = from.optString("username", "")
        val displayName = buildString {
            append(firstName)
            if (username.isNotBlank()) append(" (@$username)")
        }.trim().ifBlank { "TG User $userId" }

        val senderKey = "tg_$userId"
        val db = MovieDatabaseHelper.getInstance(applicationContext)
        if (db.isUserBanned(senderKey)) {
            TelegramApiClient.answerCallbackQuery(token, cbId, "Access restricted.")
            return
        }

        when {
            data == "chk_join" -> {
                val missing = checkMissingForceChannels(token, userId)
                if (missing.isEmpty()) {
                    TelegramApiClient.answerCallbackQuery(token, cbId, "✅ Verified! Fetching your request...")
                    if (messageId > 0L) {
                        TelegramApiClient.deleteMessage(token, chatId, messageId)
                    }
                    val pending = pendingQueries.remove(userId)
                    if (!pending.isNullOrBlank()) {
                        val prefs = getSharedPreferences("bot_prefs", MODE_PRIVATE)
                        deliverSearchOrCommand(
                            token,
                            chatId,
                            userId,
                            senderKey,
                            displayName,
                            pending,
                            prefs.getBoolean("tg_direct_search", true)
                        )
                    } else {
                        TelegramApiClient.sendMessage(
                            token,
                            chatId,
                            "✅ Verified! Now type any movie name or send /latest."
                        )
                    }
                } else {
                    TelegramApiClient.answerCallbackQuery(
                        token,
                        cbId,
                        "⚠️ Please join/request all required channels first!",
                        showAlert = true
                    )
                }
            }

            data == "pg:next" || data == "pg:prev" -> {
                val session = BotEngine.getSession(senderKey)
                if (session == null) {
                    TelegramApiClient.answerCallbackQuery(token, cbId, "Session expired. Search again.")
                    return
                }
                val maxPage = (session.results.size - 1) / BotEngine.PAGE_SIZE
                if (data == "pg:next" && session.page < maxPage) {
                    session.page++
                } else if (data == "pg:prev" && session.page > 0) {
                    session.page--
                }
                session.lastActive = System.currentTimeMillis()
                TelegramApiClient.answerCallbackQuery(token, cbId)

                val text = BotEngine.formatResultList(session, isTelegramFormat = true)
                val markup = buildResultKeyboard(session)
                if (messageId > 0L) {
                    TelegramApiClient.editMessageText(token, chatId, messageId, text, markup)
                } else {
                    TelegramApiClient.sendMessage(token, chatId, text, markup)
                }
            }

            data.startsWith("sel:") -> {
                val idx = data.removePrefix("sel:").toIntOrNull()
                val session = BotEngine.getSession(senderKey)
                if (session == null || idx == null || idx !in session.results.indices) {
                    TelegramApiClient.answerCallbackQuery(token, cbId, "Session expired. Please search again.")
                    return
                }
                session.lastActive = System.currentTimeMillis()
                val chosen = session.results[idx]
                TelegramApiClient.answerCallbackQuery(token, cbId, "Sending ${chosen.title}...")

                val isNew = db.logOrUpdateUser(senderKey, displayName, "Telegram Bot", chatId)
                db.recordReplyAnalytics("Telegram Bot", isNew)

                sendMovieDelivery(token, chatId, senderKey, chosen)
            }

            data.startsWith("rep:") -> {
                val movieId = data.removePrefix("rep:").toLongOrNull() ?: 0L
                val movie = db.getMovieById(movieId)
                val title = movie?.title ?: "Movie #$movieId"
                val link = movie?.link ?: "Unknown Link"
                db.logBrokenReport(movieId, title, link, displayName)

                TelegramApiClient.answerCallbackQuery(
                    token,
                    cbId,
                    "✅ Broken link reported! Admin has been notified.",
                    showAlert = true
                )

                // Replace button with Reported badge
                if (messageId > 0L && msg != null) {
                    val originalText = msg.optString("text", "")
                    if (originalText.isNotBlank()) {
                        val doneMarkup = JSONObject().apply {
                            put(
                                "inline_keyboard",
                                JSONArray().put(
                                    JSONArray().put(
                                        JSONObject().apply {
                                            put("text", "✅ Link Reported to Admin")
                                            put("callback_data", "rep_done")
                                        }
                                    )
                                )
                            )
                        }
                        TelegramApiClient.editMessageText(token, chatId, messageId, originalText, doneMarkup)
                    }
                }

                // Notify Admin Telegram ID if configured
                val prefs = getSharedPreferences("bot_prefs", MODE_PRIVATE)
                val adminId = prefs.getString("tg_admin_id", "")?.trim()?.toLongOrNull()
                if (adminId != null && adminId != 0L) {
                    val alert = "⚠️ Broken Link Report\n\n🎬 Movie: $title\n🔗 Link: $link\n👤 Reported by: $displayName ($userId)"
                    TelegramApiClient.sendMessage(token, adminId, alert)
                }
            }

            data == "rep_done" -> {
                TelegramApiClient.answerCallbackQuery(token, cbId, "Already reported. Thank you!")
            }
        }
    }

    private suspend fun deliverSearchOrCommand(
        token: String,
        chatId: Long,
        userId: Long,
        senderKey: String,
        displayName: String,
        text: String,
        directAllowed: Boolean
    ) {
        val reply = BotEngine.processMessage(
            context = applicationContext,
            senderKey = senderKey,
            displayName = displayName,
            platform = "Telegram Bot",
            message = text,
            tgChatId = chatId,
            allowDirectSearch = directAllowed,
            isTelegramFormat = true
        ) ?: return

        when {
            reply.isMovieDelivery && reply.singleItem != null -> {
                sendMovieDelivery(token, chatId, senderKey, reply.singleItem, preformattedText = reply.text)
            }
            reply.isList && reply.session != null -> {
                val markup = buildResultKeyboard(reply.session)
                TelegramApiClient.sendMessage(token, chatId, reply.text, markup)
            }
            else -> {
                TelegramApiClient.sendMessage(token, chatId, reply.text)
            }
        }
    }

    private suspend fun sendMovieDelivery(
        token: String,
        chatId: Long,
        senderKey: String,
        movie: MovieItem,
        preformattedText: String? = null
    ) {
        val prefs = getSharedPreferences("bot_prefs", MODE_PRIVATE)
        val autoDel = prefs.getBoolean("tg_auto_delete_enabled", false)
        val autoDelMin = prefs.getInt("tg_auto_delete_min", 5).coerceAtLeast(1)

        val baseText = preformattedText ?: BotEngine.decorateHeaderFooter(
            applicationContext,
            senderKey,
            BotEngine.formatSingleItem(movie)
        )

        val finalText = if (autoDel) {
            "$baseText\n\n⏳ Auto-deletes in $autoDelMin min (save or forward now)."
        } else {
            baseText
        }

        val markup = JSONObject().apply {
            val row = JSONArray().put(
                JSONObject().apply {
                    put("text", "⚠️ Report Broken Link")
                    put("callback_data", "rep:${movie.id}")
                }
            )
            put("inline_keyboard", JSONArray().put(row))
        }

        val sentMsgId = TelegramApiClient.sendMessage(token, chatId, finalText, markup)
        if (autoDel && sentMsgId != null) {
            scope.launch {
                delay(autoDelMin * 60_000L)
                TelegramApiClient.deleteMessage(token, chatId, sentMsgId)
            }
        }
    }

    private fun buildResultKeyboard(session: UserSession): JSONObject {
        val start = session.page * BotEngine.PAGE_SIZE
        val end = minOf(start + BotEngine.PAGE_SIZE, session.results.size)
        val rows = JSONArray()

        var currentRow = JSONArray()
        for (i in start until end) {
            val btn = JSONObject().apply {
                put("text", "🎬 ${i + 1}")
                put("callback_data", "sel:$i")
            }
            currentRow.put(btn)
            if (currentRow.length() == 3) {
                rows.put(currentRow)
                currentRow = JSONArray()
            }
        }
        if (currentRow.length() > 0) {
            rows.put(currentRow)
        }

        val navRow = JSONArray()
        if (session.page > 0) {
            navRow.put(JSONObject().apply {
                put("text", "⬅️ Prev")
                put("callback_data", "pg:prev")
            })
        }
        if (end < session.results.size) {
            navRow.put(JSONObject().apply {
                put("text", "Next ➡️")
                put("callback_data", "pg:next")
            })
        }
        if (navRow.length() > 0) {
            rows.put(navRow)
        }

        return JSONObject().apply { put("inline_keyboard", rows) }
    }

    private suspend fun checkMissingForceChannels(token: String, userId: Long): List<ForceChannel> {
        val db = MovieDatabaseHelper.getInstance(applicationContext)
        val channels = db.getAllForceChannels()
        if (channels.isEmpty()) return emptyList()

        val missing = mutableListOf<ForceChannel>()
        for (ch in channels) {
            val ok = if (ch.mode == "request") {
                db.hasJoinRequest(userId, ch.channelId) ||
                    TelegramApiClient.isChatMember(token, ch.channelId, userId)
            } else {
                TelegramApiClient.isChatMember(token, ch.channelId, userId)
            }
            if (!ok) {
                missing.add(ch)
            }
        }
        return missing
    }

    private suspend fun sendForceJoinPrompt(
        token: String,
        chatId: Long,
        missingChannels: List<ForceChannel>
    ) {
        val rows = JSONArray()
        for (ch in missingChannels) {
            val label = if (ch.mode == "request") {
                "📩 Request to Join: ${ch.title}"
            } else {
                "📢 Join Channel: ${ch.title}"
            }
            if (ch.inviteLink.startsWith("http", ignoreCase = true)) {
                rows.put(
                    JSONArray().put(
                        JSONObject().apply {
                            put("text", label)
                            put("url", ch.inviteLink)
                        }
                    )
                )
            }
        }

        rows.put(
            JSONArray().put(
                JSONObject().apply {
                    put("text", "✅ I Joined / Try Again")
                    put("callback_data", "chk_join")
                }
            )
        )

        val text = buildString {
            append("🔒 Access Locked!\n\n")
            append("Please join our channel(s) below to unlock instant movie links, then tap 'I Joined / Try Again'.")
        }
        val markup = JSONObject().apply { put("inline_keyboard", rows) }
        TelegramApiClient.sendMessage(token, chatId, text, markup)
    }

    companion object {
        const val ACTION_START_TG_BOT = "com.sohel.autoresponder.ACTION_START_TG_BOT"
        const val ACTION_STOP_TG_BOT = "com.sohel.autoresponder.ACTION_STOP_TG_BOT"

        @Volatile
        var isRunning: Boolean = false

        @Volatile
        var liveStatus: String = "Stopped"

        suspend fun sendBroadcast(
            context: Context,
            message: String,
            onProgress: (sent: Int, failed: Int, total: Int) -> Unit
        ): Triple<Int, Int, Int> {
            val prefs = context.getSharedPreferences("bot_prefs", Context.MODE_PRIVATE)
            val token = prefs.getString("tg_bot_token", "")?.trim() ?: ""
            if (token.isBlank()) return Triple(0, 0, 0)

            val db = MovieDatabaseHelper.getInstance(context)
            val chatIds = db.getAllTelegramChatIds()
            var sent = 0
            var failed = 0
            val total = chatIds.size

            for (cid in chatIds) {
                val res = TelegramApiClient.sendMessage(token, cid, message, disablePreview = false)
                if (res != null) sent++ else failed++
                onProgress(sent, failed, total)
                // Extra gentle pacing for bulk broadcast to prevent FloodWait
                delay(140L)
            }
            return Triple(sent, failed, total)
        }
    }
}
