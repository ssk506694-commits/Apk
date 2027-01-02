package com.sohel.autoresponder

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.RemoteInput
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.Bundle
import android.os.PowerManager
import android.service.notification.NotificationListenerService
import android.service.notification.StatusBarNotification
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import java.util.concurrent.ConcurrentHashMap
import kotlin.math.ceil
import kotlin.random.Random

data class QueuedReply(
    val sbn: StatusBarNotification,
    val replyText: String,
    val readyAtMs: Long
)

class WhatsAppListenerService : NotificationListenerService() {

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val lastReplyTime = ConcurrentHashMap<String, Long>()
    private val requestHistory = ConcurrentHashMap<String, MutableList<Long>>()
    private val blockedUntil = ConcurrentHashMap<String, Long>()
    private val replyQueue = Channel<QueuedReply>(Channel.UNLIMITED)

    @Volatile
    private var lastGlobalSendTime = 0L

    override fun onCreate() {
        super.onCreate()
        val prefs = getSharedPreferences("bot_prefs", MODE_PRIVATE)
        if (prefs.getBoolean("bot_enabled", false)) {
            startForegroundNotification()
        }
        startGlobalQueueConsumer()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_STOP_SERVICE -> {
                stopForegroundClean()
                return START_NOT_STICKY
            }
            ACTION_START_SERVICE -> {
                startForegroundNotification()
                return START_STICKY
            }
            else -> {
                val prefs = getSharedPreferences("bot_prefs", MODE_PRIVATE)
                if (prefs.getBoolean("bot_enabled", false)) {
                    startForegroundNotification()
                } else {
                    stopForegroundClean()
                }
            }
        }
        return START_STICKY
    }

    override fun onDestroy() {
        super.onDestroy()
        replyQueue.close()
        scope.cancel()
    }

    private fun startForegroundNotification() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val channelId = "smart_autobot_channel"
            val channel = NotificationChannel(
                channelId,
                "Smart AutoBot Background Service",
                NotificationManager.IMPORTANCE_LOW
            )
            val nm = getSystemService(NotificationManager::class.java)
            nm?.createNotificationChannel(channel)

            val notification = Notification.Builder(this, channelId)
                .setContentTitle("Smart AutoBot Active")
                .setContentText("Listening in background & lock screen")
                .setSmallIcon(R.drawable.ic_bot)
                .setOngoing(true)
                .build()

            try {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
                    startForeground(101, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC)
                } else {
                    startForeground(101, notification)
                }
            } catch (e: Exception) {
                e.printStackTrace()
            }
        }
    }

    private fun stopForegroundClean() {
        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N) {
                stopForeground(STOP_FOREGROUND_REMOVE)
            } else {
                @Suppress("DEPRECATION")
                stopForeground(true)
            }
        } catch (_: Exception) {
        }
    }

    private fun startGlobalQueueConsumer() {
        scope.launch {
            for (item in replyQueue) {
                val pm = getSystemService(Context.POWER_SERVICE) as PowerManager
                val wakeLock = pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "SmartAutoBot::ReplyLock")
                try {
                    val now = System.currentTimeMillis()
                    // Enforce BOTH per-message typing delay AND global anti-ban spacing (2.5s - 3.5s)
                    val globalGap = Random.nextLong(2500L, 3500L)
                    val targetTime = maxOf(item.readyAtMs, lastGlobalSendTime + globalGap)
                    val waitMs = (targetTime - now).coerceAtLeast(0L)

                    wakeLock.acquire(waitMs + 6000L)
                    if (waitMs > 0L) {
                        delay(waitMs)
                    }
                    sendReply(item.sbn, item.replyText)
                    lastGlobalSendTime = System.currentTimeMillis()
                } catch (e: Exception) {
                    e.printStackTrace()
                } finally {
                    if (wakeLock.isHeld) {
                        try {
                            wakeLock.release()
                        } catch (_: Exception) {
                        }
                    }
                }
            }
        }
    }

    override fun onNotificationPosted(sbn: StatusBarNotification) {
        val prefs = getSharedPreferences("bot_prefs", MODE_PRIVATE)
        if (!prefs.getBoolean("bot_enabled", false)) return

        // 1. Skip group summary notifications (major WhatsApp fix)
        if ((sbn.notification.flags and Notification.FLAG_GROUP_SUMMARY) != 0) return

        // 2. Skip notifications that have no RemoteInput reply action
        if (!hasReplyAction(sbn)) return

        val pkg = sbn.packageName
        val platform = when (pkg) {
            "com.whatsapp", "com.whatsapp.w4b" -> {
                if (!prefs.getBoolean("enable_whatsapp", true)) return
                "WhatsApp"
            }
            "org.telegram.messenger", "org.telegram.messenger.web", "org.thunderdog.challegram" -> {
                if (!prefs.getBoolean("enable_telegram", false)) return
                "Telegram App"
            }
            "com.facebook.orca" -> {
                if (!prefs.getBoolean("enable_messenger", false)) return
                "Messenger"
            }
            else -> return
        }

        val extras = sbn.notification.extras
        val isGroup = extras.getBoolean("android.isGroupConversation", false)
        if (platform == "WhatsApp" && isGroup && !prefs.getBoolean("enable_groups", false)) {
            return
        }

        val rawTitle = extras.getCharSequence(Notification.EXTRA_TITLE)?.toString()?.trim() ?: return
        val message = extras.getCharSequence(Notification.EXTRA_TEXT)?.toString()?.trim() ?: return
        if (rawTitle.isEmpty() || message.isEmpty()) return

        // 3. Clean multi-message title like "John (2 messages)" so sessions don't break
        val cleanSender = cleanSenderTitle(rawTitle)

        scope.launch {
            val db = MovieDatabaseHelper.getInstance(applicationContext)
            if (db.isUserBanned(cleanSender)) return@launch

            val now = System.currentTimeMillis()
            if ((blockedUntil[cleanSender] ?: 0L) > now) return@launch

            // Pre-check cooldown before processing
            if (now - (lastReplyTime[cleanSender] ?: 0L) < 2500L) return@launch

            // Process message through shared BotEngine (logs user ONLY if valid bot interaction)
            val botReply = BotEngine.processMessage(
                context = applicationContext,
                senderKey = cleanSender,
                displayName = cleanSender,
                platform = platform,
                message = message,
                tgChatId = 0L,
                allowDirectSearch = false,
                isTelegramFormat = false
            ) ?: return@launch

            // Anti-spam burst check (> 8 bot requests in 30 seconds -> 5 min cooldown)
            val history = requestHistory.getOrPut(cleanSender) { mutableListOf() }
            synchronized(history) {
                history.removeAll { now - it > 30_000L }
                history.add(now)
                if (history.size > 8) {
                    blockedUntil[cleanSender] = now + 5 * 60_000L
                    return@launch
                }
            }

            lastReplyTime[cleanSender] = now

            val wps = prefs.getFloat("words_per_sec", 5.0f).coerceAtLeast(1.0f)
            val minDelaySec = prefs.getInt("min_delay_sec", 2).coerceAtLeast(1)
            val wordCount = botReply.text.split(Regex("\\s+")).count { it.isNotBlank() }
            val calcSec = ceil(wordCount / wps.toDouble()).toLong().coerceAtMost(45L)
            val jitterMs = Random.nextLong(250L, 950L)
            val totalDelayMs = (maxOf(minDelaySec.toLong(), calcSec) * 1000L) + jitterMs

            replyQueue.trySend(
                QueuedReply(
                    sbn = sbn,
                    replyText = botReply.text,
                    readyAtMs = System.currentTimeMillis() + totalDelayMs
                )
            )
        }
    }

    private fun hasReplyAction(sbn: StatusBarNotification): Boolean {
        val actions = sbn.notification.actions ?: return false
        return actions.any { !it.remoteInputs.isNullOrEmpty() }
    }

    private fun cleanSenderTitle(raw: String): String {
        return raw.replace(Regex("\\s*\\(\\d+\\s+[^)]+\\)$"), "").trim().ifBlank { raw }
    }

    private fun sendReply(sbn: StatusBarNotification, text: String) {
        val actions = sbn.notification.actions ?: return
        for (action in actions) {
            val remoteInputs = action.remoteInputs ?: continue
            if (remoteInputs.isEmpty()) continue
            val intent = Intent()
            val bundle = Bundle()
            for (input in remoteInputs) {
                bundle.putCharSequence(input.resultKey, text)
            }
            RemoteInput.addResultsToIntent(remoteInputs, intent, bundle)
            try {
                action.actionIntent.send(this, 0, intent)
                break
            } catch (e: Exception) {
                e.printStackTrace()
            }
        }
    }

    companion object {
        const val ACTION_START_SERVICE = "com.sohel.autoresponder.ACTION_START_WA"
        const val ACTION_STOP_SERVICE = "com.sohel.autoresponder.ACTION_STOP_WA"

        fun processUserMessage(context: Context, sender: String, message: String): String? {
            return BotEngine.processMessage(
                context = context,
                senderKey = sender,
                displayName = sender,
                platform = "Test",
                message = message,
                allowDirectSearch = false,
                isTelegramFormat = false
            )?.text
        }
    }
}
