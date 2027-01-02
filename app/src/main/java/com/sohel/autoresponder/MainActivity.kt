package com.sohel.autoresponder

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Color
import android.graphics.Typeface
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.PowerManager
import android.provider.Settings
import android.view.Gravity
import android.view.View
import android.widget.LinearLayout
import android.widget.RadioButton
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import androidx.lifecycle.lifecycleScope
import androidx.work.Constraints
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.NetworkType
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import com.google.android.material.button.MaterialButton
import com.google.android.material.card.MaterialCardView
import com.google.android.material.materialswitch.MaterialSwitch
import com.google.android.material.textfield.TextInputEditText
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.TimeUnit

class MainActivity : AppCompatActivity() {

    private lateinit var db: MovieDatabaseHelper

    private lateinit var containerUsers: LinearLayout
    private lateinit var containerNotFound: LinearLayout
    private lateinit var containerBroken: LinearLayout
    private lateinit var containerFaqs: LinearLayout
    private lateinit var containerChannels: LinearLayout

    private lateinit var tvStatReplies: TextView
    private lateinit var tvStatNewUsers: TextView
    private lateinit var tvStatTotalUsers: TextView
    private lateinit var tvTopSearches: TextView
    private lateinit var tvPermStatus: TextView
    private lateinit var tvDbStats: TextView
    private lateinit var tvLastSync: TextView
    private lateinit var tvBackupStatus: TextView
    private lateinit var tvTgBotState: TextView

    private lateinit var etUserSearch: TextInputEditText

    private val notifPermLauncher =
        registerForActivityResult(ActivityResultContracts.RequestPermission()) { _ -> }

    private val exportJsonLauncher =
        registerForActivityResult(ActivityResultContracts.CreateDocument("application/json")) { uri ->
            if (uri != null) {
                lifecycleScope.launch(Dispatchers.IO) {
                    try {
                        val json = BackupManager.exportToJson(this@MainActivity)
                        contentResolver.openOutputStream(uri)?.use { out ->
                            out.write(json.toByteArray(Charsets.UTF_8))
                        }
                        withContext(Dispatchers.Main) {
                            tvBackupStatus.text = "Backup exported successfully!"
                            Toast.makeText(this@MainActivity, "Settings exported!", Toast.LENGTH_SHORT).show()
                        }
                    } catch (e: Exception) {
                        withContext(Dispatchers.Main) {
                            tvBackupStatus.text = "Export failed: ${e.message}"
                        }
                    }
                }
            }
        }

