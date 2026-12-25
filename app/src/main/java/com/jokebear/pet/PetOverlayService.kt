package com.jokebear.pet

import android.annotation.SuppressLint
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.graphics.Color
import android.graphics.PixelFormat
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.SystemClock
import android.provider.Settings
import android.util.DisplayMetrics
import android.util.TypedValue
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import android.view.WindowManager
import android.widget.LinearLayout
import android.widget.TextView
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import java.util.Calendar
import kotlin.math.abs

class PetOverlayService : Service() {

    private lateinit var prefs: PetPreferences
    private lateinit var windowManager: WindowManager
    private lateinit var batteryMonitor: BatteryStateMonitor

    private val handler = Handler(Looper.getMainLooper())
    private var petView: PetOverlayView? = null
    private var petParams: WindowManager.LayoutParams? = null
    private var menuView: LinearLayout? = null
    private var menuParams: WindowManager.LayoutParams? = null

    private var isHidden = false
    private var isDragging = false
    private var currentBattery: BatterySnapshot = BatterySnapshot(100, false)

    // Trigger timestamps (monotonic elapsedRealtime)
    private var lastInteractionAtMs: Long = 0L
    private var tempOverrideState: PetState? = null
    private var tempOverrideUntilMs: Long = 0L

    private var typingActive: Boolean = false
    private var typingFrantic: Boolean = false

    // One-shot meal/hour window deduplication keys
    private var lastMealWindowKey: String? = null
    private var lastSipHourKey: String? = null
    private var scheduledState: PetState? = null
    private var scheduledUntilMs: Long = 0L

    private val periodicCheckRunnable = object : Runnable {
        override fun run() {
            evaluateState()
            handler.postDelayed(this, TRIGGER_CHECK_INTERVAL_MS)
        }
    }

    private val clearTempRunnable = Runnable {
        val now = SystemClock.elapsedRealtime()
        if (now >= tempOverrideUntilMs) {
            tempOverrideState = null
            evaluateState()
        }
    }

    private val typingTimeoutRunnable = Runnable {
        typingActive = false
        typingFrantic = false
        evaluateState()
    }

    override fun onCreate() {
        super.onCreate()
        prefs = PetPreferences(this)
        windowManager = getSystemService(Context.WINDOW_SERVICE) as WindowManager
        lastInteractionAtMs = SystemClock.elapsedRealtime()

        createNotificationChannel()
        val fgsType = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE
        } else {
            0
        }
        ServiceCompat.startForeground(this, NOTIFICATION_ID, buildNotification(), fgsType)

        batteryMonitor = BatteryStateMonitor(this) { snapshot ->
            currentBattery = snapshot
            evaluateState()
        }
        batteryMonitor.start()

        TypingAccessibilityService.listener = { frantic ->
            handler.post { onTypingEvent(frantic) }
        }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (!Settings.canDrawOverlays(this)) {
            prefs.overlayEnabled = false
            stopSelf()
            return START_NOT_STICKY
        }

