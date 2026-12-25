package com.jokebear.pet

import android.accessibilityservice.AccessibilityService
import android.os.SystemClock
import android.view.accessibility.AccessibilityEvent
import java.util.ArrayDeque

/**
 * Minimal privacy-safe AccessibilityService:
 * - canRetrieveWindowContent="false"
 * - NEVER inspects event.text or event.source
 * - Only records local timestamps of TYPE_VIEW_TEXT_CHANGED to detect typing & typing speed.
 */
class TypingAccessibilityService : AccessibilityService() {

    private val recentTimestamps = ArrayDeque<Long>()

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {
        if (event?.eventType != AccessibilityEvent.TYPE_VIEW_TEXT_CHANGED) return
        val now = SystemClock.elapsedRealtime()
        recentTimestamps.addLast(now)
        while (recentTimestamps.isNotEmpty() && now - recentTimestamps.first() > SPEED_WINDOW_MS) {
            recentTimestamps.removeFirst()
        }
        val frantic = recentTimestamps.size >= FRANTIC_THRESHOLD
        listener?.invoke(frantic)
    }

    override fun onInterrupt() {
        recentTimestamps.clear()
    }

    override fun onDestroy() {
        recentTimestamps.clear()
        super.onDestroy()
    }

    companion object {
        private const val SPEED_WINDOW_MS = 1000L
        private const val FRANTIC_THRESHOLD = 5

        @Volatile
        var listener: ((isFrantic: Boolean) -> Unit)? = null
    }
}
