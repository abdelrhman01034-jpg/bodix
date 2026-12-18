package com.bodix.terminal

import android.Manifest
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import android.widget.Button
import android.widget.EditText
import android.widget.TextView
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.appcompat.widget.SwitchCompat
import androidx.core.content.ContextCompat
import org.json.JSONObject
import java.io.OutputStreamWriter
import java.net.HttpURLConnection
import java.net.URL
import java.util.concurrent.Executors

class MainActivity : AppCompatActivity() {

    companion object {
        const val PREFS_NAME = "bodix_prefs"
        const val KEY_BOT_TOKEN = "bot_token"
        const val KEY_CHAT_ID = "chat_id"
        const val KEY_FORWARD_TELEGRAM = "forward_telegram"
    }

    private lateinit var tvOverlayStatus: TextView
    private lateinit var tvNotificationStatus: TextView
    private lateinit var btnRequestOverlay: Button
    private lateinit var btnRequestNotification: Button
    private lateinit var btnStartService: Button
    private lateinit var btnStopService: Button

    private lateinit var etBotToken: EditText
    private lateinit var etChatId: EditText
    private lateinit var switchTelegramForward: SwitchCompat
    private lateinit var btnSaveTelegram: Button
    private lateinit var btnTestTelegram: Button
    private lateinit var tvTelegramStatus: TextView

    private val networkExecutor = Executors.newSingleThreadExecutor()

    private val overlayPermissionLauncher = registerForActivityResult(
        ActivityResultContracts.StartActivityForResult()
    ) {
        updatePermissionStatuses()
    }

    private val notificationPermissionLauncher = registerForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) {
        updatePermissionStatuses()
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_main)

        initViews()
        loadTelegramSettings()
        setupListeners()
        updatePermissionStatuses()
    }

    override fun onResume() {
        super.onResume()
        updatePermissionStatuses()
    }

    override fun onDestroy() {
        super.onDestroy()
        networkExecutor.shutdownNow()
    }

    private fun initViews() {
        tvOverlayStatus = findViewById(R.id.tvOverlayStatus)
        tvNotificationStatus = findViewById(R.id.tvNotificationStatus)
        btnRequestOverlay = findViewById(R.id.btnRequestOverlay)
        btnRequestNotification = findViewById(R.id.btnRequestNotification)
        btnStartService = findViewById(R.id.btnStartService)
        btnStopService = findViewById(R.id.btnStopService)

        etBotToken = findViewById(R.id.etBotToken)
        etChatId = findViewById(R.id.etChatId)
        switchTelegramForward = findViewById(R.id.switchTelegramForward)
        btnSaveTelegram = findViewById(R.id.btnSaveTelegram)
        btnTestTelegram = findViewById(R.id.btnTestTelegram)
        tvTelegramStatus = findViewById(R.id.tvTelegramStatus)
    }

    private fun setupListeners() {
        btnRequestOverlay.setOnClickListener {
            if (!Settings.canDrawOverlays(this)) {
                val intent = Intent(
                    Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
                    Uri.parse("package:$packageName")
                )
                overlayPermissionLauncher.launch(intent)
            } else {
                updatePermissionStatuses()
            }
        }

        btnRequestNotification.setOnClickListener {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                notificationPermissionLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
            } else {
                updatePermissionStatuses()
            }
        }

        btnStartService.setOnClickListener {
            if (!Settings.canDrawOverlays(this)) {
                Toast.makeText(this, R.string.msg_overlay_required, Toast.LENGTH_SHORT).show()
                return@setOnClickListener
            }
            val serviceIntent = Intent(this, FloatingTerminalService::class.java)
            ContextCompat.startForegroundService(this, serviceIntent)
        }

        btnStopService.setOnClickListener {
            val serviceIntent = Intent(this, FloatingTerminalService::class.java)
            stopService(serviceIntent)
        }

        btnSaveTelegram.setOnClickListener {
            saveTelegramSettings()
            Toast.makeText(this, R.string.msg_settings_saved, Toast.LENGTH_SHORT).show()
            tvTelegramStatus.text = getString(R.string.msg_settings_saved)
        }

        btnTestTelegram.setOnClickListener {
            saveTelegramSettings()
            val token = etBotToken.text.toString().trim()
            val chatId = etChatId.text.toString().trim()
            if (token.isEmpty() || chatId.isEmpty()) {
                tvTelegramStatus.text = getString(R.string.msg_telegram_missing)
                return@setOnClickListener
            }
            sendTestTelegramMessage(token, chatId)
        }
    }

    private fun updatePermissionStatuses() {
        val overlayGranted = Settings.canDrawOverlays(this)
        tvOverlayStatus.text = getString(
            if (overlayGranted) R.string.overlay_granted else R.string.overlay_denied
        )
        btnRequestOverlay.isEnabled = !overlayGranted

        val notificationGranted = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            ContextCompat.checkSelfPermission(
                this,
                Manifest.permission.POST_NOTIFICATIONS
            ) == PackageManager.PERMISSION_GRANTED
        } else {
            true
        }

        tvNotificationStatus.text = getString(
            if (notificationGranted) R.string.notification_granted else R.string.notification_denied
        )
        btnRequestNotification.isEnabled = !notificationGranted
    }

    private fun loadTelegramSettings() {
        val prefs = getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        etBotToken.setText(prefs.getString(KEY_BOT_TOKEN, ""))
        etChatId.setText(prefs.getString(KEY_CHAT_ID, ""))
        switchTelegramForward.isChecked = prefs.getBoolean(KEY_FORWARD_TELEGRAM, false)
    }

    private fun saveTelegramSettings() {
        val prefs = getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        prefs.edit()
            .putString(KEY_BOT_TOKEN, etBotToken.text.toString().trim())
            .putString(KEY_CHAT_ID, etChatId.text.toString().trim())
            .putBoolean(KEY_FORWARD_TELEGRAM, switchTelegramForward.isChecked)
            .apply()
    }

    private fun sendTestTelegramMessage(token: String, chatId: String) {
        tvTelegramStatus.text = getString(R.string.msg_telegram_sending)
        networkExecutor.execute {
            var connection: HttpURLConnection? = null
            try {
                val url = URL("https://api.telegram.org/bot$token/sendMessage")
                connection = (url.openConnection() as HttpURLConnection).apply {
                    requestMethod = "POST"
                    connectTimeout = 10000
                    readTimeout = 10000
                    doOutput = true
                    setRequestProperty("Content-Type", "application/json; charset=UTF-8")
                }

                val payload = JSONObject().apply {
                    put("chat_id", chatId)
                    put("text", "Bodix Floating Terminal connected successfully!")
                }

                OutputStreamWriter(connection.outputStream, Charsets.UTF_8).use { writer ->
                    writer.write(payload.toString())
                    writer.flush()
                }

                val responseCode = connection.responseCode
                runOnUiThread {
                    if (responseCode in 200..299) {
                        tvTelegramStatus.text = getString(R.string.msg_telegram_success)
                    } else {
                        tvTelegramStatus.text = getString(
                            R.string.msg_telegram_failed,
                            "HTTP $responseCode"
                        )
                    }
                }
            } catch (e: Exception) {
                runOnUiThread {
                    tvTelegramStatus.text = getString(
                        R.string.msg_telegram_failed,
                        e.localizedMessage ?: "Unknown error"
                    )
                }
            } finally {
                connection?.disconnect()
            }
        }
    }
}