        when (intent?.action) {
            ACTION_STOP -> {
                prefs.overlayEnabled = false
                stopSelf()
                return START_NOT_STICKY
            }

            ACTION_TOGGLE_LOCK -> {
                prefs.clickThrough = !prefs.clickThrough
                dismissQuickMenu()
                updateWindowFlagsAndAppearance()
                refreshNotification()
                notifyStateBroadcast()
            }

            ACTION_TOGGLE_HIDE -> {
                isHidden = !isHidden
                dismissQuickMenu()
                petView?.visibility = if (isHidden) View.GONE else View.VISIBLE
                refreshNotification()
            }

            ACTION_APPLY_SETTINGS -> {
                ensureOverlayAttached()
                updateWindowFlagsAndAppearance()
                evaluateState()
                restartPeriodicCheck()
                refreshNotification()
            }

            ACTION_SET_STATE -> {
                val stateId = intent.getStringExtra(EXTRA_STATE_ID)
                prefs.lockedStateId = stateId
                tempOverrideState = null
                ensureOverlayAttached()
                evaluateState()
                restartPeriodicCheck()
                notifyStateBroadcast()
            }

            else -> {
                prefs.overlayEnabled = true
                isHidden = false
                lastInteractionAtMs = SystemClock.elapsedRealtime()
                ensureOverlayAttached()
                updateWindowFlagsAndAppearance()
                evaluateState()
                restartPeriodicCheck()
                refreshNotification()
            }
        }
        return START_STICKY
    }

    override fun onDestroy() {
        TypingAccessibilityService.listener = null
        handler.removeCallbacksAndMessages(null)
        batteryMonitor.stop()
        dismissQuickMenu()
        removeOverlay()
        super.onDestroy()
    }

    override fun onBind(intent: Intent?): IBinder? = null

    private fun onTypingEvent(frantic: Boolean) {
        val now = SystemClock.elapsedRealtime()
        lastInteractionAtMs = now
        typingActive = true
        typingFrantic = frantic
        handler.removeCallbacks(typingTimeoutRunnable)
        handler.postDelayed(typingTimeoutRunnable, TYPING_TIMEOUT_MS)
        evaluateState()
    }

    private fun triggerTempState(state: PetState, durationMs: Long) {
        val now = SystemClock.elapsedRealtime()
        lastInteractionAtMs = now
        tempOverrideState = state
        tempOverrideUntilMs = now + durationMs
        handler.removeCallbacks(clearTempRunnable)
        handler.postDelayed(clearTempRunnable, durationMs)
        evaluateState()
    }

    /**
     * Pure trigger-based priority engine (no random rotation, no text bubbles):
     * P1: Temporary interactions (DRAG > POKE / manual feed SIP/SNACK)
     * P2: Manual locked state (if user pinned a specific pose)
     * P3: Real keyboard typing (frantic >=5/s -> SWEAT, normal -> TYPE)
     * P4: System battery state (low <=20% -> SWEAT, charging -> REST)
     * P5: Schedule & idle triggers (late night -> REST, idle 15m -> REST, meal -> SNACK, top of hour -> SIP)
     * P6: Default quiet IDLE
     */
    private fun evaluateState() {
        val view = petView ?: return
        val nowElapsed = SystemClock.elapsedRealtime()

        // P1: Dragging
        if (isDragging) {
            view.setPetState(PetState.DRAG)
            return
        }

        // P1: Temporary interaction (poke / 9s manual feed)
        val temp = tempOverrideState
        if (temp != null && nowElapsed < tempOverrideUntilMs) {
            view.setPetState(temp)
            return
        } else if (temp != null) {
            tempOverrideState = null
        }

        // P2: Real keyboard typing takes priority over locked idle/schedule so bear follows your hands
        if (typingActive) {
            view.setPetState(if (typingFrantic) PetState.SWEAT else PetState.TYPE)
            return
        }

        // P3: Manual pinned pose
        PetState.fromId(prefs.lockedStateId)?.let { pinned ->
            view.setPetState(pinned)
            return
        }

        // P4: Battery state triggers
        if (prefs.batteryLink) {
            if (currentBattery.isLowBattery) {
                view.setPetState(PetState.SWEAT)
                return
            }
            if (currentBattery.isCharging) {
                view.setPetState(PetState.REST)
                return
            }
        }

        // P5: Schedule & idle triggers
        if (prefs.scheduleTrigger) {
            val cal = Calendar.getInstance()
            val hour = cal.get(Calendar.HOUR_OF_DAY)
            val minute = cal.get(Calendar.MINUTE)
            val minuteOfDay = hour * 60 + minute
            val dayKey = "${cal.get(Calendar.YEAR)}-${cal.get(Calendar.DAY_OF_YEAR)}"

            // Late night 23:30 - 07:00 -> REST
            if (minuteOfDay >= 23 * 60 + 30 || minuteOfDay < 7 * 60) {
                view.setPetState(PetState.REST)
                return
            }

            // Active meal/hour triggered window
            val activeSched = scheduledState
            if (activeSched != null && nowElapsed < scheduledUntilMs) {
                view.setPetState(activeSched)
                return
            } else if (activeSched != null) {
                scheduledState = null
            }

            // Mealtime windows: 11:30-13:30 (lunch) & 17:30-19:30 (dinner) -> 3 min SNACK once per window
            val mealWindow = when (minuteOfDay) {
                in (11 * 60 + 30)..(13 * 60 + 30) -> "$dayKey-lunch"
                in (17 * 60 + 30)..(19 * 60 + 30) -> "$dayKey-dinner"
                else -> null
            }
            if (mealWindow != null && mealWindow != lastMealWindowKey) {
                lastMealWindowKey = mealWindow
                scheduledState = PetState.SNACK
                scheduledUntilMs = nowElapsed + MEAL_DURATION_MS
                view.setPetState(PetState.SNACK)
                return
            }

            // Hourly sip reminder: top of hour (minute 0..1) -> 2 min SIP once per hour
            val hourKey = "$dayKey-h$hour"
            if (minute in 0..1 && hourKey != lastSipHourKey && mealWindow == null) {
                lastSipHourKey = hourKey
                scheduledState = PetState.SIP
                scheduledUntilMs = nowElapsed + SIP_REMINDER_DURATION_MS
                view.setPetState(PetState.SIP)
                return
            }

            // 15 minutes with no touch/typing -> REST
            if (nowElapsed - lastInteractionAtMs >= IDLE_SLEEP_TIMEOUT_MS) {
                view.setPetState(PetState.REST)
                return
            }
        }

        // P6: Default quiet IDLE
        view.setPetState(PetState.IDLE)
    }

    @SuppressLint("ClickableViewAccessibility")
    private fun ensureOverlayAttached() {
        if (petView != null) return

        val view = PetOverlayView(this)
        val sizePx = computePetSizePx()
        val (screenW, screenH) = getScreenSize()

        val initialX = if (prefs.posX != PetPreferences.UNSET_POS) {
            prefs.posX.coerceIn(0, (screenW - sizePx).coerceAtLeast(0))
        } else {
            (screenW - sizePx - dp(16f)).coerceAtLeast(0)
        }
        val initialY = if (prefs.posY != PetPreferences.UNSET_POS) {
            prefs.posY.coerceIn(0, (screenH - sizePx).coerceAtLeast(0))
        } else {
            (screenH * 0.58f).toInt().coerceIn(0, (screenH - sizePx).coerceAtLeast(0))
        }

        val params = WindowManager.LayoutParams(
            sizePx,
            sizePx,
            overlayWindowType(),
            buildOverlayFlags(),
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.TOP or Gravity.START
            x = initialX
            y = initialY
        }

        val touchSlop = ViewConfiguration.get(this).scaledTouchSlop
        var downRawX = 0f
        var downRawY = 0f
        var startWinX = 0
        var startWinY = 0
        var moved = false
        var longPressed = false

        val guardedLongPress = Runnable {
            longPressed = true
            if (!isDragging) {
                lastInteractionAtMs = SystemClock.elapsedRealtime()
                toggleQuickMenu()
            }
        }

        view.setOnTouchListener { _, event ->
            if (prefs.clickThrough) return@setOnTouchListener false
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    downRawX = event.rawX
                    downRawY = event.rawY
                    startWinX = params.x
                    startWinY = params.y
                    moved = false
                    longPressed = false
                    lastInteractionAtMs = SystemClock.elapsedRealtime()
                    handler.postDelayed(guardedLongPress, ViewConfiguration.getLongPressTimeout().toLong())
                    true
                }

                MotionEvent.ACTION_MOVE -> {
                    val dx = (event.rawX - downRawX).toInt()
                    val dy = (event.rawY - downRawY).toInt()
                    if (!moved && (abs(dx) > touchSlop || abs(dy) > touchSlop)) {
                        moved = true
                        isDragging = true
                        handler.removeCallbacks(guardedLongPress)
                        dismissQuickMenu()
                        evaluateState()
                    }
                    if (moved) {
                        val (sw, sh) = getScreenSize()
                        params.x = (startWinX + dx).coerceIn(0, (sw - params.width).coerceAtLeast(0))
                        params.y = (startWinY + dy).coerceIn(0, (sh - params.height).coerceAtLeast(0))
                        runCatching { windowManager.updateViewLayout(view, params) }
                    }
                    true
                }

                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                    handler.removeCallbacks(guardedLongPress)
                    if (moved) {
                        isDragging = false
                        val (sw, _) = getScreenSize()
                        if (prefs.edgeSnap) {
                            val snapThreshold = dp(28f)
                            val rightEdge = (sw - params.width).coerceAtLeast(0)
                            if (params.x < snapThreshold) {
                                params.x = dp(4f)
                            } else if (rightEdge - params.x < snapThreshold) {
                                params.x = (rightEdge - dp(4f)).coerceAtLeast(0)
                            }
                            runCatching { windowManager.updateViewLayout(view, params) }
                        }
                        prefs.posX = params.x
                        prefs.posY = params.y
                        lastInteractionAtMs = SystemClock.elapsedRealtime()
                        evaluateState()
                    } else if (!longPressed && event.actionMasked == MotionEvent.ACTION_UP) {
                        dismissQuickMenu()
                        triggerTempState(PetState.POKE, POKE_DURATION_MS)
                    }
                    true
                }

                else -> false
            }
        }

        petView = view
        petParams = params
        view.alpha = prefs.petAlpha
        view.visibility = if (isHidden) View.GONE else View.VISIBLE
        windowManager.addView(view, params)
        view.startAnimation()
    }

    private fun updateWindowFlagsAndAppearance() {
        val view = petView ?: return
        val params = petParams ?: return
        val newSize = computePetSizePx()
        val (sw, sh) = getScreenSize()
        params.width = newSize
        params.height = newSize
        params.flags = buildOverlayFlags()
        params.x = params.x.coerceIn(0, (sw - newSize).coerceAtLeast(0))
        params.y = params.y.coerceIn(0, (sh - newSize).coerceAtLeast(0))
        view.alpha = prefs.petAlpha
        runCatching { windowManager.updateViewLayout(view, params) }
    }

    private fun removeOverlay() {
        petView?.let { view ->
            view.releaseBitmaps()
            runCatching { windowManager.removeView(view) }
        }
        petView = null
        petParams = null
    }

    private fun toggleQuickMenu() {
        if (menuView != null) {
            dismissQuickMenu()
            return
        }
        val anchor = petParams ?: return
        val (sw, sh) = getScreenSize()

        val row = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setBackgroundResource(R.drawable.bg_menu_pill)
            val hp = dp(8f)
            val vp = dp(6f)
            setPadding(hp, vp, hp, vp)
        }

        fun addActionChip(text: String, selected: Boolean = false, onClick: () -> Unit) {
            val tv = TextView(this).apply {
                this.text = text
                textSize = 12f
                setTextColor(if (selected) Color.WHITE else Color.parseColor("#181818"))
                setBackgroundColor(if (selected) Color.parseColor("#181818") else Color.TRANSPARENT)
                val px = dp(8f)
                val py = dp(4f)
                setPadding(px, py, px, py)
                setOnClickListener {
                    dismissQuickMenu()
                    onClick()
                }
            }
            row.addView(tv)
        }

        addActionChip("触发", selected = prefs.lockedStateId == null) {
            prefs.lockedStateId = null
            tempOverrideState = null
            lastInteractionAtMs = SystemClock.elapsedRealtime()
            evaluateState()
            notifyStateBroadcast()
        }
        addActionChip("喝水") {
            triggerTempState(PetState.SIP, FEED_DURATION_MS)
        }
        addActionChip("汉堡") {
            triggerTempState(PetState.SNACK, FEED_DURATION_MS)
        }
        addActionChip("打字", selected = prefs.lockedStateId == PetState.TYPE.id) {
            prefs.lockedStateId = PetState.TYPE.id
            evaluateState()
            notifyStateBroadcast()
        }
        addActionChip("休息", selected = prefs.lockedStateId == PetState.REST.id) {
            prefs.lockedStateId = PetState.REST.id
            evaluateState()
            notifyStateBroadcast()
        }
        addActionChip("穿透") {
            prefs.clickThrough = true
            updateWindowFlagsAndAppearance()
            refreshNotification()
            notifyStateBroadcast()
        }
        addActionChip("关") {
            prefs.overlayEnabled = false
            stopSelf()
        }

        val params = WindowManager.LayoutParams(
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.WRAP_CONTENT,
            overlayWindowType(),
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.TOP or Gravity.START
            x = (anchor.x - dp(60f)).coerceIn(dp(8f), (sw - dp(320f)).coerceAtLeast(dp(8f)))
            val aboveY = anchor.y - dp(46f)
            y = if (aboveY >= dp(28f)) aboveY else (anchor.y + anchor.height + dp(6f)).coerceAtMost(sh - dp(60f))
        }

        menuView = row
        menuParams = params
        runCatching { windowManager.addView(row, params) }
    }

    private fun dismissQuickMenu() {
        menuView?.let { runCatching { windowManager.removeView(it) } }
        menuView = null
        menuParams = null
    }

    private fun restartPeriodicCheck() {
        handler.removeCallbacks(periodicCheckRunnable)
        handler.postDelayed(periodicCheckRunnable, TRIGGER_CHECK_INTERVAL_MS)
    }

    private fun buildOverlayFlags(): Int {
        var flags = WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
            WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS
        if (prefs.clickThrough) {
            flags = flags or WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE
        }
        return flags
    }

    private fun overlayWindowType(): Int =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY
        } else {
            @Suppress("DEPRECATION")
            WindowManager.LayoutParams.TYPE_PHONE
        }

    private fun computePetSizePx(): Int = dp(BASE_PET_DP * prefs.petScale)

    private fun getScreenSize(): Pair<Int, Int> {
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            val b = windowManager.currentWindowMetrics.bounds
            b.width() to b.height()
        } else {
            val dm = DisplayMetrics()
            @Suppress("DEPRECATION")
            windowManager.defaultDisplay.getMetrics(dm)
            dm.widthPixels to dm.heightPixels
        }
    }

    private fun createNotificationChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val channel = NotificationChannel(
                CHANNEL_ID,
                getString(R.string.notification_channel_name),
                NotificationManager.IMPORTANCE_LOW
            ).apply {
                description = getString(R.string.notification_channel_desc)
                setShowBadge(false)
            }
            val nm = getSystemService(NotificationManager::class.java)
            nm.createNotificationChannel(channel)
        }
    }

    private fun buildNotification(): Notification {
        val openAppIntent = PendingIntent.getActivity(
            this, 0,
            Intent(this, MainActivity::class.java),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )

        val lockLabel = if (prefs.clickThrough) "解锁穿透" else "锁定穿透"
        val hideLabel = if (isHidden) "显示" else "隐藏"

        val lockIntent = servicePendingIntent(1, ACTION_TOGGLE_LOCK)
        val hideIntent = servicePendingIntent(2, ACTION_TOGGLE_HIDE)
        val stopIntent = servicePendingIntent(3, ACTION_STOP)

        val statusText = buildString {
            append(if (isHidden) "已隐藏" else "正在桌面陪伴")
            if (prefs.clickThrough) append(" · 已锁定穿透")
        }

        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_pet_notification)
            .setContentTitle("自嘲熊桌宠")
            .setContentText(statusText)
            .setOngoing(true)
            .setSilent(true)
            .setContentIntent(openAppIntent)
            .addAction(0, lockLabel, lockIntent)
            .addAction(0, hideLabel, hideIntent)
            .addAction(0, "关闭", stopIntent)
            .build()
    }

    private fun refreshNotification() {
        val nm = getSystemService(NotificationManager::class.java)
        nm.notify(NOTIFICATION_ID, buildNotification())
    }

    private fun servicePendingIntent(reqCode: Int, action: String): PendingIntent {
        val intent = Intent(this, PetOverlayService::class.java).apply { this.action = action }
        return PendingIntent.getService(
            this, reqCode, intent,
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )
    }

    private fun notifyStateBroadcast() {
        sendBroadcast(Intent(ACTION_UI_SYNC).setPackage(packageName))
    }

    private fun dp(value: Float): Int =
        TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, value, resources.displayMetrics).toInt()

    companion object {
        const val CHANNEL_ID = "jokebear_overlay_channel"
        const val NOTIFICATION_ID = 1001
        private const val BASE_PET_DP = 112f

        private const val TRIGGER_CHECK_INTERVAL_MS = 15_000L
        private const val TYPING_TIMEOUT_MS = 2_500L
        private const val POKE_DURATION_MS = 2_200L
        private const val FEED_DURATION_MS = 9_000L
        private const val MEAL_DURATION_MS = 3 * 60_000L
        private const val SIP_REMINDER_DURATION_MS = 2 * 60_000L
        private const val IDLE_SLEEP_TIMEOUT_MS = 15 * 60_000L

        const val ACTION_START = "com.jokebear.pet.action.START"
        const val ACTION_STOP = "com.jokebear.pet.action.STOP"
        const val ACTION_TOGGLE_LOCK = "com.jokebear.pet.action.TOGGLE_LOCK"
        const val ACTION_TOGGLE_HIDE = "com.jokebear.pet.action.TOGGLE_HIDE"
        const val ACTION_APPLY_SETTINGS = "com.jokebear.pet.action.APPLY_SETTINGS"
        const val ACTION_SET_STATE = "com.jokebear.pet.action.SET_STATE"
        const val ACTION_UI_SYNC = "com.jokebear.pet.action.UI_SYNC"
        const val EXTRA_STATE_ID = "state_id"
    }
}
