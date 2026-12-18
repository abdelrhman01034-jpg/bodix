package com.bodix.terminal

import android.annotation.SuppressLint
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.graphics.PixelFormat
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.provider.Settings
import android.view.Gravity
import android.view.LayoutInflater
import android.view.MotionEvent
import android.view.View
import android.view.WindowManager
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputMethodManager
import android.widget.Button
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import androidx.core.app.NotificationCompat
import org.json.JSONObject
import java.io.BufferedReader
import java.io.File
import java.io.InputStreamReader
import java.io.OutputStreamWriter
import java.net.HttpURLConnection
import java.net.URL
import java.util.concurrent.Executors
import kotlin.math.abs

class FloatingTerminalService : Service() {

    companion object {
        private const val CHANNEL_ID = "bodix_terminal_channel"
        private const val NOTIFICATION_ID = 1001
        private const val ACTION_STOP_SERVICE = "com.bodix.terminal.ACTION_STOP"
        private const val DRAG_THRESHOLD_PX = 10
    }

    private lateinit var windowManager: WindowManager
    private lateinit var floatingView: View
    private lateinit var layoutParams: WindowManager.LayoutParams

    private lateinit var bubbleContainer: FrameLayout
    private lateinit var terminalContainer: LinearLayout
    private lateinit var terminalHeader: LinearLayout
    private lateinit var scrollOutput: ScrollView
    private lateinit var tvOutput: TextView
    private lateinit var etCommand: EditText
    private lateinit var btnRun: Button
    private lateinit var btnClear: Button
    private lateinit var btnMinimize: Button
    private lateinit var btnClose: Button

    private val mainHandler = Handler(Looper.getMainLooper())
    private val commandExecutor = Executors.newSingleThreadExecutor()
    private val telegramExecutor = Executors.newSingleThreadExecutor()

    private lateinit var currentDir: File
    private var isAddedToWindow = false

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        currentDir = filesDir
        createNotificationChannel()
        startForegroundServiceNotification()

        if (!Settings.canDrawOverlays(this)) {
            stopSelf()
            return
        }

