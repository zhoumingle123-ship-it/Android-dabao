package com.jokebear.pet

import android.Manifest
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.view.View
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.SeekBar
import android.widget.TextView
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import com.google.android.material.button.MaterialButton
import com.google.android.material.chip.Chip
import com.google.android.material.chip.ChipGroup
import com.google.android.material.switchmaterial.SwitchMaterial
import kotlin.math.roundToInt

class MainActivity : AppCompatActivity() {

    private lateinit var prefs: PetPreferences
    private val handler = Handler(Looper.getMainLooper())
    private val previewBitmaps = HashMap<String, Bitmap>()

    private var previewState: PetState = PetState.IDLE
    private var previewFrameIdx = 0

    private lateinit var ivPreviewBear: ImageView
    private lateinit var tvPreviewStatus: TextView
    private lateinit var btnToggleOverlay: MaterialButton
    private lateinit var tvOverlayPerm: TextView
    private lateinit var btnGrantOverlay: MaterialButton
    private lateinit var rowNotificationPerm: LinearLayout
    private lateinit var tvNotifPerm: TextView
    private lateinit var btnGrantNotif: MaterialButton
    private lateinit var tvAccessPerm: TextView
    private lateinit var btnGrantAccess: MaterialButton
    private lateinit var tvScaleValue: TextView
    private lateinit var seekScale: SeekBar
    private lateinit var tvAlphaValue: TextView
    private lateinit var seekAlpha: SeekBar
    private lateinit var switchClickThrough: SwitchMaterial
    private lateinit var switchScheduleTrigger: SwitchMaterial
    private lateinit var switchBatteryLink: SwitchMaterial
    private lateinit var switchEdgeSnap: SwitchMaterial
    private lateinit var chipGroupStates: ChipGroup

    private val notifLauncher = registerForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { refreshPermissionsUi() }

