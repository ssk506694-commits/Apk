package com.sohel.autoresponder

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.os.Build

class BootReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val action = intent.action ?: return
        if (action == Intent.ACTION_BOOT_COMPLETED || action == "android.intent.action.QUICKBOOT_POWERON") {
            val prefs = context.getSharedPreferences("bot_prefs", Context.MODE_PRIVATE)
            if (!prefs.getBoolean("auto_start", true)) return

            if (prefs.getBoolean("bot_enabled", false)) {
                val waIntent = Intent(context, WhatsAppListenerService::class.java).apply {
                    this.action = WhatsAppListenerService.ACTION_START_SERVICE
                }
                startCompat(context, waIntent)
            }

            val tgToken = prefs.getString("tg_bot_token", "")?.trim() ?: ""
            if (prefs.getBoolean("tg_bot_enabled", false) && tgToken.isNotBlank()) {
                val tgIntent = Intent(context, TelegramBotService::class.java).apply {
                    this.action = TelegramBotService.ACTION_START_TG_BOT
                }
                startCompat(context, tgIntent)
            }
        }
    }

    private fun startCompat(context: Context, intent: Intent) {
        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                context.startForegroundService(intent)
            } else {
                context.startService(intent)
            }
        } catch (e: Exception) {
            e.printStackTrace()
        }
    }
}
