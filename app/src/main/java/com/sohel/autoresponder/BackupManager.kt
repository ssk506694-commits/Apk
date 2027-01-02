package com.sohel.autoresponder

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject

object BackupManager {

    fun exportToJson(context: Context): String {
        val prefs = context.getSharedPreferences("bot_prefs", Context.MODE_PRIVATE)
        val db = MovieDatabaseHelper.getInstance(context)

        val root = JSONObject()
        root.put("app", "SmartAutoBot")
        root.put("version", 7)
        root.put("exported_at", System.currentTimeMillis())

        val prefsJson = JSONObject().apply {
            put("auto_start", prefs.getBoolean("auto_start", true))
            put("enable_whatsapp", prefs.getBoolean("enable_whatsapp", true))
            put("enable_groups", prefs.getBoolean("enable_groups", false))
            put("enable_telegram", prefs.getBoolean("enable_telegram", false))
            put("enable_messenger", prefs.getBoolean("enable_messenger", false))
            put("words_per_sec", prefs.getFloat("words_per_sec", 5.0f).toDouble())
            put("min_delay_sec", prefs.getInt("min_delay_sec", 2))
            put("sheet_url", prefs.getString("sheet_url", "") ?: "")
            put("auto_sync", prefs.getBoolean("auto_sync", false))

            put("header_enabled", prefs.getBoolean("header_enabled", false))
            put("header_text", prefs.getString("header_text", "") ?: "")
            put("header_once_only", prefs.getBoolean("header_once_only", false))
            put("footer_enabled", prefs.getBoolean("footer_enabled", false))
            put("footer_text", prefs.getString("footer_text", "") ?: "")
            put("footer_once_only", prefs.getBoolean("footer_once_only", false))
            put("faq_enabled", prefs.getBoolean("faq_enabled", true))

            put("tg_bot_token", prefs.getString("tg_bot_token", "") ?: "")
            put("tg_admin_id", prefs.getString("tg_admin_id", "") ?: "")
            put("tg_start_msg", prefs.getString("tg_start_msg", "") ?: "")
            put("tg_direct_search", prefs.getBoolean("tg_direct_search", true))
            put("tg_auto_delete_enabled", prefs.getBoolean("tg_auto_delete_enabled", false))
            put("tg_auto_delete_min", prefs.getInt("tg_auto_delete_min", 5))
        }
        root.put("settings", prefsJson)

        val faqsArr = JSONArray()
        for (f in db.getAllFaqs()) {
            faqsArr.put(JSONObject().apply {
                put("keywords", f.keywords)
                put("reply", f.reply)
            })
        }
        root.put("faqs", faqsArr)

        val channelsArr = JSONArray()
        for (ch in db.getAllForceChannels()) {
            channelsArr.put(JSONObject().apply {
                put("channel_id", ch.channelId)
                put("title", ch.title)
                put("invite_link", ch.inviteLink)
                put("mode", ch.mode)
            })
        }
        root.put("force_channels", channelsArr)

        val bannedArr = JSONArray()
        for (s in db.getBannedSenders()) {
            bannedArr.put(s)
        }
        root.put("banned_users", bannedArr)

        return root.toString(2)
    }

    fun importFromJson(context: Context, jsonText: String): Result<String> {
        return try {
            val root = JSONObject(jsonText)
            val prefs = context.getSharedPreferences("bot_prefs", Context.MODE_PRIVATE)
            val db = MovieDatabaseHelper.getInstance(context)

            val s = root.optJSONObject("settings")
            if (s != null) {
                prefs.edit().apply {
                    putBoolean("auto_start", s.optBoolean("auto_start", true))
                    putBoolean("enable_whatsapp", s.optBoolean("enable_whatsapp", true))
                    putBoolean("enable_groups", s.optBoolean("enable_groups", false))
                    putBoolean("enable_telegram", s.optBoolean("enable_telegram", false))
                    putBoolean("enable_messenger", s.optBoolean("enable_messenger", false))
                    putFloat("words_per_sec", s.optDouble("words_per_sec", 5.0).toFloat())
                    putInt("min_delay_sec", s.optInt("min_delay_sec", 2))
                    putString("sheet_url", s.optString("sheet_url", ""))
                    putBoolean("auto_sync", s.optBoolean("auto_sync", false))

                    putBoolean("header_enabled", s.optBoolean("header_enabled", false))
                    putString("header_text", s.optString("header_text", ""))
                    putBoolean("header_once_only", s.optBoolean("header_once_only", false))
                    putBoolean("footer_enabled", s.optBoolean("footer_enabled", false))
                    putString("footer_text", s.optString("footer_text", ""))
                    putBoolean("footer_once_only", s.optBoolean("footer_once_only", false))
                    putBoolean("faq_enabled", s.optBoolean("faq_enabled", true))

                    putString("tg_bot_token", s.optString("tg_bot_token", ""))
                    putString("tg_admin_id", s.optString("tg_admin_id", ""))
                    putString("tg_start_msg", s.optString("tg_start_msg", ""))
                    putBoolean("tg_direct_search", s.optBoolean("tg_direct_search", true))
                    putBoolean("tg_auto_delete_enabled", s.optBoolean("tg_auto_delete_enabled", false))
                    putInt("tg_auto_delete_min", s.optInt("tg_auto_delete_min", 5))
                }.apply()
            }

            var faqCount = 0
            val faqsArr = root.optJSONArray("faqs")
            if (faqsArr != null) {
                val list = mutableListOf<FaqRule>()
                for (i in 0 until faqsArr.length()) {
                    val obj = faqsArr.optJSONObject(i) ?: continue
                    val k = obj.optString("keywords", "").trim()
                    val r = obj.optString("reply", "").trim()
                    if (k.isNotEmpty() && r.isNotEmpty()) {
                        list.add(FaqRule(0L, k, r))
                    }
                }
                db.replaceAllFaqs(list)
                faqCount = list.size
            }

            var chCount = 0
            val channelsArr = root.optJSONArray("force_channels")
            if (channelsArr != null) {
                val list = mutableListOf<ForceChannel>()
                for (i in 0 until channelsArr.length()) {
                    val obj = channelsArr.optJSONObject(i) ?: continue
                    val cid = obj.optString("channel_id", "").trim()
                    val title = obj.optString("title", "Channel").trim()
                    val link = obj.optString("invite_link", "").trim()
                    val mode = obj.optString("mode", "direct")
                    if (cid.isNotEmpty()) {
                        list.add(ForceChannel(0L, cid, title, link, mode))
                    }
                }
                db.replaceAllForceChannels(list)
                chCount = list.size
            }

            var banCount = 0
            val bannedArr = root.optJSONArray("banned_users")
            if (bannedArr != null) {
                for (i in 0 until bannedArr.length()) {
                    val sender = bannedArr.optString(i, "").trim()
                    if (sender.isNotEmpty()) {
                        db.setUserBanned(sender, true)
                        banCount++
                    }
                }
            }

            Result.success("Restored settings, $faqCount FAQs, $chCount channels, $banCount bans.")
        } catch (e: Exception) {
            Result.failure(e)
        }
    }
}