        setupFloatingWindow()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_STOP_SERVICE) {
            stopSelf()
            return START_NOT_STICKY
        }
        return START_STICKY
    }

    override fun onDestroy() {
        super.onDestroy()
        if (isAddedToWindow) {
            windowManager.removeView(floatingView)
            isAddedToWindow = false
        }
        commandExecutor.shutdownNow()
        telegramExecutor.shutdownNow()
    }

    private fun createNotificationChannel() {
        val manager = getSystemService(NotificationManager::class.java)
        val channel = NotificationChannel(
            CHANNEL_ID,
            getString(R.string.notification_channel_name),
            NotificationManager.IMPORTANCE_LOW
        )
        manager.createNotificationChannel(channel)
    }

    private fun startForegroundServiceNotification() {
        val openAppIntent = Intent(this, MainActivity::class.java)
        val openPendingIntent = PendingIntent.getActivity(
            this,
            0,
            openAppIntent,
            PendingIntent.FLAG_IMMUTABLE
        )

        val stopIntent = Intent(this, FloatingTerminalService::class.java).apply {
            action = ACTION_STOP_SERVICE
        }
        val stopPendingIntent = PendingIntent.getService(
            this,
            1,
            stopIntent,
            PendingIntent.FLAG_IMMUTABLE
        )

        val notification: Notification = NotificationCompat.Builder(this, CHANNEL_ID)
            .setContentTitle(getString(R.string.notification_title))
            .setContentText(getString(R.string.notification_text))
            .setSmallIcon(android.R.drawable.ic_dialog_info)
            .setContentIntent(openPendingIntent)
            .setOngoing(true)
            .addAction(
                android.R.drawable.ic_menu_close_clear_cancel,
                getString(R.string.action_stop_service),
                stopPendingIntent
            )
            .build()

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            startForeground(
                NOTIFICATION_ID,
                notification,
                ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE
            )
        } else {
            startForeground(NOTIFICATION_ID, notification)
        }
    }

    @SuppressLint("InflateParams")
    private fun setupFloatingWindow() {
        windowManager = getSystemService(WINDOW_SERVICE) as WindowManager
        floatingView = LayoutInflater.from(this).inflate(R.layout.layout_floating_terminal, null)

        layoutParams = WindowManager.LayoutParams(
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.TOP or Gravity.START
            x = 40
            y = 180
        }

        bubbleContainer = floatingView.findViewById(R.id.bubbleContainer)
        terminalContainer = floatingView.findViewById(R.id.terminalContainer)
        terminalHeader = floatingView.findViewById(R.id.terminalHeader)
        scrollOutput = floatingView.findViewById(R.id.scrollOutput)
        tvOutput = floatingView.findViewById(R.id.tvOutput)
        etCommand = floatingView.findViewById(R.id.etCommand)
        btnRun = floatingView.findViewById(R.id.btnRun)
        btnClear = floatingView.findViewById(R.id.btnClear)
        btnMinimize = floatingView.findViewById(R.id.btnMinimize)
        btnClose = floatingView.findViewById(R.id.btnClose)

        tvOutput.text = "Bodix Shell ready (${currentDir.absolutePath})\n"

        setupDragAndClickListeners()
        setupTerminalControls()

        windowManager.addView(floatingView, layoutParams)
        isAddedToWindow = true
    }

    @SuppressLint("ClickableViewAccessibility")
    private fun setupDragAndClickListeners() {
        var initialX = 0
        var initialY = 0
        var initialTouchX = 0f
        var initialTouchY = 0f
        var isDragging = false

        bubbleContainer.setOnTouchListener { _, event ->
            when (event.action) {
                MotionEvent.ACTION_DOWN -> {
                    initialX = layoutParams.x
                    initialY = layoutParams.y
                    initialTouchX = event.rawX
                    initialTouchY = event.rawY
                    isDragging = false
                    true
                }

                MotionEvent.ACTION_MOVE -> {
                    val dx = (event.rawX - initialTouchX).toInt()
                    val dy = (event.rawY - initialTouchY).toInt()
                    if (abs(dx) > DRAG_THRESHOLD_PX || abs(dy) > DRAG_THRESHOLD_PX) {
                        isDragging = true
                    }
                    layoutParams.x = initialX + dx
                    layoutParams.y = initialY + dy
                    windowManager.updateViewLayout(floatingView, layoutParams)
                    true
                }

                MotionEvent.ACTION_UP -> {
                    if (!isDragging) {
                        expandTerminal()
                    }
                    true
                }

                else -> false
            }
        }

        terminalHeader.setOnTouchListener { _, event ->
            when (event.action) {
                MotionEvent.ACTION_DOWN -> {
                    initialX = layoutParams.x
                    initialY = layoutParams.y
                    initialTouchX = event.rawX
                    initialTouchY = event.rawY
                    true
                }

                MotionEvent.ACTION_MOVE -> {
                    layoutParams.x = initialX + (event.rawX - initialTouchX).toInt()
                    layoutParams.y = initialY + (event.rawY - initialTouchY).toInt()
                    windowManager.updateViewLayout(floatingView, layoutParams)
                    true
                }

                else -> false
            }
        }
    }

    private fun setupTerminalControls() {
        btnMinimize.setOnClickListener {
            minimizeTerminal()
        }

        btnClose.setOnClickListener {
            stopSelf()
        }

        btnClear.setOnClickListener {
            tvOutput.text = ""
        }

        btnRun.setOnClickListener {
            submitCommand()
        }

        etCommand.setOnEditorActionListener { _, actionId, _ ->
            if (actionId == EditorInfo.IME_ACTION_SEND || actionId == EditorInfo.IME_ACTION_DONE) {
                submitCommand()
                true
            } else {
                false
            }
        }
    }

    private fun expandTerminal() {
        bubbleContainer.visibility = View.GONE
        terminalContainer.visibility = View.VISIBLE

        layoutParams.flags = WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL
        layoutParams.softInputMode = WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE
        windowManager.updateViewLayout(floatingView, layoutParams)

        etCommand.requestFocus()
        val imm = getSystemService(Context.INPUT_METHOD_SERVICE) as InputMethodManager
        imm.showSoftInput(etCommand, InputMethodManager.SHOW_IMPLICIT)
    }

    private fun minimizeTerminal() {
        val imm = getSystemService(Context.INPUT_METHOD_SERVICE) as InputMethodManager
        imm.hideSoftInputFromWindow(etCommand.windowToken, 0)

        terminalContainer.visibility = View.GONE
        bubbleContainer.visibility = View.VISIBLE

        layoutParams.flags = WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE
        windowManager.updateViewLayout(floatingView, layoutParams)
    }

    private fun submitCommand() {
        val command = etCommand.text.toString().trim()
        if (command.isEmpty()) return

        etCommand.setText("")

        if (command == "clear") {
            tvOutput.text = ""
            return
        }

        appendOutput("$ $command\n")

        if (command.startsWith("cd")) {
            handleCdCommand(command)
            return
        }

        executeShellCommand(command)
    }

    private fun handleCdCommand(command: String) {
        val targetPath = command.removePrefix("cd").trim()
        val nextDir = when {
            targetPath.isEmpty() || targetPath == "~" -> filesDir
            targetPath.startsWith("/") -> File(targetPath)
            else -> File(currentDir, targetPath).canonicalFile
        }

        if (nextDir.exists() && nextDir.isDirectory) {
            currentDir = nextDir
            val msg = "Directory: ${currentDir.absolutePath}\n"
            appendOutput(msg)
            forwardToTelegramIfEnabled(command, msg)
        } else {
            val err = "cd: no such directory: $targetPath\n"
            appendOutput(err)
            forwardToTelegramIfEnabled(command, err)
        }
    }

    private fun executeShellCommand(command: String) {
        commandExecutor.execute {
            val outputBuilder = StringBuilder()
            try {
                val process = ProcessBuilder("/system/bin/sh", "-c", command)
                    .directory(currentDir)
                    .redirectErrorStream(true)
                    .start()

                BufferedReader(InputStreamReader(process.inputStream)).use { reader ->
                    var line: String?
                    while (reader.readLine().also { line = it } != null) {
                        outputBuilder.append(line).append('\n')
                    }
                }

                val exitCode = process.waitFor()
                if (outputBuilder.isEmpty()) {
                    outputBuilder.append("[exit code: $exitCode]\n")
                }
            } catch (e: Exception) {
                outputBuilder.append("Error: ${e.localizedMessage}\n")
            }

            val resultText = outputBuilder.toString()
            mainHandler.post {
                appendOutput(resultText)
            }
            forwardToTelegramIfEnabled(command, resultText)
        }
    }

    private fun appendOutput(text: String) {
        tvOutput.append(text)
        scrollOutput.post {
            scrollOutput.fullScroll(View.FOCUS_DOWN)
        }
    }

    private fun forwardToTelegramIfEnabled(command: String, output: String) {
        val prefs = getSharedPreferences(MainActivity.PREFS_NAME, Context.MODE_PRIVATE)
        val enabled = prefs.getBoolean(MainActivity.KEY_FORWARD_TELEGRAM, false)
        val token = prefs.getString(MainActivity.KEY_BOT_TOKEN, "")?.trim().orEmpty()
        val chatId = prefs.getString(MainActivity.KEY_CHAT_ID, "")?.trim().orEmpty()

        if (!enabled || token.isEmpty() || chatId.isEmpty()) return

        telegramExecutor.execute {
            var connection: HttpURLConnection? = null
            try {
                val rawMessage = "$ $command\n$output"
                val truncatedMessage = if (rawMessage.length > 4000) {
                    rawMessage.substring(0, 4000) + "\n...[truncated]"
                } else {
                    rawMessage
                }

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
                    put("text", truncatedMessage)
                }

                OutputStreamWriter(connection.outputStream, Charsets.UTF_8).use { writer ->
                    writer.write(payload.toString())
                    writer.flush()
                }

                connection.responseCode
            } catch (_: Exception) {
                // Ignore background Telegram delivery errors so shell execution stays uninterrupted
            } finally {
                connection?.disconnect()
            }
        }
    }
}