    private val importJsonLauncher =
        registerForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
            if (uri != null) {
                lifecycleScope.launch(Dispatchers.IO) {
                    try {
                        val jsonText = contentResolver.openInputStream(uri)?.bufferedReader(Charsets.UTF_8)
                            ?.use { it.readText() } ?: ""
                        val res = BackupManager.importFromJson(this@MainActivity, jsonText)
                        withContext(Dispatchers.Main) {
                            if (res.isSuccess) {
                                tvBackupStatus.text = res.getOrNull() ?: "Restored!"
                                Toast.makeText(this@MainActivity, "Settings restored! Reloading UI...", Toast.LENGTH_LONG).show()
                                recreate()
                            } else {
                                tvBackupStatus.text = "Restore failed: ${res.exceptionOrNull()?.message}"
                            }
                        }
                    } catch (e: Exception) {
                        withContext(Dispatchers.Main) {
                            tvBackupStatus.text = "Restore failed: ${e.message}"
                        }
                    }
                }
            }
        }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_main)

        db = MovieDatabaseHelper.getInstance(this)
        val prefs = getSharedPreferences("bot_prefs", MODE_PRIVATE)

        // Request Android 13+ notification permission cleanly
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            if (ContextCompat.checkSelfPermission(this, Manifest.permission.POST_NOTIFICATIONS)
                != PackageManager.PERMISSION_GRANTED
            ) {
                notifPermLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
            }
        }

        bindViews()
        setupTopTabs()
        setupDashboardControls(prefs)
        setupHeaderFooterAndFaq(prefs)
        setupTelegramTab(prefs)
        setupUsersAndLogsTab()
    }

    override fun onResume() {
        super.onResume()
        refreshLiveIndicators()
        refreshAnalytics()
    }

    private fun bindViews() {
        containerUsers = findViewById(R.id.containerUsers)
        containerNotFound = findViewById(R.id.containerNotFound)
        containerBroken = findViewById(R.id.containerBroken)
        containerFaqs = findViewById(R.id.containerFaqs)
        containerChannels = findViewById(R.id.containerChannels)

        tvStatReplies = findViewById(R.id.tvStatReplies)
        tvStatNewUsers = findViewById(R.id.tvStatNewUsers)
        tvStatTotalUsers = findViewById(R.id.tvStatTotalUsers)
        tvTopSearches = findViewById(R.id.tvTopSearches)
        tvPermStatus = findViewById(R.id.tvPermStatus)
        tvDbStats = findViewById(R.id.tvDbStats)
        tvLastSync = findViewById(R.id.tvLastSync)
        tvBackupStatus = findViewById(R.id.tvBackupStatus)
        tvTgBotState = findViewById(R.id.tvTgBotState)
        etUserSearch = findViewById(R.id.etUserSearch)
    }

    private fun setupTopTabs() {
        val btnTabDashboard = findViewById<MaterialButton>(R.id.btnTabDashboard)
        val btnTabHeaderFaq = findViewById<MaterialButton>(R.id.btnTabHeaderFaq)
        val btnTabTelegram = findViewById<MaterialButton>(R.id.btnTabTelegram)
        val btnTabUsers = findViewById<MaterialButton>(R.id.btnTabUsers)

        val layoutDashboard = findViewById<ScrollView>(R.id.layoutDashboard)
        val layoutHeaderFaq = findViewById<ScrollView>(R.id.layoutHeaderFaq)
        val layoutTelegram = findViewById<ScrollView>(R.id.layoutTelegram)
        val layoutUsers = findViewById<LinearLayout>(R.id.layoutUsers)

        val tabs = listOf(btnTabDashboard, btnTabHeaderFaq, btnTabTelegram, btnTabUsers)
        val views = listOf<View>(layoutDashboard, layoutHeaderFaq, layoutTelegram, layoutUsers)

        fun selectTab(index: Int) {
            for (i in tabs.indices) {
                views[i].visibility = if (i == index) View.VISIBLE else View.GONE
                tabs[i].setBackgroundColor(
                    if (i == index) Color.parseColor("#059669") else Color.TRANSPARENT
                )
            }
            when (index) {
                0 -> refreshAnalytics()
                1 -> loadFaqList()
                2 -> {
                    loadChannelsList()
                    tvTgBotState.text = "Bot Status: ${TelegramBotService.liveStatus}"
                }
                3 -> {
                    loadUsersList()
                    loadNotFoundList()
                    loadBrokenReportsList()
                }
            }
        }

        selectTab(0)
        btnTabDashboard.setOnClickListener { selectTab(0) }
        btnTabHeaderFaq.setOnClickListener { selectTab(1) }
        btnTabTelegram.setOnClickListener { selectTab(2) }
        btnTabUsers.setOnClickListener { selectTab(3) }
    }

    private fun setupDashboardControls(prefs: android.content.SharedPreferences) {
        findViewById<MaterialButton>(R.id.btnRefreshAnalytics).setOnClickListener { refreshAnalytics() }

        val switchBot = findViewById<MaterialSwitch>(R.id.switchBot)
        val tvBotState = findViewById<TextView>(R.id.tvBotState)
        val switchAutoStart = findViewById<MaterialSwitch>(R.id.switchAutoStart)
        val btnPermission = findViewById<MaterialButton>(R.id.btnPermission)
        val btnBattery = findViewById<MaterialButton>(R.id.btnBattery)

        val botEnabled = prefs.getBoolean("bot_enabled", false)
        switchBot.isChecked = botEnabled
        tvBotState.text = if (botEnabled) "Status: Active (Lock Screen Ready)" else "Status: Inactive"
        switchAutoStart.isChecked = prefs.getBoolean("auto_start", true)

        switchBot.setOnCheckedChangeListener { _, isChecked ->
            prefs.edit().putBoolean("bot_enabled", isChecked).apply()
            tvBotState.text = if (isChecked) "Status: Active (Lock Screen Ready)" else "Status: Inactive"
            try {
                val si = Intent(this, WhatsAppListenerService::class.java).apply {
                    action = if (isChecked) {
                        WhatsAppListenerService.ACTION_START_SERVICE
                    } else {
                        WhatsAppListenerService.ACTION_STOP_SERVICE
                    }
                }
                if (isChecked && Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                    startForegroundService(si)
                } else {
                    startService(si)
                }
            } catch (_: Exception) {
            }
        }

        switchAutoStart.setOnCheckedChangeListener { _, isChecked ->
            prefs.edit().putBoolean("auto_start", isChecked).apply()
        }

        btnPermission.setOnClickListener {
            startActivity(Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS))
        }

        btnBattery.setOnClickListener {
            val pm = getSystemService(POWER_SERVICE) as PowerManager
            if (!pm.isIgnoringBatteryOptimizations(packageName)) {
                val intent = Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS).apply {
                    data = Uri.parse("package:$packageName")
                }
                startActivity(intent)
            } else {
                Toast.makeText(this, "Battery optimization already disabled!", Toast.LENGTH_SHORT).show()
            }
        }

        // Platform toggles
        val switchWhatsApp = findViewById<MaterialSwitch>(R.id.switchWhatsApp)
        val switchGroups = findViewById<MaterialSwitch>(R.id.switchGroups)
        val switchTelegram = findViewById<MaterialSwitch>(R.id.switchTelegram)
        val switchMessenger = findViewById<MaterialSwitch>(R.id.switchMessenger)

        switchWhatsApp.isChecked = prefs.getBoolean("enable_whatsapp", true)
        switchGroups.isChecked = prefs.getBoolean("enable_groups", false)
        switchTelegram.isChecked = prefs.getBoolean("enable_telegram", false)
        switchMessenger.isChecked = prefs.getBoolean("enable_messenger", false)

        switchWhatsApp.setOnCheckedChangeListener { _, c -> prefs.edit().putBoolean("enable_whatsapp", c).apply() }
        switchGroups.setOnCheckedChangeListener { _, c -> prefs.edit().putBoolean("enable_groups", c).apply() }
        switchTelegram.setOnCheckedChangeListener { _, c -> prefs.edit().putBoolean("enable_telegram", c).apply() }
        switchMessenger.setOnCheckedChangeListener { _, c -> prefs.edit().putBoolean("enable_messenger", c).apply() }

        // Typing Speed
        val etWordsPerSec = findViewById<TextInputEditText>(R.id.etWordsPerSec)
        val etMinDelay = findViewById<TextInputEditText>(R.id.etMinDelay)
        val btnSaveSettings = findViewById<MaterialButton>(R.id.btnSaveSettings)
        val tvSpeedHint = findViewById<TextView>(R.id.tvSpeedHint)

        val savedWps = prefs.getFloat("words_per_sec", 5.0f)
        val savedMin = prefs.getInt("min_delay_sec", 2)
        etWordsPerSec.setText(savedWps.toString())
        etMinDelay.setText(savedMin.toString())
        tvSpeedHint.text = "At $savedWps words/sec, a 200-word reply waits ~${(200 / savedWps).toInt()}s (+ global anti-ban queue)."

        btnSaveSettings.setOnClickListener {
            val wps = etWordsPerSec.text?.toString()?.toFloatOrNull()?.coerceAtLeast(1.0f) ?: 5.0f
            val minD = etMinDelay.text?.toString()?.toIntOrNull()?.coerceAtLeast(1) ?: 2
            prefs.edit().putFloat("words_per_sec", wps).putInt("min_delay_sec", minD).apply()
            tvSpeedHint.text = "Saved! At $wps words/sec, a 200-word reply waits ~${(200 / wps).toInt()}s."
            Toast.makeText(this, "Typing speed saved!", Toast.LENGTH_SHORT).show()
        }

        // Multi-Sheet Sync
        val etSheetUrl = findViewById<TextInputEditText>(R.id.etSheetUrl)
        val switchAutoSync = findViewById<MaterialSwitch>(R.id.switchAutoSync)
        val btnSync = findViewById<MaterialButton>(R.id.btnSync)

        etSheetUrl.setText(prefs.getString("sheet_url", ""))
        switchAutoSync.isChecked = prefs.getBoolean("auto_sync", false)
        updateSyncStatsDisplay(prefs)

        switchAutoSync.setOnCheckedChangeListener { _, isChecked ->
            prefs.edit().putBoolean("auto_sync", isChecked).apply()
            val wm = WorkManager.getInstance(this)
            if (isChecked) {
                val constraints = Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build()
                val req = PeriodicWorkRequestBuilder<AutoSyncWorker>(6, TimeUnit.HOURS)
                    .setConstraints(constraints)
                    .build()
                wm.enqueueUniquePeriodicWork("sheet_auto_sync", ExistingPeriodicWorkPolicy.UPDATE, req)
                Toast.makeText(this, "Auto-Sync enabled (every 6 hours)", Toast.LENGTH_SHORT).show()
            } else {
                wm.cancelUniqueWork("sheet_auto_sync")
                Toast.makeText(this, "Auto-Sync disabled", Toast.LENGTH_SHORT).show()
            }
        }

        btnSync.setOnClickListener {
            val urls = etSheetUrl.text?.toString()?.trim() ?: ""
            if (urls.isEmpty()) {
                tvDbStats.text = "Please paste at least one Google Sheet link first."
                return@setOnClickListener
            }
            prefs.edit().putString("sheet_url", urls).apply()
            tvDbStats.text = "Syncing Sheets (A=Name, B=Link, D=Size)..."

            lifecycleScope.launch {
                val res = SheetSyncManager.syncFromGoogleSheets(this@MainActivity, urls)
                if (res.isSuccess) {
                    val sum = res.getOrNull()!!
                    val failNote = if (sum.failedSheets > 0) " (${sum.failedSheets} failed)" else ""
                    tvDbStats.text = "Synced ${sum.totalItems} items from ${sum.sheetsSynced} sheet(s)$failNote."
                    updateSyncStatsDisplay(prefs, updateCountText = false)
                    refreshAnalytics()
                } else {
                    tvDbStats.text = "Error: ${res.exceptionOrNull()?.message}"
                }
            }
        }

        // Local Test Search
        val etTestQuery = findViewById<TextInputEditText>(R.id.etTestQuery)
        val btnTestSearch = findViewById<MaterialButton>(R.id.btnTestSearch)
        val tvTestResult = findViewById<TextView>(R.id.tvTestResult)

        btnTestSearch.setOnClickListener {
            val q = etTestQuery.text?.toString()?.trim() ?: ""
            if (q.isEmpty()) {
                tvTestResult.text = "Type /dhamaal, /latest, /random, 1, next, or an FAQ keyword."
                return@setOnClickListener
            }
            lifecycleScope.launch(Dispatchers.IO) {
                val reply = WhatsAppListenerService.processUserMessage(this@MainActivity, "test_user", q)
                withContext(Dispatchers.Main) {
                    tvTestResult.text = reply ?: "Ignored (not a /command, FAQ, or active selection)."
                    refreshAnalytics()
                }
            }
        }

        // Backup & Restore JSON
        findViewById<MaterialButton>(R.id.btnExportJson).setOnClickListener {
            val stamp = SimpleDateFormat("yyyyMMdd_HHmm", Locale.US).format(Date())
            exportJsonLauncher.launch("SmartAutoBot_Backup_$stamp.json")
        }

        findViewById<MaterialButton>(R.id.btnImportJson).setOnClickListener {
            importJsonLauncher.launch(arrayOf("application/json", "text/plain", "*/*"))
        }
    }

    private fun setupHeaderFooterAndFaq(prefs: android.content.SharedPreferences) {
        val switchHeader = findViewById<MaterialSwitch>(R.id.switchHeaderEnabled)
        val etHeader = findViewById<TextInputEditText>(R.id.etHeaderText)
        val rbHeaderUnlimited = findViewById<RadioButton>(R.id.rbHeaderUnlimited)
        val rbHeaderOnce = findViewById<RadioButton>(R.id.rbHeaderOnce)

        val switchFooter = findViewById<MaterialSwitch>(R.id.switchFooterEnabled)
        val etFooter = findViewById<TextInputEditText>(R.id.etFooterText)
        val rbFooterUnlimited = findViewById<RadioButton>(R.id.rbFooterUnlimited)
        val rbFooterOnce = findViewById<RadioButton>(R.id.rbFooterOnce)
        val btnSaveHeaderFooter = findViewById<MaterialButton>(R.id.btnSaveHeaderFooter)

        switchHeader.isChecked = prefs.getBoolean("header_enabled", false)
        etHeader.setText(prefs.getString("header_text", ""))
        if (prefs.getBoolean("header_once_only", false)) {
            rbHeaderOnce.isChecked = true
        } else {
            rbHeaderUnlimited.isChecked = true
        }

        switchFooter.isChecked = prefs.getBoolean("footer_enabled", false)
        etFooter.setText(prefs.getString("footer_text", ""))
        if (prefs.getBoolean("footer_once_only", false)) {
            rbFooterOnce.isChecked = true
        } else {
            rbFooterUnlimited.isChecked = true
        }

        btnSaveHeaderFooter.setOnClickListener {
            prefs.edit()
                .putBoolean("header_enabled", switchHeader.isChecked)
                .putString("header_text", etHeader.text?.toString()?.trim() ?: "")
                .putBoolean("header_once_only", rbHeaderOnce.isChecked)
                .putBoolean("footer_enabled", switchFooter.isChecked)
                .putString("footer_text", etFooter.text?.toString()?.trim() ?: "")
                .putBoolean("footer_once_only", rbFooterOnce.isChecked)
                .apply()
            Toast.makeText(this, "Header & Footer settings saved!", Toast.LENGTH_SHORT).show()
        }

        // Custom FAQ
        val switchFaq = findViewById<MaterialSwitch>(R.id.switchFaqEnabled)
        val etFaqKeywords = findViewById<TextInputEditText>(R.id.etFaqKeywords)
        val etFaqReply = findViewById<TextInputEditText>(R.id.etFaqReply)
        val btnAddFaq = findViewById<MaterialButton>(R.id.btnAddFaq)

        switchFaq.isChecked = prefs.getBoolean("faq_enabled", true)
        switchFaq.setOnCheckedChangeListener { _, checked ->
            prefs.edit().putBoolean("faq_enabled", checked).apply()
        }

        btnAddFaq.setOnClickListener {
            val kw = etFaqKeywords.text?.toString()?.trim() ?: ""
            val rep = etFaqReply.text?.toString()?.trim() ?: ""
            if (kw.isEmpty() || rep.isEmpty()) {
                Toast.makeText(this, "Enter both keywords and reply text.", Toast.LENGTH_SHORT).show()
                return@setOnClickListener
            }
            db.addFaq(kw, rep)
            etFaqKeywords.setText("")
            etFaqReply.setText("")
            loadFaqList()
            Toast.makeText(this, "FAQ rule added!", Toast.LENGTH_SHORT).show()
        }
    }

    private fun setupTelegramTab(prefs: android.content.SharedPreferences) {
        val switchTgBot = findViewById<MaterialSwitch>(R.id.switchTgBot)
        val etTgToken = findViewById<TextInputEditText>(R.id.etTgToken)
        val etTgAdminId = findViewById<TextInputEditText>(R.id.etTgAdminId)
        val switchTgDirect = findViewById<MaterialSwitch>(R.id.switchTgDirectSearch)
        val switchTgAutoDelete = findViewById<MaterialSwitch>(R.id.switchTgAutoDelete)
        val etTgAutoDeleteMin = findViewById<TextInputEditText>(R.id.etTgAutoDeleteMin)
        val etTgStartMsg = findViewById<TextInputEditText>(R.id.etTgStartMsg)
        val btnSaveTgConfig = findViewById<MaterialButton>(R.id.btnSaveTgConfig)

        etTgToken.setText(prefs.getString("tg_bot_token", ""))
        etTgAdminId.setText(prefs.getString("tg_admin_id", ""))
        switchTgDirect.isChecked = prefs.getBoolean("tg_direct_search", true)
        switchTgAutoDelete.isChecked = prefs.getBoolean("tg_auto_delete_enabled", false)
        etTgAutoDeleteMin.setText(prefs.getInt("tg_auto_delete_min", 5).toString())
        etTgStartMsg.setText(prefs.getString("tg_start_msg", ""))
        switchTgBot.isChecked = prefs.getBoolean("tg_bot_enabled", false)
        tvTgBotState.text = "Bot Status: ${TelegramBotService.liveStatus}"

        btnSaveTgConfig.setOnClickListener {
            val token = etTgToken.text?.toString()?.trim() ?: ""
            val adminId = etTgAdminId.text?.toString()?.trim() ?: ""
            val delMin = etTgAutoDeleteMin.text?.toString()?.toIntOrNull()?.coerceAtLeast(1) ?: 5
            val startMsg = etTgStartMsg.text?.toString()?.trim() ?: ""

            prefs.edit()
                .putString("tg_bot_token", token)
                .putString("tg_admin_id", adminId)
                .putBoolean("tg_direct_search", switchTgDirect.isChecked)
                .putBoolean("tg_auto_delete_enabled", switchTgAutoDelete.isChecked)
                .putInt("tg_auto_delete_min", delMin)
                .putString("tg_start_msg", startMsg)
                .apply()

            Toast.makeText(this, "Telegram settings saved!", Toast.LENGTH_SHORT).show()
            if (prefs.getBoolean("tg_bot_enabled", false) && token.isNotBlank()) {
                startStopTelegramService(true)
            }
        }

        switchTgBot.setOnCheckedChangeListener { _, isChecked ->
            val token = etTgToken.text?.toString()?.trim().orEmpty()
                .ifBlank { prefs.getString("tg_bot_token", "")?.trim() ?: "" }
            if (isChecked && token.isBlank()) {
                switchTgBot.isChecked = false
                Toast.makeText(this, "Paste your @BotFather token first!", Toast.LENGTH_SHORT).show()
                return@setOnCheckedChangeListener
            }
            prefs.edit()
                .putString("tg_bot_token", token)
                .putBoolean("tg_bot_enabled", isChecked)
                .apply()
            startStopTelegramService(isChecked)
        }

        // Force Join Channels
        val etChId = findViewById<TextInputEditText>(R.id.etChId)
        val etChTitle = findViewById<TextInputEditText>(R.id.etChTitle)
        val etChLink = findViewById<TextInputEditText>(R.id.etChLink)
        val rbChRequest = findViewById<RadioButton>(R.id.rbChRequest)
        val btnAddChannel = findViewById<MaterialButton>(R.id.btnAddChannel)

        btnAddChannel.setOnClickListener {
            val cid = etChId.text?.toString()?.trim() ?: ""
            val title = etChTitle.text?.toString()?.trim() ?: ""
            val link = etChLink.text?.toString()?.trim() ?: ""
            val mode = if (rbChRequest.isChecked) "request" else "direct"
            if (cid.isEmpty() || link.isEmpty()) {
                Toast.makeText(this, "Channel ID and Invite Link are required.", Toast.LENGTH_SHORT).show()
                return@setOnClickListener
            }
            db.addForceChannel(cid, title.ifBlank { "Join Channel" }, link, mode)
            etChId.setText("")
            etChTitle.setText("")
            etChLink.setText("")
            loadChannelsList()
            Toast.makeText(this, "Force-Join channel added!", Toast.LENGTH_SHORT).show()
        }

        // Broadcast
        val etBroadcastMsg = findViewById<TextInputEditText>(R.id.etBroadcastMsg)
        val btnSendBroadcast = findViewById<MaterialButton>(R.id.btnSendBroadcast)
        val tvBroadcastStatus = findViewById<TextView>(R.id.tvBroadcastStatus)

        btnSendBroadcast.setOnClickListener {
            val msg = etBroadcastMsg.text?.toString()?.trim() ?: ""
            if (msg.isEmpty()) {
                Toast.makeText(this, "Enter a broadcast message first.", Toast.LENGTH_SHORT).show()
                return@setOnClickListener
            }
            btnSendBroadcast.isEnabled = false
            tvBroadcastStatus.text = "Broadcasting (FloodWait-safe pacing)..."

            lifecycleScope.launch(Dispatchers.IO) {
                val (sent, failed, total) = TelegramBotService.sendBroadcast(this@MainActivity, msg) { s, f, t ->
                    runOnUiThread {
                        tvBroadcastStatus.text = "Progress: $s/$t sent ($f failed)..."
                    }
                }
                withContext(Dispatchers.Main) {
                    btnSendBroadcast.isEnabled = true
                    tvBroadcastStatus.text = if (total == 0) {
                        "No Telegram Bot users recorded yet (or missing token)."
                    } else {
                        "Done! Sent: $sent / $total (Failed: $failed)"
                    }
                }
            }
        }
    }

    private fun startStopTelegramService(start: Boolean) {
        try {
            val intent = Intent(this, TelegramBotService::class.java).apply {
                action = if (start) TelegramBotService.ACTION_START_TG_BOT else TelegramBotService.ACTION_STOP_TG_BOT
            }
            if (start && Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                startForegroundService(intent)
            } else {
                startService(intent)
            }
            tvTgBotState.text = if (start) "Bot Status: Starting..." else "Bot Status: Stopped"
        } catch (e: Exception) {
            tvTgBotState.text = "Error: ${e.message}"
        }
    }

    private fun setupUsersAndLogsTab() {
        val btnSubUsers = findViewById<MaterialButton>(R.id.btnSubUsers)
        val btnSubNotFound = findViewById<MaterialButton>(R.id.btnSubNotFound)
        val btnSubBroken = findViewById<MaterialButton>(R.id.btnSubBroken)

        val panelUsers = findViewById<LinearLayout>(R.id.panelUsers)
        val panelNotFound = findViewById<LinearLayout>(R.id.panelNotFound)
        val panelBroken = findViewById<LinearLayout>(R.id.panelBroken)

        val activeColor = Color.parseColor("#059669")
        val inactiveColor = Color.parseColor("#64748B")

        fun showSub(idx: Int) {
            panelUsers.visibility = if (idx == 0) View.VISIBLE else View.GONE
            panelNotFound.visibility = if (idx == 1) View.VISIBLE else View.GONE
            panelBroken.visibility = if (idx == 2) View.VISIBLE else View.GONE

            btnSubUsers.setBackgroundColor(if (idx == 0) activeColor else inactiveColor)
            btnSubNotFound.setBackgroundColor(if (idx == 1) activeColor else inactiveColor)
            btnSubBroken.setBackgroundColor(if (idx == 2) activeColor else inactiveColor)

            when (idx) {
                0 -> loadUsersList()
                1 -> loadNotFoundList()
                2 -> loadBrokenReportsList()
            }
        }

        btnSubUsers.setOnClickListener { showSub(0) }
        btnSubNotFound.setOnClickListener { showSub(1) }
        btnSubBroken.setOnClickListener { showSub(2) }

        findViewById<MaterialButton>(R.id.btnRefreshUsers).setOnClickListener { loadUsersList() }
        findViewById<MaterialButton>(R.id.btnClearNotFound).setOnClickListener {
            db.clearNotFoundLogs()
            loadNotFoundList()
            Toast.makeText(this, "Not-Found logs cleared.", Toast.LENGTH_SHORT).show()
        }
        findViewById<MaterialButton>(R.id.btnClearBroken).setOnClickListener {
            db.clearBrokenReports()
            loadBrokenReportsList()
            Toast.makeText(this, "Broken link reports cleared.", Toast.LENGTH_SHORT).show()
        }
    }

    private fun refreshLiveIndicators() {
        val enabledListeners = Settings.Secure.getString(contentResolver, "enabled_notification_listeners") ?: ""
        val granted = enabledListeners.contains(packageName)
        tvPermStatus.text = if (granted) {
            "Notification Access: Granted ✅"
        } else {
            "Notification Access: Not Granted ⚠️ (Tap Notif Access)"
        }
        tvPermStatus.setTextColor(
            if (granted) Color.parseColor("#059669") else Color.parseColor("#DC2626")
        )
        tvTgBotState.text = "Bot Status: ${TelegramBotService.liveStatus}"
    }

    private fun updateSyncStatsDisplay(
        prefs: android.content.SharedPreferences,
        updateCountText: Boolean = true
    ) {
        if (updateCountText) {
            tvDbStats.text = "SQLite Items: ${db.getCount()}"
        }
        val last = prefs.getLong("last_sync_time", 0L)
        tvLastSync.text = if (last > 0L) {
            val sdf = SimpleDateFormat("dd MMM, hh:mm a", Locale.getDefault())
            "Last Sync: ${sdf.format(Date(last))}"
        } else {
            "Last Sync: Never"
        }
    }

    private fun refreshAnalytics() {
        lifecycleScope.launch(Dispatchers.IO) {
            val today = db.getTodayAnalytics()
            val totalUsers = db.getTotalUserCount()
            val top = db.getTopSearches(5)
            val movieCount = db.getCount()
            withContext(Dispatchers.Main) {
                tvStatReplies.text = today.totalReplies.toString()
                tvStatNewUsers.text = today.newUsers.toString()
                tvStatTotalUsers.text = totalUsers.toString()
                tvDbStats.text = "SQLite Items: $movieCount"
                tvTopSearches.text = if (top.isEmpty()) {
                    "Top Searches: No searches recorded yet."
                } else {
                    "Top Searches: " + top.joinToString(" • ") { "${it.displayQuery} (${it.searchCount})" }
                }
            }
        }
    }

    private fun loadFaqList() {
        containerFaqs.removeAllViews()
        val list = db.getAllFaqs()
        if (list.isEmpty()) {
            containerFaqs.addView(emptyHint("No FAQ rules added yet."))
            return
        }
        for (faq in list) {
            val card = makeCard()
            val row = makeRow()
            val col = makeInfoCol()

            col.addView(TextView(this).apply {
                text = "Keys: ${faq.keywords}"
                textSize = 13f
                setTypeface(typeface, Typeface.BOLD)
                setTextColor(Color.parseColor("#0F172A"))
            })
            col.addView(TextView(this).apply {
                text = faq.reply
                textSize = 12f
                setTextColor(Color.parseColor("#64748B"))
            })

            val delBtn = MaterialButton(this).apply {
                text = "Del"
                textSize = 11f
                setBackgroundColor(Color.parseColor("#DC2626"))
                setTextColor(Color.WHITE)
                setOnClickListener {
                    db.deleteFaq(faq.id)
                    loadFaqList()
                }
            }
            row.addView(col)
            row.addView(delBtn)
            card.addView(row)
            containerFaqs.addView(card)
        }
    }

    private fun loadChannelsList() {
        containerChannels.removeAllViews()
        val list = db.getAllForceChannels()
        if (list.isEmpty()) {
            containerChannels.addView(emptyHint("No Force-Join channels configured (open access)."))
            return
        }
        for (ch in list) {
            val card = makeCard()
            val row = makeRow()
            val col = makeInfoCol()
            val badge = if (ch.mode == "request") "Request to Join" else "Direct Join"

            col.addView(TextView(this).apply {
                text = "${ch.title} [$badge]"
                textSize = 14f
                setTypeface(typeface, Typeface.BOLD)
                setTextColor(Color.parseColor("#0F172A"))
            })
            col.addView(TextView(this).apply {
                text = "ID: ${ch.channelId}\n${ch.inviteLink}"
                textSize = 12f
                setTextColor(Color.parseColor("#64748B"))
            })

            val delBtn = MaterialButton(this).apply {
                text = "Del"
                textSize = 11f
                setBackgroundColor(Color.parseColor("#DC2626"))
                setTextColor(Color.WHITE)
                setOnClickListener {
                    db.deleteForceChannel(ch.id)
                    loadChannelsList()
                }
            }
            row.addView(col)
            row.addView(delBtn)
            card.addView(row)
            containerChannels.addView(card)
        }
    }

    private fun loadUsersList() {
        containerUsers.removeAllViews()
        val filter = etUserSearch.text?.toString()?.trim() ?: ""
        val users = db.getAllUsers(filter, 150)
        if (users.isEmpty()) {
            containerUsers.addView(emptyHint("No bot users recorded yet."))
            return
        }

        val sdf = SimpleDateFormat("dd MMM, hh:mm a", Locale.getDefault())
        for (u in users) {
            val card = makeCard()
            val row = makeRow()
            val col = makeInfoCol()

            col.addView(TextView(this).apply {
                text = u.displayName
                textSize = 15f
                setTextColor(if (u.isBanned) Color.parseColor("#DC2626") else Color.parseColor("#0F172A"))
                setTypeface(typeface, Typeface.BOLD)
            })

            col.addView(TextView(this).apply {
                text = "${u.platform} • ${u.msgCount} msgs • ${sdf.format(Date(u.lastSeen))}"
                textSize = 12f
                setTextColor(Color.parseColor("#64748B"))
            })

            val banBtn = MaterialButton(this).apply {
                text = if (u.isBanned) "Unban" else "Ban"
                textSize = 12f
                setBackgroundColor(if (u.isBanned) Color.parseColor("#059669") else Color.parseColor("#DC2626"))
                setTextColor(Color.WHITE)
                setOnClickListener {
                    db.setUserBanned(u.sender, !u.isBanned)
                    loadUsersList()
                }
            }

            row.addView(col)
            row.addView(banBtn)
            card.addView(row)
            containerUsers.addView(card)
        }
    }

    private fun loadNotFoundList() {
        containerNotFound.removeAllViews()
        val logs = db.getNotFoundLogs(80)
        if (logs.isEmpty()) {
            containerNotFound.addView(emptyHint("No missed movie searches yet!"))
            return
        }
        val sdf = SimpleDateFormat("dd MMM, hh:mm a", Locale.getDefault())
        for (item in logs) {
            val card = makeCard()
            val row = makeRow()
            val col = makeInfoCol()

            col.addView(TextView(this).apply {
                text = "${item.displayQuery}  (${item.reqCount}x)"
                textSize = 15f
                setTypeface(typeface, Typeface.BOLD)
                setTextColor(Color.parseColor("#0F172A"))
            })
            col.addView(TextView(this).apply {
                text = "${item.platform} • Last asked: ${sdf.format(Date(item.lastSeen))}"
                textSize = 12f
                setTextColor(Color.parseColor("#64748B"))
            })

            val delBtn = MaterialButton(this).apply {
                text = "Done"
                textSize = 11f
                setBackgroundColor(Color.parseColor("#059669"))
                setTextColor(Color.WHITE)
                setOnClickListener {
                    db.deleteNotFound(item.queryNorm)
                    loadNotFoundList()
                }
            }
            row.addView(col)
            row.addView(delBtn)
            card.addView(row)
            containerNotFound.addView(card)
        }
    }

    private fun loadBrokenReportsList() {
        containerBroken.removeAllViews()
        val reports = db.getBrokenReports()
        if (reports.isEmpty()) {
            containerBroken.addView(emptyHint("No broken link reports!"))
            return
        }
        val sdf = SimpleDateFormat("dd MMM, hh:mm a", Locale.getDefault())
        for (rep in reports) {
            val card = makeCard()
            val row = makeRow()
            val col = makeInfoCol()

            col.addView(TextView(this).apply {
                text = "${rep.title} (${rep.reportCount} reports)"
                textSize = 14f
                setTypeface(typeface, Typeface.BOLD)
                setTextColor(Color.parseColor("#DC2626"))
            })
            col.addView(TextView(this).apply {
                text = "Link: ${rep.link}\nBy: ${rep.reporter} • ${sdf.format(Date(rep.lastReported))}"
                textSize = 11f
                setTextColor(Color.parseColor("#64748B"))
            })

            val fixBtn = MaterialButton(this).apply {
                text = "Fixed"
                textSize = 11f
                setBackgroundColor(Color.parseColor("#059669"))
                setTextColor(Color.WHITE)
                setOnClickListener {
                    db.deleteBrokenReport(rep.id)
                    loadBrokenReportsList()
                }
            }
            row.addView(col)
            row.addView(fixBtn)
            card.addView(row)
            containerBroken.addView(card)
        }
    }

    private fun emptyHint(msg: String): TextView {
        return TextView(this).apply {
            text = msg
            setTextColor(Color.parseColor("#64748B"))
            textSize = 13f
            setPadding(16, 24, 16, 24)
            gravity = Gravity.CENTER
        }
    }

    private fun makeCard(): MaterialCardView {
        return MaterialCardView(this).apply {
            radius = 24f
            cardElevation = 3f
            setCardBackgroundColor(Color.WHITE)
            val lp = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            )
            lp.setMargins(0, 0, 0, 14)
            layoutParams = lp
        }
    }

    private fun makeRow(): LinearLayout {
        return LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(24, 18, 24, 18)
        }
    }

    private fun makeInfoCol(): LinearLayout {
        return LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply {
                marginEnd = 12
            }
        }
    }
}
