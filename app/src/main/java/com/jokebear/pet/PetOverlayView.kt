package com.jokebear.pet

import android.animation.ValueAnimator
import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.os.Handler
import android.os.Looper
import android.util.TypedValue
import android.view.Gravity
import android.view.animation.LinearInterpolator
import android.view.animation.OvershootInterpolator
import android.widget.FrameLayout
import android.widget.ImageView
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.sin

class PetOverlayView(context: Context) : FrameLayout(context) {

    private val imageView = ImageView(context).apply {
        scaleType = ImageView.ScaleType.FIT_CENTER
        adjustViewBounds = false
    }

    private val handler = Handler(Looper.getMainLooper())
    private val bitmapCache = HashMap<String, Bitmap>()

    private var currentState: PetState = PetState.IDLE
    private var frameIndex: Int = 0
    private var motionPhase: Float = 0f
    private var popBoost: Float = 0f
    private var motionAnimator: ValueAnimator? = null
    private var popAnimator: ValueAnimator? = null

    private val zzzPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.parseColor("#181818")
        textSize = sp(14f)
        isFakeBoldText = true
        textAlign = Paint.Align.CENTER
    }

    private val frameRunnable = object : Runnable {
        override fun run() {
            val frames = currentState.frameFiles
            if (frames.isNotEmpty()) {
                val nextIdx = (frameIndex + 1) % frames.size
                frameIndex = nextIdx
                applyCurrentFrame()
                handler.postDelayed(this, currentState.durationForFrame(frameIndex))
            }
        }
    }

    init {
        setWillNotDraw(false)
        clipChildren = false
        clipToPadding = false
        val lp = LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT, Gravity.CENTER)
        val pad = dp(6f)
        imageView.setPadding(pad, pad, pad, pad)
        addView(imageView, lp)
        applyCurrentFrame()
    }

    fun startAnimation() {
        handler.removeCallbacks(frameRunnable)
        handler.postDelayed(frameRunnable, currentState.durationForFrame(frameIndex))
        startContinuousMotion()
    }

    fun stopAnimation() {
        handler.removeCallbacks(frameRunnable)
        motionAnimator?.cancel()
        motionAnimator = null
        popAnimator?.cancel()
        popAnimator = null
    }

    fun setPetState(state: PetState) {
        if (currentState == state) return
        currentState = state
        frameIndex = 0
        applyCurrentFrame()
        triggerPopBounce()
        handler.removeCallbacks(frameRunnable)
        handler.postDelayed(frameRunnable, currentState.durationForFrame(0))
        invalidate()
    }

    fun getPetState(): PetState = currentState

    private fun startContinuousMotion() {
        if (motionAnimator != null) return
        motionAnimator = ValueAnimator.ofFloat(0f, (2f * PI).toFloat()).apply {
            duration = 2400L
            repeatCount = ValueAnimator.INFINITE
            interpolator = LinearInterpolator()
            addUpdateListener { anim ->
                motionPhase = anim.animatedValue as Float
                applySmoothTransform()
                if (currentState.badgeText != null) invalidate()
            }
            start()
        }
    }

    private fun triggerPopBounce() {
        popAnimator?.cancel()
        popAnimator = ValueAnimator.ofFloat(1f, 0f).apply {
            duration = 280L
            interpolator = OvershootInterpolator(2.2f)
            addUpdateListener { anim ->
                popBoost = anim.animatedValue as Float
            }
            start()
        }
    }

    private fun applySmoothTransform() {
        val w = imageView.width.toFloat()
        val h = imageView.height.toFloat()
        if (w <= 0f || h <= 0f) return

        val p = motionPhase
        val d = dp(1f).toFloat()

        // Pivot at top-center when pinched/dragged, bottom-center otherwise
        imageView.pivotX = w * 0.5f
        imageView.pivotY = if (currentState == PetState.DRAG) h * 0.08f else h * 0.94f

        var tx = 0f
        var ty = 0f
        var rot = 0f

        // Rigid-body motion only (scaleX = scaleY = 1f) to avoid distorting JokeBear's IP proportions
        when (currentState) {
            PetState.IDLE -> {
                ty = -sin(p) * (1.4f * d)
            }
            PetState.TYPE -> {
                ty = -kotlin.math.abs(sin(p * 6f)) * (1.8f * d)
                rot = sin(p * 3f) * 1.2f
            }
            PetState.SIP -> {
                rot = sin(p) * 2.0f
                ty = -sin(p * 2f) * (1.0f * d)
            }
            PetState.SNACK -> {
                ty = -kotlin.math.abs(sin(p * 4f)) * (1.8f * d)
                rot = sin(p * 2f) * 1.0f
            }
            PetState.REST -> {
                ty = -sin(p) * (1.2f * d)
            }
            PetState.SWEAT -> {
                tx = sin(p * 16f) * (1.5f * d)
                ty = -kotlin.math.abs(cos(p * 8f)) * (1.2f * d)
                rot = sin(p * 10f) * 1.6f
            }
            PetState.DRAG -> {
                rot = sin(p * 3f) * 6.5f
            }
            PetState.POKE -> {
                ty = -kotlin.math.abs(sin(p * 3f)) * (1.6f * d)
                rot = sin(p * 2f) * 1.8f
            }
        }

        // Uniform tiny pop hop on state transition (no aspect-ratio warping)
        val hopY = -popBoost * (4.5f * d)
        imageView.scaleX = 1f
        imageView.scaleY = 1f
        imageView.translationX = tx
        imageView.translationY = ty + hopY
        imageView.rotation = rot
    }

    override fun dispatchDraw(canvas: Canvas) {
        super.dispatchDraw(canvas)
        val badge = currentState.badgeText
        if (badge != null) {
            val offsetY = sin(motionPhase) * dp(5f)
            zzzPaint.alpha = (150 + (sin(motionPhase) * 95).toInt()).coerceIn(85, 255)
            canvas.drawText(
                badge,
                width * 0.78f,
                height * 0.24f + offsetY,
                zzzPaint
            )
        }
    }

    private fun applyCurrentFrame() {
        val path = currentState.frameFiles.getOrNull(frameIndex) ?: return
        val bmp = loadAssetBitmap(path)
        if (bmp != null) {
            imageView.setImageBitmap(bmp)
        }
    }

    private fun loadAssetBitmap(assetPath: String): Bitmap? {
        bitmapCache[assetPath]?.let { return it }
        return runCatching {
            context.assets.open(assetPath).use { stream ->
                BitmapFactory.decodeStream(stream)
            }
        }.getOrNull()?.also { bitmapCache[assetPath] = it }
    }

    fun releaseBitmaps() {
        stopAnimation()
        imageView.setImageDrawable(null)
        bitmapCache.values.forEach { if (!it.isRecycled) it.recycle() }
        bitmapCache.clear()
    }

    private fun dp(value: Float): Int =
        TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, value, resources.displayMetrics).toInt()

    private fun sp(value: Float): Float =
        TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_SP, value, resources.displayMetrics)
}
