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
    private var currentBattery: BatterySnapshot = BatterySnapshot(100, false)
    private var autoStateIndex = 0
    private var stateBeforeTemp: PetState = PetState.IDLE

    private val autoCycleRunnable = object : Runnable {
        override fun run() {
            if (shouldAutoCycle()) {
                val list = PetState.autoCycleStates
                autoStateIndex = (autoStateIndex + 1) % list.size
                applyState(list[autoStateIndex])
            }
            handler.postDelayed(this, AUTO_CYCLE_INTERVAL_MS)
        }
    }

    private val restoreTempStateRunnable = Runnable {
        if (petView?.getPetState() == PetState.POKE) {
            applyEffectiveState()
        }
    }

    override fun onCreate() {
        super.onCreate()
        prefs = PetPreferences(this)
        windowManager = getSystemService(Context.WINDOW_SERVICE) as WindowManager
        createNotificationChannel()
        val fgsType = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE
        } else {
            0
        }
        ServiceCompat.startForeground(this, NOTIFICATION_ID, buildNotification(), fgsType)

        batteryMonitor = BatteryStateMonitor(this) { snapshot ->
            currentBattery = snapshot
            if (prefs.batteryLink && prefs.lockedStateId == null &&
                petView?.getPetState() != PetState.DRAG &&
                petView?.getPetState() != PetState.POKE
            ) {
                applyEffectiveState()
            }
        }
        batteryMonitor.start()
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
                applyEffectiveState()
                restartAutoCycleTimer()
                refreshNotification()
            }

            ACTION_SET_STATE -> {
                val stateId = intent.getStringExtra(EXTRA_STATE_ID)
                prefs.lockedStateId = stateId
                ensureOverlayAttached()
                applyEffectiveState()
                restartAutoCycleTimer()
                notifyStateBroadcast()
            }

            else -> {
                prefs.overlayEnabled = true
                isHidden = false
                ensureOverlayAttached()
                updateWindowFlagsAndAppearance()
                applyEffectiveState()
                restartAutoCycleTimer()
                refreshNotification()
            }
        }
        return START_STICKY
    }

    override fun onDestroy() {
        handler.removeCallbacksAndMessages(null)
        batteryMonitor.stop()
        dismissQuickMenu()
        removeOverlay()
        super.onDestroy()
    }

    override fun onBind(intent: Intent?): IBinder? = null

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
        val longPressRunnable = Runnable {
            if (petView?.getPetState() != PetState.DRAG) {
                toggleQuickMenu()
            }
        }

        var downRawX = 0f
        var downRawY = 0f
        var startWinX = 0
        var startWinY = 0
        var dragging = false
        var longPressed = false

        val guardedLongPress = Runnable {
            longPressed = true
            longPressRunnable.run()
        }

        view.setOnTouchListener { _, event ->
            if (prefs.clickThrough) return@setOnTouchListener false
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    downRawX = event.rawX
                    downRawY = event.rawY
                    startWinX = params.x
                    startWinY = params.y
                    dragging = false
                    longPressed = false
                    handler.postDelayed(guardedLongPress, ViewConfiguration.getLongPressTimeout().toLong())
                    true
                }

                MotionEvent.ACTION_MOVE -> {
                    val dx = (event.rawX - downRawX).toInt()
                    val dy = (event.rawY - downRawY).toInt()
                    if (!dragging && (abs(dx) > touchSlop || abs(dy) > touchSlop)) {
                        dragging = true
                        handler.removeCallbacks(guardedLongPress)
                        dismissQuickMenu()
                        stateBeforeTemp = view.getPetState()
                        applyState(PetState.DRAG)
                    }
                    if (dragging) {
                        val (sw, sh) = getScreenSize()
                        params.x = (startWinX + dx).coerceIn(0, (sw - params.width).coerceAtLeast(0))
                        params.y = (startWinY + dy).coerceIn(0, (sh - params.height).coerceAtLeast(0))
                        runCatching { windowManager.updateViewLayout(view, params) }
                    }
                    true
                }

                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                    handler.removeCallbacks(guardedLongPress)
                    if (dragging) {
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
                        applyEffectiveState()
                    } else if (!longPressed && event.actionMasked == MotionEvent.ACTION_UP) {
                        dismissQuickMenu()
                        triggerPokeReaction()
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

        addActionChip("自动", selected = prefs.lockedStateId == null) {
            prefs.lockedStateId = null
            applyEffectiveState()
            restartAutoCycleTimer()
            notifyStateBroadcast()
        }
        PetState.menuStates.forEach { st ->
            addActionChip(st.label, selected = prefs.lockedStateId == st.id) {
                prefs.lockedStateId = st.id
                applyState(st)
                notifyStateBroadcast()
            }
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

    private fun triggerPokeReaction() {
        handler.removeCallbacks(restoreTempStateRunnable)
        stateBeforeTemp = petView?.getPetState() ?: PetState.IDLE
        applyState(PetState.POKE)
        handler.postDelayed(restoreTempStateRunnable, 2200L)
    }

    private fun shouldAutoCycle(): Boolean {
        if (!prefs.autoCycle) return false
        if (prefs.lockedStateId != null) return false
        if (prefs.batteryLink && (currentBattery.isLowBattery || currentBattery.isCharging)) return false
        val st = petView?.getPetState()
        return st != PetState.DRAG && st != PetState.POKE
    }

    private fun applyEffectiveState() {
        val locked = PetState.fromId(prefs.lockedStateId)
        if (locked != null) {
            applyState(locked)
            return
        }
        if (prefs.batteryLink) {
            when {
                currentBattery.isLowBattery -> {
                    applyState(PetState.SWEAT)
                    return
                }
                currentBattery.isCharging -> {
                    applyState(PetState.REST)
                    return
                }
            }
        }
        val list = PetState.autoCycleStates
        applyState(list[autoStateIndex % list.size])
    }

    private fun applyState(state: PetState) {
        petView?.setPetState(state)
    }

    private fun restartAutoCycleTimer() {
        handler.removeCallbacks(autoCycleRunnable)
        if (prefs.autoCycle) {
            handler.postDelayed(autoCycleRunnable, AUTO_CYCLE_INTERVAL_MS)
        }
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
        private const val AUTO_CYCLE_INTERVAL_MS = 22_000L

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