    private val syncReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            syncUiFromPrefs()
        }
    }

    private val previewRunnable = object : Runnable {
        override fun run() {
            val frames = previewState.frameFiles
            if (frames.isNotEmpty()) {
                val idx = previewFrameIdx % frames.size
                val path = frames[idx]
                loadPreviewBitmap(path)?.let { ivPreviewBear.setImageBitmap(it) }
                previewFrameIdx = (idx + 1) % frames.size
                handler.postDelayed(this, previewState.durationForFrame(idx))
            } else {
                handler.postDelayed(this, 300L)
            }
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_main)
        prefs = PetPreferences(this)

        bindViews()
        setupStateChips()
        setupListeners()
        syncUiFromPrefs()
    }

    override fun onResume() {
        super.onResume()
        refreshPermissionsUi()
        syncUiFromPrefs()
        val filter = IntentFilter(PetOverlayService.ACTION_UI_SYNC)
        ContextCompat.registerReceiver(this, syncReceiver, filter, ContextCompat.RECEIVER_NOT_EXPORTED)
        handler.removeCallbacks(previewRunnable)
        handler.post(previewRunnable)
    }

    override fun onPause() {
        super.onPause()
        runCatching { unregisterReceiver(syncReceiver) }
        handler.removeCallbacks(previewRunnable)
    }

    override fun onDestroy() {
        previewBitmaps.values.forEach { if (!it.isRecycled) it.recycle() }
        previewBitmaps.clear()
        super.onDestroy()
    }

    private fun bindViews() {
        ivPreviewBear = findViewById(R.id.ivPreviewBear)
        tvPreviewStatus = findViewById(R.id.tvPreviewStatus)
        btnToggleOverlay = findViewById(R.id.btnToggleOverlay)
        tvOverlayPerm = findViewById(R.id.tvOverlayPerm)
        btnGrantOverlay = findViewById(R.id.btnGrantOverlay)
        rowNotificationPerm = findViewById(R.id.rowNotificationPerm)
        tvNotifPerm = findViewById(R.id.tvNotifPerm)
        btnGrantNotif = findViewById(R.id.btnGrantNotif)
        tvAccessPerm = findViewById(R.id.tvAccessPerm)
        btnGrantAccess = findViewById(R.id.btnGrantAccess)
        tvScaleValue = findViewById(R.id.tvScaleValue)
        seekScale = findViewById(R.id.seekScale)
        tvAlphaValue = findViewById(R.id.tvAlphaValue)
        seekAlpha = findViewById(R.id.seekAlpha)
        switchClickThrough = findViewById(R.id.switchClickThrough)
        switchScheduleTrigger = findViewById(R.id.switchScheduleTrigger)
        switchBatteryLink = findViewById(R.id.switchBatteryLink)
        switchEdgeSnap = findViewById(R.id.switchEdgeSnap)
        chipGroupStates = findViewById(R.id.chipGroupStates)
    }

    private fun setupStateChips() {
        val autoChip = buildChip("触发", tagValue = null)
        chipGroupStates.addView(autoChip)
        PetState.menuStates.forEach { state ->
            chipGroupStates.addView(buildChip(state.label, tagValue = state.id))
        }
    }

    private fun buildChip(text: String, tagValue: String?): Chip {
        return Chip(this).apply {
            id = View.generateViewId()
            this.text = text
            tag = tagValue
            isCheckable = true
            setOnClickListener {
                val chosenId = tag as? String
                prefs.lockedStateId = chosenId
                previewState = PetState.fromId(chosenId) ?: PetState.IDLE
                previewFrameIdx = 0
                tvPreviewStatus.text = if (chosenId == null) {
                    "当前模式：触发模式（默认待机）"
                } else {
                    "当前动作：${previewState.label}（已固定）"
                }
                if (prefs.overlayEnabled) {
                    sendServiceAction(PetOverlayService.ACTION_SET_STATE) {
                        putExtra(PetOverlayService.EXTRA_STATE_ID, chosenId)
                    }
                }
            }
        }
    }

    private fun setupListeners() {
        btnGrantOverlay.setOnClickListener {
            val intent = Intent(
                Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
                Uri.parse("package:$packageName")
            )
            startActivity(intent)
        }

        btnGrantNotif.setOnClickListener {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                notifLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
            }
        }

        btnGrantAccess.setOnClickListener {
            startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS))
        }

        btnToggleOverlay.setOnClickListener {
            if (!prefs.overlayEnabled) {
                if (!Settings.canDrawOverlays(this)) {
                    Toast.makeText(this, "请先开启悬浮窗权限", Toast.LENGTH_SHORT).show()
                    btnGrantOverlay.performClick()
                    return@setOnClickListener
                }
                prefs.overlayEnabled = true
                startOverlayService(PetOverlayService.ACTION_START)
            } else {
                prefs.overlayEnabled = false
                sendServiceAction(PetOverlayService.ACTION_STOP)
            }
            updateToggleButton()
        }

        seekScale.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(seekBar: SeekBar?, progress: Int, fromUser: Boolean) {
                val scale = (50 + progress) / 100f
                tvScaleValue.text = "${(scale * 100).roundToInt()}%"
                if (fromUser) {
                    prefs.petScale = scale
                    if (prefs.overlayEnabled) sendServiceAction(PetOverlayService.ACTION_APPLY_SETTINGS)
                }
            }
            override fun onStartTrackingTouch(seekBar: SeekBar?) {}
            override fun onStopTrackingTouch(seekBar: SeekBar?) {}
        })

        seekAlpha.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(seekBar: SeekBar?, progress: Int, fromUser: Boolean) {
                val alpha = (30 + progress) / 100f
                tvAlphaValue.text = "${(alpha * 100).roundToInt()}%"
                if (fromUser) {
                    prefs.petAlpha = alpha
                    if (prefs.overlayEnabled) sendServiceAction(PetOverlayService.ACTION_APPLY_SETTINGS)
                }
            }
            override fun onStartTrackingTouch(seekBar: SeekBar?) {}
            override fun onStopTrackingTouch(seekBar: SeekBar?) {}
        })

        switchClickThrough.setOnCheckedChangeListener { buttonView, isChecked ->
            if (!buttonView.isPressed) return@setOnCheckedChangeListener
            prefs.clickThrough = isChecked
            if (prefs.overlayEnabled) sendServiceAction(PetOverlayService.ACTION_APPLY_SETTINGS)
        }

        switchScheduleTrigger.setOnCheckedChangeListener { buttonView, isChecked ->
            if (!buttonView.isPressed) return@setOnCheckedChangeListener
            prefs.scheduleTrigger = isChecked
            if (prefs.overlayEnabled) sendServiceAction(PetOverlayService.ACTION_APPLY_SETTINGS)
        }

        switchBatteryLink.setOnCheckedChangeListener { buttonView, isChecked ->
            if (!buttonView.isPressed) return@setOnCheckedChangeListener
            prefs.batteryLink = isChecked
            if (prefs.overlayEnabled) sendServiceAction(PetOverlayService.ACTION_APPLY_SETTINGS)
        }

        switchEdgeSnap.setOnCheckedChangeListener { buttonView, isChecked ->
            if (!buttonView.isPressed) return@setOnCheckedChangeListener
            prefs.edgeSnap = isChecked
        }
    }

    private fun refreshPermissionsUi() {
        val hasOverlay = Settings.canDrawOverlays(this)
        tvOverlayPerm.text = if (hasOverlay) "悬浮窗权限：已授权" else "悬浮窗权限：未授权"
        tvOverlayPerm.setTextColor(ContextCompat.getColor(this, if (hasOverlay) R.color.bear_ok else R.color.bear_warn))
        btnGrantOverlay.visibility = if (hasOverlay) View.GONE else View.VISIBLE

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            rowNotificationPerm.visibility = View.VISIBLE
            val hasNotif = ContextCompat.checkSelfPermission(
                this, Manifest.permission.POST_NOTIFICATIONS
            ) == PackageManager.PERMISSION_GRANTED
            tvNotifPerm.text = if (hasNotif) "通知栏控制权限：已授权" else "通知栏控制权限：未授权"
            tvNotifPerm.setTextColor(ContextCompat.getColor(this, if (hasNotif) R.color.bear_ok else R.color.bear_warn))
            btnGrantNotif.visibility = if (hasNotif) View.GONE else View.VISIBLE
        } else {
            rowNotificationPerm.visibility = View.GONE
        }

        val hasAccess = isTypingAccessibilityEnabled()
        tvAccessPerm.text = if (hasAccess) "键盘打字感知：已开启" else "键盘打字感知：未开启"
        tvAccessPerm.setTextColor(ContextCompat.getColor(this, if (hasAccess) R.color.bear_ok else R.color.bear_warn))
        btnGrantAccess.visibility = if (hasAccess) View.GONE else View.VISIBLE
    }

    private fun isTypingAccessibilityEnabled(): Boolean {
        val expected = "$packageName/${TypingAccessibilityService::class.java.canonicalName}"
        val enabledServices = Settings.Secure.getString(
            contentResolver,
            Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES
        ) ?: return false
        return enabledServices.split(':').any { it.equals(expected, ignoreCase = true) }
    }

    private fun syncUiFromPrefs() {
        val scalePct = (prefs.petScale * 100).roundToInt()
        seekScale.progress = (scalePct - 50).coerceIn(0, seekScale.max)
        tvScaleValue.text = "$scalePct%"

        val alphaPct = (prefs.petAlpha * 100).roundToInt()
        seekAlpha.progress = (alphaPct - 30).coerceIn(0, seekAlpha.max)
        tvAlphaValue.text = "$alphaPct%"

        switchClickThrough.isChecked = prefs.clickThrough
        switchScheduleTrigger.isChecked = prefs.scheduleTrigger
        switchBatteryLink.isChecked = prefs.batteryLink
        switchEdgeSnap.isChecked = prefs.edgeSnap

        val lockedId = prefs.lockedStateId
        for (i in 0 until chipGroupStates.childCount) {
            val chip = chipGroupStates.getChildAt(i) as? Chip ?: continue
            val matches = (chip.tag as? String) == lockedId
            if (matches) {
                chipGroupStates.check(chip.id)
                break
            }
        }
        previewState = PetState.fromId(lockedId) ?: PetState.IDLE
        tvPreviewStatus.text = if (lockedId == null) {
            "当前模式：触发模式（默认待机）"
        } else {
            "当前动作：${previewState.label}（已固定）"
        }

        updateToggleButton()
    }

    private fun updateToggleButton() {
        btnToggleOverlay.text = if (prefs.overlayEnabled) "关闭桌面自嘲熊" else "开启桌面自嘲熊"
    }

    private fun startOverlayService(action: String) {
        val intent = Intent(this, PetOverlayService::class.java).apply { this.action = action }
        ContextCompat.startForegroundService(this, intent)
    }

    private fun sendServiceAction(action: String, extras: (Intent.() -> Unit)? = null) {
        val intent = Intent(this, PetOverlayService::class.java).apply {
            this.action = action
            extras?.invoke(this)
        }
        startService(intent)
    }

    private fun loadPreviewBitmap(path: String): Bitmap? {
        previewBitmaps[path]?.let { return it }
        return runCatching {
            assets.open(path).use { BitmapFactory.decodeStream(it) }
        }.getOrNull()?.also { previewBitmaps[path] = it }
    }
}
