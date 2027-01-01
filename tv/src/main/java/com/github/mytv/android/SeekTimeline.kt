package com.github.mytv.android

import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlin.math.abs

/** One sequence of remote key events. All positions and timestamps are in milliseconds. */
internal class SeekTimeline(
    val start: Long,
    val end: Long,
    position: Long,
    val mode: Int,
    now: Long = end,
) {
    companion object {
        const val MEDIA = 0
        const val REPLAY = 1
        const val LIVE = 2
        const val STEP = 15_000L
        const val REPEAT_MS = 400L
        const val SETTLE_MS = 500L
    }

    val playableEnd = if (mode == LIVE) now.coerceIn(start, end) else end
    val origin = position.coerceIn(start, playableEnd)
    var target = origin
        private set
    var dueAt = 0L
        private set
    private var lastStep = -REPEAT_MS
    private var direction = 0

    // Repeats that do not move the cursor still postpone the single stream reload.
    fun signal(forward: Boolean, repeat: Boolean, uptime: Long) {
        dueAt = uptime + SETTLE_MS
        val sign = if (forward) 1 else -1
        if (repeat && direction == sign && uptime - lastStep < REPEAT_MS) return
        lastStep = uptime
        direction = sign
        val next = (target + sign * STEP).coerceIn(start, playableEnd)
        target = when {
            mode == LIVE && forward && playableEnd - next < 10_000L -> playableEnd
            // Finite replay URLs require at least a minute of playable material.
            mode == REPLAY && forward -> maxOf(target, minOf(next, end - 60_000L))
            mode == REPLAY && next < target -> minOf(next, maxOf(start, end - 60_000L))
            else -> next
        }
    }

    val atLiveEdge get() = mode == LIVE && target == playableEnd
    val changed get() = target != origin

    val right: Long get() = if (end == Long.MAX_VALUE) maxOf(origin, target) + 60_000L else end
    val left get() = start

    fun fraction(value: Long): Float =
        ((value - left).toDouble() / (right - left).coerceAtLeast(1L)).coerceIn(0.0, 1.0).toFloat()

    fun label(value: Long): String {
        if (mode == MEDIA) {
            val seconds = value / 1000L
            return String.format(Locale.US, "%02d:%02d:%02d", seconds / 3600, seconds / 60 % 60, seconds % 60)
        }
        val day = SimpleDateFormat("yyyyMMdd", Locale.US)
        val pattern = if (day.format(Date(left)) != day.format(Date(right))) "MM/dd HH:mm:ss" else "HH:mm:ss"
        return SimpleDateFormat(pattern, Locale.US).format(Date(value))
    }

    fun offset(): String {
        val seconds = abs(target - origin) / 1000L
        val sign = if (target < origin) "−" else "+"
        return String.format(Locale.US, "%s%02d:%02d", sign, seconds / 60, seconds % 60)
    }
}
